#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>

#define LOG_TAG "MusicPlayerRustAudioOut"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Return value backend kinds matching Rust AudioOutputBackendKind
#define MP_BACKEND_NONE 0
#define MP_BACKEND_AAUDIO 1
#define MP_BACKEND_OPENSL_ES 2

typedef int32_t (*mp_audio_render_cb)(void* user_data, int16_t* out_pcm, int32_t num_frames);

// Minimal AAudio ABI declarations resolved dynamically via dlopen("libaaudio.so")
// so minSdk 24 builds never link directly against libaaudio.so.
typedef struct AAudioStreamStruct AAudioStream;
typedef struct AAudioStreamBuilderStruct AAudioStreamBuilder;
typedef int32_t aaudio_result_t;
typedef int32_t aaudio_format_t;
typedef int32_t aaudio_direction_t;
typedef int32_t aaudio_sharing_mode_t;
typedef int32_t aaudio_performance_mode_t;
typedef int32_t aaudio_usage_t;
typedef int32_t aaudio_content_type_t;
typedef int32_t aaudio_data_callback_result_t;

#define MP_AAUDIO_OK 0
#define MP_AAUDIO_DIRECTION_OUTPUT 0
#define MP_AAUDIO_FORMAT_PCM_I16 1
#define MP_AAUDIO_SHARING_MODE_SHARED 1
#define MP_AAUDIO_PERFORMANCE_MODE_NONE 10
#define MP_AAUDIO_USAGE_MEDIA 1
#define MP_AAUDIO_CONTENT_TYPE_MUSIC 2
#define MP_AAUDIO_CALLBACK_RESULT_CONTINUE 0
#define MP_AAUDIO_CALLBACK_RESULT_STOP 1

typedef aaudio_data_callback_result_t (*mp_aaudio_data_cb)(
    AAudioStream* stream,
    void* user_data,
    void* audio_data,
    int32_t num_frames
);

typedef void (*mp_aaudio_error_cb)(
    AAudioStream* stream,
    void* user_data,
    aaudio_result_t error
);

typedef aaudio_result_t (*pfn_AAudio_createStreamBuilder)(AAudioStreamBuilder** builder);
typedef aaudio_result_t (*pfn_AAudioStreamBuilder_delete)(AAudioStreamBuilder* builder);
typedef void (*pfn_AAudioStreamBuilder_setDirection)(AAudioStreamBuilder* builder, aaudio_direction_t dir);
typedef void (*pfn_AAudioStreamBuilder_setSampleRate)(AAudioStreamBuilder* builder, int32_t sample_rate);
typedef void (*pfn_AAudioStreamBuilder_setChannelCount)(AAudioStreamBuilder* builder, int32_t channel_count);
typedef void (*pfn_AAudioStreamBuilder_setFormat)(AAudioStreamBuilder* builder, aaudio_format_t format);
typedef void (*pfn_AAudioStreamBuilder_setSharingMode)(AAudioStreamBuilder* builder, aaudio_sharing_mode_t mode);
typedef void (*pfn_AAudioStreamBuilder_setPerformanceMode)(AAudioStreamBuilder* builder, aaudio_performance_mode_t mode);
typedef void (*pfn_AAudioStreamBuilder_setUsage)(AAudioStreamBuilder* builder, aaudio_usage_t usage);
typedef void (*pfn_AAudioStreamBuilder_setContentType)(AAudioStreamBuilder* builder, aaudio_content_type_t content_type);
typedef void (*pfn_AAudioStreamBuilder_setDataCallback)(AAudioStreamBuilder* builder, mp_aaudio_data_cb cb, void* user_data);
typedef void (*pfn_AAudioStreamBuilder_setErrorCallback)(AAudioStreamBuilder* builder, mp_aaudio_error_cb cb, void* user_data);
typedef aaudio_result_t (*pfn_AAudioStreamBuilder_openStream)(AAudioStreamBuilder* builder, AAudioStream** stream);
typedef aaudio_result_t (*pfn_AAudioStream_close)(AAudioStream* stream);
typedef aaudio_result_t (*pfn_AAudioStream_requestStart)(AAudioStream* stream);
typedef aaudio_result_t (*pfn_AAudioStream_requestStop)(AAudioStream* stream);
typedef int32_t (*pfn_AAudioStream_getSampleRate)(AAudioStream* stream);
typedef int32_t (*pfn_AAudioStream_getChannelCount)(AAudioStream* stream);

