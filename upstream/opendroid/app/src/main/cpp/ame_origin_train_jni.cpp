#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "OriginTrainJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "OriginTrainJNI", __VA_ARGS__)

namespace {

constexpr uint32_t kCkptMagic = 0x524F4D4F; // 'OMOR'
constexpr uint32_t kCkptVersion = 1;
constexpr int kFeatDim = 64;
constexpr int kRank = 8;
constexpr int kNumClasses = 16;
constexpr float kLoraAlpha = 16.0f;
constexpr float kScale = kLoraAlpha / static_cast<float>(kRank);

std::atomic<bool> g_abort_requested{false};

// Deterministic immutable base projection W_base[kNumClasses][kFeatDim].
void fill_base_weights(std::vector<float>& w_base) {
    w_base.resize(kNumClasses * kFeatDim);
    for (int c = 0; c < kNumClasses; ++c) {
        for (int f = 0; f < kFeatDim; ++f) {
            const float angle = static_cast<float>((c + 1) * (f + 3)) * 0.37f;
            w_base[c * kFeatDim + f] = 0.08f * std::sin(angle);
        }
    }
}

struct AdapterParams {
    uint32_t step = 0;
    std::vector<float> a;     // [kRank * kFeatDim]
    std::vector<float> b;     // [kNumClasses * kRank]
    std::vector<float> bias;  // [kNumClasses]

