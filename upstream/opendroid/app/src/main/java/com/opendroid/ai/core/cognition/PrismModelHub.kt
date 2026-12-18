package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import kotlinx.serialization.Serializable

@Serializable
enum class ModelExecutionMode(val label: String, val description: String) {
    MANUAL("Manual", "Use only the explicitly selected primary provider and model."),
    LOCAL("Local", "Run locally on-device using Gemma 4 E2B by default with lightweight Qwen fallback."),
    SMART_AUTO("Smart Auto", "Gemma-first intelligent routing: fast local Gemma for everyday/emotional turns, cloud reasoning when required."),
    HYBRID("Hybrid", "Combine fast on-device ORIGIN understanding/drafting with cloud enrichment when online and permitted."),
    PARALLEL("Parallel", "Execute independent specialist tasks concurrently across connections within budget limits."),
    COUNCIL("Council", "Run multiple diverse models independently and synthesize by evidence consistency without tool side-effects."),
    RACE("Race", "Query top candidates concurrently; accept the first valid, non-empty response and cancel slower runs."),
    DEEP("Deep", "Advanced deep reasoning profile using stronger reasoning models and expanded token/thinking budgets."),
    LOCAL_ONLY("Offline", "Strict offline privacy mode using on-device ORIGIN / LiteRT-LM / AI Core only."),
    FAILOVER("Failover", "Try primary first and automatically fail over along ordered allowed backup connections.")
}

@Serializable
enum class ProviderRole(val label: String) {
    CHAT("Everyday Chat"),
    FAST_VOICE("Fast Voice"),
    PLANNER("Device Planner"),
    CRITIC("Safety Critic"),
    LOCAL_FALLBACK("Offline ORIGIN"),
    CODE("Code & Tech"),
    RESEARCH("Research & Synthesis"),
    MULTIMODAL("Vision & Media"),
    TRAINING("Local Training")
}

@Serializable
data class ProviderConnectionSpec(
    val id: String,
    val displayName: String,
    val providerName: String,
    val endpointUrl: String = "",
    /** Logical reference (e.g. "keystore:Google Gemini" or "none"); never embeds raw secrets. */
    val credentialRef: String = "none",
    val enabled: Boolean = true,
    val supportedModels: List<String> = emptyList(),
    val defaultModelId: String = "",
    val privacyTier: PrivacyTier = PrivacyTier.CLOUD_MANAGED,
    val preferredRoles: List<ProviderRole> = emptyList(),
    val estimatedLatencyMs: Long = 0L,
    val healthy: Boolean = true,
    val estimatedCostPerTurnUsd: Double = 0.0
) {
    val isLocalPrivate: Boolean
        get() = privacyTier == PrivacyTier.LOCAL_PRIVATE
}

@Serializable
data class BudgetGuardConfig(
    val maxCallsPerTurn: Int = 3,
    val maxDailyEstimatedCostUsd: Double = 1.50,
    val spentTodayEstimatedUsd: Double = 0.0,
    val preferLocalForRoutineVoice: Boolean = true
)

/**
 * PRISM FOUNDATION — Centralized Multi-Provider Connection Registry & Role Router.
 */
object PrismModelHub {

