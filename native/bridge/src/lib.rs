use std::collections::BTreeSet;
use std::panic::AssertUnwindSafe;
use std::sync::{Mutex, MutexGuard, OnceLock};

use jni::EnvUnowned;
use jni::errors::LogErrorAndDefault;
use jni::objects::{JByteArray, JClass};
use jni::sys::jlong;
use slipstream_core::{Core, CoreError, MAX_INPUT_BYTES};

fn registry() -> &'static Mutex<BTreeSet<usize>> {
    static REGISTRY: OnceLock<Mutex<BTreeSet<usize>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(BTreeSet::new()))
}

fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn error_json(code: &'static str, detail: &str) -> String {
    CoreError::new(code, detail).to_json()
}

fn create_core() -> jlong {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let pointer = Box::into_raw(Box::new(Mutex::new(Core::new()))) as usize;
        lock_unpoisoned(registry()).insert(pointer);
        pointer as jlong
    }))
    .unwrap_or(0)
}

fn destroy_core(handle: jlong) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if handle == 0 {
            return;
        }
        let pointer = handle as usize;
        let mut live = lock_unpoisoned(registry());
        if !live.remove(&pointer) {
            return;
        }
        // SAFETY: `pointer` was created by `Box::into_raw` in `create_core` and
        // removed from the live registry while holding the registry lock.
        unsafe {
            drop(Box::from_raw(pointer as *mut Mutex<Core>));
        }
    }));
}

fn handle_input(handle: jlong, input: &str) -> String {
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if handle == 0 {
            return error_json("invalid_handle", "handle is zero");
        }
        let pointer = handle as usize;
        let live = lock_unpoisoned(registry());
        if !live.contains(&pointer) {
            return error_json("invalid_handle", "handle is not live");
        }
        // SAFETY: `pointer` is registered as a live `Box<Mutex<Core>>` and the
        // registry lock prevents `destroy_core` from freeing it while in use.
        let core = unsafe { &*(pointer as *const Mutex<Core>) };
        let mut core = lock_unpoisoned(core);
        match core.handle(input) {
            Ok(json) => json,
            Err(error) => error.to_json(),
        }
    }));
    result.unwrap_or_else(|_| error_json("internal_error", "panic in native core"))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rlow_slipstream_bridge_NativeCore_nativeCreate<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> jlong {
    create_core()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rlow_slipstream_bridge_NativeCore_nativeHandle<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    input: JByteArray<'local>,
) -> JByteArray<'local> {
    env.with_env(|env| -> jni::errors::Result<JByteArray<'local>> {
        let length = match input.len(env) {
            Ok(length) => length,
            Err(_) => {
                return env.byte_array_from_slice(
                    error_json("invalid_input", "input byte array is null").as_bytes(),
                );
            }
        };
        if length > MAX_INPUT_BYTES {
            return env.byte_array_from_slice(
                error_json("input_too_large", "input exceeds the bridge limit").as_bytes(),
            );
        }

        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => {
                return env.byte_array_from_slice(
                    error_json("invalid_input", "could not read input byte array").as_bytes(),
                );
            }
        };
        let input_str = match std::str::from_utf8(&bytes) {
            Ok(input_str) => input_str,
            Err(_) => {
                return env.byte_array_from_slice(
                    error_json("invalid_utf8", "input is not valid UTF-8").as_bytes(),
                );
            }
        };

        let json = handle_input(handle, input_str);
        env.byte_array_from_slice(json.as_bytes())
    })
    .resolve::<LogErrorAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rlow_slipstream_bridge_NativeCore_nativeDestroy<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    destroy_core(handle);
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    fn parse(output: &str) -> Value {
        serde_json::from_str(output).expect("bridge output is valid JSON")
    }

    #[test]
    fn invalid_handle_returns_error_json() {
        let output = handle_input(0, "{}");
        let value = parse(&output);
        assert_eq!(value["ok"], false);
        assert_eq!(value["error"], "invalid_handle");

        let output = handle_input(123_456, "{}");
        let value = parse(&output);
        assert_eq!(value["ok"], false);
        assert_eq!(value["error"], "invalid_handle");
    }

    #[test]
    fn create_handle_destroy_lifecycle() {
        let handle = create_core();
        assert_ne!(handle, 0);

        let snapshot = r#"{"type":"snapshot","session":1,"sourceId":"s1","threadId":"t1","title":"Title","context":"Context","revision":1,"baseline":false,"replyAvailable":true,"contentAvailable":true,"messages":[{"sender":"A","text":"hello","timestamp":1}]}"#;
        let output = handle_input(handle, snapshot);
        let value = parse(&output);
        assert_eq!(value["ok"], true);
        assert_eq!(value["unreadTotal"], 1);

        let malformed = handle_input(handle, "not json");
        let value = parse(&malformed);
        assert_eq!(value["ok"], false);
        assert_eq!(value["error"], "malformed_json");

        destroy_core(handle);
        let after_destroy = handle_input(handle, snapshot);
        let value = parse(&after_destroy);
        assert_eq!(value["ok"], false);
        assert_eq!(value["error"], "invalid_handle");

        destroy_core(handle);
    }
}
