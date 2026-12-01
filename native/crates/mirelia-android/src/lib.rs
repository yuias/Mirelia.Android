//! JNI bindings for the Mirelia Android app (`libmirelia_android.so`).

mod engine_jni;
mod tags_jni;

use std::ffi::c_void;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::OnceLock;

use jni::ids::JStaticMethodID;
use jni::objects::JClass;
use jni::refs::Global;
use jni::signature::{Primitive, ReturnType};
use jni::sys::{JNI_ERR, JNI_VERSION_1_6, jint};
use jni::{JavaVM, jni_sig, jni_str};
use mirelia_audio::{EngineConfig, EngineError};

/// Result code returned by every JNI export: 0 means success.
pub const OK: i32 = 0;
/// Code for a caught panic or any other internal failure.
pub const ERR_INTERNAL: i32 = -99;

/// Maps an engine error to the result code the Kotlin side sees. The values mirror the
/// upstream `MireliaResult` codes.
pub fn engine_result_code(err: &EngineError) -> i32 {
    match err {
        EngineError::InvalidArg(_) => -1,
        EngineError::Unsupported(_) => -2,
        EngineError::DeviceLost(_) => -3,
        EngineError::DeviceBusy(_) => -4,
        EngineError::Decode(_) => -5,
        EngineError::Io(_) => -6,
        EngineError::Format(_) => -7,
        EngineError::State(_) => -8,
        EngineError::Internal(_) => ERR_INTERNAL,
    }
}

/// Engine settings used for every engine this library creates.
pub fn engine_config() -> EngineConfig {
    EngineConfig {
        target_latency_ms: 0,
        decode_ahead_ms: 2000,
        // Only consulted when `open_device` gets a fixed `desired` format, which happens
        // once the app has requested an output rate with `setOutputRate`. It must stay
        // `true`: otherwise `load` rejects every track at another rate with `Format`.
        allow_resample: true,
        // The engine only passes this flag to backends. This backend converts to integer
        // without dither, which is exact for 16/24-bit sources, and `Off` records that. The
        // upstream default is `Always`, so the field is set explicitly.
        dither: mirelia_audio::DitherMode::Off,
    }
}

/// The class and method `onNativeWake` is called through. Cached in `JNI_OnLoad` because
/// `FindClass` from a natively attached thread uses the system class loader and cannot see
/// app classes.
struct WakeTarget {
    class: Global<JClass<'static>>,
    method: JStaticMethodID,
}

static WAKE_TARGET: OnceLock<WakeTarget> = OnceLock::new();

/// Calls `NativeEngine.onNativeWake()` from the current thread.
///
/// Runs on an AAudio error-callback thread, while the engine thread may be inside a stream
/// drop that waits for this very callback to return. So this must not take the engine mutex
/// or any other lock, and does nothing but the JNI call.
pub(crate) fn wake_native() {
    // A panic must not unwind into the C callback that called us.
    let _ = catch_unwind(|| {
        let (Some(target), Ok(vm)) = (WAKE_TARGET.get(), JavaVM::singleton()) else {
            return;
        };
        // Attaches the thread permanently if it is not attached yet. jni detaches a thread
        // only when it made the attachment, at thread exit. A pending exception is cleared
        // by the attach call and comes back as an error that is ignored here.
        let _ = vm.attach_current_thread(|env| -> jni::errors::Result<()> {
            // SAFETY: `method` was looked up on `class` with signature `()V` in `JNI_OnLoad`,
            // and the call passes no arguments.
            unsafe {
                env.call_static_method_unchecked(
                    &target.class,
                    target.method,
                    ReturnType::Primitive(Primitive::Void),
                    &[],
                )?;
            }
            Ok(())
        });
    });
}

/// Called by the runtime when `System.loadLibrary` loads this library.
///
/// # Safety
///
/// `vm` must be the valid `JavaVM` pointer the runtime passes.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn JNI_OnLoad(
    vm: *mut jni::sys::JavaVM,
    _reserved: *mut c_void,
) -> jint {
    // SAFETY: the runtime passes a valid, non-null JavaVM that supports JNI 1.6.
    let vm = unsafe { JavaVM::from_raw(vm) };
    // Still on the loader thread here, so `FindClass` resolves app classes.
    let cached = catch_unwind(AssertUnwindSafe(|| {
        vm.attach_current_thread(|env| -> jni::errors::Result<WakeTarget> {
            let class = env.find_class(jni_str!("app/rly3h/mirelia/engine/NativeEngine"))?;
            let method =
                env.get_static_method_id(&class, jni_str!("onNativeWake"), jni_sig!(() -> void))?;
            let class = env.new_global_ref(class)?;
            Ok(WakeTarget { class, method })
        })
    }));
    match cached {
        Ok(Ok(target)) => {
            let _ = WAKE_TARGET.set(target);
            JNI_VERSION_1_6
        }
        // Without the wake target a device loss would never reach Kotlin, so fail the load.
        _ => JNI_ERR,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_result_code_covers_every_variant() {
        let cases = [
            (EngineError::InvalidArg(String::new()), -1),
            (EngineError::Unsupported(String::new()), -2),
            (EngineError::DeviceLost(String::new()), -3),
            (EngineError::DeviceBusy(String::new()), -4),
            (EngineError::Decode(String::new()), -5),
            (EngineError::Io(String::new()), -6),
            (EngineError::Format(String::new()), -7),
            (EngineError::State(String::new()), -8),
            (EngineError::Internal(String::new()), -99),
        ];
        for (err, code) in &cases {
            assert_eq!(engine_result_code(err), *code, "{err:?}");
        }
    }

    #[test]
    fn engine_config_allows_resampling() {
        assert!(engine_config().allow_resample);
    }

    #[test]
    fn engine_config_disables_dither() {
        assert!(matches!(
            engine_config().dither,
            mirelia_audio::DitherMode::Off
        ));
    }
}
