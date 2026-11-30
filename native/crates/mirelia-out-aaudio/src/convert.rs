//! Float-to-integer sample conversion for the integer output formats.
//!
//! Everything here runs in the audio callback, so it takes slices only and never allocates.

/// Output sample format; [`Self::aaudio`] maps each variant to its AAudio code.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SampleFormat {
    F32,
    I16,
    I24Packed,
    I32,
}

impl SampleFormat {
    /// AAUDIO_FORMAT_PCM_* code: I16 = 1, F32 = 2, I24Packed = 3, I32 = 4.
    pub fn aaudio(self) -> i32 {
        match self {
            Self::I16 => 1,
            Self::F32 => 2,
            Self::I24Packed => 3,
            Self::I32 => 4,
        }
    }

    /// None for any other code, including 0 (unspecified) and -1 (invalid).
    pub fn from_aaudio(code: i32) -> Option<Self> {
        match code {
            1 => Some(Self::I16),
            2 => Some(Self::F32),
            3 => Some(Self::I24Packed),
            4 => Some(Self::I32),
            _ => None,
        }
    }

    pub fn bytes_per_sample(self) -> usize {
        match self {
            Self::F32 | Self::I32 => 4,
            Self::I16 => 2,
            Self::I24Packed => 3,
        }
    }
}

/// Writes `src` as `format` into `dst` (len = src.len() * bytes_per_sample, native = little
/// endian). F32 copies bits. Integer: (s * 2^(N-1)).round(), saturated to the N-bit range;
/// N = 16 and 24 in f32 arithmetic (power-of-two scaling is exact), N = 32 in f64. NaN -> 0
/// (Rust's saturating float-to-int cast). No dither.
pub fn convert(src: &[f32], format: SampleFormat, dst: &mut [u8]) {
    let width = format.bytes_per_sample();
    assert!(
        dst.len() == src.len() * width,
        "dst length must be src length times bytes per sample"
    );
    for (&s, out) in src.iter().zip(dst.chunks_exact_mut(width)) {
        match format {
            SampleFormat::F32 => out.copy_from_slice(&s.to_bits().to_le_bytes()),
            SampleFormat::I16 => {
                let v = (s * 32768.0).round() as i16;
                out.copy_from_slice(&v.to_le_bytes());
            }
            SampleFormat::I24Packed => {
                // Saturate to the 24-bit range inside an i32, then keep the low 3 bytes.
                let v = ((s * 8_388_608.0).round() as i32).clamp(-8_388_608, 8_388_607);
                out.copy_from_slice(&v.to_le_bytes()[..3]);
            }
            SampleFormat::I32 => {
                let v = (f64::from(s) * 2_147_483_648.0).round() as i32;
                out.copy_from_slice(&v.to_le_bytes());
            }
        }
    }
}