    /**
     * Synthesizes a complete runtime connection catalog by combining persisted custom/edited specs
     * with live state derived from [LLMConfig] (API key availability, Ollama URL, latency telemetry,
     * and ORIGIN local LiteRT-LM availability).
     */
    fun buildCatalog(
        config: LLMConfig,
        originLocalDownloaded: Boolean = false
    ): List<ProviderConnectionSpec> {
        val persistedById = config.providerConnections.associateBy { it.id }

        val discovered = ProviderCatalog.providers
            .distinctBy { it.canonicalName }
            .map { info ->
            val canonical = info.canonicalName
            val id = canonicalId(canonical)
            val existing = persistedById[id]
            val caps = PrismCapabilityResolver.resolveCapabilities(config, providerOverride = canonical)
            val hasCredential = !ProviderCatalog.requiresApiKey(canonical) ||
                config.apiKeys[canonical].orEmpty().isNotBlank()
            val endpoint = when (canonical) {
                "Ollama" -> config.ollamaUrl.trim()
                "Copilot API" -> config.copilotUrl.trim()
                "Custom OpenAI Compatible" -> config.customEndpoints[canonical].orEmpty().trim()
                else -> config.customEndpoints[canonical].orEmpty().trim()
            }
            val endpointReady = canonical !in setOf("Custom OpenAI Compatible", "Copilot API", "Ollama") ||
                endpoint.isNotBlank()
            val models = when {
                existing?.supportedModels?.isNotEmpty() == true -> existing.supportedModels
                canonical == "LiteRT-LM (On-device)" -> OnDeviceModelRegistry.liteRTOnly.map { it.id }
                else -> config.modelCache[canonical]?.map { it.id }.orEmpty()
                    .ifEmpty { listOf(config.selectedModelFor(canonical)) }
            }
            val selectedModel = existing?.defaultModelId?.takeIf { it.isNotBlank() }
                ?: config.selectedModelFor(canonical)

            val roles = existing?.preferredRoles?.takeIf { it.isNotEmpty() } ?: defaultRolesFor(canonical, caps)
            val latency = existing?.estimatedLatencyMs?.takeIf { it > 0L }
                ?: config.latencyBenchmarks[canonical]
                ?: if (caps.runsLocally) 650L else 1200L

            val costPerTurn = existing?.estimatedCostPerTurnUsd ?: when {
                caps.runsLocally || caps.privacyTier == PrivacyTier.SELF_HOSTED -> 0.0
                canonical == "Groq" || canonical == "Google Gemini" -> 0.0005
                else -> 0.0025
            }

            ProviderConnectionSpec(
                id = id,
                displayName = existing?.displayName?.ifBlank { info.displayName } ?: info.displayName,
                providerName = canonical,
                endpointUrl = existing?.endpointUrl?.ifBlank { endpoint } ?: endpoint,
                credentialRef = if (ProviderCatalog.requiresApiKey(canonical)) "keystore:$canonical" else "none",
                enabled = existing?.enabled ?: true,
                supportedModels = models,
                defaultModelId = selectedModel,
                privacyTier = caps.privacyTier,
                preferredRoles = roles,
                estimatedLatencyMs = latency,
                healthy = if (canonical == "LiteRT-LM (On-device)") originLocalDownloaded || existing?.healthy == true
                else (hasCredential && endpointReady),
                estimatedCostPerTurnUsd = costPerTurn
            )
        }

        // Preserve any extra user-defined custom connections added via Model Hub
        val knownIds = discovered.mapTo(HashSet()) { it.id }
        val customExtras = config.providerConnections.filter { it.id !in knownIds }
        return discovered + customExtras
    }

