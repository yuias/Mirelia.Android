//! `R8brainResampler` against the `StreamResampler` contract that the engine's built-in
//! `Converter` follows (see its tests in `mirelia-audio/src/resample.rs`).

use std::f32::consts::TAU;
use std::sync::Arc;

use mirelia_audio::resample::{
    ResampleStage, ResamplerError, ResamplerFactory, SelectedResampler, StreamResampler,
};
use mirelia_r8brain::R8brainFactory;

const PAIRS: [(u32, u32); 7] = [
    (44100, 48000),
    (48000, 44100),
    (88200, 48000),
    (96000, 48000),
    (192000, 48000),
    (22050, 48000),
    (44100, 96000),
];

fn create(in_rate: u32, out_rate: u32, channels: usize) -> Box<dyn StreamResampler> {
    R8brainFactory
        .create(in_rate, out_rate, channels)
        .unwrap_or_else(|e| panic!("{in_rate}->{out_rate} x{channels}: {e:?}"))
}

// Deterministic broadband noise in [-0.5, 0.5), interleaved.
fn noise(frames: usize, channels: usize) -> Vec<f32> {
    let mut state = 0x2545_f491_u32;
    (0..frames * channels)
        .map(|_| {
            state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (state >> 8) as f32 / (1 << 24) as f32 - 0.5
        })
        .collect()
}

// f32 equality that tells 0.0 from -0.0, so "identical" means the same bits.
fn bits(samples: &[f32]) -> Vec<u32> {
    samples.iter().map(|s| s.to_bits()).collect()
}

fn out_len(frames: usize, in_rate: u32, out_rate: u32) -> usize {
    (frames as u64 * u64::from(out_rate)).div_ceil(u64::from(in_rate)) as usize
}

fn convert_in_blocks(conv: &mut dyn StreamResampler, signal: &[f32], channels: usize) -> Vec<f32> {
    // Zero-frame calls are legal input and must not change the output.
    const BLOCKS: [usize; 10] = [1, 0, 7, 4096, 333, 0, 2058, 5, 1000, 64];
    let mut out = Vec::new();
    let mut pos = 0;
    let mut i = 0;
    while pos < signal.len() {
        let end = (pos + BLOCKS[i % BLOCKS.len()] * channels).min(signal.len());
        conv.process(&signal[pos..end], &mut out).unwrap();
        pos = end;
        i += 1;
    }
    conv.flush(&mut out).unwrap();
    out
}

fn convert_whole(conv: &mut dyn StreamResampler, signal: &[f32]) -> Vec<f32> {
    let mut out = Vec::new();
    conv.process(signal, &mut out).unwrap();
    conv.flush(&mut out).unwrap();
    out
}

#[test]
fn output_matches_for_any_block_split() {
    let frames = 30_001;
    for channels in [1, 2] {
        for (in_rate, out_rate) in PAIRS {
            let signal = noise(frames, channels);
            let got =
                convert_in_blocks(&mut *create(in_rate, out_rate, channels), &signal, channels);
            let want = convert_whole(&mut *create(in_rate, out_rate, channels), &signal);
            let same = got.len() == want.len()
                && got
                    .iter()
                    .zip(&want)
                    .all(|(a, b)| a.to_bits() == b.to_bits());
            assert!(same, "{in_rate}->{out_rate} x{channels}");
        }
    }
}

#[test]
fn stereo_output_equals_two_mono_runs() {
    let frames = 12_345;
    let left = noise(frames, 1);
    let right: Vec<f32> = (0..frames)
        .map(|n| 0.8 * (997.0 * std::f32::consts::TAU * n as f32 / 44100.0).sin())
        .collect();
    let stereo: Vec<f32> = left
        .iter()
        .zip(&right)
        .flat_map(|(&l, &r)| [l, r])
        .collect();
    for (in_rate, out_rate) in PAIRS {
        let both = convert_in_blocks(&mut *create(in_rate, out_rate, 2), &stereo, 2);
        let l = convert_in_blocks(&mut *create(in_rate, out_rate, 1), &left, 1);
        let r = convert_in_blocks(&mut *create(in_rate, out_rate, 1), &right, 1);
        let joined: Vec<f32> = l.iter().zip(&r).flat_map(|(&l, &r)| [l, r]).collect();
        assert_eq!(l.len(), r.len());
        assert_eq!(bits(&both), bits(&joined), "{in_rate}->{out_rate}");
    }
}

#[test]
fn flush_emits_the_exact_output_length() {
    for channels in [1, 2] {
        for (in_rate, out_rate) in PAIRS {
            for frames in [1_usize, 100, 1023, 1024, 1025, 12_345, 30_000] {
                let mut conv = create(in_rate, out_rate, channels);
                let out = convert_in_blocks(&mut *conv, &noise(frames, channels), channels);
                assert_eq!(
                    out.len(),
                    out_len(frames, in_rate, out_rate) * channels,
                    "{in_rate}->{out_rate} x{channels} N={frames}"
                );
                assert_eq!(conv.pending_frames(), 0);
            }
        }
    }
}

