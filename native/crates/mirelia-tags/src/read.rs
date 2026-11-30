//! Tag, stream property and artwork reading for the formats lofty supports.
//!
//! Text whose bytes are not trustworthy Unicode (ID3v1, ID3v2 ISO-8859-1 frames, FLAC
//! Vorbis comments that are not UTF-8) is collected as bytes and decoded in one joint
//! `decode_legacy` pass over the fields actually used.

use std::fs::File;
use std::io::{self, BufReader, Seek};
use std::path::Path;

use lofty::config::ParseOptions;
use lofty::error::FileParseError;
use lofty::file::{FileType, TaggedFile, TaggedFileExt};
use lofty::id3::v2::{Frame, TextInformationFrame};
use lofty::picture::{Picture, PictureType};
use lofty::prelude::{Accessor, AudioFile, ItemKey};
use lofty::probe::Probe;
use lofty::{TextEncoding, mpeg::MpegFile};

use crate::legacy::decode_legacy_detail;
use crate::{latin1_bytes, vorbis_raw};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TagInfo {
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub album_artist: Option<String>,
    pub genre: Option<String>,
    pub year: Option<i32>,
    pub track_number: Option<u32>,
    pub disc_number: Option<u32>,
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub channels: u16,
    pub bit_depth: Option<u16>,
    pub has_artwork: bool,
    /// WHATWG name of the encoding `decode_legacy` reported for this file's legacy fields.
    /// None if there were none, or `decode_legacy` reported None (ASCII, UTF-8, or
    /// windows-1252 without a byte in 0x80-0x9F).
    pub legacy_encoding: Option<&'static str>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Artwork {
    pub mime: String,
    pub data: Vec<u8>,
}

#[derive(Debug)]
pub enum TagError {
    Io(io::Error),
    Unsupported(String),
    Malformed(String),
}

impl std::fmt::Display for TagError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Io(e) => write!(f, "I/O error: {e}"),
            Self::Unsupported(m) => write!(f, "unsupported file: {m}"),
            Self::Malformed(m) => write!(f, "malformed file: {m}"),
        }
    }
}

impl std::error::Error for TagError {}

impl From<io::Error> for TagError {
    fn from(e: io::Error) -> Self {
        Self::Io(e)
    }
}

impl From<FileParseError> for TagError {
    fn from(e: FileParseError) -> Self {
        let mut source = std::error::Error::source(&e);
        while let Some(s) = source {
            if let Some(io_err) = s.downcast_ref::<io::Error>() {
                return Self::Io(io::Error::new(io_err.kind(), io_err.to_string()));
            }
            source = s.source();
        }
        let detail = std::error::Error::source(&e).map_or_else(String::new, |s| format!(": {s}"));
        if e.is_unknown_format() {
            Self::Unsupported(format!("{e}{detail}"))
        } else {
            Self::Malformed(format!("{e}{detail}"))
        }
    }
}

/// One piece of a text value, after the interior-NUL split.
enum Part {
    /// Bytes in an unknown legacy charset; they go through `decode_legacy`.
    /// `may_be_cut`: an ID3v1 field that fills its whole 30 bytes, so its last character
    /// may have been cut off by the format.
    Legacy {
        bytes: Vec<u8>,
        may_be_cut: bool,
    },
    Unicode(String),
}

const TITLE: usize = 0;
const ARTIST: usize = 1;
const ALBUM: usize = 2;
const ALBUM_ARTIST: usize = 3;
const GENRE: usize = 4;
const FIELD_COUNT: usize = 5;

/// Parts per text field, indexed by the constants above.
type Fields = [Vec<Part>; FIELD_COUNT];

/// A NUL separates values (ID3v2 multi-value text); empty parts are dropped.
fn legacy_parts(bytes: &[u8], may_be_cut: bool) -> Vec<Part> {
    bytes
        .split(|&b| b == 0)
        .filter(|p| !p.is_empty())
        .map(|p| Part::Legacy {
            bytes: p.to_vec(),
            may_be_cut,
        })
        .collect()
}

fn unicode_parts(s: &str) -> Vec<Part> {
    s.split('\0')
        .filter(|p| !p.is_empty())
        .map(|p| Part::Unicode(p.to_owned()))
        .collect()
}

/// A lofty ISO-8859-1 string; falls back to Unicode if it holds a char above U+00FF.
fn latin1_parts(s: &str) -> Vec<Part> {
    latin1_bytes(s).map_or_else(|| unicode_parts(s), |b| legacy_parts(&b, false))
}

/// Size of the ID3v1 title, artist and album fields.
const ID3V1_FIELD_LEN: usize = 30;