#define OPENSL_BUF_FRAMES 1024
#define OPENSL_BUF_COUNT 2

typedef struct MpAndroidAudioOut {
    int32_t sample_rate_hz;
    int32_t channel_count;
    int32_t backend_kind;
    mp_audio_render_cb render_cb;
    void* user_data;
    atomic_bool running;
    atomic_bool reopen_needed;

    // AAudio state
    void* lib_aaudio;
    AAudioStream* aa_stream;
    pfn_AAudioStream_close aa_close;
    pfn_AAudioStream_requestStart aa_start;
    pfn_AAudioStream_requestStop aa_stop;

    // OpenSL ES state
    SLObjectItf sl_engine_obj;
    SLEngineItf sl_engine;
    SLObjectItf sl_mix_obj;
    SLObjectItf sl_player_obj;
    SLPlayItf sl_play;
    SLAndroidSimpleBufferQueueItf sl_bq;
    int16_t* sl_buffers[OPENSL_BUF_COUNT];
    int32_t sl_buf_bytes;
    int32_t sl_next_buf;
} MpAndroidAudioOut;

static int32_t query_android_sdk_int(void) {
    char prop[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.build.version.sdk", prop) > 0) {
        int32_t val = atoi(prop);
        if (val > 0) return val;
    }
    return 24;
}

