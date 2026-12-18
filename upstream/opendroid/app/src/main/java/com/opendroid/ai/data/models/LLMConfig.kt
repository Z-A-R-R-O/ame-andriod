package com.opendroid.ai.data.models

import android.util.Log
import kotlinx.serialization.Serializable
import com.opendroid.ai.core.llm.AIModel
import com.opendroid.ai.core.llm.ClaudeModelCatalog
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.OnDeviceLatencyProfile
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.core.voice.SpeechRecognitionOptions
import com.opendroid.ai.core.voice.SpeechRecognitionQualityProfile
import com.opendroid.ai.core.voice.VoiceOutputProvider
import com.opendroid.ai.core.voice.KokoroBackendMode
import com.opendroid.ai.core.voice.LearnedSpeechCorrection
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.PersonalDictionaryEntry
import com.opendroid.ai.core.voice.ResonanceIdentityCatalog
import com.opendroid.ai.core.voice.ResponseModalityPolicy
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity

private const val TAG = "LLMConfig"

// android.util.Log is unavailable in plain-JVM unit tests; the warning is
// best-effort signal, never worth failing model resolution over.
private fun warnCoercion() = runCatching {
    Log.w(TAG, "Unresolvable Claude model selection; coercing to ${ClaudeModelCatalog.defaultModelId}.")
}

@Serializable
enum class AiResponseProfile(
    val label: String,
    val summary: String,
    val historyLimit: Int,
    val maxOutputTokens: Int,
    val thinkingBudget: Int?
) {
    INSTANT(
        label = "Instant",
        summary = "Lowest latency for everyday voice conversation (~1-2.5s target); zero-thinking direct streaming.",
        historyLimit = 4,
        maxOutputTokens = 320,
        thinkingBudget = 0
    ),
    ADAPTIVE(
        label = "Adaptive",
        summary = "Balanced reasoning and streaming speed with standard 8-turn context.",
        historyLimit = 8,
        maxOutputTokens = 550,
        thinkingBudget = null
    ),
    DEEP(
        label = "Deep",
        summary = "Extended 12-turn context and full reasoning budget for complex answers.",
        historyLimit = 12,
        maxOutputTokens = 1200,
        thinkingBudget = null
    )
}

