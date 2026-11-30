//! JNI bindings for the Mirelia Android app (`libmirelia_android.so`).

use std::ffi::c_void;
use std::sync::OnceLock;

use jni::JavaVM;
use jni::sys::{JNI_VERSION_1_6, jint};
use mirelia_audio::{EngineConfig, EngineError};

static JVM: OnceLock<JavaVM> = OnceLock::new();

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
        allow_resample: true,
        // Output is never dithered: dither only applies to float-to-int conversion,
        // and the engine renders float.
        dither: mirelia_audio::DitherMode::Off,
    }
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
    let _ = JVM.set(vm);
    JNI_VERSION_1_6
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
    fn engine_config_disables_dither() {
        assert!(matches!(
            engine_config().dither,
            mirelia_audio::DitherMode::Off
        ));
    }
}