static aaudio_data_callback_result_t aaudio_data_callback(
    AAudioStream* stream,
    void* user_data,
    void* audio_data,
    int32_t num_frames
) {
    (void)stream;
    MpAndroidAudioOut* ctx = (MpAndroidAudioOut*)user_data;
    if (!ctx || !ctx->render_cb || !atomic_load_explicit(&ctx->running, memory_order_acquire)) {
        if (audio_data && ctx && num_frames > 0) {
            memset(audio_data, 0, (size_t)num_frames * (size_t)ctx->channel_count * sizeof(int16_t));
        }
        return MP_AAUDIO_CALLBACK_RESULT_STOP;
    }

    int16_t* out = (int16_t*)audio_data;
    int32_t written = ctx->render_cb(ctx->user_data, out, num_frames);
    if (written < num_frames && written >= 0) {
        size_t offset_samples = (size_t)written * (size_t)ctx->channel_count;
        size_t rem_bytes = (size_t)(num_frames - written) * (size_t)ctx->channel_count * sizeof(int16_t);
        memset(out + offset_samples, 0, rem_bytes);
    }
    return MP_AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void aaudio_error_callback(AAudioStream* stream, void* user_data, aaudio_result_t error) {
    (void)stream;
    (void)error;
    MpAndroidAudioOut* ctx = (MpAndroidAudioOut*)user_data;
    if (ctx) {
        atomic_store_explicit(&ctx->reopen_needed, true, memory_order_release);
    }
}

static void opensl_bq_callback(SLAndroidSimpleBufferQueueItf bq, void* context) {
    MpAndroidAudioOut* ctx = (MpAndroidAudioOut*)context;
    if (!ctx || !atomic_load_explicit(&ctx->running, memory_order_acquire)) {
        return;
    }
    int32_t idx = ctx->sl_next_buf;
    ctx->sl_next_buf = (idx + 1) % OPENSL_BUF_COUNT;
    int16_t* buf = ctx->sl_buffers[idx];
    if (ctx->render_cb) {
        int32_t written = ctx->render_cb(ctx->user_data, buf, OPENSL_BUF_FRAMES);
        if (written < OPENSL_BUF_FRAMES) {
            size_t offset_samples = (size_t)(written > 0 ? written : 0) * (size_t)ctx->channel_count;
            size_t rem_bytes = (size_t)(OPENSL_BUF_FRAMES - (written > 0 ? written : 0))
                * (size_t)ctx->channel_count * sizeof(int16_t);
            memset(buf + offset_samples, 0, rem_bytes);
        }
    } else {
        memset(buf, 0, (size_t)ctx->sl_buf_bytes);
    }
    (*bq)->Enqueue(bq, buf, (SLuint32)ctx->sl_buf_bytes);
}

static SLuint32 to_opensl_sample_rate(int32_t hz) {
    switch (hz) {
        case 8000: return SL_SAMPLINGRATE_8;
        case 11025: return SL_SAMPLINGRATE_11_025;
        case 12000: return SL_SAMPLINGRATE_12;
        case 16000: return SL_SAMPLINGRATE_16;
        case 22050: return SL_SAMPLINGRATE_22_05;
        case 24000: return SL_SAMPLINGRATE_24;
        case 32000: return SL_SAMPLINGRATE_32;
        case 44100: return SL_SAMPLINGRATE_44_1;
        case 48000: return SL_SAMPLINGRATE_48;
        case 64000: return SL_SAMPLINGRATE_64;
        case 88200: return SL_SAMPLINGRATE_88_2;
        case 96000: return SL_SAMPLINGRATE_96;
        case 192000: return SL_SAMPLINGRATE_192;
        default: return (SLuint32)hz * 1000u;
    }
}

static bool init_aaudio(MpAndroidAudioOut* ctx) {
    void* lib = dlopen("libaaudio.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        return false;
    }

    pfn_AAudio_createStreamBuilder fn_create =
        (pfn_AAudio_createStreamBuilder)dlsym(lib, "AAudio_createStreamBuilder");
    pfn_AAudioStreamBuilder_delete fn_delete =
        (pfn_AAudioStreamBuilder_delete)dlsym(lib, "AAudioStreamBuilder_delete");
    pfn_AAudioStreamBuilder_setDirection fn_set_dir =
        (pfn_AAudioStreamBuilder_setDirection)dlsym(lib, "AAudioStreamBuilder_setDirection");
    pfn_AAudioStreamBuilder_setSampleRate fn_set_sr =
        (pfn_AAudioStreamBuilder_setSampleRate)dlsym(lib, "AAudioStreamBuilder_setSampleRate");
    pfn_AAudioStreamBuilder_setChannelCount fn_set_ch =
        (pfn_AAudioStreamBuilder_setChannelCount)dlsym(lib, "AAudioStreamBuilder_setChannelCount");
    pfn_AAudioStreamBuilder_setFormat fn_set_fmt =
        (pfn_AAudioStreamBuilder_setFormat)dlsym(lib, "AAudioStreamBuilder_setFormat");
    pfn_AAudioStreamBuilder_setSharingMode fn_set_share =
        (pfn_AAudioStreamBuilder_setSharingMode)dlsym(lib, "AAudioStreamBuilder_setSharingMode");
    pfn_AAudioStreamBuilder_setPerformanceMode fn_set_perf =
        (pfn_AAudioStreamBuilder_setPerformanceMode)dlsym(lib, "AAudioStreamBuilder_setPerformanceMode");
    pfn_AAudioStreamBuilder_setUsage fn_set_usage =
        (pfn_AAudioStreamBuilder_setUsage)dlsym(lib, "AAudioStreamBuilder_setUsage");
    pfn_AAudioStreamBuilder_setContentType fn_set_content =
        (pfn_AAudioStreamBuilder_setContentType)dlsym(lib, "AAudioStreamBuilder_setContentType");
    pfn_AAudioStreamBuilder_setDataCallback fn_set_dcb =
        (pfn_AAudioStreamBuilder_setDataCallback)dlsym(lib, "AAudioStreamBuilder_setDataCallback");
    pfn_AAudioStreamBuilder_setErrorCallback fn_set_ecb =
        (pfn_AAudioStreamBuilder_setErrorCallback)dlsym(lib, "AAudioStreamBuilder_setErrorCallback");
    pfn_AAudioStreamBuilder_openStream fn_open =
        (pfn_AAudioStreamBuilder_openStream)dlsym(lib, "AAudioStreamBuilder_openStream");

    ctx->aa_close = (pfn_AAudioStream_close)dlsym(lib, "AAudioStream_close");
    ctx->aa_start = (pfn_AAudioStream_requestStart)dlsym(lib, "AAudioStream_requestStart");
    ctx->aa_stop = (pfn_AAudioStream_requestStop)dlsym(lib, "AAudioStream_requestStop");
    pfn_AAudioStream_getSampleRate fn_get_sr =
        (pfn_AAudioStream_getSampleRate)dlsym(lib, "AAudioStream_getSampleRate");
    pfn_AAudioStream_getChannelCount fn_get_ch =
        (pfn_AAudioStream_getChannelCount)dlsym(lib, "AAudioStream_getChannelCount");

    if (!fn_create || !fn_delete || !fn_open || !fn_set_dcb || !ctx->aa_close || !ctx->aa_start || !ctx->aa_stop) {
        dlclose(lib);
        return false;
    }

    AAudioStreamBuilder* builder = NULL;
    if (fn_create(&builder) != MP_AAUDIO_OK || !builder) {
        dlclose(lib);
        return false;
    }

    if (fn_set_dir) fn_set_dir(builder, MP_AAUDIO_DIRECTION_OUTPUT);
    if (fn_set_sr) fn_set_sr(builder, ctx->sample_rate_hz);
    if (fn_set_ch) fn_set_ch(builder, ctx->channel_count);
    if (fn_set_fmt) fn_set_fmt(builder, MP_AAUDIO_FORMAT_PCM_I16);
    if (fn_set_share) fn_set_share(builder, MP_AAUDIO_SHARING_MODE_SHARED);
    if (fn_set_perf) fn_set_perf(builder, MP_AAUDIO_PERFORMANCE_MODE_NONE);
    if (fn_set_usage) fn_set_usage(builder, MP_AAUDIO_USAGE_MEDIA);
    if (fn_set_content) fn_set_content(builder, MP_AAUDIO_CONTENT_TYPE_MUSIC);
    fn_set_dcb(builder, aaudio_data_callback, ctx);
    if (fn_set_ecb) fn_set_ecb(builder, aaudio_error_callback, ctx);

    AAudioStream* stream = NULL;
    aaudio_result_t open_res = fn_open(builder, &stream);
    fn_delete(builder);

    if (open_res != MP_AAUDIO_OK || !stream) {
        dlclose(lib);
        return false;
    }

    if (fn_get_sr) {
        int32_t actual_sr = fn_get_sr(stream);
        if (actual_sr > 0) ctx->sample_rate_hz = actual_sr;
    }
    if (fn_get_ch) {
        int32_t actual_ch = fn_get_ch(stream);
        if (actual_ch > 0) ctx->channel_count = actual_ch;
    }

    ctx->lib_aaudio = lib;
    ctx->aa_stream = stream;
    ctx->backend_kind = MP_BACKEND_AAUDIO;
    LOGI("Initialized AAudio stream sr=%d ch=%d", ctx->sample_rate_hz, ctx->channel_count);
    return true;
}

static bool init_opensl(MpAndroidAudioOut* ctx) {
    SLresult res = slCreateEngine(&ctx->sl_engine_obj, 0, NULL, 0, NULL, NULL);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_engine_obj)->Realize(ctx->sl_engine_obj, SL_BOOLEAN_FALSE);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_engine_obj)->GetInterface(ctx->sl_engine_obj, SL_IID_ENGINE, &ctx->sl_engine);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_engine)->CreateOutputMix(ctx->sl_engine, &ctx->sl_mix_obj, 0, NULL, NULL);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_mix_obj)->Realize(ctx->sl_mix_obj, SL_BOOLEAN_FALSE);
    if (res != SL_RESULT_SUCCESS) return false;

    SLDataLocator_AndroidSimpleBufferQueue loc_bq = {
        SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
        OPENSL_BUF_COUNT
    };
    SLuint32 channel_mask = (ctx->channel_count == 1)
        ? SL_SPEAKER_FRONT_CENTER
        : (SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT);

    SLDataFormat_PCM fmt_pcm = {
        SL_DATAFORMAT_PCM,
        (SLuint32)ctx->channel_count,
        to_opensl_sample_rate(ctx->sample_rate_hz),
        SL_PCMSAMPLEFORMAT_FIXED_16,
        SL_PCMSAMPLEFORMAT_FIXED_16,
        channel_mask,
        SL_BYTEORDER_LITTLEENDIAN
    };
    SLDataSource audio_src = { &loc_bq, &fmt_pcm };
    SLDataLocator_OutputMix loc_mix = { SL_DATALOCATOR_OUTPUTMIX, ctx->sl_mix_obj };
    SLDataSink audio_snk = { &loc_mix, NULL };

    const SLInterfaceID ids[2] = { SL_IID_ANDROIDSIMPLEBUFFERQUEUE, SL_IID_ANDROIDCONFIGURATION };
    const SLboolean req[2] = { SL_BOOLEAN_TRUE, SL_BOOLEAN_FALSE };

    res = (*ctx->sl_engine)->CreateAudioPlayer(
        ctx->sl_engine, &ctx->sl_player_obj, &audio_src, &audio_snk, 2, ids, req
    );
    if (res != SL_RESULT_SUCCESS) return false;

    SLAndroidConfigurationItf cfg = NULL;
    if ((*ctx->sl_player_obj)->GetInterface(ctx->sl_player_obj, SL_IID_ANDROIDCONFIGURATION, &cfg) == SL_RESULT_SUCCESS && cfg) {
        SLint32 stream_type = SL_ANDROID_STREAM_MEDIA;
        (*cfg)->SetConfiguration(cfg, SL_ANDROID_KEY_STREAM_TYPE, &stream_type, sizeof(stream_type));
    }

    res = (*ctx->sl_player_obj)->Realize(ctx->sl_player_obj, SL_BOOLEAN_FALSE);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_player_obj)->GetInterface(ctx->sl_player_obj, SL_IID_PLAY, &ctx->sl_play);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_player_obj)->GetInterface(ctx->sl_player_obj, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &ctx->sl_bq);
    if (res != SL_RESULT_SUCCESS) return false;

    res = (*ctx->sl_bq)->RegisterCallback(ctx->sl_bq, opensl_bq_callback, ctx);
    if (res != SL_RESULT_SUCCESS) return false;

    ctx->sl_buf_bytes = OPENSL_BUF_FRAMES * ctx->channel_count * (int32_t)sizeof(int16_t);
    for (int i = 0; i < OPENSL_BUF_COUNT; i++) {
        ctx->sl_buffers[i] = (int16_t*)calloc((size_t)OPENSL_BUF_FRAMES * (size_t)ctx->channel_count, sizeof(int16_t));
        if (!ctx->sl_buffers[i]) return false;
    }

    ctx->backend_kind = MP_BACKEND_OPENSL_ES;
    LOGI("Initialized OpenSL ES fallback stream sr=%d ch=%d", ctx->sample_rate_hz, ctx->channel_count);
    return true;
}