@Serializable
data class LLMConfig(
    val activeProvider: String = "Google Gemini",
    // Read from the catalog rather than repeated here, so one seed cannot drift
    // from the other. It is replaced by the provider's live list on first fetch.
    val activeModel: String = ProviderCatalog.defaultModel("Google Gemini"),
    /**
     * Provider/model pairs. `null` means the setting predates this field and is
     * resolved lazily from [activeProvider]/[activeModel] without an upgrade
     * write. An explicit empty map is a valid migrated value.
     */
    val selectedModels: Map<String, String>? = null,
    val apiKeys: Map<String, String> = emptyMap(), // Provider -> API Key
    val customEndpoints: Map<String, String> = emptyMap(), // Provider -> URL
    // Off by default: LLM-generated plans must be confirmed by the user before
    // executing device actions (calls, messages, settings changes).
    val autoConfirmPlans: Boolean = false,
    // Auto mode (see docs: upstream issue 18 spec). null = never set; resolvedAutoMode()
    // migrates the legacy autoConfirmPlans flag (true behaved like YOLO).
    val autoMode: AutoMode? = null,
    // Action name -> grant timestamp (epoch millis; 0L = seeded default).
    // null = never seeded; effectiveGrantedActions() falls back to defaults.
    // An explicit empty map means "user revoked everything" and stays empty.
    val grantedActions: Map<String, Long>? = null,
    val latencyBenchmarks: Map<String, Long> = emptyMap(), // Provider -> latency Ms
    /** Per-device, per-model-tier local planning measurements. */
    val onDeviceLatencyProfiles: Map<String, OnDeviceLatencyProfile> = emptyMap(),
    /** Provider names explicitly allowed as planning fallbacks; empty means none. */
    val fallbackProviders: List<String> = emptyList(),
    val elevenLabsApiKey: String = "",
    val elevenLabsVoiceId: String = "",
    val ollamaUrl: String = "",
    // Read via resolvedOllamaTimeoutSeconds(); a cold local model load routinely
    // outlasts the shared client's 15-second limit.
    val ollamaTimeoutSeconds: Int = OllamaTimeout.DEFAULT_SECONDS,
    val copilotUrl: String = "",
    val multiAgentModeEnabled: Boolean = false,
    val wakeCooldownMs: Long = WakeEngineConfig.DEFAULT_COOLDOWN_MS,
    val showFloatingButton: Boolean = true,
    val wakePhraseMode: WakePhraseMode = WakePhraseMode.BOTH,
    val wakePronunciation: WakePronunciation = WakePronunciation.AH_MEH,
    val wakeCustomPhonemes: String = "",
    val wakeSensitivity: WakeSensitivity = WakeSensitivity.BALANCED,
    val playWakeGreeting: Boolean = false,
    val aoraIsolatedSentinel: Boolean = true,
    val aoraAllowScreenOffStandby: Boolean = false,
    val aoraTempSuspended: Boolean = false,
    val aoraAdaptiveEchoEnabled: Boolean = true,
    val aoraSpeakerGuardEnabled: Boolean = false,
    val ownerVoiceProfile: com.opendroid.ai.core.aora.OwnerVoiceProfile = com.opendroid.ai.core.aora.OwnerVoiceProfile(),
    val aoraEdgeConfig: com.opendroid.ai.core.aora.AoraEdgeConfig = com.opendroid.ai.core.aora.AoraEdgeConfig(),
    val speechProviderMode: SpeechProviderMode = SpeechProviderMode.AUTO,
    val speechLanguageCode: String = "",
    val speechModelId: SpeechModelId = SpeechModelId.WHISPER_BASE_INT8,
    val speechQualityProfile: SpeechRecognitionQualityProfile = SpeechRecognitionQualityProfile.BALANCED,
    val speechCustomVocabulary: List<String> = listOf("Ameila", "AME", "Ame", "Zarro"),
    val personalDictionary: List<PersonalDictionaryEntry>? = null,
    val learnedSpeechCorrections: List<LearnedSpeechCorrection> = emptyList(),
    val speechCorrectionLearningEnabled: Boolean = true,
    val voiceInputSourceMode: VoiceInputSourceMode = VoiceInputSourceMode.AUTO,
    val personalityProfile: PersonalityProfileConfig = PersonalityProfileConfig(),
    val enableNeuralNoiseSuppression: Boolean = true,
    val enableIntelligentSpeechRouting: Boolean = true,
    val continuousConversationEnabled: Boolean = false,
    val aiResponseProfile: AiResponseProfile = AiResponseProfile.INSTANT,
    val allowCloudSpeechFallback: Boolean = false,
    val cloudSpeechEndpoint: String = SpeechRecognitionOptions.DEFAULT_CLOUD_ENDPOINT,
    val cloudSpeechModel: String = SpeechRecognitionOptions.DEFAULT_CLOUD_MODEL,
    val cloudSpeechProviderKeyName: String = "OpenAI",
    val voiceOutputProvider: VoiceOutputProvider = VoiceOutputProvider.AUTO,
    val responseModalityPolicy: ResponseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
    val voiceOutputMuted: Boolean = false,
    val kokoroBackendMode: KokoroBackendMode = KokoroBackendMode.AUTO,
    val voiceProfileId: String = com.opendroid.ai.core.voice.KokoroVoiceProfile.DEFAULT.id,
    val omniVoiceIdentityId: String = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
    val angelicIdentityMigrated: Boolean = false,
    val omniVoiceGenerationMode: OmniVoiceGenerationMode = OmniVoiceGenerationMode.AUTO,
    val omniVoiceThermalAutoAdapt: Boolean = true,
    val omniVoicePredictivePrewarm: Boolean = true,
    val ttsSpeechRate: Float = com.opendroid.ai.core.voice.KokoroModelSpec.DEFAULT_SPEED,
    val ttsSpeechPitch: Float = 1.02f,
    val ttsPreferredVoiceName: String = "",
    val isDarkMode: Boolean = true,
    val lastModelFetch: Map<String, Long> = emptyMap(), // Provider -> last fetch timestamp
    val modelCache: Map<String, List<AIModel>> = emptyMap(), // Provider -> cached AIModels list
    val modelExecutionMode: com.opendroid.ai.core.cognition.ModelExecutionMode =
        com.opendroid.ai.core.cognition.ModelExecutionMode.SMART_AUTO,
    val providerConnections: List<com.opendroid.ai.core.cognition.ProviderConnectionSpec> = emptyList(),
    val roleModelOverrides: Map<com.opendroid.ai.core.cognition.ProviderRole, String> = emptyMap(),
    val budgetGuardConfig: com.opendroid.ai.core.cognition.BudgetGuardConfig =
        com.opendroid.ai.core.cognition.BudgetGuardConfig(),
    val preferredOriginModelId: String = "gemma-4-e2b-it-litert",
    val originGemma4Migrated: Boolean = false,
    val explicitOriginModelLock: Boolean = false,
    val originDatasetOptIn: Boolean = false,
    val originMaxDatasetItems: Int = 500,
    val activeOriginAdapterId: String? = null,
    val rememberedLaunchActions: Map<String, Long> = emptyMap()
)

