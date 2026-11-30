//! Tag reading and legacy charset decoding.

mod legacy;
mod read;
mod vorbis_raw;

pub use legacy::{decode_legacy, latin1_bytes};
pub use read::{Artwork, TagError, TagInfo, read_artwork, read_tags};
