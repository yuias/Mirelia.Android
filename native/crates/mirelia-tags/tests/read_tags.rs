//! Reads synthetic files written to a temp dir; no binary fixtures are checked in.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};

use mirelia_tags::{TagError, decode_legacy, read_artwork, read_tags};

const CP932_NIHONGO: &[u8] = &[0x93, 0xFA, 0x96, 0x7B, 0x8C, 0xEA];

// ---------------------------------------------------------------- builders

fn syncsafe(n: u32) -> [u8; 4] {
    [
        ((n >> 21) & 0x7F) as u8,
        ((n >> 14) & 0x7F) as u8,
        ((n >> 7) & 0x7F) as u8,
        (n & 0x7F) as u8,
    ]
}

/// ID3v2.3 frame (plain big-endian size).
fn id3_frame(id: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut f = id.to_vec();
    f.extend((body.len() as u32).to_be_bytes());
    f.extend([0, 0]);
    f.extend(body);
    f
}

/// A text frame body: the encoding byte followed by the raw text bytes.
fn text_frame(id: &[u8; 4], encoding: u8, text: &[u8]) -> Vec<u8> {
    let mut body = vec![encoding];
    body.extend(text);
    id3_frame(id, &body)
}

fn id3v2(frames: &[Vec<u8>]) -> Vec<u8> {
    let body: Vec<u8> = frames.concat();
    let mut t = b"ID3".to_vec();
    t.extend([3, 0, 0]);
    t.extend(syncsafe(body.len() as u32));
    t.extend(body);
    t
}

fn id3v1(title: &[u8], artist: &[u8]) -> Vec<u8> {
    let mut t = b"TAG".to_vec();
    for (b, n) in [
        (title, 30),
        (artist, 30),
        (&b""[..], 30),
        (b"2001", 4),
        (b"", 30),
    ] {
        let mut v = b.to_vec();
        v.resize(n, 0);
        t.extend(v);
    }
    t.push(255);
    assert_eq!(t.len(), 128);
    t
}

/// MPEG-1 Layer III, 128 kbps, 44.1 kHz, stereo, no padding: 417-byte frames.
fn mpeg_frames(n: usize) -> Vec<u8> {
    let mut out = Vec::new();
    for _ in 0..n {
        let mut fr = vec![0xFF, 0xFB, 0x90, 0x00];
        fr.resize(417, 0);
        out.extend(fr);
    }
    out
}

fn flac_block(kind: u8, last: bool, body: &[u8]) -> Vec<u8> {
    let mut b = vec![kind | if last { 0x80 } else { 0 }];
    b.extend(&(body.len() as u32).to_be_bytes()[1..]);
    b.extend(body);
    b
}

fn streaminfo(rate: u32, channels: u8, bps: u8, total: u64) -> Vec<u8> {
    let mut s = Vec::new();
    s.extend(4096u16.to_be_bytes());
    s.extend(4096u16.to_be_bytes());
    s.extend([0, 0, 0, 0, 0, 0]);
    let packed: u64 = (u64::from(rate) << 44)
        | (u64::from(channels - 1) << 41)
        | (u64::from(bps - 1) << 36)
        | total;
    s.extend(packed.to_be_bytes());
    s.extend([0u8; 16]);
    assert_eq!(s.len(), 34);
    s
}

fn vorbis_comment(items: &[&[u8]]) -> Vec<u8> {
    let vendor = b"test";
    let mut v = (vendor.len() as u32).to_le_bytes().to_vec();
    v.extend(vendor);
    v.extend((items.len() as u32).to_le_bytes());
    for it in items {
        v.extend((it.len() as u32).to_le_bytes());
        v.extend(*it);
    }
    v
}

fn flac_picture(ptype: u32, mime: &str, data: &[u8]) -> Vec<u8> {
    let mut p = ptype.to_be_bytes().to_vec();
    p.extend((mime.len() as u32).to_be_bytes());
    p.extend(mime.as_bytes());
    p.extend(0u32.to_be_bytes()); // description
    for _ in 0..4 {
        p.extend(1u32.to_be_bytes()); // width, height, depth, colours
    }
    p.extend((data.len() as u32).to_be_bytes());
    p.extend(data);
    p
}

/// `fLaC` + STREAMINFO + VORBIS_COMMENT + the given PICTURE bodies.
fn flac(streaminfo: &[u8], comments: &[&[u8]], pictures: &[Vec<u8>]) -> Vec<u8> {
    let mut out = b"fLaC".to_vec();
    out.extend(flac_block(0, false, streaminfo));
    out.extend(flac_block(
        4,
        pictures.is_empty(),
        &vorbis_comment(comments),
    ));
    for (i, p) in pictures.iter().enumerate() {
        out.extend(flac_block(6, i + 1 == pictures.len(), p));
    }
    out
}

fn default_streaminfo() -> Vec<u8> {
    streaminfo(44100, 2, 16, 44100 * 3)
}

// ---------------------------------------------------------------- temp files

struct TempFile(PathBuf);

