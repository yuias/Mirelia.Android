//! AAudio stream through raw `ndk-sys` bindings: open, read-back, data callback, error
//! hand-off to a pump thread, and the ordered shutdown.
//!
//! Real-time rules for [`data_callback`]: no allocation, no lock, no logging, no JVM call.

use std::ffi::{CStr, c_void};
use std::ptr;
use std::slice;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use mirelia_audio::events::{EventKind, EventSink};
use mirelia_audio::output::{
    DeviceInfo, OutputError, OutputStream, RenderCallback, RenderInfo, ShareMode, StreamFormat,
    StreamOptions,
};
use ndk_sys as sys;

use crate::slot::RenderSlot;
use crate::{
    DropAction, OpenedStream, OutputControl, ProbedOutput, SampleFormat, WakeFn, drop_action,
    play_out_budget, play_out_sleep, render_converted, tail_duration,
};

/// `MireliaResult` code carried by the `DeviceLost` event.
const DEVICE_LOST_CODE: i32 = -3;
/// The integer path's scratch buffer holds at least this many frames.
const MIN_SCRATCH_FRAMES: i32 = 4096;
/// How long a cut waits for the stream to pause before flushing.
const CUT_PAUSE_TIMEOUT: Duration = Duration::from_millis(200);
/// The pump renders once per this much wall time.
const PUMP_PERIOD: Duration = Duration::from_millis(10);

/// What the render slot owns: the engine callback and, for integer formats, the f32 scratch
/// buffer it renders into before conversion.
struct Renderer {
    callback: RenderCallback,
    scratch: Box<[f32]>,
}

#[derive(Default)]
struct PumpState {
    /// Set once the stream is being dropped; no pump may start after that.
    closing: bool,
    handle: Option<JoinHandle<()>>,
}

/// User data of the AAudio callbacks. Shared by reference only: everything mutable is behind
/// an atomic, a lock or the render slot.
struct CallbackCtx {
    slot: Arc<RenderSlot<Renderer>>,
    /// Used by the error callback only (AAudio's own non-real-time thread).
    events: Mutex<EventSink>,
    wake: Option<WakeFn>,
    pump: Mutex<PumpState>,
    pump_stop: Arc<AtomicBool>,
    error_seen: AtomicBool,
    sample_rate: u32,
    channels: usize,
    format: SampleFormat,
}

// The context is shared with AAudio's callback threads by raw pointer, so the compiler does
// not check these bounds on its own.
const _: () = {
    const fn assert_send_sync<T: Send + Sync>() {}
    assert_send_sync::<CallbackCtx>();
};

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl CallbackCtx {
    /// Reports the loss, then lets a pump thread own the engine callback so the engine's
    /// flush handshakes keep completing. Runs on AAudio's error thread; it never stops or
    /// closes the stream.
    fn hand_off_to_pump(&self) {
        self.error_seen.store(true, Ordering::Release);
        {
            let mut pump = lock(&self.pump);
            // A drop in progress already joined or will find no pump; a second error
            // callback must not start a second pump.
            if pump.closing || pump.handle.is_some() {
                return;
            }
            lock(&self.events).push(EventKind::DeviceLost, 0, DEVICE_LOST_CODE);

            let slot = self.slot.clone();
            let stop = self.pump_stop.clone();
            let (sample_rate, channels) = (self.sample_rate, self.channels);
            // If the thread cannot be spawned there is no pump; the event above still
            // reaches the host, which then recovers without waiting on the engine.
            pump.handle = std::thread::Builder::new()
                .name("mirelia-aaudio-pump".into())
                .spawn(move || pump_loop(&slot, &stop, sample_rate, channels))
                .ok();
        }
        if let Some(wake) = &self.wake {
            wake();
        }
    }
}

/// Calls the engine callback every 10 ms of wall time, discarding the output, so the engine
/// still sees a render thread after the device is gone.
fn pump_loop(
    slot: &Arc<RenderSlot<Renderer>>,
    stop: &AtomicBool,
    sample_rate: u32,
    channels: usize,
) {
    let frames = usize::try_from(sample_rate / 100).unwrap_or(1).max(1);
    let mut buffer = vec![0.0f32; frames * channels];
    let Some(mut access) = slot.take_over(|| stop.load(Ordering::Acquire)) else {
        return;
    };
    let info = RenderInfo::default();
    let mut next = Instant::now();
    loop {
        while !stop.load(Ordering::Acquire) {
            let now = Instant::now();
            if now >= next {
                break;
            }
            // Woken early by the stream drop; the loop re-checks `stop`.
            std::thread::park_timeout(next - now);
        }
        if stop.load(Ordering::Acquire) {
            return;
        }
        access.call(|renderer| (renderer.callback)(&mut buffer, &info));
        next = (next + PUMP_PERIOD).max(Instant::now());
    }
}

