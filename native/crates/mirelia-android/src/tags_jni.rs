//! Exports of `app.rly3h.mirelia.library.NativeTags`.
//!
//! Every export catches panics and reports them as a failure value (null, or
//! `ERR_INTERNAL` in `numbers[0]`), because a panic must never unwind into the JVM. No
//! export leaves a Java exception pending: a failed JNI call is cleared and reported the
//! same way.

use std::path::Path;

use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JClass, JLongArray, JObjectArray, JString};
use jni::refs::Reference;
use jni::{Env, EnvUnowned, jni_mangle};
use mirelia_tags::{TagError, TagInfo};

use crate::engine_jni::{fill_array, guarded};
use crate::{ERR_INTERNAL, OK};

const ERR_INVALID_ARG: i32 = -1;
const ERR_UNSUPPORTED: i32 = -2;
const ERR_IO: i32 = -6;
const ERR_FORMAT: i32 = -7;

/// Number of strings `readTags` returns: title, artist, album, album artist, genre and the
/// legacy encoding.
const TEXT_LEN: usize = 6;
/// Number of `Long` values `readTags` writes: result code, year, track, disc, duration,
/// sample rate, channels, bit depth and the artwork flag.
const NUMBERS_LEN: usize = 9;

/// Maps a tag error to the result code in `numbers[0]`. The values mirror the engine's
/// result codes.
fn tag_error_code(err: &TagError) -> i32 {
    match err {
        TagError::Io(_) => ERR_IO,
        TagError::Unsupported(_) => ERR_UNSUPPORTED,
        TagError::Malformed(_) => ERR_FORMAT,
    }
}

/// `[title, artist, album, albumArtist, genre, legacyEncoding]`; a missing value is `None`.
fn pack_texts(info: &TagInfo) -> [Option<&str>; TEXT_LEN] {
    [
        info.title.as_deref(),
        info.artist.as_deref(),
        info.album.as_deref(),
        info.album_artist.as_deref(),
        info.genre.as_deref(),
        info.legacy_encoding,
    ]
}

/// `[code, year, track, disc, durationMs, sampleRate, channels, bitDepth, hasArtwork]`.
/// Year, track, disc and bit depth are -1 when missing. Sample rate and channels are 0 when
/// the file did not say.
fn pack_numbers(info: &TagInfo) -> [i64; NUMBERS_LEN] {
    [
        i64::from(OK),
        info.year.map_or(-1, i64::from),
        info.track_number.map_or(-1, i64::from),
        info.disc_number.map_or(-1, i64::from),
        i64::try_from(info.duration_ms).unwrap_or(i64::MAX),
        i64::from(info.sample_rate),
        i64::from(info.channels),
        info.bit_depth.map_or(-1, i64::from),
        i64::from(info.has_artwork),
    ]
}

/// A null `hintTld` and a hint that cannot be read both mean no hint: it only steers the
/// charset guess, and `decode_legacy` validates it.
fn read_hint(env: &Env, hint_tld: &JString) -> Option<String> {
    if hint_tld.is_null() {
        return None;
    }
    hint_tld.try_to_string(env).ok()
}

fn read_tags_array<'l>(
    env: &mut Env<'l>,
    path: &JString,
    hint_tld: &JString,
    numbers: &JLongArray,
) -> Result<JObjectArray<'l, JString<'l>>, i32> {
    if !numbers.len(env).is_ok_and(|len| len >= NUMBERS_LEN) {
        return Err(ERR_INVALID_ARG);
    }
    let path = path.try_to_string(env).map_err(|_| ERR_INVALID_ARG)?;
    let hint = read_hint(env, hint_tld);
    let info = mirelia_tags::read_tags(Path::new(&path), hint.as_deref())
        .map_err(|e| tag_error_code(&e))?;

    // Build the strings first: `numbers` must not report success if the result is lost.
    let texts =
        JObjectArray::<JString>::new(env, TEXT_LEN, JString::null()).map_err(|_| ERR_INTERNAL)?;
    for (index, text) in pack_texts(&info).into_iter().enumerate() {
        if let Some(text) = text {
            let text = JString::from_str(env, text).map_err(|_| ERR_INTERNAL)?;
            texts
                .set_element(env, index, &text)
                .map_err(|_| ERR_INTERNAL)?;
        }
    }
    fill_array(env, numbers, &pack_numbers(&info));
    Ok(texts)
}

