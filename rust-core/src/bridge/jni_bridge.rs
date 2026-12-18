use std::panic::{catch_unwind, AssertUnwindSafe};
use std::slice;
use std::sync::atomic::{AtomicBool, Ordering};

use jni::objects::{JByteArray, JByteBuffer, JClass, JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::audio::eq::{
    create_processor, get_processor, release_processor, EqSettings, BAND_COUNT,
};
use crate::library::duplicate::{
    decode_duplicate_request, encode_duplicate_response, find_duplicates,
};
use crate::library::hash::compute_sha256_file;
use crate::smart_mix::scoring::{
    decode_smart_mix_request, encode_smart_mix_response, plan_smart_mix,
};
use crate::BRIDGE_VERSION;

static INITIALIZED: AtomicBool = AtomicBool::new(false);

fn guard<T>(default: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(default)
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeGetBridgeVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    BRIDGE_VERSION
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeInitialize(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    guard(JNI_FALSE, || {
        INITIALIZED.store(true, Ordering::Release);
        JNI_TRUE
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeCreateEqProcessor(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    guard(-1, || create_processor())
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeConfigureEqProcessor(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sample_rate_hz: jint,
    channel_count: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(proc) = get_processor(handle) else {
            return JNI_FALSE;
        };
        let Ok(mut locked) = proc.lock() else {
            return JNI_FALSE;
        };
        locked.configure(sample_rate_hz, channel_count);
        JNI_TRUE
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFlushEqProcessor(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(proc) = get_processor(handle) else {
            return JNI_FALSE;
        };
        let Ok(mut locked) = proc.lock() else {
            return JNI_FALSE;
        };
        locked.flush();
        JNI_TRUE
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeUpdateEqSettings(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
    band_gains_db: JFloatArray,
    preamp_db: jfloat,
    clipping_protection: jboolean,
    loudness_normalization: jboolean,
    track_loudness_gain_db: jfloat,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(proc) = get_processor(handle) else {
            return JNI_FALSE;
        };
        let mut gains = [0.0f32; BAND_COUNT];
        let len = env
            .get_array_length(&band_gains_db)
            .unwrap_or(0)
            .clamp(0, BAND_COUNT as i32) as usize;
        if len > 0 && env.get_float_array_region(&band_gains_db, 0, &mut gains[..len]).is_err() {
            return JNI_FALSE;
        }
        let Ok(mut locked) = proc.lock() else {
            return JNI_FALSE;
        };
        locked.update_settings(EqSettings {
            enabled: enabled != JNI_FALSE,
            band_gains_db: gains,
            preamp_db,
            clipping_protection: clipping_protection != JNI_FALSE,
            loudness_normalization: loudness_normalization != JNI_FALSE,
            track_loudness_gain_db,
        });
        JNI_TRUE
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeProcessPcm16Direct(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    direct_buffer: JByteBuffer,
    byte_offset: jint,
    byte_length: jint,
) -> jint {
    guard(-1, || {
        if byte_offset < 0 || byte_length < 0 {
            return -1;
        }
        if byte_length == 0 {
            return 0;
        }
        let Some(proc) = get_processor(handle) else {
            return -1;
        };
        let Ok(ptr) = env.get_direct_buffer_address(&direct_buffer) else {
            return -1;
        };
        let Ok(cap) = env.get_direct_buffer_capacity(&direct_buffer) else {
            return -1;
        };
        let off = byte_offset as usize;
        let len = byte_length as usize;
        let Some(end) = off.checked_add(len) else {
            return -1;
        };
        if ptr.is_null() || end > cap {
            return -1;
        }

        // SAFETY: `ptr` comes from JNI `GetDirectBufferAddress`, verified non-null and within `[0, cap)`.
        // Media3 invokes `queueInput` sequentially from its audio thread; the slice lives solely for this call.
        let slice = unsafe { slice::from_raw_parts_mut(ptr.add(off), len) };
        let Ok(mut locked) = proc.lock() else {
            return -1;
        };
        locked.process_pcm16_le_in_place(slice) as jint
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeReleaseEqProcessor(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        if release_processor(handle) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeComputeSha256File(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    guard(std::ptr::null_mut(), || {
        let Ok(path_jstr) = env.get_string(&path) else {
            return std::ptr::null_mut();
        };
        let path_str = path_jstr.to_string_lossy();
        let Ok(hash) = compute_sha256_file(path_str.as_ref()) else {
            return std::ptr::null_mut();
        };
        env.new_string(hash)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFindDuplicates(
    env: JNIEnv,
    _class: JClass,
    payload: JByteArray,
) -> jbyteArray {
    guard(std::ptr::null_mut(), || {
        let Ok(bytes) = env.convert_byte_array(&payload) else {
            return std::ptr::null_mut();
        };
        let Ok(tracks) = decode_duplicate_request(&bytes) else {
            return std::ptr::null_mut();
        };
        let groups = find_duplicates(&tracks);
        let encoded = encode_duplicate_response(&groups);
        env.byte_array_from_slice(&encoded)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativePlanSmartMix(
    env: JNIEnv,
    _class: JClass,
    payload: JByteArray,
) -> jbyteArray {
    guard(std::ptr::null_mut(), || {
        let Ok(bytes) = env.convert_byte_array(&payload) else {
            return std::ptr::null_mut();
        };
        let Ok(req) = decode_smart_mix_request(&bytes) else {
            return std::ptr::null_mut();
        };
        let plan = plan_smart_mix(&req);
        let encoded = encode_smart_mix_response(&plan);
        env.byte_array_from_slice(&encoded)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}