#[test]
fn first_output_frame_is_aligned_to_the_first_source_frame() {
    let (in_rate, out_rate) = (44100_u32, 48000_u32);
    let frames = 20_000;
    let freq = 997.0_f64;
    let signal: Vec<f32> = (0..frames)
        .map(|n| (f64::from(TAU) * freq * n as f64 / f64::from(in_rate)).cos() as f32)
        .collect();
    let out = convert_in_blocks(&mut *create(in_rate, out_rate, 1), &signal, 1);

    // Stay clear of the start and end transients.
    let margin = 4_000;
    for (m, got) in out.iter().enumerate().take(out.len() - margin).skip(margin) {
        let want = (f64::from(TAU) * freq * m as f64 / f64::from(out_rate)).cos() as f32;
        assert!((got - want).abs() < 1e-3, "frame {m}: {got} vs {want}");
    }
}

#[test]
fn pending_frames_counts_the_tail_and_flush_clears_it() {
    let (in_rate, out_rate) = (44100_u32, 48000_u32);
    let mut conv = create(in_rate, out_rate, 2);
    let mut out = Vec::new();
    assert_eq!(conv.pending_frames(), 0);

    // Less than one chunk: nothing is emitted yet, all of it is owed.
    conv.process(&noise(100, 2), &mut out).unwrap();
    assert!(out.is_empty());
    assert_eq!(conv.pending_frames(), 109);

    conv.process(&noise(10_000, 2), &mut out).unwrap();
    let fed = 10_100_u64;
    let owed = (fed * 48000).div_ceil(44100);
    assert_eq!(conv.pending_frames(), owed - (out.len() / 2) as u64);
    assert!(conv.pending_frames() > 0);

    conv.flush(&mut out).unwrap();
    assert_eq!(conv.pending_frames(), 0);
    assert_eq!((out.len() / 2) as u64, owed);
}

#[test]
fn reset_makes_the_next_run_identical() {
    let channels = 2;
    let signal = noise(9_000, channels);
    let want = convert_in_blocks(&mut *create(44100, 48000, channels), &signal, channels);

    // Leave the first run unflushed with filter state and FIFO contents.
    let mut conv = create(44100, 48000, channels);
    let mut sink = Vec::new();
    conv.process(&noise(5_000, channels), &mut sink).unwrap();
    conv.reset().unwrap();
    assert_eq!(conv.pending_frames(), 0);
    assert_eq!(
        bits(&convert_in_blocks(&mut *conv, &signal, channels)),
        bits(&want)
    );

    conv.reset().unwrap();
    assert_eq!(
        bits(&convert_in_blocks(&mut *conv, &signal, channels)),
        bits(&want)
    );
}

#[test]
fn process_after_flush_without_reset_fails() {
    let mut conv = create(44100, 48000, 2);
    let mut out = Vec::new();
    conv.process(&noise(3_000, 2), &mut out).unwrap();
    conv.flush(&mut out).unwrap();
    assert_eq!(
        conv.process(&noise(10, 2), &mut out),
        Err(ResamplerError::Failed)
    );

    // A reset starts a usable run again.
    conv.reset().unwrap();
    assert_eq!(conv.process(&noise(10, 2), &mut out), Ok(()));
}

#[test]
fn invalid_requests_are_unsupported() {
    for (in_rate, out_rate, channels) in [
        (44100, 48000, 0),
        (0, 48000, 2),
        (44100, 0, 2),
        (48000, 48000, 2),
    ] {
        assert_eq!(
            R8brainFactory.create(in_rate, out_rate, channels).err(),
            Some(ResamplerError::Unsupported),
            "{in_rate}->{out_rate} x{channels}"
        );
    }
}

#[test]
fn stage_uses_r8brain_without_failure() {
    let signal = noise(20_000, 2);
    let mut stage = ResampleStage::new(
        Some(Arc::new(SelectedResampler::new(Arc::new(R8brainFactory)))),
        44100,
        48000,
        2,
    );
    let mut got = Vec::new();
    for block in signal.chunks(4096 * 2) {
        stage.process(block, &mut got);
    }
    stage.flush(&mut got);

    let want = convert_in_blocks(&mut *create(44100, 48000, 2), &signal, 2);
    assert_eq!(bits(&got), bits(&want));
    assert_eq!(stage.take_failure(), None);
}

// r8brain's start-up latency grows with in/out, and the engine accepts source rates up to
// 768 kHz, so a short stream at a steep ratio must still flush to its exact length.
#[test]
fn flush_converges_on_steep_downsampling() {
    for (in_rate, out_rate) in [(768000, 1000), (768000, 8000), (192000, 8000)] {
        for frames in [1_usize, 100, 1025] {
            let mut conv = create(in_rate, out_rate, 2);
            let out = convert_whole(&mut *conv, &noise(frames, 2));
            assert_eq!(
                out.len(),
                out_len(frames, in_rate, out_rate) * 2,
                "{in_rate}->{out_rate} N={frames}"
            );
        }
    }
}
