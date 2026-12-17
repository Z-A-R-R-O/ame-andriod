package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor

/**
 * Privacy classification for an execution provider/model pair (PRISM foundation).
 */
enum class PrivacyTier {
    LOCAL_PRIVATE,
    SELF_HOSTED,
    CLOUD_MANAGED
}

/**
 * Explicit capability contract for any AI provider + model pairing.
 * Never overclaims unsupported features or silent network/cost side effects.
 */
data class ModelCapabilities(
    val providerName: String,
    val modelId: String,
    val supportsTextGeneration: Boolean,
    val supportsStreaming: Boolean,
    val supportsToolCalling: Boolean,
    val supportsStructuredOutput: Boolean,
    val supportsVision: Boolean,
    val supportsConfigurableReasoning: Boolean,
    val maxContextTokens: Int,
    val runsLocally: Boolean,
    val requiresNetwork: Boolean,
    val supportsCancellation: Boolean,
    val privacyTier: PrivacyTier,
    val isPaidOrMetered: Boolean
)

data class CapabilityGateResult(
    val allowed: Boolean,
    val reason: String? = null
)

/**
 * Resolves honest runtime capabilities across all cloud and on-device providers in [ProviderCatalog].
 */
object PrismCapabilityResolver {

    fun resolveCapabilities(
        config: LLMConfig,
        providerOverride: String? = null,
        modelOverride: String? = null
    ): ModelCapabilities {
        val canonicalProvider = ProviderCatalog.canonicalName(providerOverride ?: config.activeProvider)
        val modelId = modelOverride?.takeIf { it.isNotBlank() }
            ?: if (ProviderCatalog.isKnown(canonicalProvider)) config.selectedModelFor(canonicalProvider) else ""
        val lowerModel = modelId.lowercase()

        if (!ProviderCatalog.isKnown(canonicalProvider)) {
            return ModelCapabilities(
                providerName = canonicalProvider,
                modelId = modelId,
                supportsTextGeneration = false,
                supportsStreaming = false,
                supportsToolCalling = false,
                supportsStructuredOutput = false,
                supportsVision = false,
                supportsConfigurableReasoning = false,
                maxContextTokens = 0,
                runsLocally = false,
                requiresNetwork = true,
                supportsCancellation = true,
                privacyTier = PrivacyTier.CLOUD_MANAGED,
                isPaidOrMetered = false
            )
        }

        val isGeminiNano = canonicalProvider == "Google Gemini" && lowerModel == "gemini-nano"
        val isOnDevice = ProviderCatalog.isOnDevice(canonicalProvider) || isGeminiNano
        val isSelfHosted = canonicalProvider == "Ollama" || canonicalProvider == "Custom OpenAI Compatible"

        val contextTokens = when {
            isGeminiNano -> 1280
            ProviderCatalog.isOnDevice(canonicalProvider) -> OnDeviceModelRegistry.contextWindowFor(modelId)
            canonicalProvider == "Google Gemini" -> 1_000_000
            canonicalProvider == "Anthropic Claude" -> 200_000
            canonicalProvider == "OpenAI" || canonicalProvider == "OpenRouter" -> 128_000
            canonicalProvider == "DeepSeek" || canonicalProvider == "Mistral AI" -> 128_000
            canonicalProvider == "Groq" -> 32_768
            else -> 32_768
        }

        val supportsReasoningConfig = when {
            canonicalProvider == "Google Gemini" && lowerModel.startsWith("gemini-2.5") -> true
            canonicalProvider == "OpenAI" && (lowerModel.startsWith("o1") || lowerModel.startsWith("o3") || lowerModel.startsWith("o4")) -> true
            canonicalProvider == "Anthropic Claude" && (lowerModel.contains("sonnet-4") || lowerModel.contains("opus-4") || lowerModel.contains("3-7")) -> true
            canonicalProvider == "DeepSeek" && lowerModel.contains("reasoner") -> true
            else -> false
        }

        val supportsVision = when {
            isOnDevice -> false
            canonicalProvider == "Google Gemini" -> true
            canonicalProvider == "OpenAI" -> lowerModel.contains("gpt-4o") || lowerModel.contains("gpt-4") || lowerModel.contains("vision")
            canonicalProvider == "Anthropic Claude" -> true
            else -> false
        }

        val privacyTier = when {
            isOnDevice -> PrivacyTier.LOCAL_PRIVATE
            isSelfHosted -> PrivacyTier.SELF_HOSTED
            else -> PrivacyTier.CLOUD_MANAGED
        }

        val isPaid = !isOnDevice && !isSelfHosted

        return ModelCapabilities(
            providerName = canonicalProvider,
            modelId = modelId,
            supportsTextGeneration = true,
            supportsStreaming = canonicalProvider != "Unknown" && !isGeminiNano,
            supportsToolCalling = true,
            supportsStructuredOutput = !isGeminiNano,
            supportsVision = supportsVision,
            supportsConfigurableReasoning = supportsReasoningConfig,
            maxContextTokens = contextTokens,
            runsLocally = isOnDevice,
            requiresNetwork = !isOnDevice,
            supportsCancellation = true,
            privacyTier = privacyTier,
            isPaidOrMetered = isPaid
        )
    }

    /**
     * Maps requested [AiResponseProfile] to a provider-supported `thinkingBudget`, returning `null`
     * when the active model does not expose configurable reasoning parameters.
     */
    fun resolveThinkingBudget(
        profile: AiResponseProfile,
        capabilities: ModelCapabilities
    ): Int? {
        if (!capabilities.supportsConfigurableReasoning) return null
        return profile.thinkingBudget
    }

    fun canServeRequest(
        capabilities: ModelCapabilities,
        privacyRequirement: PrivacyRequirement,
        isNetworkConnected: Boolean,
        allowPaidCloud: Boolean = true
    ): CapabilityGateResult {
        if (!capabilities.supportsTextGeneration) {
            return CapabilityGateResult(false, "Selected provider '${capabilities.providerName}' is unrecognized.")
        }
        if ((privacyRequirement == PrivacyRequirement.LOCAL_ONLY_REQUIRED || privacyRequirement == PrivacyRequirement.OFFLINE_NO_CLOUD) &&
            !capabilities.runsLocally
        ) {
            return CapabilityGateResult(
                allowed = false,
                reason = "Local-only / offline privacy requirement blocks external provider '${capabilities.providerName}'."
            )
        }
        if (capabilities.requiresNetwork && !isNetworkConnected) {
            return CapabilityGateResult(
                allowed = false,
                reason = "Network is offline and active provider '${capabilities.providerName}' requires connectivity."
            )
        }
        if (capabilities.isPaidOrMetered && !allowPaidCloud) {
            return CapabilityGateResult(
                allowed = false,
                reason = "Paid or metered cloud provider '${capabilities.providerName}' is disabled by preference."
            )
        }
        return CapabilityGateResult(allowed = true)
    }
}