/// Decodes all legacy parts of the file in one pass and joins each field's parts with "/".
fn resolve(
    fields: Fields,
    hint_tld: Option<&str>,
) -> ([Option<String>; FIELD_COUNT], Option<&'static str>) {
    let legacy: Vec<(&[u8], bool)> = fields
        .iter()
        .flatten()
        .filter_map(|p| match p {
            Part::Legacy { bytes, may_be_cut } => Some((bytes.as_slice(), *may_be_cut)),
            Part::Unicode(_) => None,
        })
        .collect();
    let (mut decoded, mut encoding) = (Vec::new(), None);
    if !legacy.is_empty() {
        let all: Vec<&[u8]> = legacy.iter().map(|(b, _)| *b).collect();
        let fell_back;
        (decoded, encoding, fell_back) = decode_legacy_detail(&all, hint_tld);

        // ID3v1 cuts a field at 30 bytes, possibly in the middle of a multibyte character,
        // and one such dangling lead byte makes the whole file fall back to windows-1252.
        // The cut tail is expected, so retry the joint pass with 0-3 bytes removed from each
        // possibly cut field (at most three fields, so at most 63 retries on this rare
        // path), fewest removed bytes first, and keep the first result that does not fall
        // back. Trimming per field matters: a full-length field that ends on a character
        // boundary must stay whole next to a cut one. The cut tail is dropped.
        let cut: Vec<usize> = (0..legacy.len()).filter(|&i| legacy[i].1).collect();
        if fell_back && !cut.is_empty() {
            let mut trims: Vec<Vec<usize>> = vec![Vec::new()];
            for _ in &cut {
                trims = trims
                    .into_iter()
                    .flat_map(|t| {
                        (0..=3).map(move |n| {
                            let mut t = t.clone();
                            t.push(n);
                            t
                        })
                    })
                    .collect();
            }
            // The sort is stable, so equal sums stay in generation order.
            trims.sort_by_key(|t| t.iter().sum::<usize>());
            for trim in trims.iter().filter(|t| t.iter().sum::<usize>() > 0) {
                let mut trimmed = all.clone();
                for (&i, &n) in cut.iter().zip(trim) {
                    trimmed[i] = &all[i][..all[i].len().saturating_sub(n)];
                }
                let (retry, retry_encoding, retry_fell_back) =
                    decode_legacy_detail(&trimmed, hint_tld);
                // Only a multibyte encoding is evidence of a cut character. A single-byte
                // one decodes any trimmed text, so accepting it would drop real bytes.
                if !retry_fell_back && retry_encoding.is_some_and(|e| !e.is_single_byte()) {
                    (decoded, encoding) = (retry, retry_encoding);
                    break;
                }
            }
        }
    }

    let mut decoded = decoded.into_iter();
    let texts = fields.map(|parts| {
        let texts: Vec<String> = parts
            .into_iter()
            .map(|p| match p {
                Part::Legacy { .. } => decoded.next().unwrap_or_default(),
                Part::Unicode(s) => s,
            })
            .collect();
        (!texts.is_empty()).then(|| texts.join("/"))
    });
    (texts, encoding.map(|e| e.name()))
}

fn open(path: &Path) -> Result<(FileType, BufReader<File>), TagError> {
    let probe = Probe::new(BufReader::new(File::open(path)?)).guess_file_type()?;
    let file_type = probe
        .file_type()
        .or_else(|| FileType::from_path(path))
        .ok_or_else(|| TagError::Unsupported("unknown audio format".to_owned()))?;
    let mut reader = probe.into_inner();
    reader.rewind()?;
    Ok((file_type, reader))
}

/// Tags in lookup order: the primary tag, then the rest.
fn tags_in_order(tagged: &TaggedFile) -> impl Iterator<Item = &lofty::tag::Tag> {
    tagged.primary_tag().into_iter().chain(tagged.tags())
}

/// Front cover if the tag has one, else its first picture; the first tag with any wins.
fn front_picture(tagged: &TaggedFile) -> Option<&Picture> {
    tags_in_order(tagged).find_map(|t| {
        t.get_picture_type(PictureType::CoverFront)
            .or_else(|| t.pictures().first())
    })
}

/// ID3v2 text frames by concrete type, because only these carry the declared encoding.
fn id3v2_fields(tag: &lofty::id3::v2::Id3v2Tag) -> Fields {
    let mut fields = Fields::default();
    for frame in tag {
        let Frame::Text(TextInformationFrame {
            encoding, value, ..
        }) = frame
        else {
            continue;
        };
        let slot = match frame.id().as_str() {
            "TIT2" => TITLE,
            "TPE1" => ARTIST,
            "TALB" => ALBUM,
            "TPE2" => ALBUM_ARTIST,
            "TCON" => GENRE,
            _ => continue,
        };
        if !fields[slot].is_empty() {
            continue;
        }
        fields[slot] = if *encoding == TextEncoding::Latin1 {
            latin1_parts(value)
        } else {
            unicode_parts(value)
        };
    }
    fields
}

