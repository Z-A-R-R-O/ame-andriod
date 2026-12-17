package com.opendroid.ai.core.cognition

import java.io.File

/**
 * Formal 4-system separation of learning in SINGULARITY II — NEURALIS (Section 05).
 */
enum class LearningSubsystem(
    val title: String,
    val immediateEffect: Boolean,
    val persistenceMechanism: String,
    val optInRequired: Boolean
) {
    MEMORY(
        title = "Memory Learning",
        immediateEffect = true,
        persistenceMechanism = "MNEMOSYNE ULTRA Room + FTS4/hybrid index (confirmed facts, preferences, temporal validity).",
        optInRequired = false
    ),
    BEHAVIORAL(
        title = "Behavioral Learning",
        immediateEffect = true,
        persistenceMechanism = "DataStore LLMConfig / BloomUltra / PrismModelHub overrides (voice corrections, tone, role preferences).",
        optInRequired = false
    ),
    PROCEDURAL(
        title = "Procedural Learning",
        immediateEffect = true,
        persistenceMechanism = "ProceduralMemory / Macro & Routine definitions (reusable verified action sequences).",
        optInRequired = false
    ),
    NEURAL(
        title = "Neural Learning (ORIGIN LEARN)",
        immediateEffect = false,
        persistenceMechanism = "Versioned SHA-256 binary LoRA checkpoints (.ckpt via libame_origin_train_jni.so) + external LiteRT LoraConfig path.",
        optInRequired = true
    )
}

/**
 * Exact, auditable description of what ORIGIN LEARN trains natively on-device (Section 03 & 04).
 */
object OriginNeuralAuditSpec {
    const val TRAINED_COMPONENT = "Auxiliary rank-8 LoRA linear classification & style-conditioning head (W = W_base + 2.0 * (B @ A) + bias)"
    const val NATIVE_LIBRARY = "libame_origin_train_jni.so (ame_origin_train_jni.cpp, ARMv8.2-A -O3 NEON)"
    const val INPUT_DIM = OriginNativeTrainer.FEATURE_DIM // 64
    const val LORA_RANK = OriginNativeTrainer.LORA_RANK     // 8
    const val OUTPUT_DIM = OriginNativeTrainer.NUM_CLASSES  // 16 OriginTrainingClass targets
    const val TRAINABLE_FP32_PARAMS = 656                   // (8*64) + (16*8) + 16
    const val OPTIMIZER_AND_OBJECTIVE = "AdamW (beta1=0.9, beta2=0.999, wd=1e-4) minimizing softmax cross-entropy + L2 decay"
    const val FULL_LLM_TRAINING_SUPPORTED_ON_DEVICE = false
    const val EXTERNAL_TRANSFORMER_LORA_INFERENCE_SUPPORTED = true

    /**
     * Resolves an optional externally trained LiteRT transformer LoRA file (`.tflite` or `.bin`
     * placed under `files/origin_adapters/transformer`) supported read-only via
     * `com.google.ai.edge.litertlm.LoraConfig`.
     */
    fun findExternalTransformerLoraPath(filesDir: File): String? {
        val dir = File(filesDir, "origin_adapters/transformer")
        if (!dir.exists() || !dir.isDirectory) return null
        return dir.listFiles()
            ?.firstOrNull { f ->
                f.isFile && f.length() > 0L && (f.name.endsWith(".tflite") || f.name.endsWith(".bin") || f.name.endsWith(".lora"))
            }
            ?.absolutePath
    }
}