unsafe extern "C" fn data_callback(
    stream: *mut sys::AAudioStream,
    user_data: *mut c_void,
    audio_data: *mut c_void,
    num_frames: i32,
) -> sys::aaudio_data_callback_result_t {
    // SAFETY: `user_data` is the context pointer given to the builder. The stream wrapper
    // frees the context only after `AAudioStream_close`, which returns after the last callback.
    let ctx = unsafe { &*user_data.cast::<CallbackCtx>() };
    let frames = usize::try_from(num_frames).unwrap_or(0);
    if frames == 0 || audio_data.is_null() {
        return sys::AAUDIO_CALLBACK_RESULT_CONTINUE as i32;
    }
    let (channels, format) = (ctx.channels, ctx.format);
    let bytes = frames * channels * format.bytes_per_sample();

    // SAFETY: `stream` is the live stream this callback belongs to.
    let (written, read) = unsafe {
        (
            sys::AAudioStream_getFramesWritten(stream),
            sys::AAudioStream_getFramesRead(stream),
        )
    };
    // The block being written counts as queued. Computed once; chunks share it.
    let queued = (written + frames as i64 - read).clamp(0, i64::from(u32::MAX)) as u32;
    let info = RenderInfo {
        device_queued_frames: queued,
    };

    let rendered = ctx.slot.run(|renderer| {
        let Renderer { callback, scratch } = renderer;
        if format == SampleFormat::F32 {
            // SAFETY: AAudio passes a writable, float-aligned buffer of `num_frames` frames
            // in the stream's format (F32 here) that stays valid until this callback returns.
            let out =
                unsafe { slice::from_raw_parts_mut(audio_data.cast::<f32>(), frames * channels) };
            callback(out, &info);
        } else {
            // SAFETY: as above, with `bytes` being the size of `num_frames` frames in `format`.
            let out = unsafe { slice::from_raw_parts_mut(audio_data.cast::<u8>(), bytes) };
            render_converted(scratch, channels, frames, format, out, |chunk, _| {
                callback(chunk, &info);
            });
        }
    });

    if rendered.is_none() {
        // The pump owns the engine callback. All supported formats are signed PCM or
        // float, where zero bytes are silence.
        // SAFETY: the buffer is writable for `bytes` bytes, see above.
        unsafe { ptr::write_bytes(audio_data.cast::<u8>(), 0, bytes) };
        return sys::AAUDIO_CALLBACK_RESULT_STOP as i32;
    }
    sys::AAUDIO_CALLBACK_RESULT_CONTINUE as i32
}

unsafe extern "C" fn error_callback(
    _stream: *mut sys::AAudioStream,
    user_data: *mut c_void,
    _error: sys::aaudio_result_t,
) {
    // SAFETY: as in `data_callback`; AAudio also finishes this callback before `close` returns.
    let ctx = unsafe { &*user_data.cast::<CallbackCtx>() };
    ctx.hand_off_to_pump();
}

fn describe(code: i32) -> String {
    // SAFETY: returns a pointer to a static NUL-terminated string for any code.
    let text = unsafe { CStr::from_ptr(sys::AAudio_convertResultToText(code)) };
    format!("{} ({code})", text.to_string_lossy())
}

fn map_error(code: i32) -> OutputError {
    let message = describe(code);
    match code {
        c if c == sys::AAUDIO_ERROR_DISCONNECTED || c == sys::AAUDIO_ERROR_NO_SERVICE => {
            OutputError::DeviceLost(message)
        }
        c if c == sys::AAUDIO_ERROR_UNAVAILABLE => OutputError::DeviceBusy(message),
        c if c == sys::AAUDIO_ERROR_ILLEGAL_ARGUMENT
            || c == sys::AAUDIO_ERROR_INVALID_FORMAT
            || c == sys::AAUDIO_ERROR_INVALID_RATE
            || c == sys::AAUDIO_ERROR_OUT_OF_RANGE =>
        {
            OutputError::Format(message)
        }
        _ => OutputError::Internal(message),
    }
}

fn check(code: i32) -> Result<(), OutputError> {
    if code == sys::AAUDIO_OK {
        Ok(())
    } else {
        Err(map_error(code))
    }
}

/// Rate, channels and format to ask for.
struct Requested {
    sample_rate: i32,
    channels: i32,
    format: i32,
}