fn id3v1_fields(tag: &lofty::id3::v1::Id3v1Tag) -> Fields {
    let mut fields = Fields::default();
    for (slot, value) in [
        (TITLE, tag.title()),
        (ARTIST, tag.artist()),
        (ALBUM, tag.album()),
    ] {
        // lofty maps the bytes 1:1 to U+0000-U+00FF; the field is space padded.
        fields[slot] = match value.as_deref().and_then(latin1_bytes) {
            Some(mut bytes) => {
                while bytes.last() == Some(&b' ') {
                    bytes.pop();
                }
                legacy_parts(&bytes, bytes.len() == ID3V1_FIELD_LEN)
            }
            None => Vec::new(),
        };
    }
    // The genre comes from lofty's fixed ASCII table.
    fields[GENRE] = tag.genre().map_or_else(Vec::new, |g| unicode_parts(&g));
    fields
}

fn vorbis_fields(comments: &[(String, Vec<u8>)]) -> Fields {
    let mut fields = Fields::default();
    for (slot, key) in [
        (TITLE, "TITLE"),
        (ARTIST, "ARTIST"),
        (ALBUM, "ALBUM"),
        (ALBUM_ARTIST, "ALBUMARTIST"),
        (GENRE, "GENRE"),
    ] {
        // Repeated items are joined with "/" in file order, like NUL-separated ID3v2 values.
        for (_, value) in comments.iter().filter(|(k, _)| k == key) {
            fields[slot].extend(match std::str::from_utf8(value) {
                Ok(s) => unicode_parts(s),
                Err(_) => legacy_parts(value, false),
            });
        }
    }
    fields
}

fn generic_fields(tag: &lofty::tag::Tag) -> Fields {
    let mut fields = Fields::default();
    for (slot, value) in [
        (TITLE, tag.title()),
        (ARTIST, tag.artist()),
        (ALBUM, tag.album()),
        (GENRE, tag.genre()),
        (
            ALBUM_ARTIST,
            tag.get_string(ItemKey::AlbumArtist).map(Into::into),
        ),
    ] {
        fields[slot] = value.map_or_else(Vec::new, |v| unicode_parts(&v));
    }
    fields
}

/// `hint_tld`: TLD-style hint for chardetng ("jp", "cn", "tw", "kr", "ru", ...), normalized
/// by `decode_legacy`; anything unusable counts as None.
pub fn read_tags(path: &Path, hint_tld: Option<&str>) -> Result<TagInfo, TagError> {
    let (file_type, mut reader) = open(path)?;
    let options = ParseOptions::new();

    let (fields, tagged) = match file_type {
        FileType::Mpeg => {
            let mpeg = MpegFile::read_from(&mut reader, options)?;
            let mut fields = mpeg.id3v2().map(id3v2_fields).unwrap_or_default();
            // ID3v1 fills only what ID3v2 lacks, so an unused (often 30-byte cut) copy never
            // takes part in the charset detection.
            let v1 = mpeg.id3v1().map(id3v1_fields).unwrap_or_default();
            for (field, fallback) in fields.iter_mut().zip(v1) {
                if field.is_empty() {
                    *field = fallback;
                }
            }
            (fields, TaggedFile::from(mpeg))
        }
        FileType::Flac => {
            let fields = vorbis_fields(&vorbis_raw::read_comments(&mut reader)?);
            reader.rewind()?;
            (fields, Probe::with_file_type(reader, file_type).read()?)
        }
        _ => {
            // MP4 text atoms with invalid UTF-8 are dropped by lofty, so such a field is
            // missing here; MP4 text is UTF-8 by specification and not parsed by hand.
            let tagged = Probe::with_file_type(reader, file_type).read()?;
            let fields = tagged
                .primary_tag()
                .or_else(|| tagged.first_tag())
                .map(generic_fields)
                .unwrap_or_default();
            (fields, tagged)
        }
    };

    let ([title, artist, album, album_artist, genre], legacy_encoding) = resolve(fields, hint_tld);
    let properties = tagged.properties();
    Ok(TagInfo {
        title,
        artist,
        album,
        album_artist,
        genre,
        year: tags_in_order(&tagged)
            .find_map(|t| t.date())
            .map(|d| i32::from(d.year)),
        track_number: tags_in_order(&tagged).find_map(|t| t.track()),
        disc_number: tags_in_order(&tagged).find_map(|t| t.disk()),
        duration_ms: u64::try_from(properties.duration().as_millis()).unwrap_or(u64::MAX),
        sample_rate: properties.sample_rate().unwrap_or(0),
        channels: properties.channels().map_or(0, u16::from),
        bit_depth: properties.bit_depth().map(u16::from),
        has_artwork: front_picture(&tagged).is_some(),
        legacy_encoding,
    })
}

/// Front cover if present, else the first picture.
pub fn read_artwork(path: &Path) -> Result<Option<Artwork>, TagError> {
    let (file_type, reader) = open(path)?;
    let tagged = Probe::with_file_type(reader, file_type)
        .options(ParseOptions::new().read_properties(false))
        .read()?;
    Ok(front_picture(&tagged).map(|p| Artwork {
        mime: p
            .mime_type()
            .map_or("application/octet-stream", |m| m.as_str())
            .to_owned(),
        data: p.data().to_vec(),
    }))
}