impl TempFile {
    fn new(name: &str, bytes: &[u8]) -> Self {
        static NEXT: AtomicUsize = AtomicUsize::new(0);
        let dir = std::env::temp_dir().join(format!(
            "mirelia-tags-test-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join(name);
        std::fs::write(&path, bytes).unwrap();
        Self(path)
    }

    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempFile {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(self.0.parent().unwrap());
    }
}

fn mp3(tag: &[Vec<u8>], v1: Option<Vec<u8>>) -> TempFile {
    let mut bytes = if tag.is_empty() {
        Vec::new()
    } else {
        id3v2(tag)
    };
    bytes.extend(mpeg_frames(20));
    bytes.extend(v1.unwrap_or_default());
    TempFile::new("a.mp3", &bytes)
}

// ---------------------------------------------------------------- tests

#[test]
fn id3v1_cp932_title_decodes_to_nihongo() {
    let f = mp3(&[], Some(id3v1(CP932_NIHONGO, b"Artist")));
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本語"));
    assert_eq!(info.artist.as_deref(), Some("Artist"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn id3v2_latin1_flagged_tit2_cp932_decodes_to_nihongo() {
    let f = mp3(&[text_frame(b"TIT2", 0, CP932_NIHONGO)], None);
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本語"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn id3v2_utf16_frame_untouched() {
    // BOM + "日本" in UTF-16LE.
    let f = mp3(
        &[text_frame(
            b"TIT2",
            1,
            &[0xFF, 0xFE, 0xE5, 0x65, 0x2C, 0x67],
        )],
        None,
    );
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本"));
    assert_eq!(info.legacy_encoding, None);
}

#[test]
fn id3v2_wins_over_id3v1() {
    let f = mp3(
        &[text_frame(b"TIT2", 0, b"Title v2")],
        Some(id3v1(b"Title v1", b"Artist v1")),
    );
    let info = read_tags(f.path(), None).unwrap();
    assert_eq!(info.title.as_deref(), Some("Title v2"));
    // ID3v1 fills the field ID3v2 lacks.
    assert_eq!(info.artist.as_deref(), Some("Artist v1"));
}

#[test]
fn id3v1_copy_that_is_not_used_does_not_spoil_detection() {
    // Title cut in the middle of a double-byte character, as ID3v1 does at 30 bytes.
    let mut cut = CP932_NIHONGO.repeat(5);
    cut.truncate(29);
    let f = mp3(
        &[text_frame(b"TIT2", 0, CP932_NIHONGO)],
        Some(id3v1(&cut, b"")),
    );
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本語"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn id3v2_latin1_interior_nul_joined_with_slash() {
    let f = mp3(
        &[text_frame(b"TALB", 0, &[0x41, 0x00, 0x42, 0x00, 0x00])],
        None,
    );
    let info = read_tags(f.path(), None).unwrap();
    assert_eq!(info.album.as_deref(), Some("A/B"));
}

#[test]
fn mp3_properties_and_numbers() {
    let f = mp3(
        &[
            text_frame(b"TRCK", 0, b"3/12"),
            text_frame(b"TPOS", 0, b"2"),
            text_frame(b"TYER", 0, b"1999"),
        ],
        None,
    );
    let info = read_tags(f.path(), None).unwrap();
    assert_eq!(info.track_number, Some(3));
    assert_eq!(info.disc_number, Some(2));
    assert_eq!(info.year, Some(1999));
    assert_eq!(info.sample_rate, 44100);
    assert_eq!(info.channels, 2);
    assert_eq!(info.bit_depth, None);
    assert!(!info.has_artwork);
}

#[test]
fn flac_vorbis_invalid_utf8_cp932_decodes() {
    let mut title = b"TITLE=".to_vec();
    title.extend(CP932_NIHONGO);
    let f = TempFile::new(
        "a.flac",
        &flac(
            &default_streaminfo(),
            &[&title, b"ARTIST=Valid Artist"],
            &[],
        ),
    );
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本語"));
    assert_eq!(info.artist.as_deref(), Some("Valid Artist"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn flac_vorbis_valid_utf8_untouched() {
    let f = TempFile::new(
        "a.flac",
        &flac(&default_streaminfo(), &["TITLE=日本語".as_bytes()], &[]),
    );
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("日本語"));
    assert_eq!(info.legacy_encoding, None);
}

#[test]
fn flac_picture_front_cover_extracted() {
    let png = b"\x89PNG\r\n\x1a\nOTHER".to_vec();
    let jpg = b"\xFF\xD8\xFF\xE0FRONT".to_vec();
    let f = TempFile::new(
        "a.flac",
        &flac(
            &default_streaminfo(),
            &[b"TITLE=t"],
            &[
                flac_picture(0, "image/png", &png),
                flac_picture(3, "image/jpeg", &jpg),
            ],
        ),
    );
    let art = read_artwork(f.path()).unwrap().expect("artwork");
    assert_eq!(art.mime, "image/jpeg");
    assert_eq!(art.data, jpg);
    assert!(read_tags(f.path(), None).unwrap().has_artwork);
}

#[test]
fn flac_picture_without_front_cover_gives_first() {
    let png = b"\x89PNG\r\n\x1a\nOTHER".to_vec();
    let jpg = b"\xFF\xD8\xFF\xE0BACK".to_vec();
    let f = TempFile::new(
        "a.flac",
        &flac(
            &default_streaminfo(),
            &[b"TITLE=t"],
            &[
                flac_picture(0, "image/png", &png),
                flac_picture(4, "image/jpeg", &jpg),
            ],
        ),
    );
    let art = read_artwork(f.path()).unwrap().expect("artwork");
    assert_eq!(art.mime, "image/png");
    assert_eq!(art.data, png);
}

#[test]
fn flac_without_pictures_has_no_artwork() {
    let f = TempFile::new("a.flac", &flac(&default_streaminfo(), &[b"TITLE=t"], &[]));
    assert_eq!(read_artwork(f.path()).unwrap(), None);
    assert!(!read_tags(f.path(), None).unwrap().has_artwork);
}

#[test]
fn flac_stream_properties() {
    let f = TempFile::new(
        "a.flac",
        &flac(&streaminfo(96000, 2, 24, 96000 * 5), &[b"TITLE=t"], &[]),
    );
    let info = read_tags(f.path(), None).unwrap();
    assert_eq!(info.sample_rate, 96000);
    assert_eq!(info.channels, 2);
    assert_eq!(info.bit_depth, Some(24));
    assert_eq!(info.duration_ms, 5000);
}

#[test]
fn missing_file_is_io_error() {
    let dir = TempFile::new("a.mp3", b"");
    let missing = dir.path().with_file_name("missing.mp3");
    assert!(matches!(read_tags(&missing, None), Err(TagError::Io(_))));
    assert!(matches!(read_artwork(&missing), Err(TagError::Io(_))));
}

#[test]
fn unrecognised_content_is_an_error_not_a_panic() {
    let f = TempFile::new("a.bin", b"not audio at all, just text");
    assert!(read_tags(f.path(), None).is_err());
}

fn cp932(text: &str) -> Vec<u8> {
    let (bytes, _, errors) = encoding_rs::SHIFT_JIS.encode(text);
    assert!(!errors);
    bytes.into_owned()
}

#[test]
fn id3v1_title_cut_inside_a_character_is_trimmed_not_mojibake() {
    // "A" + 14 two-byte characters + the lead byte of the 15th = 30 bytes.
    let mut title = b"A".to_vec();
    title.extend(cp932("宇多田ヒカルのベストアルバム日本語"));
    title.truncate(30);
    assert_eq!(title.len(), 30);
    let f = mp3(&[], Some(id3v1(&title, &cp932("宇多田ヒカル"))));
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("A宇多田ヒカルのベストアルバム"));
    assert_eq!(info.artist.as_deref(), Some("宇多田ヒカル"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn id3v1_full_length_field_on_a_character_boundary_is_unchanged() {
    let full = cp932("宇多田ヒカルのベストアルバム日");
    assert_eq!(full.len(), 30);
    let mut cut = b"A".to_vec();
    cut.extend(&full);
    cut.truncate(30);

    // Alone, then next to a cut field: the whole character at the end must survive.
    let f = mp3(&[], Some(id3v1(&full, b"")));
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(
        info.title.as_deref(),
        Some("宇多田ヒカルのベストアルバム日")
    );

    let f = mp3(&[], Some(id3v1(&cut, &full)));
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.title.as_deref(), Some("A宇多田ヒカルのベストアルバム"));
    assert_eq!(
        info.artist.as_deref(),
        Some("宇多田ヒカルのベストアルバム日")
    );
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}

#[test]
fn id3v1_full_length_single_byte_title_is_not_trimmed() {
    // 30 bytes of CP1251 text. With hint kr the detector's guess errors and every candidate
    // fails, so the plain result is the windows-1252 fallback. No character was cut, so
    // trimming the tail until some other single-byte encoding fits would only lose bytes.
    let title: [u8; 30] = [
        202, 202, 135, 209, 200, 216, 202, 219, 205, 198, 201, 215, 136, 193, 223, 213, 194, 222,
        214, 197, 132, 194, 208, 197, 218, 194, 135, 192, 209, 214,
    ];

    let (plain, plain_encoding) = decode_legacy(&[&title], Some("kr"));
    assert_eq!(plain_encoding.map(|e| e.name()), Some("windows-1252"));

    let f = mp3(&[], Some(id3v1(&title, b"")));
    let info = read_tags(f.path(), Some("kr")).unwrap();
    assert_eq!(info.title.as_deref(), Some(plain[0].as_str()));
    assert_eq!(info.legacy_encoding, Some("windows-1252"));
}

#[test]
fn flac_repeated_items_are_joined_with_slash_in_file_order() {
    let mut second = b"ARTIST=".to_vec();
    second.extend(CP932_NIHONGO);
    let f = TempFile::new(
        "a.flac",
        &flac(
            &default_streaminfo(),
            &[b"ARTIST=First", b"artist=Second", &second, b"TITLE=t"],
            &[],
        ),
    );
    let info = read_tags(f.path(), Some("jp")).unwrap();
    assert_eq!(info.artist.as_deref(), Some("First/Second/日本語"));
    assert_eq!(info.legacy_encoding, Some("Shift_JIS"));
}