/// Returns null on failure and then writes the result code to `numbers[0]`.
#[jni_mangle("app.rly3h.mirelia.library.NativeTags")]
pub fn read_tags<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
    hint_tld: JString<'l>,
    numbers: JLongArray<'l>,
) -> JObjectArray<'l, JString<'l>> {
    env.with_env_no_catch(|env| -> jni::errors::Result<_> {
        let result = guarded(Err(ERR_INTERNAL), || {
            read_tags_array(env, &path, &hint_tld, &numbers)
        });
        Ok(result.unwrap_or_else(|code| {
            env.exception_clear();
            fill_array(env, &numbers, &[i64::from(code)]);
            JObjectArray::default()
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Returns the front cover (else the first picture) or null when there is none or the file
/// cannot be read.
#[jni_mangle("app.rly3h.mirelia.library.NativeTags")]
pub fn read_artwork<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> JByteArray<'l> {
    env.with_env_no_catch(|env| -> jni::errors::Result<_> {
        let artwork = guarded(None, || {
            let path = path.try_to_string(env).ok()?;
            mirelia_tags::read_artwork(Path::new(&path)).ok().flatten()
        });
        let array = artwork.and_then(|artwork| env.byte_array_from_slice(&artwork.data).ok());
        Ok(array.unwrap_or_else(|| {
            env.exception_clear();
            JByteArray::default()
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Decodes one field of unknown charset. Any failure gives an empty string, so the Kotlin
/// side always gets a non-null `String`.
#[jni_mangle("app.rly3h.mirelia.library.NativeTags")]
pub fn decode_legacy<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    bytes: JByteArray<'l>,
    hint_tld: JString<'l>,
) -> JString<'l> {
    env.with_env_no_catch(|env| -> jni::errors::Result<_> {
        let text = guarded(String::new(), || {
            let Ok(bytes) = env.convert_byte_array(&bytes) else {
                return String::new();
            };
            let hint = read_hint(env, &hint_tld);
            let (mut texts, _) = mirelia_tags::decode_legacy(&[&bytes], hint.as_deref());
            texts.pop().unwrap_or_default()
        });
        Ok(JString::from_str(env, text).unwrap_or_else(|_| {
            env.exception_clear();
            JString::null()
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn info() -> TagInfo {
        TagInfo {
            title: Some("Title".to_owned()),
            artist: None,
            album: Some("Album".to_owned()),
            album_artist: None,
            genre: Some("Genre".to_owned()),
            year: Some(1999),
            track_number: Some(7),
            disc_number: Some(2),
            duration_ms: 215_000,
            sample_rate: 96_000,
            channels: 2,
            bit_depth: Some(24),
            has_artwork: true,
            legacy_encoding: Some("Shift_JIS"),
        }
    }

    #[test]
    fn packs_tag_numbers_with_missing_as_minus_one() {
        assert_eq!(
            pack_numbers(&info()),
            [0, 1999, 7, 2, 215_000, 96_000, 2, 24, 1]
        );

        let missing = TagInfo {
            year: None,
            track_number: None,
            disc_number: None,
            bit_depth: None,
            has_artwork: false,
            ..info()
        };
        assert_eq!(
            pack_numbers(&missing),
            [0, -1, -1, -1, 215_000, 96_000, 2, -1, 0]
        );
    }

    #[test]
    fn packs_unknown_rate_and_channels_as_zero() {
        let unknown = TagInfo {
            sample_rate: 0,
            channels: 0,
            ..info()
        };
        let numbers = pack_numbers(&unknown);
        assert_eq!(numbers[5], 0);
        assert_eq!(numbers[6], 0);
    }

    #[test]
    fn packs_texts_in_index_order_with_legacy_encoding_last() {
        assert_eq!(
            pack_texts(&info()),
            [
                Some("Title"),
                None,
                Some("Album"),
                None,
                Some("Genre"),
                Some("Shift_JIS"),
            ]
        );
    }

    #[test]
    fn maps_tag_errors_to_result_codes() {
        let io = TagError::Io(std::io::Error::other("gone"));
        assert_eq!(tag_error_code(&io), -6);
        assert_eq!(tag_error_code(&TagError::Unsupported(String::new())), -2);
        assert_eq!(tag_error_code(&TagError::Malformed(String::new())), -7);
    }
}