MpAndroidAudioOut* mp_audio_out_create(
    int32_t sample_rate_hz,
    int32_t channel_count,
    mp_audio_render_cb render_cb,
    void* user_data
) {
    MpAndroidAudioOut* ctx = (MpAndroidAudioOut*)calloc(1, sizeof(MpAndroidAudioOut));
    if (!ctx) return NULL;
    ctx->sample_rate_hz = sample_rate_hz > 0 ? sample_rate_hz : 48000;
    ctx->channel_count = (channel_count == 1) ? 1 : 2;
    ctx->render_cb = render_cb;
    ctx->user_data = user_data;
    atomic_init(&ctx->running, false);
    atomic_init(&ctx->reopen_needed, false);

    int32_t sdk = query_android_sdk_int();
    if (sdk >= 27 && init_aaudio(ctx)) {
        return ctx;
    }
    if (init_opensl(ctx)) {
        return ctx;
    }
    LOGE("Failed to initialize both AAudio and OpenSL ES outputs (sdk=%d)", sdk);
    free(ctx);
    return NULL;
}

bool mp_audio_out_start(MpAndroidAudioOut* ctx) {
    if (!ctx) return false;
    atomic_store_explicit(&ctx->running, true, memory_order_release);
    if (ctx->backend_kind == MP_BACKEND_AAUDIO && ctx->aa_stream && ctx->aa_start) {
        return ctx->aa_start(ctx->aa_stream) == MP_AAUDIO_OK;
    }
    if (ctx->backend_kind == MP_BACKEND_OPENSL_ES && ctx->sl_play && ctx->sl_bq) {
        (*ctx->sl_bq)->Clear(ctx->sl_bq);
        SLresult res = (*ctx->sl_play)->SetPlayState(ctx->sl_play, SL_PLAYSTATE_PLAYING);
        if (res != SL_RESULT_SUCCESS) return false;
        ctx->sl_next_buf = 0;
        for (int i = 0; i < OPENSL_BUF_COUNT; i++) {
            opensl_bq_callback(ctx->sl_bq, ctx);
        }
        return true;
    }
    return false;
}