    void init_fresh() {
        step = 0;
        a.resize(kRank * kFeatDim);
        b.assign(kNumClasses * kRank, 0.0f);
        bias.assign(kNumClasses, 0.0f);
        // Deterministic Kaiming-like initialization for A; B=0 preserves base output initially
        for (int r = 0; r < kRank; ++r) {
            for (int f = 0; f < kFeatDim; ++f) {
                const float angle = static_cast<float>((r + 2) * (f + 5)) * 0.51f;
                a[r * kFeatDim + f] = 0.12f * std::cos(angle);
            }
        }
    }
};

bool load_ckpt(const std::string& path, AdapterParams& params) {
    std::ifstream ifs(path, std::ios::binary);
    if (!ifs.is_open()) return false;

    uint32_t hdr[5] = {0};
    ifs.read(reinterpret_cast<char*>(hdr), sizeof(hdr));
    if (!ifs || hdr[0] != kCkptMagic || hdr[1] != kCkptVersion ||
        hdr[2] != kFeatDim || hdr[3] != kRank || hdr[4] != kNumClasses) {
        return false;
    }
    ifs.read(reinterpret_cast<char*>(&params.step), sizeof(uint32_t));
    params.a.resize(kRank * kFeatDim);
    params.b.resize(kNumClasses * kRank);
    params.bias.resize(kNumClasses);
    ifs.read(reinterpret_cast<char*>(params.a.data()), params.a.size() * sizeof(float));
    ifs.read(reinterpret_cast<char*>(params.b.data()), params.b.size() * sizeof(float));
    ifs.read(reinterpret_cast<char*>(params.bias.data()), params.bias.size() * sizeof(float));
    return static_cast<bool>(ifs);
}

bool save_ckpt(const std::string& path, const AdapterParams& params) {
    std::string tmp_path = path + ".tmp";
    {
        std::ofstream ofs(tmp_path, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open()) return false;
        const uint32_t hdr[5] = {
            kCkptMagic,
            kCkptVersion,
            static_cast<uint32_t>(kFeatDim),
            static_cast<uint32_t>(kRank),
            static_cast<uint32_t>(kNumClasses)
        };
        ofs.write(reinterpret_cast<const char*>(hdr), sizeof(hdr));
        ofs.write(reinterpret_cast<const char*>(&params.step), sizeof(uint32_t));
        ofs.write(reinterpret_cast<const char*>(params.a.data()), params.a.size() * sizeof(float));
        ofs.write(reinterpret_cast<const char*>(params.b.data()), params.b.size() * sizeof(float));
        ofs.write(reinterpret_cast<const char*>(params.bias.data()), params.bias.size() * sizeof(float));
        ofs.flush();
        if (!ofs) return false;
    }
    std::remove(path.c_str());
    return std::rename(tmp_path.c_str(), path.c_str()) == 0;
}

void forward_sample(
    const float* x,
    const std::vector<float>& w_base,
    const AdapterParams& params,
    float* hidden_out,
    float* probs_out
) {
    for (int r = 0; r < kRank; ++r) {
        float acc = 0.0f;
        const float* a_row = &params.a[r * kFeatDim];
        for (int f = 0; f < kFeatDim; ++f) {
            acc += a_row[f] * x[f];
        }
        hidden_out[r] = acc;
    }
    float max_logit = -1e30f;
    float logits[kNumClasses];
    for (int c = 0; c < kNumClasses; ++c) {
        const float* w_row = &w_base[c * kFeatDim];
        const float* b_row = &params.b[c * kRank];
        float base_acc = 0.0f;
        for (int f = 0; f < kFeatDim; ++f) {
            base_acc += w_row[f] * x[f];
        }
        float lora_acc = 0.0f;
        for (int r = 0; r < kRank; ++r) {
            lora_acc += b_row[r] * hidden_out[r];
        }
        const float z = base_acc + kScale * lora_acc + params.bias[c];
        logits[c] = z;
        if (z > max_logit) max_logit = z;
    }
    float sum_exp = 0.0f;
    for (int c = 0; c < kNumClasses; ++c) {
        const float e = std::exp(logits[c] - max_logit);
        probs_out[c] = e;
        sum_exp += e;
    }
    const float inv_sum = 1.0f / std::max(sum_exp, 1e-12f);
    for (int c = 0; c < kNumClasses; ++c) {
        probs_out[c] *= inv_sum;
    }
}

void evaluate_split(
    const float* x_all,
    const int32_t* y_all,
    int n_samples,
    const std::vector<float>& w_base,
    const AdapterParams& params,
    float& out_loss,
    float& out_acc
) {
    if (n_samples <= 0) {
        out_loss = 0.0f;
        out_acc = 0.0f;
        return;
    }
    double loss_sum = 0.0;
    int correct = 0;
    float hidden[kRank];
    float probs[kNumClasses];
    for (int i = 0; i < n_samples; ++i) {
        const int target = std::clamp<int>(y_all[i], 0, kNumClasses - 1);
        forward_sample(&x_all[i * kFeatDim], w_base, params, hidden, probs);
        loss_sum += -std::log(std::max(probs[target], 1e-7f));
        int best_c = 0;
        for (int c = 1; c < kNumClasses; ++c) {
            if (probs[c] > probs[best_c]) best_c = c;
        }
        if (best_c == target) ++correct;
    }
    out_loss = static_cast<float>(loss_sum / static_cast<double>(n_samples));
    out_acc = static_cast<float>(correct) / static_cast<float>(n_samples);
}

void adamw_step(
    std::vector<float>& w,
    const std::vector<float>& grad,
    std::vector<float>& m,
    std::vector<float>& v,
    uint32_t step,
    float lr,
    float wd
) {
    constexpr float beta1 = 0.9f;
    constexpr float beta2 = 0.999f;
    constexpr float eps = 1e-8f;
    const float bc1 = 1.0f - std::pow(beta1, static_cast<float>(step));
    const float bc2 = 1.0f - std::pow(beta2, static_cast<float>(step));
    for (size_t i = 0; i < w.size(); ++i) {
        const float g = grad[i];
        m[i] = beta1 * m[i] + (1.0f - beta1) * g;
        v[i] = beta2 * v[i] + (1.0f - beta2) * g * g;
        const float m_hat = m[i] / bc1;
        const float v_hat = v[i] / bc2;
        w[i] = w[i] * (1.0f - lr * wd) - lr * (m_hat / (std::sqrt(v_hat) + eps));
    }
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_cognition_OriginNativeTrainer_nativeRequestAbort(
    JNIEnv*,
    jobject
) {
    g_abort_requested.store(true);
}

JNIEXPORT void JNICALL
Java_com_opendroid_ai_core_cognition_OriginNativeTrainer_nativeResetAbort(
    JNIEnv*,
    jobject
) {
    g_abort_requested.store(false);
}

JNIEXPORT jstring JNICALL
Java_com_opendroid_ai_core_cognition_OriginNativeTrainer_nativeTrainLoRaAdapter(
    JNIEnv* env,
    jobject,
    jstring ckpt_path_j,
    jfloatArray train_x_j,
    jintArray train_y_j,
    jfloatArray val_x_j,
    jintArray val_y_j,
    jint epochs,
    jfloat learning_rate,
    jfloat weight_decay,
    jboolean resume_existing
) {
    g_abort_requested.store(false);
    const char* c_path = env->GetStringUTFChars(ckpt_path_j, nullptr);
    const std::string ckpt_path = c_path ? c_path : "";
    if (c_path) env->ReleaseStringUTFChars(ckpt_path_j, c_path);

    const jsize n_train = env->GetArrayLength(train_y_j);
    const jsize n_val = val_y_j ? env->GetArrayLength(val_y_j) : 0;
    if (n_train <= 0 || env->GetArrayLength(train_x_j) < n_train * kFeatDim) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"invalid_training_dimensions\"}");
    }

