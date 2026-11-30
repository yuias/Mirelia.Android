//! Raw reader for the FLAC `VORBIS_COMMENT` block. lofty drops comment values that are not
//! valid UTF-8, and those are exactly the legacy-charset values this crate has to decode.

use std::io::{self, Read, Seek, SeekFrom};

const BLOCK_VORBIS_COMMENT: u8 = 4;

/// The only comments the caller uses. Other items (a base64 METADATA_BLOCK_PICTURE can be
/// megabytes) are not copied.
const WANTED_KEYS: [&str; 5] = ["TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "GENRE"];

/// Comments with a wanted key, as `(UPPER-CASE key, raw value)` in file order. A missing or truncated block
/// yields what could be read; only real I/O failures are errors.
pub(crate) fn read_comments<R: Read + Seek>(reader: &mut R) -> io::Result<Vec<(String, Vec<u8>)>> {
    reader.seek(SeekFrom::Start(0))?;

    // lofty accepts an ID3v2 tag in front of the stream marker.
    let mut head = [0u8; 10];
    let mut start = 0;
    if read_exact_or_eof(reader, &mut head)? && &head[..3] == b"ID3" {
        let size = head[6..10]
            .iter()
            .fold(0u64, |n, b| (n << 7) | u64::from(b & 0x7F));
        let footer = if head[5] & 0x10 != 0 { 10 } else { 0 };
        start = 10 + size + footer;
    }
    reader.seek(SeekFrom::Start(start))?;

    let mut marker = [0u8; 4];
    if !read_exact_or_eof(reader, &mut marker)? || &marker != b"fLaC" {
        return Ok(Vec::new());
    }

    loop {
        let mut header = [0u8; 4];
        if !read_exact_or_eof(reader, &mut header)? {
            return Ok(Vec::new());
        }
        let last = header[0] & 0x80 != 0;
        let len = u32::from_be_bytes([0, header[1], header[2], header[3]]);

        if header[0] & 0x7F == BLOCK_VORBIS_COMMENT {
            let mut body = Vec::new();
            reader.take(u64::from(len)).read_to_end(&mut body)?;
            return Ok(parse_comments(&body));
        }
        if last {
            return Ok(Vec::new());
        }
        // Seeking past the end is allowed; the next header read then hits EOF.
        reader.seek(SeekFrom::Current(i64::from(len)))?;
    }
}

/// `Ok(false)` when the reader ended before `buf` was full.
fn read_exact_or_eof<R: Read>(reader: &mut R, buf: &mut [u8]) -> io::Result<bool> {
    match reader.read_exact(buf) {
        Ok(()) => Ok(true),
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => Ok(false),
        Err(e) => Err(e),
    }
}

fn parse_comments(body: &[u8]) -> Vec<(String, Vec<u8>)> {
    fn take<'a>(rest: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
        let (head, tail) = rest.split_at_checked(n)?;
        *rest = tail;
        Some(head)
    }
    fn take_u32(rest: &mut &[u8]) -> Option<usize> {
        let raw = take(rest, 4)?;
        usize::try_from(u32::from_le_bytes([raw[0], raw[1], raw[2], raw[3]])).ok()
    }

    let mut rest = body;
    let mut items = Vec::new();
    let Some(vendor_len) = take_u32(&mut rest) else {
        return items;
    };
    if take(&mut rest, vendor_len).is_none() {
        return items;
    }
    let Some(count) = take_u32(&mut rest) else {
        return items;
    };
    // The count comes from the file, so it only bounds the loop; the data ends it sooner.
    for _ in 0..count {
        let Some(len) = take_u32(&mut rest) else {
            break;
        };
        let Some(item) = take(&mut rest, len) else {
            break;
        };
        let Some(eq) = item.iter().position(|&b| b == b'=') else {
            continue;
        };
        // Vorbis keys are case-insensitive ASCII.
        if let Ok(key) = std::str::from_utf8(&item[..eq])
            && let Some(wanted) = WANTED_KEYS.iter().find(|w| w.eq_ignore_ascii_case(key))
        {
            items.push(((*wanted).to_owned(), item[eq + 1..].to_vec()));
        }
    }
    items
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn comment_block(items: &[&[u8]]) -> Vec<u8> {
        let mut v = 1u32.to_le_bytes().to_vec();
        v.push(b'v');
        v.extend((items.len() as u32).to_le_bytes());
        for it in items {
            v.extend((it.len() as u32).to_le_bytes());
            v.extend(*it);
        }
        v
    }

    #[test]
    fn keeps_invalid_utf8_bytes_and_drops_unwanted_keys() {
        let body = comment_block(&[b"title=\x93\xFA", b"NOEQUALS", b"album=b=c", b"COMMENT=x"]);
        let items = parse_comments(&body);
        assert_eq!(
            items,
            vec![
                ("TITLE".to_string(), vec![0x93, 0xFA]),
                ("ALBUM".to_string(), b"b=c".to_vec())
            ]
        );
    }

    #[test]
    fn truncated_body_yields_the_complete_items_only() {
        let mut body = comment_block(&[b"TITLE=ok", b"ARTIST=cut off"]);
        body.truncate(body.len() - 3);
        assert_eq!(
            parse_comments(&body),
            vec![("TITLE".to_string(), b"ok".to_vec())]
        );
    }

    #[test]
    fn skips_a_leading_id3v2_tag_and_other_blocks() {
        let body = comment_block(&[b"TITLE=t"]);
        let mut file = b"ID3\x04\x00\x00\x00\x00\x00\x02xx".to_vec();
        file.extend(b"fLaC");
        file.extend([0x00, 0, 0, 2, 9, 9]); // STREAMINFO stand-in, not last
        file.push(0x80 | BLOCK_VORBIS_COMMENT);
        file.extend(&(body.len() as u32).to_be_bytes()[1..]);
        file.extend(&body);
        let items = read_comments(&mut Cursor::new(file)).unwrap();
        assert_eq!(items, vec![("TITLE".to_string(), b"t".to_vec())]);
    }

    #[test]
    fn not_flac_gives_no_items() {
        assert!(
            read_comments(&mut Cursor::new(b"RIFFxxxxxxxxxx".to_vec()))
                .unwrap()
                .is_empty()
        );
    }
}