fun LLMConfig.toWakeEngineConfig(): WakeEngineConfig = WakeEngineConfig(
    phraseMode = wakePhraseMode,
    pronunciation = wakePronunciation,
    customPhonemes = wakeCustomPhonemes,
    sensitivity = wakeSensitivity,
    cooldownMs = wakeCooldownMs.coerceIn(500L, 10_000L),
    preRollDurationMs = 1_400L
)

fun LLMConfig.resolvedPersonalDictionary(): List<PersonalDictionaryEntry> =
    PersonalDictionaryDefaults.resolveEntries(personalDictionary)

fun LLMConfig.toSpeechRecognitionOptions(isNetworkConnected: Boolean = true): SpeechRecognitionOptions =
    SpeechRecognitionOptions(
        mode = speechProviderMode,
        languageCode = speechLanguageCode,
        selectedModelId = speechModelId,
        qualityProfile = speechQualityProfile,
        customVocabulary = speechCustomVocabulary,
        personalDictionary = resolvedPersonalDictionary(),
        learnedCorrections = if (speechCorrectionLearningEnabled) learnedSpeechCorrections else emptyList(),
        voiceInputSourceMode = voiceInputSourceMode,
        enableNeuralNoiseSuppression = enableNeuralNoiseSuppression,
        enableIntelligentSpeechRouting = enableIntelligentSpeechRouting,
        allowCloudFallback = allowCloudSpeechFallback,
        cloudEndpointUrl = cloudSpeechEndpoint.ifBlank { SpeechRecognitionOptions.DEFAULT_CLOUD_ENDPOINT },
        cloudModel = cloudSpeechModel.ifBlank { SpeechRecognitionOptions.DEFAULT_CLOUD_MODEL },
        cloudApiKey = apiKeys[cloudSpeechProviderKeyName].orEmpty(),
        isNetworkConnected = isNetworkConnected
    )

/** Bounds for the user-set Ollama read/write timeout, in seconds. */
object OllamaTimeout {
    const val DEFAULT_SECONDS = 120
    const val MIN_SECONDS = 15
    const val MAX_SECONDS = 600

    fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
}

fun LLMConfig.resolvedOllamaTimeoutSeconds(): Int = OllamaTimeout.clamp(ollamaTimeoutSeconds)

fun LLMConfig.resolvedAutoMode(): AutoMode =
    autoMode ?: if (autoConfirmPlans) AutoMode.YOLO else AutoMode.OFF

