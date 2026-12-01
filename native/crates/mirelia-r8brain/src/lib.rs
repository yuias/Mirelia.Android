//! Sample-rate conversion over r8brain-free-src.
//!
//! The C++ shim in `cpp/r8b_shim.cpp` is compiled by `build.rs` and reached through the
//! private `ffi` module. [`R8brainFactory`] is the public entry point: it plugs r8brain
//! into the engine as a [`StreamResampler`].

use mirelia_audio::resample::{ResamplerError, ResamplerFactory, StreamResampler};

use ffi::Channel;

mod ffi {
    use std::ffi::c_void;
    use std::slice;

    unsafe extern "C" {
        fn mr8b_new(in_rate: f64, out_rate: f64, max_in_len: i32, trans_band: f64) -> *mut c_void;
        fn mr8b_process(r: *mut c_void, input: *mut f64, len: i32, out: *mut *mut f64) -> i32;
        fn mr8b_clear(r: *mut c_void) -> i32;
        fn mr8b_delete(r: *mut c_void);
    }

    /// Owns one single-channel r8brain resampler.
    pub(crate) struct Channel {
        handle: *mut c_void,
        max_in_len: usize,
    }

    // SAFETY: the shim object has no thread affinity and is only reachable through
    // `&mut self`, so moving it to another thread is sound. r8brain's shared filter
    // cache is internally synchronised.
    unsafe impl Send for Channel {}

    impl Channel {
        /// Returns `None` when the shim rejects the parameters or fails to allocate.
        pub(crate) fn new(
            in_rate: f64,
            out_rate: f64,
            max_in_len: usize,
            trans_band: f64,
        ) -> Option<Self> {
            let len = i32::try_from(max_in_len).ok()?;
            // SAFETY: plain value arguments; the shim validates them and returns null on
            // failure.
            let handle = unsafe { mr8b_new(in_rate, out_rate, len, trans_band) };
            (!handle.is_null()).then_some(Self { handle, max_in_len })
        }

        /// Feeds `input` (at most `max_in_len` samples) and returns the samples r8brain
        /// produced. The slice points either into r8brain's own buffer or into `input`
        /// (when r8brain passes samples through), so it borrows both until it is dropped.
        /// `None` on failure.
        ///
        /// `input` is `&mut` because r8brain may use it as scratch space.
        pub(crate) fn process<'a>(&'a mut self, input: &'a mut [f64]) -> Option<&'a [f64]> {
            if input.len() > self.max_in_len {
                return None;
            }
            let len = i32::try_from(input.len()).ok()?;
            let mut out: *mut f64 = std::ptr::null_mut();
            // SAFETY: `handle` is live (owned by `self`); `input` is valid for `len`
            // reads and writes; `out` is a valid pointer to a local.
            let written = unsafe { mr8b_process(self.handle, input.as_mut_ptr(), len, &mut out) };
            let written = usize::try_from(written).ok()?;
            if written == 0 {
                return Some(&[]);
            }
            // SAFETY: the shim returned `written > 0` samples at the non-null `out`. That
            // is either the resampler's own buffer, valid until the next call on it, or
            // `input` itself; the returned borrow of both `self` and `input` prevents a
            // further call or a write to `input` while the slice is alive.
            Some(unsafe { slice::from_raw_parts(out, written) })
        }

        /// Discards the filter state so the next input starts a new stream.
        pub(crate) fn clear(&mut self) -> bool {
            // SAFETY: `handle` is live (owned by `self`).
            unsafe { mr8b_clear(self.handle) == 0 }
        }
    }

    impl Drop for Channel {
        fn drop(&mut self) {
            // SAFETY: `handle` came from `mr8b_new`, is non-null, and is deleted only here.
            unsafe { mr8b_delete(self.handle) };
        }
    }
}

/// Frames fed to r8brain per call. Fixed so the output does not depend on how the caller
/// splits its blocks.
const CHUNK_FRAMES: usize = 1024;
/// The transition band of upstream desktop's preset, in percent of the spectrum.
const TRANSITION_BAND_PERCENT: f64 = 2.0;
/// r8brain's start-up latency is about 2.3 chunks per unit of in/out rate ratio when
/// downsampling (measured: 1785 chunks at 768000 -> 1000 Hz), and about 2 chunks otherwise.
/// `flush` may feed this many chunks of zeros per unit of ratio, plus
/// `FLUSH_MARGIN_CHUNKS`, beyond the ones the owed frames need: a short stream owes few
/// frames but still has to run through that latency.
const FLUSH_MARGIN_CHUNKS_PER_RATIO: u64 = 8;
const FLUSH_MARGIN_CHUNKS: u64 = 8;