/// Builds and opens a shared, power-saving, media/music output stream. Without `request`
/// rate, channels and format stay unspecified; with `ctx` the data and error callbacks are
/// attached. Frames per callback, buffer size and channel mask are left to AAudio.
fn open_raw(
    request: Option<Requested>,
    device: i32,
    ctx: *mut CallbackCtx,
) -> Result<*mut sys::AAudioStream, OutputError> {
    let mut builder = ptr::null_mut();
    // SAFETY: `builder` is a valid out-pointer.
    check(unsafe { sys::AAudio_createStreamBuilder(&mut builder) })?;

    // SAFETY: `builder` is the valid builder created above; it is deleted below, after which
    // it is not used again. `ctx` outlives the stream (see `AAudioOutput::drop`).
    let (result, stream) = unsafe {
        sys::AAudioStreamBuilder_setDirection(builder, sys::AAUDIO_DIRECTION_OUTPUT as i32);
        sys::AAudioStreamBuilder_setSharingMode(builder, sys::AAUDIO_SHARING_MODE_SHARED as i32);
        sys::AAudioStreamBuilder_setPerformanceMode(
            builder,
            sys::AAUDIO_PERFORMANCE_MODE_POWER_SAVING as i32,
        );
        sys::AAudioStreamBuilder_setUsage(builder, sys::AAUDIO_USAGE_MEDIA as i32);
        sys::AAudioStreamBuilder_setContentType(builder, sys::AAUDIO_CONTENT_TYPE_MUSIC as i32);
        sys::AAudioStreamBuilder_setDeviceId(builder, device);
        if let Some(request) = request {
            sys::AAudioStreamBuilder_setSampleRate(builder, request.sample_rate);
            sys::AAudioStreamBuilder_setChannelCount(builder, request.channels);
            sys::AAudioStreamBuilder_setFormat(builder, request.format);
        }
        if !ctx.is_null() {
            sys::AAudioStreamBuilder_setDataCallback(builder, Some(data_callback), ctx.cast());
            sys::AAudioStreamBuilder_setErrorCallback(builder, Some(error_callback), ctx.cast());
        }
        let mut stream = ptr::null_mut();
        let result = sys::AAudioStreamBuilder_openStream(builder, &mut stream);
        sys::AAudioStreamBuilder_delete(builder);
        (result, stream)
    };
    check(result)?;
    Ok(stream)
}

/// Opens an unstarted stream with no rate, channels or format requested, applies `read` to
/// it and closes it. The stream never starts, so nothing is rendered or heard.
fn with_unstarted<T>(
    device: i32,
    read: impl FnOnce(*mut sys::AAudioStream) -> T,
) -> Result<T, OutputError> {
    let stream = open_raw(None, device, ptr::null_mut())?;
    let value = read(stream);
    // SAFETY: `stream` was just opened and is closed exactly once, after the last read.
    unsafe { sys::AAudioStream_close(stream) };
    Ok(value)
}

pub(super) fn probe_device(
    control: &OutputControl,
    device_id: Option<&str>,
) -> Result<DeviceInfo, OutputError> {
    let device = match device_id {
        Some(id) => id
            .parse::<i32>()
            .map_err(|_| OutputError::DeviceLost(format!("not an AAudio device id: {id}")))?,
        None => control.requested().1,
    };
    // SAFETY: `with_unstarted` passes a stream that is open until the closure returns.
    let (rate, channels) = with_unstarted(device, |stream| unsafe {
        (
            sys::AAudioStream_getSampleRate(stream),
            sys::AAudioStream_getChannelCount(stream),
        )
    })?;
    Ok(DeviceInfo {
        id: device.to_string(),
        name: "AAudio".into(),
        is_default: device == 0,
        native_rate: u32::try_from(rate).unwrap_or(0),
        native_channels: u16::try_from(channels).unwrap_or(0),
    })
}

pub(super) fn probe_output(device_id: i32) -> Result<ProbedOutput, OutputError> {
    if device_id < 0 {
        return Err(OutputError::DeviceLost(format!(
            "not an AAudio device id: {device_id}"
        )));
    }
    // SAFETY: `with_unstarted` passes a stream that is open until the closure returns.
    let (sample_rate, hw_sample_rate) = with_unstarted(device_id, |stream| unsafe {
        (
            sys::AAudioStream_getSampleRate(stream),
            sys::AAudioStream_getHardwareSampleRate(stream),
        )
    })?;
    Ok(ProbedOutput {
        sample_rate,
        hw_sample_rate,
    })
}

