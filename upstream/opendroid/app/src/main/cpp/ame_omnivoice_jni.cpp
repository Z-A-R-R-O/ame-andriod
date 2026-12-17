#include <jni.h>
#include <android/log.h>

#include "omnivoice.h"

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "AmeOmniVoiceJNI"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct AmeOmniVoiceHandle {
    ov_context * ov = nullptr;
    std::atomic<bool> cancel_requested {false};
    std::atomic<bool> log_enabled {false};
    std::atomic<int64_t> last_lm_ms {0};
    std::atomic<int64_t> last_codec_ms {0};
    std::atomic<int64_t> last_total_ms {0};
    std::atomic<int64_t> last_frames {0};
    std::atomic<int64_t> last_cfg_mode {0};
};

std::mutex g_log_mutex;
std::atomic<bool> g_log_verbose {false};
thread_local AmeOmniVoiceHandle * t_active_handle = nullptr;

static bool jni_cancel_cb(void * ud) {
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(ud);
    return h && h->cancel_requested.load(std::memory_order_acquire);
}

static void jni_log_cb(enum ov_log_level level, const char * msg, void * ud) {
    (void) ud;
    if (!msg) return;
    AmeOmniVoiceHandle * h = t_active_handle;
    if (h) {
        double ms = 0.0;
        int n_steps = 0;
        if (sscanf(msg, "[MaskGIT] Total LM forward: %lf ms across %d steps", &ms, &n_steps) >= 1) {
            h->last_lm_ms.store((int64_t) (ms + 0.5), std::memory_order_relaxed);
        } else if (sscanf(msg, "[Perf] CodecDecode %lf ms", &ms) == 1) {
            h->last_codec_ms.store((int64_t) (ms + 0.5), std::memory_order_relaxed);
        } else {
            int T = 0;
            double dur = 0.0, rtf = 0.0;
            if (sscanf(msg, "[Perf] Total %lf ms (T=%d, audio %lf s, RTF %lf)", &ms, &T, &dur, &rtf) >= 2) {
                h->last_total_ms.store((int64_t) (ms + 0.5), std::memory_order_relaxed);
                h->last_frames.store((int64_t) T, std::memory_order_relaxed);
            }
        }
    }
    if (level >= OV_LOG_WARN || g_log_verbose.load(std::memory_order_relaxed)) {
        int prio = (level == OV_LOG_ERROR) ? ANDROID_LOG_ERROR :
                   (level == OV_LOG_WARN)  ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
        __android_log_print(prio, LOG_TAG, "%s", msg);
    }
}

