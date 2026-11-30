//! Exports of `app.rly3h.mirelia.engine.NativeEngine`.
//!
//! Every export catches panics and returns `ERR_INTERNAL` (or a neutral value for exports
//! without a result code), because a panic must never unwind into the JVM.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JIntArray, JLongArray, JPrimitiveArray, JString, TypeArray};
use jni::sys::{jboolean, jfloat, jint, jlong};
use jni::{Env, EnvUnowned, jni_mangle};
use mirelia_audio::events::EngineEvent;
use mirelia_audio::output::ShareMode;
use mirelia_audio::{Engine, EngineError, LoadParams, Position, Slot};
use mirelia_out_aaudio::{AAudioBackend, OpenedStream, OutputControl, SampleFormat, WakeFn};

use crate::{ERR_INTERNAL, OK, engine_config, engine_result_code, wake_native};

const ERR_INVALID_ARG: i32 = -1;

/// Number of `Long` values `position` writes.
const POSITION_LEN: usize = 5;
/// Number of `Int` values `outputInfo` writes.
const OUTPUT_INFO_LEN: usize = 8;
/// `Long` values per event in `pollEvents`.
const EVENT_LEN: usize = 4;

/// What the `Long` handle given to Kotlin points at.
struct EngineHandle {
    engine: Mutex<Engine>,
    output: Arc<OutputControl>,
}

/// Sets `OutputControl`'s `play_out` flag for the lifetime of the guard and clears it on
/// drop, including while a panic unwinds. The flag must never outlive one engine call: it
/// would otherwise leak into a later, unrelated stream drop.
struct PlayOutGuard<'a>(&'a OutputControl);

impl<'a> PlayOutGuard<'a> {
    fn set(control: &'a OutputControl, play_out: bool) -> Self {
        control.set_play_out(play_out);
        Self(control)
    }
}

impl Drop for PlayOutGuard<'_> {
    fn drop(&mut self) {
        self.0.set_play_out(false);
    }
}

/// Runs `f`, returning `fallback` if it panics.
pub(crate) fn guarded<T>(fallback: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(fallback)
}

/// # Safety
///
/// `handle` must be 0 or a value returned by `create` that has not been passed to `destroy`.
unsafe fn handle_ref<'a>(handle: jlong) -> Option<&'a EngineHandle> {
    // SAFETY: guaranteed by the caller; Kotlin keeps one handle per engine and never uses it
    // after `destroy`.
    unsafe { (handle as *const EngineHandle).as_ref() }
}

/// Locks the engine and runs `f` on it, mapping the outcome to a result code. A panic, or a
/// mutex poisoned by an earlier panic, gives `ERR_INTERNAL`.
///
/// Inside `f`, create a [`PlayOutGuard`] first so it is dropped before the lock is released.
fn call_engine(
    handle: jlong,
    f: impl FnOnce(&mut Engine, &OutputControl) -> Result<(), EngineError>,
) -> i32 {
    guarded(ERR_INTERNAL, || {
        // SAFETY: the Kotlin side passes only live handles (see `handle_ref`).
        let Some(handle) = (unsafe { handle_ref(handle) }) else {
            return ERR_INVALID_ARG;
        };
        let Ok(mut engine) = handle.engine.lock() else {
            return ERR_INTERNAL;
        };
        match f(&mut engine, &handle.output) {
            Ok(()) => OK,
            Err(err) => engine_result_code(&err),
        }
    })
}

fn parse_slot(slot: i32) -> Option<Slot> {
    match slot {
        0 => Some(Slot::Current),
        1 => Some(Slot::Next),
        _ => None,
    }
}

/// Validates a `setOutput` request. The error is the result code to return.
fn parse_output_request(format: i32, device_id: i32) -> Result<(SampleFormat, i32), i32> {
    let format = SampleFormat::from_aaudio(format).ok_or(ERR_INVALID_ARG)?;
    if device_id < 0 {
        return Err(ERR_INVALID_ARG);
    }
    Ok((format, device_id))
}

/// `[state, token, frame, totalFrames, sampleRate]`.
fn pack_position(position: &Position) -> [i64; POSITION_LEN] {
    [
        i64::from(position.state.as_u8()),
        position.user_token as i64,
        position.frame,
        position.total_frames,
        i64::from(position.sample_rate),
    ]
}

/// Writes `[kind, token, code, timeNs]` per event and returns how many fit into `out`.
fn pack_events(events: &[EngineEvent], out: &mut [i64]) -> usize {
    let (slots, _) = out.as_chunks_mut::<EVENT_LEN>();
    let count = events.len().min(slots.len());
    for (event, slot) in events.iter().zip(slots) {
        *slot = [
            i64::from(event.kind as u8),
            event.token as i64,
            i64::from(event.code),
            event.time_ns as i64,
        ];
    }
    count
}