fun LLMConfig.effectiveGrantedActions(): Map<String, Long> =
    grantedActions ?: AutoMode.DEFAULT_GRANTS.associateWith { 0L }

data class ApprovalSettings(
    val mode: AutoMode,
    val grantedActions: Set<String>
)

fun LLMConfig.approvalSettings(): ApprovalSettings = ApprovalSettings(
    mode = resolvedAutoMode(),
    grantedActions = effectiveGrantedActions().keys
)

fun LLMConfig.isScopedLaunchRemembered(scopedKey: String?): Boolean {
    val clean = scopedKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return rememberedLaunchActions.keys.any { it.lowercase() == clean } ||
        (resolvedAutoMode() == AutoMode.AUTO &&
            clean.substringBefore(':').uppercase() in effectiveGrantedActions().keys)
}

/**
 * Resolves a Claude model ID for outbound use without coercing to the default.
 *
 * Order: catalog (current IDs + legacy aliases), then any ID Anthropic returned
 * via `/v1/models` in [modelCache] this session. Returns `null` when neither
 * trusts the selection — callers then decide whether to warn and fall back.
 */
fun LLMConfig.resolveClaudeModelOrNull(selected: String): String? {
    ClaudeModelCatalog.resolve(selected)?.let { return it }
    val trimmed = selected.trim()
    if (trimmed.isEmpty()) return null
    val provider = ProviderCatalog.canonicalName("Anthropic Claude")
    val trusted = modelCache[provider].orEmpty()
    return if (trusted.any { it.id == trimmed }) trimmed else null
}

/** Like [resolveClaudeModelOrNull], coercing untrusted IDs to the catalog default. */
fun LLMConfig.resolveClaudeModelId(selected: String): String =
    resolveClaudeModelOrNull(selected) ?: run {
        warnCoercion()
        ClaudeModelCatalog.defaultModelId
    }

fun LLMConfig.selectedModelFor(providerName: String): String {
    val provider = ProviderCatalog.canonicalName(providerName)
    val migratedPairs = selectedModels
        ?.entries
        ?.associate { (key, value) -> ProviderCatalog.canonicalName(key) to value }
    val legacySelection = activeModel.takeIf {
        ProviderCatalog.canonicalName(activeProvider) == provider && it.isNotBlank()
    }
    val selected = migratedPairs?.get(provider)?.takeIf(String::isNotBlank)
        ?: (if (selectedModels == null) legacySelection else null)
        ?: ProviderCatalog.defaultModel(provider)

    return if (provider == "Anthropic Claude") {
        resolveClaudeModelId(selected)
    } else {
        selected.trim()
    }
}

fun LLMConfig.withSelectedModel(providerName: String, model: String): LLMConfig {
    val provider = ProviderCatalog.canonicalName(providerName)
    require(ProviderCatalog.isKnown(provider)) { "Unknown LLM provider." }
    val safeModel = if (provider == "Anthropic Claude") {
        resolveClaudeModelId(model)
    } else {
        model.trim().ifBlank { ProviderCatalog.defaultModel(provider) }
    }
    val pairs = buildMap {
        selectedModels?.forEach { (key, value) ->
            put(ProviderCatalog.canonicalName(key), value)
        }
        if (selectedModels == null && activeModel.isNotBlank()) {
            put(ProviderCatalog.canonicalName(activeProvider), activeModel)
        }
        put(provider, safeModel)
    }
    return copy(
        activeModel = if (ProviderCatalog.canonicalName(activeProvider) == provider) safeModel else activeModel,
        selectedModels = pairs
    )
}

fun LLMConfig.withActiveProvider(providerName: String): LLMConfig {
    val provider = ProviderCatalog.canonicalName(providerName)
    require(ProviderCatalog.isKnown(provider)) { "Unknown LLM provider." }
    return copy(
        activeProvider = provider,
        activeModel = selectedModelFor(provider)
    )
}