/// r8brain-free-src, `CDSPResampler24` with a 2 % transition band (upstream desktop's
/// preset).
#[derive(Clone, Copy, Debug, Default)]
pub struct R8brainFactory;

impl ResamplerFactory for R8brainFactory {
    fn create(
        &self,
        in_rate: u32,
        out_rate: u32,
        channels: usize,
    ) -> Result<Box<dyn StreamResampler>, ResamplerError> {
        if channels == 0 || in_rate == 0 || out_rate == 0 || in_rate == out_rate {
            return Err(ResamplerError::Unsupported);
        }
        // Handles created before a failure are dropped, and so freed, on the early return.
        let handles = (0..channels)
            .map(|_| {
                Channel::new(
                    f64::from(in_rate),
                    f64::from(out_rate),
                    CHUNK_FRAMES,
                    TRANSITION_BAND_PERCENT,
                )
                .ok_or(ResamplerError::Failed)
            })
            .collect::<Result<Vec<_>, _>>()?;
        Ok(Box::new(R8brainResampler {
            channels: handles,
            in_rate,
            out_rate,
            fifo: Vec::with_capacity(CHUNK_FRAMES * channels * 2),
            scratch: vec![vec![0.0; CHUNK_FRAMES]; channels],
            fed: 0,
            emitted: 0,
            flushed: false,
        }))
    }
}

/// One streaming r8brain conversion, made by [`R8brainFactory`].
///
/// A run starts at creation or `reset`. Input is converted in whole [`CHUNK_FRAMES`]
/// chunks; the last partial chunk waits in the FIFO until more input or `flush`.
pub struct R8brainResampler {
    // One single-channel resampler per channel.
    channels: Vec<Channel>,
    in_rate: u32,
    out_rate: u32,
    // Interleaved input not yet forming a whole chunk.
    fifo: Vec<f32>,
    // Per-channel input of one chunk. Refilled before every call, because r8brain may
    // overwrite its input.
    scratch: Vec<Vec<f64>>,
    fed: u64,
    emitted: u64,
    flushed: bool,
}

impl R8brainResampler {
    /// Output frames the run owes for the source fed so far: the first output frame of
    /// source frame `n` is at output index `ceil(n * out / in)`.
    fn expected(&self) -> u64 {
        (self.fed * u64::from(self.out_rate)).div_ceil(u64::from(self.in_rate))
    }

    /// Converts the `CHUNK_FRAMES` interleaved frames at the start of `chunk` and appends
    /// at most `cap` output frames to `out`. More than `cap` is dropped when `trim` is
    /// set (the zero chunks of `flush` overshoot by design) and is a failure otherwise,
    /// because `process` must never lose frames.
    fn run_chunk(
        &mut self,
        chunk: &[f32],
        out: &mut Vec<f32>,
        cap: u64,
        trim: bool,
    ) -> Result<(), ResamplerError> {
        let channels = self.channels.len();
        let base = out.len();
        // Frames produced by the first channel; every other channel must match.
        let mut produced = 0;
        let mut kept = 0;
        for (c, (handle, scratch)) in self.channels.iter_mut().zip(&mut self.scratch).enumerate() {
            for (dst, frame) in scratch.iter_mut().zip(chunk.chunks_exact(channels)) {
                *dst = f64::from(frame[c]);
            }
            let converted = handle.process(scratch).ok_or(ResamplerError::Failed)?;
            if c == 0 {
                produced = converted.len();
                if !trim && produced as u64 > cap {
                    return Err(ResamplerError::Failed);
                }
                kept = produced.min(usize::try_from(cap).unwrap_or(usize::MAX));
                out.resize(base + kept * channels, 0.0);
            } else if converted.len() != produced {
                out.truncate(base);
                return Err(ResamplerError::Failed);
            }
            for (frame, &sample) in out[base..].chunks_exact_mut(channels).zip(converted) {
                // r8brain works in f64; the engine's samples are f32.
                frame[c] = sample as f32;
            }
        }
        self.emitted += kept as u64;
        Ok(())
    }
}

impl StreamResampler for R8brainResampler {
    fn process(&mut self, input: &[f32], out: &mut Vec<f32>) -> Result<(), ResamplerError> {
        let channels = self.channels.len();
        if self.flushed || !input.len().is_multiple_of(channels) {
            return Err(ResamplerError::Failed);
        }
        self.fed += (input.len() / channels) as u64;
        self.fifo.extend_from_slice(input);
        let chunk_samples = CHUNK_FRAMES * channels;
        // Taken out so the chunks can borrow it while `self` is mutated.
        let fifo = std::mem::take(&mut self.fifo);
        let mut start = 0;
        let mut result = Ok(());
        while fifo.len() - start >= chunk_samples {
            let cap = self.expected() - self.emitted;
            result = self.run_chunk(&fifo[start..start + chunk_samples], out, cap, false);
            if result.is_err() {
                break;
            }
            start += chunk_samples;
        }
        self.fifo = fifo;
        self.fifo.drain(..start);
        result
    }