void mp_audio_out_stop(MpAndroidAudioOut* ctx) {
    if (!ctx) return;
    atomic_store_explicit(&ctx->running, false, memory_order_release);
    if (ctx->backend_kind == MP_BACKEND_AAUDIO && ctx->aa_stream && ctx->aa_stop) {
        ctx->aa_stop(ctx->aa_stream);
    } else if (ctx->backend_kind == MP_BACKEND_OPENSL_ES && ctx->sl_play) {
        (*ctx->sl_play)->SetPlayState(ctx->sl_play, SL_PLAYSTATE_STOPPED);
        if (ctx->sl_bq) {
            (*ctx->sl_bq)->Clear(ctx->sl_bq);
        }
    }
}

void mp_audio_out_destroy(MpAndroidAudioOut* ctx) {
    if (!ctx) return;
    mp_audio_out_stop(ctx);

    if (ctx->aa_stream && ctx->aa_close) {
        ctx->aa_close(ctx->aa_stream);
        ctx->aa_stream = NULL;
    }
    if (ctx->lib_aaudio) {
        dlclose(ctx->lib_aaudio);
        ctx->lib_aaudio = NULL;
    }

    if (ctx->sl_player_obj) {
        (*ctx->sl_player_obj)->Destroy(ctx->sl_player_obj);
        ctx->sl_player_obj = NULL;
    }
    if (ctx->sl_mix_obj) {
        (*ctx->sl_mix_obj)->Destroy(ctx->sl_mix_obj);
        ctx->sl_mix_obj = NULL;
    }
    if (ctx->sl_engine_obj) {
        (*ctx->sl_engine_obj)->Destroy(ctx->sl_engine_obj);
        ctx->sl_engine_obj = NULL;
    }
    for (int i = 0; i < OPENSL_BUF_COUNT; i++) {
        free(ctx->sl_buffers[i]);
        ctx->sl_buffers[i] = NULL;
    }
    free(ctx);
}

int32_t mp_audio_out_backend_kind(const MpAndroidAudioOut* ctx) {
    return ctx ? ctx->backend_kind : MP_BACKEND_NONE;
}

int32_t mp_audio_out_sample_rate(const MpAndroidAudioOut* ctx) {
    return ctx ? ctx->sample_rate_hz : 0;
}

int32_t mp_audio_out_channel_count(const MpAndroidAudioOut* ctx) {
    return ctx ? ctx->channel_count : 0;
}

bool mp_audio_out_take_reopen_needed(MpAndroidAudioOut* ctx) {
    if (!ctx) return false;
    return atomic_exchange_explicit(&ctx->reopen_needed, false, memory_order_acq_rel);
}