pub(super) fn open_stream(
    control: &Arc<OutputControl>,
    wake: Option<&WakeFn>,
    options: StreamOptions,
    format: StreamFormat,
    callback: RenderCallback,
    events: EventSink,
) -> Result<Box<dyn OutputStream>, OutputError> {
    // The dither flag is not read: the integer path never dithers (exact conversion).
    if options.mode == ShareMode::Exclusive {
        return Err(OutputError::Unsupported(
            "AAudio exclusive mode is not supported".into(),
        ));
    }
    let (sample_format, device) = control.requested();
    let (rate, channels) = (
        i32::try_from(format.sample_rate)
            .map_err(|_| OutputError::Format("sample rate out of range".into()))?,
        i32::from(format.channels),
    );
    if rate == 0 || channels == 0 {
        return Err(OutputError::Format("empty stream format".into()));
    }

    let ctx = Box::into_raw(Box::new(CallbackCtx {
        slot: Arc::new(RenderSlot::new(Renderer {
            callback,
            scratch: Box::default(),
        })),
        events: Mutex::new(events),
        wake: wake.cloned(),
        pump: Mutex::new(PumpState::default()),
        pump_stop: Arc::new(AtomicBool::new(false)),
        error_seen: AtomicBool::new(false),
        sample_rate: format.sample_rate,
        channels: usize::from(format.channels),
        format: sample_format,
    }));
    let request = Requested {
        sample_rate: rate,
        channels,
        format: sample_format.aaudio(),
    };
    let stream = match open_raw(Some(request), device, ctx) {
        Ok(stream) => stream,
        Err(error) => {
            // SAFETY: the stream was not opened, so AAudio holds no copy of the pointer.
            drop(unsafe { Box::from_raw(ctx) });
            return Err(error);
        }
    };

    // From here on, dropping `output` closes the stream and frees the context.
    let mut output = AAudioOutput {
        stream,
        ctx,
        control: control.clone(),
        generation: None,
        started: false,
        format,
        buffer_capacity: 0,
    };
    // SAFETY: `stream` is open and owned by `output`.
    let actual = unsafe {
        (
            sys::AAudioStream_getSampleRate(stream),
            sys::AAudioStream_getChannelCount(stream),
            sys::AAudioStream_getFormat(stream),
        )
    };
    if actual != (rate, channels, sample_format.aaudio()) {
        return Err(OutputError::Format(format!(
            "asked for {rate} Hz, {channels} ch, format {}; got {} Hz, {} ch, format {}",
            sample_format.aaudio(),
            actual.0,
            actual.1,
            actual.2
        )));
    }

    // SAFETY: `stream` is open and owned by `output`.
    let (capacity, hardware, device_id) = unsafe {
        (
            sys::AAudioStream_getBufferCapacityInFrames(stream),
            (
                sys::AAudioStream_getHardwareSampleRate(stream),
                sys::AAudioStream_getHardwareChannelCount(stream),
                sys::AAudioStream_getHardwareFormat(stream),
            ),
            sys::AAudioStream_getDeviceId(stream),
        )
    };
    output.buffer_capacity = capacity;

    if sample_format != SampleFormat::F32 {
        let frames = usize::try_from(capacity.max(MIN_SCRATCH_FRAMES)).unwrap_or(0);
        let scratch = vec![0.0f32; frames * usize::from(format.channels)].into_boxed_slice();
        // Installed through the slot, so it cannot race with a callback. The stream is not
        // started yet; the only possible competitor is a pump after an immediate disconnect.
        // SAFETY: `ctx` is live; only shared access is made through it.
        let installed = unsafe { &*ctx }
            .slot
            .run(|renderer| renderer.scratch = scratch);
        if installed.is_none() {
            return Err(OutputError::DeviceLost(
                "device disconnected while opening".into(),
            ));
        }
    }

    output.generation = Some(control.publish(OpenedStream {
        sample_rate: actual.0,
        channels: actual.1,
        format: sample_format,
        hw_sample_rate: hardware.0,
        hw_channels: hardware.1,
        hw_format: hardware.2,
        device_id,
    }));

    // SAFETY: `stream` is open and owned by `output`.
    check(unsafe { sys::AAudioStream_requestStart(stream) })?;
    output.started = true;
    Ok(Box::new(output))
}

/// An open AAudio stream plus the context its callbacks use.
struct AAudioOutput {
    stream: *mut sys::AAudioStream,
    /// From `Box::into_raw`; re-boxed and freed only in `drop`, after the stream is closed.
    ctx: *mut CallbackCtx,
    control: Arc<OutputControl>,
    /// Generation of the entry published in `control`, if any.
    generation: Option<u64>,
    started: bool,
    format: StreamFormat,
    buffer_capacity: i32,
}