/// `[rate, channels, format, hwRate, hwChannels, hwFormat, deviceId, open]`; all zero when no
/// stream is open.
fn pack_output_info(opened: Option<OpenedStream>) -> [i32; OUTPUT_INFO_LEN] {
    let Some(o) = opened else {
        return [0; OUTPUT_INFO_LEN];
    };
    [
        o.sample_rate,
        o.channels,
        o.format.aaudio(),
        o.hw_sample_rate,
        o.hw_channels,
        o.hw_format,
        o.device_id,
        1,
    ]
}

/// Copies `values` to the start of `array`. A too-short array is a caller bug; it is left
/// untouched rather than leaving an exception pending in the JVM.
pub(crate) fn fill_array<T: TypeArray>(env: &Env, array: &JPrimitiveArray<T>, values: &[T]) {
    if array.len(env).is_ok_and(|len| len >= values.len()) {
        let _ = array.set_region(env, 0, values);
    }
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn create<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>) -> jlong {
    // 0 is never a valid handle, so a panic reads as a failed create.
    guarded(0, || {
        let output = Arc::new(OutputControl::new());
        let wake: WakeFn = Arc::new(wake_native);
        let backend = AAudioBackend::new(Some(wake), output.clone());
        let engine = Engine::new(engine_config(), Box::new(backend));
        let handle = Box::new(EngineHandle {
            engine: Mutex::new(engine),
            output,
        });
        Box::into_raw(handle) as jlong
    })
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn destroy<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) {
    guarded((), || {
        if handle == 0 {
            return;
        }
        // SAFETY: the handle came from `create` and Kotlin calls `destroy` once, after the
        // last use.
        let handle = unsafe { Box::from_raw(handle as *mut EngineHandle) };
        // Dropping the engine drops its stream; destroy always cuts the buffered tail.
        handle.output.set_play_out(false);
        drop(handle);
    });
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn open_device<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) -> jint {
    call_engine(handle, |engine, _| {
        engine.open_device(None, None, ShareMode::Shared).map(drop)
    })
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn close_device<'l>(
    _env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    play_out_tail: jboolean,
) {
    call_engine(handle, |engine, output| {
        let _flag = PlayOutGuard::set(output, play_out_tail);
        engine.close_device();
        Ok(())
    });
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn load<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    slot: jint,
    path: JString<'l>,
    start_frame: jlong,
    token: jlong,
    play_out_tail: jboolean,
) -> jint {
    env.with_env_no_catch(|env| -> jni::errors::Result<jint> {
        Ok(guarded(ERR_INTERNAL, || {
            let Some(slot) = parse_slot(slot) else {
                return ERR_INVALID_ARG;
            };
            // Upstream publishes token 0 when nothing has been published since
            // open/stop/clear/close, so a load must not use it.
            if token == 0 {
                return ERR_INVALID_ARG;
            }
            let Ok(path) = path.try_to_string(env) else {
                return ERR_INVALID_ARG;
            };
            let params = LoadParams {
                path: PathBuf::from(path),
                start_frame,
                end_frame: -1,
                gain_db: 0.0,
                user_token: token as u64,
            };
            call_engine(handle, |engine, output| {
                // Only a Current load can drop a stream (on a format change).
                let _flag = PlayOutGuard::set(output, play_out_tail && slot == Slot::Current);
                engine.load(slot, params)
            })
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn clear<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong, slot: jint) -> jint {
    let Some(slot) = parse_slot(slot) else {
        return ERR_INVALID_ARG;
    };
    call_engine(handle, |engine, _| engine.clear(slot))
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn play<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) -> jint {
    call_engine(handle, |engine, _| engine.play())
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn pause<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) -> jint {
    call_engine(handle, |engine, _| engine.pause())
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn stop<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) -> jint {
    call_engine(handle, |engine, _| engine.stop())
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn seek<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong, frame: jlong) -> jint {
    call_engine(handle, |engine, _| engine.seek(frame))
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn skip_to_next<'l>(_env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) -> jint {
    call_engine(handle, |engine, _| engine.skip_to_next())
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn set_volume<'l>(
    _env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    gain: jfloat,
) -> jint {
    call_engine(handle, |engine, _| engine.set_volume(gain))
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn position<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    out: JLongArray<'l>,
) {
    env.with_env_no_catch(|env| -> jni::errors::Result<()> {
        guarded((), || {
            let mut packed = [0; POSITION_LEN];
            call_engine(handle, |engine, _| {
                packed = pack_position(&engine.position());
                Ok(())
            });
            fill_array(env, &out, &packed);
        });
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn poll_events<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    out: JLongArray<'l>,
) -> jint {
    env.with_env_no_catch(|env| -> jni::errors::Result<jint> {
        // A failed call reads as "no events": events are hints, and the position is read
        // separately.
        Ok(guarded(0, || {
            let Ok(len) = out.len(env) else {
                return 0;
            };
            let capacity = len / EVENT_LEN;
            if capacity == 0 {
                return 0;
            }
            let mut packed = vec![0; capacity * EVENT_LEN];
            let mut count = 0;
            call_engine(handle, |engine, _| {
                let mut events = vec![EngineEvent::default(); capacity];
                let polled = engine.poll_events(&mut events);
                count = pack_events(&events[..polled], &mut packed);
                Ok(())
            });
            fill_array(env, &out, &packed[..count * EVENT_LEN]);
            count as jint
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn set_output<'l>(
    _env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    format: jint,
    device_id: jint,
) -> jint {
    guarded(ERR_INTERNAL, || {
        let (format, device_id) = match parse_output_request(format, device_id) {
            Ok(request) => request,
            Err(code) => return code,
        };
        // Held under the engine mutex so a misuse of the single-thread rule cannot let
        // a concurrent stream open see the new format with the old device id.
        call_engine(handle, |_, output| {
            output.request(format, device_id);
            Ok(())
        })
    })
}

#[jni_mangle("app.rly3h.mirelia.engine.NativeEngine")]
pub fn output_info<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    out: JIntArray<'l>,
) {
    env.with_env_no_catch(|env| -> jni::errors::Result<()> {
        guarded((), || {
            // SAFETY: the Kotlin side passes only live handles (see `handle_ref`).
            let opened = unsafe { handle_ref(handle) }.and_then(|handle| handle.output.opened());
            fill_array(env, &out, &pack_output_info(opened));
        });
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::*;
    use mirelia_audio::State;
    use mirelia_audio::events::EventKind;

    #[test]
    fn packs_events_as_quadruples() {
        let events = [
            EngineEvent {
                kind: EventKind::TrackStarted,
                token: 7,
                code: 0,
                time_ns: 1_000,
            },
            EngineEvent {
                kind: EventKind::Error,
                token: u64::MAX,
                code: -5,
                time_ns: 2_000,
            },
            EngineEvent {
                kind: EventKind::DeviceLost,
                token: 0,
                code: -3,
                time_ns: 3_000,
            },
        ];
        let mut out = [-1; 12];
        assert_eq!(pack_events(&events, &mut out), 3);
        assert_eq!(out, [2, 7, 0, 1_000, 7, -1, -5, 2_000, 6, 0, -3, 3_000]);

        // Room for two quadruples and a partial third: only two are written.
        let mut small = [-1; 10];
        assert_eq!(pack_events(&events, &mut small), 2);
        assert_eq!(small[8..], [-1, -1]);

        assert_eq!(pack_events(&[], &mut out), 0);
    }

    #[test]
    fn packs_position() {
        let position = Position {
            state: State::Stalled,
            user_token: 42,
            frame: 123_456,
            total_frames: -1,
            sample_rate: 96_000,
            host_time_ns: 5,
            buffer_fill: 0.5,
        };
        assert_eq!(pack_position(&position), [3, 42, 123_456, -1, 96_000]);
    }

    #[test]
    fn packs_output_info_and_zeros_when_closed() {
        let opened = OpenedStream {
            sample_rate: 44_100,
            channels: 2,
            format: SampleFormat::I24Packed,
            hw_sample_rate: 48_000,
            hw_channels: 4,
            hw_format: 4,
            device_id: 9,
        };
        assert_eq!(
            pack_output_info(Some(opened)),
            [44_100, 2, 3, 48_000, 4, 4, 9, 1]
        );
        assert_eq!(pack_output_info(None), [0; OUTPUT_INFO_LEN]);
    }

    #[test]
    fn output_request_rejects_unknown_format_and_negative_device() {
        assert_eq!(parse_output_request(1, 0), Ok((SampleFormat::I16, 0)));
        assert_eq!(parse_output_request(2, 17), Ok((SampleFormat::F32, 17)));
        assert_eq!(parse_output_request(3, 1), Ok((SampleFormat::I24Packed, 1)));
        assert_eq!(parse_output_request(4, 1), Ok((SampleFormat::I32, 1)));
        for format in [0, -1, 5, i32::MAX] {
            assert_eq!(parse_output_request(format, 0), Err(-1), "format {format}");
        }
        assert_eq!(parse_output_request(2, -1), Err(-1));
        assert_eq!(parse_output_request(2, i32::MIN), Err(-1));
    }

    #[test]
    fn play_out_guard_clears_on_return_and_panic() {
        let control = OutputControl::new();
        {
            let _guard = PlayOutGuard::set(&control, true);
            assert!(control.play_out());
        }
        assert!(!control.play_out());

        let result = catch_unwind(AssertUnwindSafe(|| {
            let _guard = PlayOutGuard::set(&control, true);
            assert!(control.play_out());
            panic!("engine call failed");
        }));
        assert!(result.is_err());
        assert!(!control.play_out());

        // The guard with `false` leaves the flag off.
        let _guard = PlayOutGuard::set(&control, false);
        assert!(!control.play_out());
    }
}
