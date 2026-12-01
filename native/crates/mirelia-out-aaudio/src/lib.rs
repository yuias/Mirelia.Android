//! AAudio output backend for the Mirelia audio core.
//!
//! The pure parts (sample conversion, render hand-off, drop policy) build and test on the
//! host. The AAudio calls themselves live in `aaudio.rs` and exist only on Android; on other
//! targets the backend reports `Unsupported`.

mod convert;
mod drop;
#[cfg_attr(not(target_os = "android"), allow(dead_code))]
mod slot;

use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use mirelia_audio::events::EventSink;
use mirelia_audio::output::{
    DeviceInfo, OutputBackend, OutputError, OutputStream, RenderCallback, StreamFormat,
    StreamOptions,
};

pub use convert::*;
pub use drop::{DropAction, drop_action, play_out_budget, play_out_sleep, tail_duration};

#[cfg(target_os = "android")]
mod aaudio;

/// Stand-ins so the crate (and the JNI crate above it) still builds and tests on the host.
#[cfg(not(target_os = "android"))]
mod aaudio {
    use super::*;

    const MESSAGE: &str = "AAudio is only available on Android";

    pub(super) fn probe_device(
        _control: &OutputControl,
        _device_id: Option<&str>,
    ) -> Result<DeviceInfo, OutputError> {
        Err(OutputError::Unsupported(MESSAGE.into()))
    }

    pub(super) fn probe_output(_device_id: i32) -> Result<ProbedOutput, OutputError> {
        Err(OutputError::Unsupported(MESSAGE.into()))
    }

    pub(super) fn open_stream(
        _control: &Arc<OutputControl>,
        _wake: Option<&WakeFn>,
        _options: StreamOptions,
        _format: StreamFormat,
        _callback: RenderCallback,
        _events: EventSink,
    ) -> Result<Box<dyn OutputStream>, OutputError> {
        Err(OutputError::Unsupported(MESSAGE.into()))
    }
}

/// Called once the pump thread has been started after a device loss, so the host can nudge
/// its engine thread.
pub type WakeFn = Arc<dyn Fn() + Send + Sync>;

/// What the opened stream really is, as read back from AAudio.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct OpenedStream {
    pub sample_rate: i32,
    pub channels: i32,
    pub format: SampleFormat,
    /// Raw AAudio hardware values.
    pub hw_sample_rate: i32,
    pub hw_channels: i32,
    pub hw_format: i32,
    pub device_id: i32,
}

/// The rates AAudio reports for the output a stream would land on, as raw values.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ProbedOutput {
    pub sample_rate: i32,
    pub hw_sample_rate: i32,
}

/// Opens an unstarted stream on `device_id` (0 = OS routing) with the builder settings of
/// `probe_device` and no rate, channel count or format, reads both rates and closes it.
/// The settings match a real stream's, so the probe lands on the same output (a deep buffer
/// where the phone has one) and its hardware rate is the rate that output runs at.
/// A negative `device_id` gives `OutputError::DeviceLost`.
pub fn probe_output(device_id: i32) -> Result<ProbedOutput, OutputError> {
    aaudio::probe_output(device_id)
}

/// Shared by the JNI handle and the backend. The JNI side writes the request while the
/// device is closed. The backend reads it in `open_stream` and publishes what it opened.
pub struct OutputControl {
    format: AtomicI32,
    device_id: AtomicI32,
    play_out: AtomicBool,
    /// Generation of the stream that published the entry, so a stream dropped after its
    /// successor opened does not erase the successor's entry. Engine thread only, and
    /// never touched from an audio callback.
    opened: Mutex<Option<(u64, OpenedStream)>>,
    next_generation: AtomicU64,
}

impl OutputControl {
    /// FLOAT output, device 0 (the OS picks the route).
    pub fn new() -> Self {
        Self {
            format: AtomicI32::new(SampleFormat::F32.aaudio()),
            device_id: AtomicI32::new(0),
            play_out: AtomicBool::new(false),
            opened: Mutex::new(None),
            next_generation: AtomicU64::new(1),
        }
    }

    /// Sets what the next `open_stream` asks AAudio for.
    pub fn request(&self, format: SampleFormat, device_id: i32) {
        self.format.store(format.aaudio(), Ordering::Release);
        self.device_id.store(device_id, Ordering::Release);
    }

    pub fn requested(&self) -> (SampleFormat, i32) {
        let format = SampleFormat::from_aaudio(self.format.load(Ordering::Acquire))
            .unwrap_or(SampleFormat::F32);
        (format, self.device_id.load(Ordering::Acquire))
    }

