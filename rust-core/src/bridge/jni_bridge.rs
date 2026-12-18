use std::panic::{catch_unwind, AssertUnwindSafe};
use std::slice;
use std::sync::atomic::{AtomicBool, Ordering};

use jni::objects::{JByteArray, JByteBuffer, JClass, JFloatArray, JLongArray, JString};
use jni::sys::{
    jboolean, jbyteArray, jfloat, jfloatArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE,
};
use jni::JNIEnv;

use crate::audio::engine::{create_audio_engine, destroy_audio_engine, get_audio_engine};
use crate::audio::eq::{
    create_processor, get_processor, release_processor, EqSettings, BAND_COUNT,
};
use crate::library::duplicate::{
    decode_duplicate_request, encode_duplicate_response, find_duplicates,
};
use crate::library::hash::compute_sha256_file;
use crate::library::metadata::analyze_audio_file_headers;
use crate::library::query::{decode_query_request, encode_query_response, query_tracks};
use crate::lyrics::{encode_lrc_lines, parse_lrc};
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
    guard(-1, create_processor)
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

#[allow(clippy::too_many_arguments)]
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
        if len > 0
            && env
                .get_float_array_region(&band_gains_db, 0, &mut gains[..len])
                .is_err()
        {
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
        let Some(slice) = direct_slice_mut(&env, &direct_buffer, byte_offset, byte_length) else {
            return if byte_offset >= 0 && byte_length == 0 {
                0
            } else {
                -1
            };
        };
        let Some(proc) = get_processor(handle) else {
            return -1;
        };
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

// ---------------------------------------------------------------------------
// Expanded Rust Processing Core: Lyrics, Batch Library Query, Metadata Tags
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeParseLrc(
    mut env: JNIEnv,
    _class: JClass,
    lrc_content: JString,
) -> jbyteArray {
    guard(std::ptr::null_mut(), || {
        let Ok(jstr) = env.get_string(&lrc_content) else {
            return std::ptr::null_mut();
        };
        let lines = parse_lrc(jstr.to_string_lossy().as_ref());
        let encoded = encode_lrc_lines(&lines);
        env.byte_array_from_slice(&encoded)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeQueryTracks(
    env: JNIEnv,
    _class: JClass,
    payload: JByteArray,
) -> jbyteArray {
    guard(std::ptr::null_mut(), || {
        let Ok(bytes) = env.convert_byte_array(&payload) else {
            return std::ptr::null_mut();
        };
        let Ok(req) = decode_query_request(&bytes) else {
            return std::ptr::null_mut();
        };
        let indices = query_tracks(&req);
        let encoded = encode_query_response(&indices);
        env.byte_array_from_slice(&encoded)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeAnalyzeAudioHeaders(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jfloatArray {
    guard(std::ptr::null_mut(), || {
        let Ok(jstr) = env.get_string(&path) else {
            return std::ptr::null_mut();
        };
        let meta = analyze_audio_file_headers(jstr.to_string_lossy().as_ref());
        let packed: [jfloat; 3] = [
            if meta.replay_gain_db.is_some() {
                1.0
            } else {
                0.0
            },
            meta.replay_gain_db.unwrap_or(0.0),
            meta.bpm as f32,
        ];
        let Ok(arr) = env.new_float_array(3) else {
            return std::ptr::null_mut();
        };
        if env.set_float_array_region(&arr, 0, &packed).is_err() {
            return std::ptr::null_mut();
        }
        arr.into_raw()
    })
}

// ---------------------------------------------------------------------------
// Rust Audio Engine JNI Control & Zero-Copy DirectByteBuffer Feeds
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeCreateAudioEngine(
    _env: JNIEnv,
    _class: JClass,
    preferred_sample_rate_hz: jint,
) -> jlong {
    guard(-1, || create_audio_engine(preferred_sample_rate_hz))
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeDestroyAudioEngine(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        if destroy_audio_engine(handle) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineLoadFile(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    path: JString,
    ext_hint: JString,
    known_duration_ms: jlong,
    make_active: jboolean,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let Ok(p) = env.get_string(&path) else {
            return JNI_FALSE;
        };
        let ext = env
            .get_string(&ext_hint)
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default();
        let ok = engine.load_local_file(
            slot.max(0) as usize,
            p.to_string_lossy().into_owned(),
            ext,
            known_duration_ms.max(0) as u64,
            make_active != JNI_FALSE,
        );
        if ok {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineLoadStream(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    ext_hint: JString,
    total_bytes: jlong,
    known_duration_ms: jlong,
    make_active: jboolean,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let ext = env
            .get_string(&ext_hint)
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default();
        let total = if total_bytes > 0 {
            Some(total_bytes as u64)
        } else {
            None
        };
        let ok = engine.load_stream(
            slot.max(0) as usize,
            ext,
            total,
            known_duration_ms.max(0) as u64,
            make_active != JNI_FALSE,
        );
        if ok {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineLoadExternalPcm(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    sample_rate_hz: jint,
    channels: jint,
    known_duration_ms: jlong,
    make_active: jboolean,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let ok = engine.load_external_pcm(
            slot.max(0) as usize,
            sample_rate_hz.max(8_000) as u32,
            channels.clamp(1, 8) as usize,
            known_duration_ms.max(0) as u64,
            make_active != JNI_FALSE,
        );
        if ok {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineAppendStreamDirect(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    direct_buffer: JByteBuffer,
    byte_offset: jint,
    byte_length: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let Some(slice) = direct_slice(&env, &direct_buffer, byte_offset, byte_length) else {
            return JNI_FALSE;
        };
        if engine.append_stream_bytes(slot.max(0) as usize, slice) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineFinishStream(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        if engine.finish_stream(slot.max(0) as usize) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEnginePushExternalPcmDirect(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    direct_buffer: JByteBuffer,
    byte_offset: jint,
    byte_length: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let Some(slice) = direct_slice(&env, &direct_buffer, byte_offset, byte_length) else {
            return JNI_FALSE;
        };
        if engine.push_external_pcm16(slot.max(0) as usize, slice) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineFinishExternalPcm(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        if engine.finish_external_pcm(slot.max(0) as usize) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineConfigureExternalPcm(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    sample_rate_hz: jint,
    channels: jint,
    base_pos_ms: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        if engine.configure_external_pcm(
            slot.max(0) as usize,
            sample_rate_hz.max(8_000) as u32,
            channels.clamp(1, 8) as usize,
            base_pos_ms.max(0) as u64,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEnginePlay(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| if e.play() { JNI_TRUE } else { JNI_FALSE })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEnginePause(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| if e.pause() { JNI_TRUE } else { JNI_FALSE })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineStop(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| if e.stop_all() { JNI_TRUE } else { JNI_FALSE })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineSeekMs(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    position_ms: jlong,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| {
                if e.seek_ms(position_ms.max(0) as u64) {
                    JNI_TRUE
                } else {
                    JNI_FALSE
                }
            })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineSetVolume(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    volume: jfloat,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| if e.set_volume(volume) { JNI_TRUE } else { JNI_FALSE })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineSetCrossfadeSec(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sec: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| {
                if e.set_crossfade_sec(sec.max(0) as u32) {
                    JNI_TRUE
                } else {
                    JNI_FALSE
                }
            })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineTriggerCrossfade(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_slot: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| {
                if e.trigger_manual_crossfade(target_slot.max(0) as usize) {
                    JNI_TRUE
                } else {
                    JNI_FALSE
                }
            })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineSwitchActiveSlot(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_slot: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| {
                if e.switch_active_slot(target_slot.max(0) as usize) {
                    JNI_TRUE
                } else {
                    JNI_FALSE
                }
            })
            .unwrap_or(JNI_FALSE)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineClearSlot(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        get_audio_engine(handle)
            .map(|e| {
                if e.clear_slot(slot.max(0) as usize) {
                    JNI_TRUE
                } else {
                    JNI_FALSE
                }
            })
            .unwrap_or(JNI_FALSE)
    })
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEngineUpdateEqSettings(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
    band_gains_db: JFloatArray,
    preamp_db: jfloat,
    clipping_protection: jboolean,
    loudness_normalization: jboolean,
    rg_db_slot0: jfloat,
    rg_db_slot1: jfloat,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let mut gains = [0.0f32; BAND_COUNT];
        let len = env
            .get_array_length(&band_gains_db)
            .unwrap_or(0)
            .clamp(0, BAND_COUNT as i32) as usize;
        if len > 0
            && env
                .get_float_array_region(&band_gains_db, 0, &mut gains[..len])
                .is_err()
        {
            return JNI_FALSE;
        }
        let ok = engine.update_eq_settings(
            EqSettings {
                enabled: enabled != JNI_FALSE,
                band_gains_db: gains,
                preamp_db,
                clipping_protection: clipping_protection != JNI_FALSE,
                loudness_normalization: loudness_normalization != JNI_FALSE,
                track_loudness_gain_db: 0.0,
            },
            rg_db_slot0,
            rg_db_slot1,
        );
        if ok {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeEnginePollSnapshot(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    out_snapshot: JLongArray,
) -> jboolean {
    guard(JNI_FALSE, || {
        let Some(engine) = get_audio_engine(handle) else {
            return JNI_FALSE;
        };
        let len = env.get_array_length(&out_snapshot).unwrap_or(0).max(0) as usize;
        if len == 0 {
            return JNI_FALSE;
        }
        let snap = engine.poll_snapshot();
        let mut buf = [0i64; 10];
        let written = snap.write_to_i64_slice(&mut buf[..len.min(10)]);
        if env
            .set_long_array_region(&out_snapshot, 0, &buf[..written])
            .is_err()
        {
            return JNI_FALSE;
        }
        JNI_TRUE
    })
}

fn direct_slice<'a>(
    env: &JNIEnv,
    direct_buffer: &JByteBuffer,
    byte_offset: jint,
    byte_length: jint,
) -> Option<&'a [u8]> {
    if byte_offset < 0 || byte_length <= 0 {
        return None;
    }
    let ptr = env.get_direct_buffer_address(direct_buffer).ok()?;
    let cap = env.get_direct_buffer_capacity(direct_buffer).ok()?;
    let off = byte_offset as usize;
    let len = byte_length as usize;
    let end = off.checked_add(len)?;
    if ptr.is_null() || end > cap {
        return None;
    }
    // SAFETY: Pointer comes from JNI `GetDirectBufferAddress`, bounds-checked against `cap`.
    Some(unsafe { slice::from_raw_parts(ptr.add(off), len) })
}

fn direct_slice_mut<'a>(
    env: &JNIEnv,
    direct_buffer: &JByteBuffer,
    byte_offset: jint,
    byte_length: jint,
) -> Option<&'a mut [u8]> {
    if byte_offset < 0 || byte_length <= 0 {
        return None;
    }
    let ptr = env.get_direct_buffer_address(direct_buffer).ok()?;
    let cap = env.get_direct_buffer_capacity(direct_buffer).ok()?;
    let off = byte_offset as usize;
    let len = byte_length as usize;
    let end = off.checked_add(len)?;
    if ptr.is_null() || end > cap {
        return None;
    }
    // SAFETY: Pointer comes from JNI `GetDirectBufferAddress`, bounds-checked against `cap`.
    Some(unsafe { slice::from_raw_parts_mut(ptr.add(off), len) })
}
