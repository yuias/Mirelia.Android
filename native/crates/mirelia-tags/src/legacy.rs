//! Decoding of text fields whose bytes are not trustworthy Unicode (ID3v1, ID3v2
//! ISO-8859-1 frames, invalid-UTF-8 Vorbis comments).

use chardetng::{EncodingDetector, Iso2022JpDetection, Utf8Detection};
use encoding_rs::Encoding;

/// Encodings tried in order when the detector's guess decodes a field with errors.
fn candidates(hint: &str) -> Vec<&'static Encoding> {
    match hint {
        "jp" => vec![encoding_rs::SHIFT_JIS, encoding_rs::EUC_JP],
        "cn" => vec![encoding_rs::GBK],
        "tw" => vec![encoding_rs::BIG5],
        "kr" => vec![encoding_rs::EUC_KR],
        "ru" => vec![encoding_rs::WINDOWS_1251],
        _ => Vec::new(),
    }
}

/// Decodes every field with `enc`; the flag is true if any field had malformed input.
fn decode_all(enc: &'static Encoding, fields: &[&[u8]]) -> (Vec<String>, bool) {
    let mut had_errors = false;
    let texts = fields
        .iter()
        .map(|f| {
            let (text, errors) = enc.decode_without_bom_handling(f);
            had_errors |= errors;
            text.into_owned()
        })
        .collect();
    (texts, had_errors)
}

/// Decodes the suspect fields of one file together, so short fields borrow statistics
/// from the others. `hint_tld` is a TLD-style hint ("jp", "cn", ...); anything that is not
/// ASCII letters after lower-casing counts as `None`.
///
/// The encoding is `None` when the text needs no charset hint to be right (ASCII, UTF-8,
/// or windows-1252 without a byte in 0x80-0x9F, i.e. plain ISO-8859-1).
pub fn decode_legacy(
    fields: &[&[u8]],
    hint_tld: Option<&str>,
) -> (Vec<String>, Option<&'static Encoding>) {
    let (texts, encoding, _) = decode_legacy_detail(fields, hint_tld);
    (texts, encoding)
}

/// `decode_legacy`, plus whether it ended at the windows-1252 fallback (every guess and
/// candidate decoded some field with errors).
pub(crate) fn decode_legacy_detail(
    fields: &[&[u8]],
    hint_tld: Option<&str>,
) -> (Vec<String>, Option<&'static Encoding>, bool) {
    // chardetng panics on upper-case, '.' and non-ASCII hints.
    let hint = hint_tld
        .map(str::to_ascii_lowercase)
        .filter(|h| !h.is_empty() && h.bytes().all(|b| b.is_ascii_lowercase()));

    if fields.iter().all(|f| f.is_ascii()) {
        let texts = fields
            .iter()
            .map(|f| String::from_utf8_lossy(f).into_owned())
            .collect();
        return (texts, None, false);
    }

    // Per field: a multi-byte character split across two fields would pass a check on the
    // concatenation.
    if fields.iter().all(|f| std::str::from_utf8(f).is_ok()) {
        let texts = fields
            .iter()
            .map(|f| String::from_utf8_lossy(f).into_owned())
            .collect();
        return (texts, None, false);
    }

    // ISO-2022-JP is 7-bit and all-ASCII input returned above; UTF-8 was handled above.
    let mut detector = EncodingDetector::new(Iso2022JpDetection::Deny);
    detector.feed(&fields.join(&b"\n"[..]), true);
    let guess = detector.guess(hint.as_deref().map(str::as_bytes), Utf8Detection::Deny);

    let (texts, had_errors) = decode_all(guess, fields);
    let (texts, encoding) = if !had_errors {
        (texts, guess)
    } else {
        let rescued = candidates(hint.as_deref().unwrap_or(""))
            .into_iter()
            .map(|enc| (enc, decode_all(enc, fields)))
            .find(|(_, (_, errors))| !errors);
        match rescued {
            Some((enc, (texts, _))) => (texts, enc),
            // windows-1252 decodes any byte. It is reported as Some below so the row
            // stays in the charset-hint re-read.
            None => {
                return (
                    decode_all(encoding_rs::WINDOWS_1252, fields).0,
                    Some(encoding_rs::WINDOWS_1252),
                    true,
                );
            }
        }
    };

    let plain_latin1 = encoding == encoding_rs::WINDOWS_1252
        && fields
            .iter()
            .all(|f| f.iter().all(|b| !(0x80..=0x9F).contains(b)));
    (
        texts,
        if plain_latin1 { None } else { Some(encoding) },
        false,
    )
}

