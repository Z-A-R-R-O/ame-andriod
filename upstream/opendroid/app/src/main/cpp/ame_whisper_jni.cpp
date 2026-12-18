#include <jni.h>
#include <android/log.h>

#include "whisper.h"
#include "ggml-backend.h"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "AmeWhisperJNI"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct AmeWhisperHandle {
    whisper_context * ctx = nullptr;
    std::atomic<bool> cancel_requested {false};
    std::mutex decode_mutex;
    std::string backend_label = "CPU";
    bool requested_gpu = false;
    bool using_vulkan = false;
};

std::mutex g_init_log_mutex;
std::string g_captured_backend;
bool g_saw_vulkan_backend = false;

static void jni_whisper_log_cb(enum ggml_log_level level, const char * text, void * user_data) {
    (void) user_data;
    if (!text) return;
    const bool mentionsVulkan =
        std::strstr(text, "Vulkan") != nullptr || std::strstr(text, "vulkan") != nullptr;
    const bool isFailureOrMissing =
        std::strstr(text, "no GPU found") != nullptr ||
        std::strstr(text, "Found 0 Vulkan") != nullptr ||
        std::strstr(text, "failed to initialize") != nullptr ||
        std::strstr(text, "use_gpu = 0") != nullptr ||
        std::strstr(text, "not found") != nullptr;
    if (isFailureOrMissing && (mentionsVulkan || std::strstr(text, "whisper_backend_init_gpu") != nullptr)) {
        g_saw_vulkan_backend = false;
        g_captured_backend = "CPU NEON";
    } else if (mentionsVulkan &&
               (std::strstr(text, "using Vulkan") != nullptr ||
                std::strstr(text, "using vulkan") != nullptr ||
                std::strstr(text, "whisper_backend_init_gpu: using ") != nullptr)) {
        g_saw_vulkan_backend = true;
        g_captured_backend = "Vulkan GPU";
    }
    if (level == GGML_LOG_LEVEL_ERROR) {
        ALOGE("%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        ALOGW("%s", text);
    } else if (mentionsVulkan || std::strstr(text, "whisper_backend_init_gpu") != nullptr) {
        ALOGI("%s", text);
    }
}

static bool jni_whisper_abort_cb(void * user_data) {
    auto * h = reinterpret_cast<AmeWhisperHandle *>(user_data);
    return h != nullptr && h->cancel_requested.load(std::memory_order_acquire);
}

static std::string jstr_to_utf8(JNIEnv * env, jstring js) {
    if (!js) return "";
    const char * p = env->GetStringUTFChars(js, nullptr);
    std::string out(p ? p : "");
    if (p) env->ReleaseStringUTFChars(js, p);
    return out;
}

static jstring new_utf8_jstring(JNIEnv * env, const std::string & s) {
    return env->NewStringUTF(s.c_str());
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_opendroid_ai_core_voice_WhisperCppNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jobject thiz,
    jstring jModelPath,
    jboolean jUseGpu,
    jboolean jFlashAttn
) {
    (void) thiz;
    const std::string modelPath = jstr_to_utf8(env, jModelPath);
    if (modelPath.empty()) {
        ALOGE("Empty whisper model path");
        return 0L;
    }

    std::lock_guard<std::mutex> initLock(g_init_log_mutex);
    g_captured_backend.clear();
    g_saw_vulkan_backend = false;
    whisper_log_set(jni_whisper_log_cb, nullptr);

    const size_t devCount = ggml_backend_dev_count();
    for (size_t i = 0; i < devCount; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev != nullptr) {
            ALOGI("ggml backend device[%zu]: name=%s desc=%s type=%d",
                  i,
                  ggml_backend_dev_name(dev),
                  ggml_backend_dev_description(dev),
                  static_cast<int>(ggml_backend_dev_type(dev)));
        }
    }

    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = (jUseGpu == JNI_TRUE);
    cparams.flash_attn = (jFlashAttn == JNI_TRUE);
    cparams.gpu_device = 0;

    whisper_context * ctx = whisper_init_from_file_with_params(modelPath.c_str(), cparams);
    if (!ctx) {
        ALOGE("whisper_init_from_file_with_params failed for %s (use_gpu=%d)", modelPath.c_str(), (int) cparams.use_gpu);
        return 0L;
    }

    auto * handle = new AmeWhisperHandle();
    handle->ctx = ctx;
    handle->requested_gpu = cparams.use_gpu;
    handle->using_vulkan = cparams.use_gpu && g_saw_vulkan_backend;
    handle->backend_label = handle->using_vulkan ? "Vulkan GPU" : "CPU NEON";
    ALOGI("Loaded whisper model %s | requested_gpu=%d | backend=%s | flash_attn=%d",
          modelPath.c_str(), (int) cparams.use_gpu, handle->backend_label.c_str(), (int) cparams.flash_attn);
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT jstring JNICALL
Java_com_opendroid_ai_core_voice_WhisperCppNativeBridge_nativeTranscribe(
    JNIEnv * env,
    jobject thiz,
    jlong jHandle,
    jfloatArray jPcm16k,
    jstring jLanguageCode,
    jstring jInitialPrompt,
    jint jNumThreads,
    jboolean jSingleSegment
) {
    (void) thiz;
    constexpr char SEP = '\x1F';
    auto * handle = reinterpret_cast<AmeWhisperHandle *>(jHandle);
    if (!handle || !handle->ctx) {
        return new_utf8_jstring(env, std::string("ERR") + SEP + "Whisper context is not initialized");
    }
    if (!jPcm16k) {
        return new_utf8_jstring(env, std::string("ERR") + SEP + "Null PCM array");
    }
    const jsize nSamples = env->GetArrayLength(jPcm16k);
    if (nSamples <= 0) {
        return new_utf8_jstring(env, std::string("OK") + SEP + "" + SEP + "0" + SEP + "0" + SEP + handle->backend_label + SEP + "");
    }

    std::vector<float> pcm(static_cast<size_t>(nSamples));
    jfloat * rawPcm = env->GetFloatArrayElements(jPcm16k, nullptr);
    if (!rawPcm) {
        return new_utf8_jstring(env, std::string("ERR") + SEP + "Failed to pin PCM array");
    }
    std::memcpy(pcm.data(), rawPcm, static_cast<size_t>(nSamples) * sizeof(float));
    env->ReleaseFloatArrayElements(jPcm16k, rawPcm, JNI_ABORT);

    const std::string lang = jstr_to_utf8(env, jLanguageCode);
    const std::string prompt = jstr_to_utf8(env, jInitialPrompt);
    const int clampedThreads = std::max(1, std::min(static_cast<int>(jNumThreads), 8));

    std::lock_guard<std::mutex> lock(handle->decode_mutex);
    if (!handle->ctx) {
        return new_utf8_jstring(env, std::string("ERR") + SEP + "Whisper context already freed");
    }

    handle->cancel_requested.store(false, std::memory_order_release);

    struct whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.n_threads = clampedThreads;
    wparams.translate = false;
    wparams.no_context = true;
    wparams.no_timestamps = true;
    wparams.single_segment = (jSingleSegment == JNI_TRUE);
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_special = false;
    wparams.print_timestamps = false;
    wparams.suppress_blank = true;
    wparams.suppress_nst = true;
    wparams.temperature = 0.0f;
    wparams.temperature_inc = 0.2f;
    wparams.language = (lang.empty() || lang == "auto") ? nullptr : lang.c_str();
    wparams.detect_language = false;
    wparams.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
    wparams.carry_initial_prompt = !prompt.empty();
    wparams.abort_callback = jni_whisper_abort_cb;
    wparams.abort_callback_user_data = handle;

    whisper_reset_timings(handle->ctx);
    const int rc = whisper_full(handle->ctx, wparams, pcm.data(), static_cast<int>(pcm.size()));
    if (handle->cancel_requested.load(std::memory_order_acquire)) {
        return new_utf8_jstring(env, std::string("ABORTED") + SEP + "Transcription cancelled");
    }
    if (rc != 0) {
        return new_utf8_jstring(env, std::string("ERR") + SEP + "whisper_full returned " + std::to_string(rc));
    }

    const int nSeg = whisper_full_n_segments(handle->ctx);
    std::string outText;
    for (int i = 0; i < nSeg; ++i) {
        const char * segText = whisper_full_get_segment_text(handle->ctx, i);
        if (segText) {
            outText += segText;
        }
    }
    // Strip any accidental SEP bytes in decoded text cleanly
    for (char & ch : outText) {
        if (ch == SEP) ch = ' ';
    }

    const int langId = whisper_full_lang_id(handle->ctx);
    const char * detectedLangPtr = (langId >= 0) ? whisper_lang_str(langId) : nullptr;
    const std::string detectedLang = detectedLangPtr ? detectedLangPtr : lang;

    long long encodeMs = 0LL;
    long long decodeMs = 0LL;
    if (const struct whisper_timings * timings = whisper_get_timings(handle->ctx)) {
        encodeMs = static_cast<long long>(timings->encode_ms + 0.5f);
        decodeMs = static_cast<long long>(timings->decode_ms + timings->batchd_ms + 0.5f);
    }

    std::string packed = std::string("OK") + SEP +
        detectedLang + SEP +
        std::to_string(encodeMs) + SEP +
        std::to_string(decodeMs) + SEP +
        handle->backend_label + SEP +
        outText;
    return new_utf8_jstring(env, packed);
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_WhisperCppNativeBridge_nativeAbort(
    JNIEnv * env,
    jobject thiz,
    jlong jHandle
) {
    (void) env;
    (void) thiz;
    auto * handle = reinterpret_cast<AmeWhisperHandle *>(jHandle);
    if (handle) {
        handle->cancel_requested.store(true, std::memory_order_release);
    }
}

JNIEXPORT jstring JNICALL
Java_com_opendroid_ai_core_voice_WhisperCppNativeBridge_nativeGetBackendInfo(
    JNIEnv * env,
    jobject thiz,
    jlong jHandle
) {
    (void) thiz;
    auto * handle = reinterpret_cast<AmeWhisperHandle *>(jHandle);
    return new_utf8_jstring(env, handle ? handle->backend_label : "NONE");
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_voice_WhisperCppNativeBridge_nativeFreeModel(
    JNIEnv * env,
    jobject thiz,
    jlong jHandle
) {
    (void) env;
    (void) thiz;
    auto * handle = reinterpret_cast<AmeWhisperHandle *>(jHandle);
    if (!handle) return;
    {
        handle->cancel_requested.store(true, std::memory_order_release);
        std::lock_guard<std::mutex> lock(handle->decode_mutex);
        if (handle->ctx) {
            whisper_free(handle->ctx);
            handle->ctx = nullptr;
        }
    }
    delete handle;
}

} // extern "C"