    fun selectCandidatesForTurn(
        config: LLMConfig,
        category: CognitiveCategory,
        privacyRequirement: PrivacyRequirement,
        isNetworkConnected: Boolean,
        catalog: List<ProviderConnectionSpec> = buildCatalog(config)
    ): List<ProviderConnectionSpec> {
        val activeCanonical = ProviderCatalog.canonicalName(config.activeProvider)
        val allowCloud = privacyRequirement == PrivacyRequirement.STANDARD &&
            config.modelExecutionMode != ModelExecutionMode.LOCAL_ONLY &&
            config.modelExecutionMode != ModelExecutionMode.LOCAL &&
            isNetworkConnected

        val eligible = catalog.filter { spec ->
            spec.enabled && spec.healthy && (spec.isLocalPrivate || (spec.privacyTier == PrivacyTier.SELF_HOSTED && isNetworkConnected && config.modelExecutionMode != ModelExecutionMode.LOCAL_ONLY && config.modelExecutionMode != ModelExecutionMode.LOCAL) || allowCloud)
        }

        val budgetMax = config.budgetGuardConfig.maxCallsPerTurn.coerceIn(1, 5)

        return when (config.modelExecutionMode) {
            ModelExecutionMode.MANUAL -> {
                listOfNotNull(
                    eligible.firstOrNull { it.providerName == activeCanonical }
                        ?: catalog.firstOrNull { it.providerName == activeCanonical }
                )
            }
            ModelExecutionMode.LOCAL,
            ModelExecutionMode.LOCAL_ONLY -> {
                eligible.filter { it.isLocalPrivate }
                    .ifEmpty { catalog.filter { it.providerName == "LiteRT-LM (On-device)" || it.providerName == "On-Device AI" } }
                    .sortedWith(
                        compareByDescending<ProviderConnectionSpec> { it.providerName == "LiteRT-LM (On-device)" && it.healthy }
                            .thenByDescending { it.providerName == activeCanonical }
                    )
                    .take(budgetMax)
            }
            ModelExecutionMode.SMART_AUTO -> {
                val desiredRole = when (category) {
                    CognitiveCategory.CASUAL_CONVERSATION -> ProviderRole.FAST_VOICE
                    CognitiveCategory.PLANNING -> ProviderRole.PLANNER
                    CognitiveCategory.SENSITIVE_ACTION -> ProviderRole.CRITIC
                    else -> ProviderRole.CHAT
                }
                val roleOverrideId = config.roleModelOverrides[desiredRole]
                val overrideSpec = roleOverrideId?.let { id ->
                    eligible.firstOrNull { it.id == id || it.providerName == id }
                }
                val gemmaFirstPreferred = category == CognitiveCategory.CASUAL_CONVERSATION ||
                    category == CognitiveCategory.EMOTIONAL_CONVERSATION ||
                    category == CognitiveCategory.MEMORY_RECALL ||
                    config.budgetGuardConfig.preferLocalForRoutineVoice
                val gemmaCandidate = if (gemmaFirstPreferred) {
                    eligible.firstOrNull { it.providerName == "LiteRT-LM (On-device)" && it.healthy }
                        ?: eligible.firstOrNull { it.isLocalPrivate && it.healthy }
                } else null
                val primary = overrideSpec
                    ?: gemmaCandidate
                    ?: eligible.firstOrNull { desiredRole in it.preferredRoles }
                    ?: eligible.firstOrNull { it.providerName == activeCanonical }
                    ?: eligible.minByOrNull { it.estimatedLatencyMs }
                listOfNotNull(primary)
            }
            ModelExecutionMode.DEEP -> {
                val deepOverride = config.roleModelOverrides[ProviderRole.RESEARCH]?.let { id ->
                    eligible.firstOrNull { it.id == id || it.providerName == id }
                }
                val deepCandidate = deepOverride
                    ?: eligible.firstOrNull { !it.isLocalPrivate && ProviderRole.RESEARCH in it.preferredRoles && it.providerName == activeCanonical }
                    ?: eligible.firstOrNull { !it.isLocalPrivate && ProviderRole.RESEARCH in it.preferredRoles }
                    ?: eligible.firstOrNull { it.providerName == activeCanonical }
                    ?: eligible.firstOrNull { it.providerName == "LiteRT-LM (On-device)" }
                    ?: eligible.firstOrNull()
                listOfNotNull(deepCandidate)
            }
            ModelExecutionMode.FAILOVER -> {
                val primary = eligible.firstOrNull { it.providerName == activeCanonical }
                val backups = config.fallbackProviders.mapNotNull { name ->
                    val canon = ProviderCatalog.canonicalName(name)
                    eligible.firstOrNull { it.providerName == canon && it.providerName != activeCanonical }
                }
                val remainingLocal = if (allowCloud) emptyList() else eligible.filter { it.isLocalPrivate }
                (listOfNotNull(primary) + backups + remainingLocal)
                    .distinctBy { it.id }
                    .take(budgetMax)
            }
            ModelExecutionMode.HYBRID -> {
                val local = eligible.firstOrNull { it.isLocalPrivate }
                val cloud = eligible.firstOrNull { !it.isLocalPrivate && it.providerName == activeCanonical }
                    ?: eligible.firstOrNull { !it.isLocalPrivate }
                listOfNotNull(local, cloud).distinctBy { it.id }.take(budgetMax)
            }
            ModelExecutionMode.PARALLEL,
            ModelExecutionMode.COUNCIL,
            ModelExecutionMode.RACE -> {
                val remainingBudget = (config.budgetGuardConfig.maxDailyEstimatedCostUsd -
                    config.budgetGuardConfig.spentTodayEstimatedUsd).coerceAtLeast(0.0)
                val affordable = eligible.filter {
                    it.estimatedCostPerTurnUsd <= remainingBudget || it.estimatedCostPerTurnUsd == 0.0
                }.sortedWith(
                    compareByDescending<ProviderConnectionSpec> { it.providerName == activeCanonical }
                        .thenBy { it.estimatedLatencyMs }
                )
                affordable.distinctBy { it.id }.take(budgetMax)
            }
        }
    }

    fun canonicalId(providerName: String): String =
        ProviderCatalog.canonicalName(providerName)
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')

    private fun defaultRolesFor(providerName: String, caps: ModelCapabilities): List<ProviderRole> =
        buildList {
            add(ProviderRole.CHAT)
            if (caps.runsLocally) {
                add(ProviderRole.LOCAL_FALLBACK)
                add(ProviderRole.FAST_VOICE)
                add(ProviderRole.TRAINING)
            }
            if (caps.supportsToolCalling) add(ProviderRole.PLANNER)
            if (caps.supportsConfigurableReasoning) {
                add(ProviderRole.RESEARCH)
                add(ProviderRole.CRITIC)
                add(ProviderRole.CODE)
            }
            if (caps.supportsVision) add(ProviderRole.MULTIMODAL)
            if (providerName == "Groq") add(ProviderRole.FAST_VOICE)
        }.distinct()
}