static std::string jstr_to_utf8(JNIEnv * env, jstring js) {
    if (!js) return "";
    const char * p = env->GetStringUTFChars(js, nullptr);
    std::string out(p ? p : "");
    if (p) env->ReleaseStringUTFChars(js, p);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeInit(
    JNIEnv * env,
    jobject thiz,
    jstring jModelPath,
    jstring jCodecPath,
    jstring jDevice,
    jboolean jDecodeOnly,
    jstring jVkCachePath) {
    (void) thiz;
    ov_log_set(jni_log_cb, nullptr);

    std::string model_path = jstr_to_utf8(env, jModelPath);
    std::string codec_path = jstr_to_utf8(env, jCodecPath);
    std::string device     = jstr_to_utf8(env, jDevice);
    std::string vk_cache   = jstr_to_utf8(env, jVkCachePath);

    ov_init_params ip;
    ov_init_default_params(&ip);
    ip.model_path             = model_path.c_str();
    ip.codec_path             = codec_path.c_str();
    ip.device                 = device.empty() ? nullptr : device.c_str();
    ip.use_fa                 = true;
    ip.clamp_fp16             = false;
    ip.codec_decode_only      = (jDecodeOnly == JNI_TRUE);
    ip.vk_pipeline_cache_path = vk_cache.empty() ? nullptr : vk_cache.c_str();

    ov_context * ov = ov_init(&ip);
    if (!ov) {
        ALOGE("ov_init failed: %s", ov_last_error());
        return 0L;
    }

    auto * h = new AmeOmniVoiceHandle();
    h->ov = ov;
    ALOGI("ov_init ok device=%s decodeOnly=%d cache=%s",
          device.empty() ? "auto" : device.c_str(),
          (int) ip.codec_decode_only,
          vk_cache.empty() ? "none" : vk_cache.c_str());
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeFree(
    JNIEnv * env,
    jobject thiz,
    jlong handle) {
    (void) env;
    (void) thiz;
    if (!handle) return;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    if (h->ov) {
        ov_free(h->ov);
        h->ov = nullptr;
    }
    delete h;
}

JNIEXPORT jint JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeNumCodebooks(
    JNIEnv * env,
    jobject thiz,
    jlong handle) {
    (void) env;
    (void) thiz;
    if (!handle) return 0;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    return h->ov ? ov_num_codebooks(h->ov) : 0;
}

JNIEXPORT jintArray JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeExtractVoiceRef(
    JNIEnv * env,
    jobject thiz,
    jlong handle,
    jfloatArray jPcm24k) {
    (void) thiz;
    if (!handle || !jPcm24k) return nullptr;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    if (!h->ov) return nullptr;

    jsize n = env->GetArrayLength(jPcm24k);
    if (n <= 0) return nullptr;
    std::vector<float> pcm((size_t) n);
    env->GetFloatArrayRegion(jPcm24k, 0, n, pcm.data());

    ov_voice_ref ref = {};
    t_active_handle = h;
    ov_status rc = ov_extract_voice_ref(h->ov, pcm.data(), (int) n, &ref);
    t_active_handle = nullptr;
    if (rc != OV_STATUS_OK || !ref.ref_codes || ref.ref_T <= 0 || ref.num_codebooks <= 0) {
        ov_voice_ref_free(&ref);
        return nullptr;
    }
    const jsize count = (jsize) (ref.num_codebooks * ref.ref_T);
    jintArray arr = env->NewIntArray(count);
    if (arr) {
        env->SetIntArrayRegion(arr, 0, count, reinterpret_cast<const jint *>(ref.ref_codes));
    }
    ov_voice_ref_free(&ref);
    return arr;
}

JNIEXPORT jfloatArray JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeSynthesize(
    JNIEnv * env,
    jobject thiz,
    jlong handle,
    jstring jText,
    jstring jLang,
    jstring jInstruct,
    jintArray jRefTokens,
    jint jRefT,
    jstring jRefText,
    jint jSteps,
    jfloat jGuidanceScale,
    jint jCfgScheduleMode,
    jlong jSeed,
    jboolean jDenoise,
    jint jTOverride) {
    (void) thiz;
    if (!handle || !jText) return nullptr;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    if (!h->ov) return nullptr;

    h->cancel_requested.store(false, std::memory_order_release);
    h->last_lm_ms.store(0, std::memory_order_relaxed);
    h->last_codec_ms.store(0, std::memory_order_relaxed);
    h->last_total_ms.store(0, std::memory_order_relaxed);
    h->last_frames.store(0, std::memory_order_relaxed);
    h->last_cfg_mode.store((int64_t) jCfgScheduleMode, std::memory_order_relaxed);

    std::string text     = jstr_to_utf8(env, jText);
    std::string lang     = jstr_to_utf8(env, jLang);
    std::string instruct = jstr_to_utf8(env, jInstruct);
    std::string ref_text = jstr_to_utf8(env, jRefText);

    std::vector<int32_t> ref_tokens;
    if (jRefTokens && jRefT > 0) {
        jsize len = env->GetArrayLength(jRefTokens);
        if (len > 0) {
            ref_tokens.resize((size_t) len);
            env->GetIntArrayRegion(jRefTokens, 0, len, reinterpret_cast<jint *>(ref_tokens.data()));
        }
    }

    ov_tts_params tp;
    ov_tts_default_params(&tp);
    tp.text                 = text.c_str();
    tp.lang                 = lang.c_str();
    tp.instruct             = instruct.c_str();
    tp.T_override           = (int) jTOverride;
    tp.denoise              = (jDenoise == JNI_TRUE);
    tp.preprocess_prompt    = true;
    tp.mg_num_step          = (jSteps > 0) ? (int) jSteps : 8;
    tp.mg_guidance_scale    = jGuidanceScale;
    tp.mg_seed              = (jSeed < 0) ? 42ULL : (uint64_t) jSeed;
    tp.cfg_schedule_mode    = (int) jCfgScheduleMode;
    tp.cancel               = jni_cancel_cb;
    tp.cancel_user_data     = h;
    tp.ref_audio_tokens     = ref_tokens.empty() ? nullptr : ref_tokens.data();
    tp.ref_T                = ref_tokens.empty() ? 0 : (int) jRefT;
    tp.ref_text             = ref_tokens.empty() ? "" : ref_text.c_str();

    ov_audio out = {};
    t_active_handle = h;
    const auto t0 = std::chrono::steady_clock::now();
    ov_status rc = ov_synthesize(h->ov, &tp, &out);
    const auto t1 = std::chrono::steady_clock::now();
    t_active_handle = nullptr;

    if (h->last_total_ms.load(std::memory_order_relaxed) == 0) {
        h->last_total_ms.store(
            std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count(),
            std::memory_order_relaxed);
    }

    if (rc != OV_STATUS_OK || !out.samples || out.n_samples <= 0) {
        if (rc != OV_STATUS_CANCELLED) {
            ALOGE("ov_synthesize failed rc=%d err=%s", (int) rc, ov_last_error());
        }
        ov_audio_free(&out);
        return nullptr;
    }

    jfloatArray arr = env->NewFloatArray(out.n_samples);
    if (arr) {
        env->SetFloatArrayRegion(arr, 0, out.n_samples, out.samples);
    }
    ov_audio_free(&out);
    return arr;
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeCancel(
    JNIEnv * env,
    jobject thiz,
    jlong handle) {
    (void) env;
    (void) thiz;
    if (!handle) return;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    h->cancel_requested.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeClearCancel(
    JNIEnv * env,
    jobject thiz,
    jlong handle) {
    (void) env;
    (void) thiz;
    if (!handle) return;
    auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
    h->cancel_requested.store(false, std::memory_order_release);
}

JNIEXPORT jstring JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeLastError(
    JNIEnv * env,
    jobject thiz) {
    (void) thiz;
    const char * err = ov_last_error();
    return env->NewStringUTF(err ? err : "");
}

JNIEXPORT jlongArray JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeLastMetrics(
    JNIEnv * env,
    jobject thiz,
    jlong handle) {
    (void) thiz;
    jlong vals[5] = {0, 0, 0, 0, 0};
    if (handle) {
        auto * h = reinterpret_cast<AmeOmniVoiceHandle *>(handle);
        vals[0] = h->last_lm_ms.load(std::memory_order_relaxed);
        vals[1] = h->last_codec_ms.load(std::memory_order_relaxed);
        vals[2] = h->last_total_ms.load(std::memory_order_relaxed);
        vals[3] = h->last_frames.load(std::memory_order_relaxed);
        vals[4] = h->last_cfg_mode.load(std::memory_order_relaxed);
    }
    jlongArray out = env->NewLongArray(5);
    if (out) env->SetLongArrayRegion(out, 0, 5, vals);
    return out;
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_OmniVoiceNativeBridge_nativeSetVerboseLogging(
    JNIEnv * env,
    jobject thiz,
    jboolean enabled) {
    (void) env;
    (void) thiz;
    g_log_verbose.store(enabled == JNI_TRUE, std::memory_order_relaxed);
}

} // extern "C"
