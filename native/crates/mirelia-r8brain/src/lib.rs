//! Sample-rate conversion over r8brain-free-src.
//!
//! The C++ shim in `cpp/r8b_shim.cpp` is compiled by `build.rs`; this crate only exposes
//! it through the private `ffi` module.

#[allow(
    dead_code,
    reason = "the public resampler built on `Channel` is added separately"
)]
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