/// Bytes of a lofty ISO-8859-1 string: each char U+0000-U+00FF becomes one byte.
/// `None` if any char is above U+00FF.
pub fn latin1_bytes(s: &str) -> Option<Vec<u8>> {
    s.chars().map(|c| u8::try_from(u32::from(c)).ok()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const CP932_NIHONGO: &[u8] = &[0x93, 0xFA, 0x96, 0x7B, 0x8C, 0xEA];
    const CP1251_PRIVET: &[u8] = &[0xCF, 0xF0, 0xE8, 0xE2, 0xE5, 0xF2];

    fn one(bytes: &[u8], hint: Option<&str>) -> (String, Option<&'static Encoding>) {
        let (mut texts, enc) = decode_legacy(&[bytes], hint);
        assert_eq!(texts.len(), 1);
        (texts.remove(0), enc)
    }

    #[test]
    fn cp932_nihongo_with_jp_hint() {
        assert_eq!(
            one(CP932_NIHONGO, Some("jp")),
            ("日本語".into(), Some(encoding_rs::SHIFT_JIS))
        );
    }

    #[test]
    fn eucjp_nihongo_with_jp_hint() {
        assert_eq!(
            one(&[0xC6, 0xFC, 0xCB, 0xDC, 0xB8, 0xEC], Some("jp")),
            ("日本語".into(), Some(encoding_rs::EUC_JP))
        );
    }

    #[test]
    fn gbk_with_cn_hint() {
        assert_eq!(
            one(&[0xD6, 0xD0, 0xCE, 0xC4], Some("cn")),
            ("中文".into(), Some(encoding_rs::GBK))
        );
    }

    #[test]
    fn big5_with_tw_hint() {
        assert_eq!(
            one(&[0xA4, 0xA4, 0xA4, 0xE5], Some("tw")),
            ("中文".into(), Some(encoding_rs::BIG5))
        );
    }

    #[test]
    fn euckr_with_kr_hint() {
        assert_eq!(
            one(&[0xC7, 0xD1, 0xB1, 0xB9, 0xBE, 0xEE], Some("kr")),
            ("한국어".into(), Some(encoding_rs::EUC_KR))
        );
    }

    #[test]
    fn cp1251_with_ru_hint() {
        assert_eq!(
            one(CP1251_PRIVET, Some("ru")),
            ("Привет".into(), Some(encoding_rs::WINDOWS_1251))
        );
    }

    #[test]
    fn real_latin1_cafe_preserved_and_not_legacy() {
        let cafe = [0x43, 0x61, 0x66, 0xE9];
        assert_eq!(one(&cafe, Some("jp")), ("Café".into(), None));
        assert_eq!(one(&cafe, None), ("Café".into(), None));
    }

    #[test]
    fn cp1251_with_jp_hint_falls_back_to_windows1252() {
        assert_eq!(
            one(CP1251_PRIVET, Some("jp")),
            ("Ïðèâåò".into(), Some(encoding_rs::WINDOWS_1252))
        );
    }

    #[test]
    fn utf8_bytes_in_latin1_field_decode_as_utf8() {
        let (texts, enc) = decode_legacy(
            &[
                &[0xE6, 0x97, 0xA5, 0xE6, 0x9C, 0xAC, 0xE8, 0xAA, 0x9E],
                b"ASCII",
            ],
            Some("jp"),
        );
        assert_eq!(texts, ["日本語", "ASCII"]);
        assert_eq!(enc, None);
    }

    #[test]
    fn utf8_check_is_per_field() {
        let (_, enc) = decode_legacy(&[&[0xE6], &[0x97, 0xA5]], Some("jp"));
        assert!(enc.is_some());
    }

    #[test]
    fn ascii_untouched_and_no_encoding() {
        let (texts, enc) = decode_legacy(&[b"Hello", b"World"], Some("jp"));
        assert_eq!(texts, ["Hello", "World"]);
        assert_eq!(enc, None);
    }

    #[test]
    fn fields_detected_jointly() {
        let ai: &[u8] = &[0x88, 0xA4];
        let long: &[u8] = &[
            0x89, 0x46, 0x91, 0xBD, 0x93, 0x63, 0x83, 0x71, 0x83, 0x4A, 0x83, 0x8B, 0x82, 0xCC,
            0x83, 0x78, 0x83, 0x58, 0x83, 0x67, 0x83, 0x41, 0x83, 0x8B, 0x83, 0x6F, 0x83, 0x80,
        ];
        assert_ne!(one(ai, None).0, "愛");
        let (texts, enc) = decode_legacy(&[ai, long], None);
        assert_eq!(texts, ["愛", "宇多田ヒカルのベストアルバム"]);
        assert_eq!(enc, Some(encoding_rs::SHIFT_JIS));
    }

    #[test]
    fn hint_is_normalized_without_panic() {
        assert_eq!(
            one(CP932_NIHONGO, Some("JP")),
            one(CP932_NIHONGO, Some("jp"))
        );
        let none = one(CP932_NIHONGO, None);
        for hint in ["co.jp", "", "日本"] {
            assert_eq!(one(CP932_NIHONGO, Some(hint)), none, "hint {hint:?}");
        }
    }

    #[test]
    fn latin1_bytes_roundtrip() {
        for b in 0x01..=0xFFu8 {
            let s = char::from(b).to_string();
            assert_eq!(latin1_bytes(&s), Some(vec![b]));
        }
        assert_eq!(latin1_bytes("a\u{0100}"), None);
    }
}