    fn flush(&mut self, out: &mut Vec<f32>) -> Result<(), ResamplerError> {
        let chunk_samples = CHUNK_FRAMES * self.channels.len();
        // Chunks that cover the owed frames at the input rate, plus r8brain's start-up
        // latency, which grows with in/out. A flush that needs more is not converging.
        let owed = self.expected() - self.emitted;
        let ratio = u64::from(self.in_rate).div_ceil(u64::from(self.out_rate));
        let owed_chunks = (owed * u64::from(self.in_rate))
            .div_ceil(u64::from(self.out_rate))
            .div_ceil(CHUNK_FRAMES as u64);
        let mut budget = owed_chunks + FLUSH_MARGIN_CHUNKS_PER_RATIO * ratio + FLUSH_MARGIN_CHUNKS;

        let mut fifo = std::mem::take(&mut self.fifo);
        let mut result = Ok(());
        while self.emitted < self.expected() {
            if budget == 0 {
                result = Err(ResamplerError::Failed);
                break;
            }
            budget -= 1;
            // The FIFO holds less than one chunk here, so this only pads.
            fifo.resize(chunk_samples, 0.0);
            let cap = self.expected() - self.emitted;
            result = self.run_chunk(&fifo, out, cap, true);
            fifo.clear();
            if result.is_err() {
                break;
            }
        }
        self.fifo = fifo;
        if result.is_ok() {
            self.flushed = true;
        }
        result
    }

    fn pending_frames(&self) -> u64 {
        self.expected() - self.emitted
    }

    fn reset(&mut self) -> Result<(), ResamplerError> {
        for handle in &mut self.channels {
            if !handle.clear() {
                return Err(ResamplerError::Failed);
            }
        }
        self.fifo.clear();
        self.fed = 0;
        self.emitted = 0;
        self.flushed = false;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::ffi::Channel;

    const CHUNK: usize = 1024;
    const CHUNKS: usize = 50;

    fn sine_chunks() -> Vec<Vec<f64>> {
        (0..CHUNKS)
            .map(|c| {
                (0..CHUNK)
                    .map(|i| {
                        let n = (c * CHUNK + i) as f64;
                        (2.0 * std::f64::consts::PI * 440.0 * n / 44_100.0).sin() * 0.5
                    })
                    .collect()
            })
            .collect()
    }

    fn run(channel: &mut Channel, chunks: &[Vec<f64>]) -> Vec<f64> {
        let mut out = Vec::new();
        for chunk in chunks {
            let mut input = chunk.clone();
            out.extend_from_slice(channel.process(&mut input).expect("process failed"));
        }
        out
    }

    #[test]
    fn shim_resamples_a_block() {
        let mut channel = Channel::new(44_100.0, 48_000.0, CHUNK, 2.0).expect("new failed");
        let out = run(&mut channel, &sine_chunks());
        let max = (CHUNK * CHUNKS * 48_000).div_ceil(44_100);
        assert!(!out.is_empty());
        assert!(out.len() <= max, "{} > {max}", out.len());
    }

    #[test]
    fn shim_clear_restarts_identically() {
        let chunks = sine_chunks();
        let mut fresh = Channel::new(44_100.0, 48_000.0, CHUNK, 2.0).expect("new failed");
        let expected = run(&mut fresh, &chunks);

        let mut reused = Channel::new(44_100.0, 48_000.0, CHUNK, 2.0).expect("new failed");
        run(&mut reused, &chunks[..7]);
        assert!(reused.clear());
        let actual = run(&mut reused, &chunks);

        assert!(!expected.is_empty());
        assert_eq!(expected.len(), actual.len());
        assert!(
            expected
                .iter()
                .zip(&actual)
                .all(|(a, b)| a.to_bits() == b.to_bits())
        );
    }

    #[test]
    fn shim_rejects_bad_arguments() {
        assert!(Channel::new(0.0, 48_000.0, CHUNK, 2.0).is_none());
        assert!(Channel::new(44_100.0, f64::NAN, CHUNK, 2.0).is_none());
        assert!(Channel::new(48_000.0, 48_000.0, CHUNK, 2.0).is_none());
        assert!(Channel::new(44_100.0, 48_000.0, 0, 2.0).is_none());
        assert!(Channel::new(44_100.0, 48_000.0, CHUNK, 0.0).is_none());
        let mut channel = Channel::new(44_100.0, 48_000.0, 16, 2.0).expect("new failed");
        assert!(channel.process(&mut [0.0; 17]).is_none());
    }
}
