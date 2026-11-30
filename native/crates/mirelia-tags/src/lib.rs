//! Tag reading and legacy charset decoding.

mod legacy;

pub use legacy::{decode_legacy, latin1_bytes};