    /// The stream the backend opened last and has not dropped yet.
    pub fn opened(&self) -> Option<OpenedStream> {
        self.opened_guard().map(|(_, opened)| opened)
    }

    /// Whether a stream dropped now should play its buffered tail out. Default false.
    /// Set by the JNI side around one engine call only, because a flag that outlived the
    /// call would also play out the tail of a later, unrelated stream drop.
    pub fn set_play_out(&self, on: bool) {
        self.play_out.store(on, Ordering::Release);
    }

    pub fn play_out(&self) -> bool {
        self.play_out.load(Ordering::Acquire)
    }

    fn opened_guard(&self) -> MutexGuard<'_, Option<(u64, OpenedStream)>> {
        // The data is plain `Copy` values, so a poisoned lock is still consistent.
        self.opened.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Publishes the read-back of a new stream and returns its generation.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    fn publish(&self, opened: OpenedStream) -> u64 {
        let generation = self.next_generation.fetch_add(1, Ordering::Relaxed);
        *self.opened_guard() = Some((generation, opened));
        generation
    }

    /// Clears the entry only if it still belongs to `generation`: the engine may open the
    /// next stream before it drops the previous one.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    fn clear_if(&self, generation: u64) {
        let mut guard = self.opened_guard();
        if guard.is_some_and(|(current, _)| current == generation) {
            *guard = None;
        }
    }
}

impl Default for OutputControl {
    fn default() -> Self {
        Self::new()
    }
}

/// The AAudio implementation of the engine's output backend.
pub struct AAudioBackend {
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    wake: Option<WakeFn>,
    control: Arc<OutputControl>,
}

impl AAudioBackend {
    pub fn new(wake: Option<WakeFn>, control: Arc<OutputControl>) -> Self {
        Self { wake, control }
    }
}

impl OutputBackend for AAudioBackend {
    fn name(&self) -> &'static str {
        "aaudio"
    }

    /// AAudio has no enumeration; routing is the OS's job.
    fn enumerate(&mut self) -> Result<Vec<DeviceInfo>, OutputError> {
        Ok(vec![self.probe_device(None)?])
    }

    fn probe_device(&mut self, device_id: Option<&str>) -> Result<DeviceInfo, OutputError> {
        aaudio::probe_device(&self.control, device_id)
    }

    /// The requested format and device come from [`OutputControl`]; `device_id` is not used.
    fn open_stream(
        &mut self,
        _device_id: Option<&str>,
        format: StreamFormat,
        options: StreamOptions,
        callback: RenderCallback,
        events: EventSink,
    ) -> Result<Box<dyn OutputStream>, OutputError> {
        aaudio::open_stream(
            &self.control,
            self.wake.as_ref(),
            options,
            format,
            callback,
            events,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn opened(rate: i32) -> OpenedStream {
        OpenedStream {
            sample_rate: rate,
            channels: 2,
            format: SampleFormat::I16,
            hw_sample_rate: rate,
            hw_channels: 2,
            hw_format: 1,
            device_id: 7,
        }
    }

    #[test]
    fn output_control_defaults_to_float_os_route() {
        let control = OutputControl::new();
        assert_eq!(control.requested(), (SampleFormat::F32, 0));
        assert_eq!(control.opened(), None);
    }

    #[test]
    fn output_control_request_roundtrip() {
        let control = OutputControl::default();
        for format in [
            SampleFormat::I16,
            SampleFormat::I24Packed,
            SampleFormat::I32,
            SampleFormat::F32,
        ] {
            control.request(format, 42);
            assert_eq!(control.requested(), (format, 42));
        }
    }

    #[test]
    fn output_control_play_out_defaults_off_and_roundtrips() {
        let control = OutputControl::new();
        assert!(!control.play_out());
        control.set_play_out(true);
        assert!(control.play_out());
        control.set_play_out(false);
        assert!(!control.play_out());
    }

    #[test]
    fn output_control_clear_keeps_a_newer_stream() {
        let control = OutputControl::new();
        let old = control.publish(opened(44_100));
        let new = control.publish(opened(96_000));
        control.clear_if(old);
        assert_eq!(control.opened(), Some(opened(96_000)));
        control.clear_if(new);
        assert_eq!(control.opened(), None);
    }

    #[cfg(not(target_os = "android"))]
    #[test]
    fn probe_output_is_unsupported_on_host() {
        assert!(matches!(probe_output(0), Err(OutputError::Unsupported(_))));
        assert!(matches!(probe_output(-1), Err(OutputError::Unsupported(_))));
    }

    #[test]
    fn backend_reports_its_name() {
        let backend = AAudioBackend::new(None, Arc::new(OutputControl::new()));
        assert_eq!(backend.name(), "aaudio");
    }
}