    jfloat* train_x = env->GetFloatArrayElements(train_x_j, nullptr);
    jint* train_y = env->GetIntArrayElements(train_y_j, nullptr);
    jfloat* val_x = (val_x_j && n_val > 0) ? env->GetFloatArrayElements(val_x_j, nullptr) : nullptr;
    jint* val_y = (val_y_j && n_val > 0) ? env->GetIntArrayElements(val_y_j, nullptr) : nullptr;

    auto release_arrays = [&]() {
        if (train_x) env->ReleaseFloatArrayElements(train_x_j, train_x, JNI_ABORT);
        if (train_y) env->ReleaseIntArrayElements(train_y_j, train_y, JNI_ABORT);
        if (val_x) env->ReleaseFloatArrayElements(val_x_j, val_x, JNI_ABORT);
        if (val_y) env->ReleaseIntArrayElements(val_y_j, val_y, JNI_ABORT);
    };

    std::vector<float> w_base;
    fill_base_weights(w_base);

    AdapterParams params;
    if (!resume_existing || !load_ckpt(ckpt_path, params)) {
        params.init_fresh();
    }

    float initial_train_loss = 0.0f;
    float initial_train_acc = 0.0f;
    evaluate_split(train_x, train_y, n_train, w_base, params, initial_train_loss, initial_train_acc);

    float initial_val_loss = initial_train_loss;
    float initial_val_acc = initial_train_acc;
    if (val_x && val_y && n_val > 0) {
        evaluate_split(val_x, val_y, n_val, w_base, params, initial_val_loss, initial_val_acc);
    }

    std::vector<float> grad_a(kRank * kFeatDim, 0.0f);
    std::vector<float> grad_b(kNumClasses * kRank, 0.0f);
    std::vector<float> grad_bias(kNumClasses, 0.0f);
    std::vector<float> m_a(kRank * kFeatDim, 0.0f), v_a(kRank * kFeatDim, 0.0f);
    std::vector<float> m_b(kNumClasses * kRank, 0.0f), v_b(kNumClasses * kRank, 0.0f);
    std::vector<float> m_bias(kNumClasses, 0.0f), v_bias(kNumClasses, 0.0f);

    const auto t0 = std::chrono::steady_clock::now();
    int epochs_completed = 0;
    bool aborted = false;

    float hidden[kRank];
    float probs[kNumClasses];
    float d_logits[kNumClasses];
    float d_hidden[kRank];

    const int target_epochs = std::clamp<int>(epochs, 1, 200);
    const float lr = std::clamp<float>(learning_rate, 1e-5f, 0.5f);
    const float wd = std::clamp<float>(weight_decay, 0.0f, 0.1f);