/// Renders `frames` frames into `dst` through `scratch` in chunks of at most
/// scratch.len() / channels frames, calling `render(chunk, frame_offset)` in order.
/// Never allocates. Used by the integer data callback.
pub fn render_converted(
    scratch: &mut [f32],
    channels: usize,
    frames: usize,
    format: SampleFormat,
    dst: &mut [u8],
    mut render: impl FnMut(&mut [f32], usize),
) {
    let max_frames = scratch.len().checked_div(channels).unwrap_or(0);
    assert!(max_frames > 0, "scratch must hold at least one frame");
    let frame_bytes = channels * format.bytes_per_sample();
    assert!(
        dst.len() >= frames * frame_bytes,
        "dst too small for the requested frames"
    );

    let mut done = 0;
    while done < frames {
        let n = max_frames.min(frames - done);
        let chunk = &mut scratch[..n * channels];
        render(chunk, done);
        convert(
            chunk,
            format,
            &mut dst[done * frame_bytes..(done + n) * frame_bytes],
        );
        done += n;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FORMATS: [SampleFormat; 3] = [
        SampleFormat::I16,
        SampleFormat::I24Packed,
        SampleFormat::I32,
    ];

    fn convert_one(s: f32, format: SampleFormat) -> Vec<u8> {
        let mut dst = vec![0u8; format.bytes_per_sample()];
        convert(&[s], format, &mut dst);
        dst
    }

    /// Reads one sample as a sign-extended integer.
    fn decode(bytes: &[u8], format: SampleFormat) -> i64 {
        match format {
            SampleFormat::I16 => i16::from_le_bytes([bytes[0], bytes[1]]).into(),
            SampleFormat::I24Packed => i32::from_le_bytes([0, bytes[0], bytes[1], bytes[2]])
                .wrapping_shr(8)
                .into(),
            SampleFormat::I32 => {
                i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]).into()
            }
            SampleFormat::F32 => unreachable!(),
        }
    }

    #[test]
    fn sample_format_aaudio_codes() {
        for (f, code) in [
            (SampleFormat::I16, 1),
            (SampleFormat::F32, 2),
            (SampleFormat::I24Packed, 3),
            (SampleFormat::I32, 4),
        ] {
            assert_eq!(f.aaudio(), code);
            assert_eq!(SampleFormat::from_aaudio(code), Some(f));
        }
        assert_eq!(SampleFormat::from_aaudio(0), None);
        assert_eq!(SampleFormat::from_aaudio(-1), None);
        assert_eq!(SampleFormat::F32.bytes_per_sample(), 4);
        assert_eq!(SampleFormat::I16.bytes_per_sample(), 2);
        assert_eq!(SampleFormat::I24Packed.bytes_per_sample(), 3);
        assert_eq!(SampleFormat::I32.bytes_per_sample(), 4);
    }

    #[test]
    fn i16_source_roundtrips_exactly() {
        let src: Vec<f32> = (i16::MIN..=i16::MAX).map(|v| v as f32 / 32768.0).collect();
        let mut dst = vec![0u8; src.len() * 2];
        convert(&src, SampleFormat::I16, &mut dst);
        for (v, out) in (i16::MIN..=i16::MAX).zip(dst.as_chunks::<2>().0) {
            assert_eq!(*out, v.to_le_bytes());
        }
    }

    #[test]
    fn i24_source_roundtrips_exactly() {
        const CHUNK: usize = 1 << 16;
        let mut src = vec![0f32; CHUNK];
        let mut dst = vec![0u8; CHUNK * 3];
        for base in (-8_388_608i32..8_388_608).step_by(CHUNK) {
            for (i, s) in src.iter_mut().enumerate() {
                *s = (base + i as i32) as f32 / 8_388_608.0;
            }
            convert(&src, SampleFormat::I24Packed, &mut dst);
            for (i, out) in dst.as_chunks::<3>().0.iter().enumerate() {
                assert_eq!(
                    decode(out, SampleFormat::I24Packed),
                    i64::from(base) + i as i64
                );
            }
        }
    }

    #[test]
    fn i16_source_into_i24_and_i32_is_exact_shift() {
        for v in i16::MIN..=i16::MAX {
            let s = v as f32 / 32768.0;
            let want = i64::from(v);
            assert_eq!(
                decode(
                    &convert_one(s, SampleFormat::I24Packed),
                    SampleFormat::I24Packed
                ),
                want << 8
            );
            assert_eq!(
                decode(&convert_one(s, SampleFormat::I32), SampleFormat::I32),
                want << 16
            );
        }
    }

    #[test]
    fn i24_source_into_i32_is_exact_shift() {
        for v in -8_388_608i32..8_388_608 {
            let s = v as f32 / 8_388_608.0;
            let want = i64::from(v) << 8;
            assert_eq!(
                decode(&convert_one(s, SampleFormat::I32), SampleFormat::I32),
                want
            );
        }
    }

    #[test]
    fn full_scale_and_overrange_clamp() {
        let max = [32_767i64, 8_388_607, 2_147_483_647];
        let min = [-32_768i64, -8_388_608, -2_147_483_648];
        for (i, f) in FORMATS.into_iter().enumerate() {
            assert_eq!(decode(&convert_one(1.0, f), f), max[i]);
            assert_eq!(decode(&convert_one(1.5, f), f), max[i]);
            assert_eq!(decode(&convert_one(-1.0, f), f), min[i]);
            assert_eq!(decode(&convert_one(-1.5, f), f), min[i]);
            assert_eq!(decode(&convert_one(f32::INFINITY, f), f), max[i]);
            assert_eq!(decode(&convert_one(f32::NEG_INFINITY, f), f), min[i]);
        }
    }

    #[test]
    fn nan_converts_to_zero() {
        for f in FORMATS {
            assert_eq!(decode(&convert_one(f32::NAN, f), f), 0);
        }
    }

    #[test]
    fn i24_packed_is_little_endian_3_bytes() {
        // 0x123456 / 2^23 is exact in f32.
        assert_eq!(
            convert_one(0x12_3456 as f32 / 8_388_608.0, SampleFormat::I24Packed),
            [0x56, 0x34, 0x12]
        );
        assert_eq!(
            convert_one(-1.0 / 8_388_608.0, SampleFormat::I24Packed),
            [0xFF, 0xFF, 0xFF]
        );
        assert_eq!(
            convert_one(-1.0, SampleFormat::I24Packed),
            [0x00, 0x00, 0x80]
        );
    }

    #[test]
    fn f32_output_copies_bits() {
        let src = [
            0.0,
            -0.0,
            1.0,
            -1.5,
            f32::MIN_POSITIVE,
            f32::from_bits(1),
            f32::INFINITY,
            f32::from_bits(0x7fc0_1234),
        ];
        let mut dst = [0u8; 32];
        convert(&src, SampleFormat::F32, &mut dst);
        for (s, out) in src.iter().zip(dst.as_chunks::<4>().0) {
            assert_eq!(*out, s.to_bits().to_le_bytes());
        }
    }

    #[test]
    fn chunks_larger_than_scratch_render_in_order() {
        let channels = 2;
        let frames = 11;
        // Holds 3 frames (6 samples); the extra sample is never used.
        let mut scratch = [0f32; 7];
        let mut dst = vec![0u8; frames * channels * 2];
        let mut calls = Vec::new();
        render_converted(
            &mut scratch,
            channels,
            frames,
            SampleFormat::I16,
            &mut dst,
            |chunk, offset| {
                calls.push((chunk.len() / channels, offset));
                for (i, s) in chunk.iter_mut().enumerate() {
                    // Sample index in the whole stream, exact in I16 as v / 32768.
                    *s = (offset * channels + i) as f32 / 32768.0;
                }
            },
        );
        assert_eq!(calls, [(3, 0), (3, 3), (3, 6), (2, 9)]);
        for (i, out) in dst.as_chunks::<2>().0.iter().enumerate() {
            assert_eq!(*out, (i as i16).to_le_bytes());
        }
    }
}