// SAFETY: the raw pointers are the only non-`Send` fields. The stream is only stopped,
// paused, flushed and closed (from `drop`), and AAudio control calls are thread-safe. The
// context is only shared by reference, and all its contents are `Sync`.
unsafe impl Send for AAudioOutput {}

impl OutputStream for AAudioOutput {
    fn format(&self) -> StreamFormat {
        self.format
    }
}

impl AAudioOutput {
    fn state(&self) -> i32 {
        // SAFETY: `stream` stays open until `drop` closes it.
        unsafe { sys::AAudioStream_getState(self.stream) }
    }

    /// Waits while the stream is in `transitional`, until it changes, `timeout` passes or
    /// AAudio reports an error. A disconnect ends the wait too, as a state change.
    fn wait_out(&self, transitional: u32, timeout: Duration) {
        let transitional = transitional as i32;
        if self.state() != transitional {
            return;
        }
        let mut next = transitional;
        let nanos = i64::try_from(timeout.as_nanos()).unwrap_or(i64::MAX);
        // SAFETY: `stream` is open and `next` is a valid out-pointer. The result needs no
        // handling: after a timeout or an error the drop closes the stream anyway.
        let _ = unsafe {
            sys::AAudioStream_waitForStateChange(self.stream, transitional, &mut next, nanos)
        };
    }
}

impl Drop for AAudioOutput {
    fn drop(&mut self) {
        // SAFETY: the context is freed only at the end of this function.
        let ctx = unsafe { &*self.ctx };

        // 1. Stop the pump. `closing` keeps the error callback from starting one later.
        let pump = {
            let mut pump = lock(&ctx.pump);
            pump.closing = true;
            pump.handle.take()
        };
        let pump_started = pump.is_some();
        if let Some(handle) = pump {
            ctx.pump_stop.store(true, Ordering::Release);
            handle.thread().unpark();
            // A panicked pump has nothing left to clean up.
            let _ = handle.join();
        }

        // 2. Decide what happens to the device buffer. A stream that never started has none.
        let device_lost = pump_started
            || ctx.error_seen.load(Ordering::Acquire)
            || self.state() == sys::AAUDIO_STREAM_STATE_DISCONNECTED as i32;
        let action = if self.started {
            drop_action(self.control.play_out(), device_lost)
        } else {
            DropAction::CloseOnly
        };

        // 3. Run it. All results are ignored: the stream is closed right after either way.
        match action {
            DropAction::PlayOut => {
                let rate = self.format.sample_rate;
                let budget = play_out_budget(self.buffer_capacity, rate);
                // Counts are read before the stop: on the legacy AudioTrack path (no MMAP)
                // the stream reports STOPPED within microseconds with frames still queued,
                // framesRead jumps to framesWritten and timestamps fail. Closing then cuts
                // the tail, so wait it out ourselves; the stop itself keeps draining.
                // SAFETY: `stream` is open.
                let (written, read) = unsafe {
                    (
                        sys::AAudioStream_getFramesWritten(self.stream),
                        sys::AAudioStream_getFramesRead(self.stream),
                    )
                };
                let tail = tail_duration(written, read, rate);
                let stopped_at = Instant::now();
                // SAFETY: `stream` is open.
                let _ = unsafe { sys::AAudioStream_requestStop(self.stream) };
                self.wait_out(sys::AAUDIO_STREAM_STATE_STOPPING, budget);
                // A drop is not the render callback, so sleeping here is allowed.
                thread::sleep(play_out_sleep(tail, stopped_at.elapsed(), budget));
            }
            DropAction::Cut => {
                // The engine's worker is already shut down here, so nothing waits on the
                // callback that pausing stops. The flush discards the buffered tail.
                // SAFETY: `stream` is open.
                let _ = unsafe { sys::AAudioStream_requestPause(self.stream) };
                self.wait_out(sys::AAUDIO_STREAM_STATE_PAUSING, CUT_PAUSE_TIMEOUT);
                // SAFETY: `stream` is open.
                let _ = unsafe { sys::AAudioStream_requestFlush(self.stream) };
            }
            DropAction::CloseOnly => {}
        }

        // 4. Close; AAudio returns only after the last callback has finished.
        // SAFETY: `stream` is open and is not used after this call.
        let _ = unsafe { sys::AAudioStream_close(self.stream) };

        // 5. No callback can run any more, so the context can go.
        // SAFETY: `ctx` came from `Box::into_raw` and is freed exactly once, here; `ctx` (the
        // shared reference above) is not used after this point.
        drop(unsafe { Box::from_raw(self.ctx) });

        // 6. Erase the read-back, unless a newer stream has replaced it.
        if let Some(generation) = self.generation {
            self.control.clear_if(generation);
        }
    }
}