    for (int ep = 0; ep < target_epochs; ++ep) {
        if (g_abort_requested.load()) {
            aborted = true;
            break;
        }
        std::fill(grad_a.begin(), grad_a.end(), 0.0f);
        std::fill(grad_b.begin(), grad_b.end(), 0.0f);
        std::fill(grad_bias.begin(), grad_bias.end(), 0.0f);

        const float inv_n = 1.0f / static_cast<float>(n_train);
        for (int i = 0; i < n_train; ++i) {
            const float* xi = &train_x[i * kFeatDim];
            const int target = std::clamp<int>(train_y[i], 0, kNumClasses - 1);
            forward_sample(xi, w_base, params, hidden, probs);

            for (int c = 0; c < kNumClasses; ++c) {
                const float g = (probs[c] - (c == target ? 1.0f : 0.0f)) * inv_n;
                d_logits[c] = g;
                grad_bias[c] += g;
            }
            for (int c = 0; c < kNumClasses; ++c) {
                float* gb_row = &grad_b[c * kRank];
                const float dl = kScale * d_logits[c];
                for (int r = 0; r < kRank; ++r) {
                    gb_row[r] += dl * hidden[r];
                }
            }
            for (int r = 0; r < kRank; ++r) {
                float dh = 0.0f;
                for (int c = 0; c < kNumClasses; ++c) {
                    dh += d_logits[c] * params.b[c * kRank + r];
                }
                d_hidden[r] = kScale * dh;
            }
            for (int r = 0; r < kRank; ++r) {
                float* ga_row = &grad_a[r * kFeatDim];
                const float dh = d_hidden[r];
                for (int f = 0; f < kFeatDim; ++f) {
                    ga_row[f] += dh * xi[f];
                }
            }
        }

        params.step += 1;
        adamw_step(params.a, grad_a, m_a, v_a, params.step, lr, wd);
        adamw_step(params.b, grad_b, m_b, v_b, params.step, lr, wd);
        adamw_step(params.bias, grad_bias, m_bias, v_bias, params.step, lr, 0.0f);
        epochs_completed += 1;
    }

    float final_train_loss = 0.0f;
    float final_train_acc = 0.0f;
    evaluate_split(train_x, train_y, n_train, w_base, params, final_train_loss, final_train_acc);

    float final_val_loss = final_train_loss;
    float final_val_acc = final_train_acc;
    if (val_x && val_y && n_val > 0) {
        evaluate_split(val_x, val_y, n_val, w_base, params, final_val_loss, final_val_acc);
    }

    const bool saved = !ckpt_path.empty() && save_ckpt(ckpt_path, params);
    const auto elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0
    ).count();

    release_arrays();

    std::ostringstream oss;
    oss << "{"
        << "\"ok\":" << (saved ? "true" : "false") << ","
        << "\"aborted\":" << (aborted ? "true" : "false") << ","
        << "\"epochsCompleted\":" << epochs_completed << ","
        << "\"totalSteps\":" << params.step << ","
        << "\"trainableParams\":" << (kRank * kFeatDim + kNumClasses * kRank + kNumClasses) << ","
        << "\"initialLoss\":" << initial_train_loss << ","
        << "\"finalLoss\":" << final_train_loss << ","
        << "\"initialValLoss\":" << initial_val_loss << ","
        << "\"finalValLoss\":" << final_val_loss << ","
        << "\"initialTrainAcc\":" << initial_train_acc << ","
        << "\"finalTrainAcc\":" << final_train_acc << ","
        << "\"initialValAcc\":" << initial_val_acc << ","
        << "\"finalValAcc\":" << final_val_acc << ","
        << "\"elapsedMs\":" << elapsed_ms
        << "}";
    LOGI("OriginTrain: %s", oss.str().c_str());
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jfloatArray JNICALL
Java_com_opendroid_ai_core_cognition_OriginNativeTrainer_nativeScoreFeatures(
    JNIEnv* env,
    jobject,
    jstring ckpt_path_j,
    jfloatArray feat_j
) {
    const jfloatArray out = env->NewFloatArray(kNumClasses);
    if (!out || env->GetArrayLength(feat_j) < kFeatDim) return out;

    const char* c_path = env->GetStringUTFChars(ckpt_path_j, nullptr);
    const std::string ckpt_path = c_path ? c_path : "";
    if (c_path) env->ReleaseStringUTFChars(ckpt_path_j, c_path);

    std::vector<float> w_base;
    fill_base_weights(w_base);
    AdapterParams params;
    if (!load_ckpt(ckpt_path, params)) {
        params.init_fresh();
    }

    jfloat* feat = env->GetFloatArrayElements(feat_j, nullptr);
    float hidden[kRank];
    float probs[kNumClasses];
    forward_sample(feat, w_base, params, hidden, probs);
    env->ReleaseFloatArrayElements(feat_j, feat, JNI_ABORT);

    env->SetFloatArrayRegion(out, 0, kNumClasses, probs);
    return out;
}

} // extern "C"
