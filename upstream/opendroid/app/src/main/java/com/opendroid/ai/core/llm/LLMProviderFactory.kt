package com.opendroid.ai.core.llm

import android.util.Log
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.SecretRegistry
import com.opendroid.ai.core.llm.providers.*
import com.opendroid.ai.core.llm.providers.HybridOnDeviceProvider
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.security.ProfileStoreResult
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlin.math.min
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class LLMProviderFactory private constructor(
    private val claudeProvider: Provider<ClaudeProvider>,
    private val openAIProvider: Provider<OpenAIProvider>,
    private val geminiProvider: Provider<GeminiProvider>,
    private val mistralProvider: Provider<MistralProvider>,
    private val groqProvider: Provider<GroqProvider>,
    private val ollamaProvider: Provider<OllamaProvider>,
    private val openRouterProvider: Provider<OpenRouterProvider>,
    private val togetherAIProvider: Provider<TogetherAIProvider>,
    private val cohereProvider: Provider<CohereProvider>,
    private val deepSeekProvider: Provider<DeepSeekProvider>,
    private val copilotProvider: Provider<CopilotProvider>,
    private val opencodeGoProvider: Provider<OpencodeGoProvider>,
    private val customOpenAIProvider: Provider<CustomOpenAIProvider>,
    private val gemmaProvider: Provider<GemmaProvider>,
    private val liteRTLMProvider: Provider<LiteRTLMProvider>,
    private val hybridOnDeviceProvider: Provider<HybridOnDeviceProvider>,
    private val settingsRepository: SettingsRepository,
    private val onDeviceLatencyTracker: OnDeviceLatencyTracker,
    private val actionDispatcher: dagger.Lazy<ActionDispatcher>,
    private val intentClassifier: dagger.Lazy<IntentClassifier>,
    private val deviceStateProvider: DeviceStateProvider,
    private val userProfileStore: dagger.Lazy<UserProfileStore>?,
    @Suppress("UNUSED_PARAMETER") hasProfileStore: Boolean
) {

    @Inject
    constructor(
        claudeProvider: Provider<ClaudeProvider>,
        openAIProvider: Provider<OpenAIProvider>,
        geminiProvider: Provider<GeminiProvider>,
        mistralProvider: Provider<MistralProvider>,
        groqProvider: Provider<GroqProvider>,
        ollamaProvider: Provider<OllamaProvider>,
        openRouterProvider: Provider<OpenRouterProvider>,
        togetherAIProvider: Provider<TogetherAIProvider>,
        cohereProvider: Provider<CohereProvider>,
        deepSeekProvider: Provider<DeepSeekProvider>,
        copilotProvider: Provider<CopilotProvider>,
        opencodeGoProvider: Provider<OpencodeGoProvider>,
        customOpenAIProvider: Provider<CustomOpenAIProvider>,
        gemmaProvider: Provider<GemmaProvider>,
        liteRTLMProvider: Provider<LiteRTLMProvider>,
        hybridOnDeviceProvider: Provider<HybridOnDeviceProvider>,
        settingsRepository: SettingsRepository,
        onDeviceLatencyTracker: OnDeviceLatencyTracker,
        actionDispatcher: dagger.Lazy<ActionDispatcher>,
        intentClassifier: dagger.Lazy<IntentClassifier>,
        deviceStateProvider: DeviceStateProvider,
        userProfileStore: dagger.Lazy<UserProfileStore>
    ) : this(
        claudeProvider = claudeProvider,
        openAIProvider = openAIProvider,
        geminiProvider = geminiProvider,
        mistralProvider = mistralProvider,
        groqProvider = groqProvider,
        ollamaProvider = ollamaProvider,
        openRouterProvider = openRouterProvider,
        togetherAIProvider = togetherAIProvider,
        cohereProvider = cohereProvider,
        deepSeekProvider = deepSeekProvider,
        copilotProvider = copilotProvider,
        opencodeGoProvider = opencodeGoProvider,
        customOpenAIProvider = customOpenAIProvider,
        gemmaProvider = gemmaProvider,
        liteRTLMProvider = liteRTLMProvider,
        hybridOnDeviceProvider = hybridOnDeviceProvider,
        settingsRepository = settingsRepository,
        onDeviceLatencyTracker = onDeviceLatencyTracker,
        actionDispatcher = actionDispatcher,
        intentClassifier = intentClassifier,
        deviceStateProvider = deviceStateProvider,
        userProfileStore = userProfileStore,
        hasProfileStore = true
    )

    constructor(
        claudeProvider: Provider<ClaudeProvider>,
        openAIProvider: Provider<OpenAIProvider>,
        geminiProvider: Provider<GeminiProvider>,
        mistralProvider: Provider<MistralProvider>,
        groqProvider: Provider<GroqProvider>,
        ollamaProvider: Provider<OllamaProvider>,
        openRouterProvider: Provider<OpenRouterProvider>,
        togetherAIProvider: Provider<TogetherAIProvider>,
        cohereProvider: Provider<CohereProvider>,
        deepSeekProvider: Provider<DeepSeekProvider>,
        copilotProvider: Provider<CopilotProvider>,
        opencodeGoProvider: Provider<OpencodeGoProvider>,
        customOpenAIProvider: Provider<CustomOpenAIProvider>,
        gemmaProvider: Provider<GemmaProvider>,
        liteRTLMProvider: Provider<LiteRTLMProvider>,
        hybridOnDeviceProvider: Provider<HybridOnDeviceProvider>,
        settingsRepository: SettingsRepository,
        onDeviceLatencyTracker: OnDeviceLatencyTracker,
        actionDispatcher: dagger.Lazy<ActionDispatcher>,
        intentClassifier: dagger.Lazy<IntentClassifier>,
        deviceStateProvider: DeviceStateProvider
    ) : this(
        claudeProvider = claudeProvider,
        openAIProvider = openAIProvider,
        geminiProvider = geminiProvider,
        mistralProvider = mistralProvider,
        groqProvider = groqProvider,
        ollamaProvider = ollamaProvider,
        openRouterProvider = openRouterProvider,
        togetherAIProvider = togetherAIProvider,
        cohereProvider = cohereProvider,
        deepSeekProvider = deepSeekProvider,
        copilotProvider = copilotProvider,
        opencodeGoProvider = opencodeGoProvider,
        customOpenAIProvider = customOpenAIProvider,
        gemmaProvider = gemmaProvider,
        liteRTLMProvider = liteRTLMProvider,
        hybridOnDeviceProvider = hybridOnDeviceProvider,
        settingsRepository = settingsRepository,
        onDeviceLatencyTracker = onDeviceLatencyTracker,
        actionDispatcher = actionDispatcher,
        intentClassifier = intentClassifier,
        deviceStateProvider = deviceStateProvider,
        userProfileStore = null,
        hasProfileStore = false
    )

    private val planningRequestRewriter = PlanningRequestRewriter(
        classifyComplexity = { intentClassifier.get().classifyComplexity(it) },
        registeredActions = { actionDispatcher.get().getAllRegisteredActions() },
        deviceState = { deviceStateProvider.getFullStateString() }
    )

    fun getProviderByName(name: String): LLMProvider {
        val rawProvider = when (name) {
            "Anthropic Claude" -> claudeProvider.get()
            "OpenAI" -> openAIProvider.get()
            "Google Gemini" -> geminiProvider.get()
            "Mistral AI" -> mistralProvider.get()
            "Groq" -> groqProvider.get()
            "Ollama" -> ollamaProvider.get()
            "OpenRouter" -> openRouterProvider.get()
            "Together AI" -> togetherAIProvider.get()
            "Cohere" -> cohereProvider.get()
            "DeepSeek" -> deepSeekProvider.get()
            "Copilot API" -> copilotProvider.get()
            "Opencode-Go" -> opencodeGoProvider.get()
            "Custom OpenAI Compatible" -> customOpenAIProvider.get()
            // Hybrid on-device: both old and new names map here
            "On-Device AI",
            "Gemma 4 (On-device)" -> hybridOnDeviceProvider.get()
            // Direct backend access (for advanced users / testing)
            "LiteRT-LM (On-device)" -> liteRTLMProvider.get()
            else -> {
                // A name this build doesn't know, such as a provider renamed or removed
                // without a ProviderCatalog alias. Never substitute another vendor (#82).
                Log.w(TAG, "Unknown LLM provider persisted; refusing to route it to another vendor.")
                return UnknownProvider(name)
            }
        }
        return WrappedLLMProvider(
            delegate = rawProvider,
            configProvider = { settingsRepository.llmConfig.first() },
            requestRewriter = planningRequestRewriter::rewrite,
            userNameProvider = {
                (userProfileStore?.get()?.read() as? ProfileStoreResult.Success)?.value?.name
            }
        )
    }

    suspend fun getActiveProvider(): LLMProvider {
        val config = settingsRepository.llmConfig.first()
        return getProviderByName(ProviderCatalog.canonicalName(config.activeProvider))
    }

    /**
     * Returns the active planner followed only by explicitly configured,
     * available fallbacks. Risk is evaluated before any alternate provider is
     * contacted; high-impact plans never cross a provider boundary silently.
     */
    suspend fun getPlanningProviders(actionNames: Collection<String>): List<LLMProvider> {
        val config = settingsRepository.llmConfig.first()
        val activeName = ProviderCatalog.canonicalName(config.activeProvider)
        val active = getProviderByName(activeName)
        val risk = ActionSchema.highestRisk(actionNames)
        val fallbackNames = ProviderSelectionPolicy.explicitFallbacks(
            activeProvider = activeName,
            configuredFallbacks = config.fallbackProviders,
            risk = risk
        )

        val availableFallbacks = fallbackNames.mapNotNull { providerName ->
            if (!isConfigured(config, providerName)) return@mapNotNull null
            val provider = getProviderByName(providerName)
            provider.takeIf { runCatching { it.isAvailable() }.getOrDefault(false) }
        }
        return listOf(active) + availableFallbacks
    }

    suspend fun recordPlanningLatency(response: LLMResponse): LatencyBudgetResult? =
        runCatching { onDeviceLatencyTracker.recordPlanning(response) }.getOrNull()

    /**
     * Preloads the active LiteRT-LM on-device model asynchronously when local/multi-model execution
     * or offline resilience requires it, leaving online cloud-only manual mode untouched.
     */
    suspend fun prewarmLocalModelIfSafe(config: LLMConfig, isNetworkAvailable: Boolean): Boolean {
        val canonical = ProviderCatalog.canonicalName(config.activeProvider)
        if (isNetworkAvailable &&
            canonical == "Google Gemini" &&
            !config.apiKeys["Google Gemini"].isNullOrBlank()
        ) {
            runCatching {
                (getProviderByName("Google Gemini") as? com.opendroid.ai.core.llm.providers.GeminiProvider)?.prewarmConnection()
            }
        }
        val usesLocalDirectly = canonical == "LiteRT-LM (On-device)" ||
            config.modelExecutionMode in setOf(
                com.opendroid.ai.core.cognition.ModelExecutionMode.LOCAL,
                com.opendroid.ai.core.cognition.ModelExecutionMode.LOCAL_ONLY
            )
        val multiModelUsesLocal = config.modelExecutionMode in setOf(
            com.opendroid.ai.core.cognition.ModelExecutionMode.SMART_AUTO,
            com.opendroid.ai.core.cognition.ModelExecutionMode.HYBRID,
            com.opendroid.ai.core.cognition.ModelExecutionMode.RACE,
            com.opendroid.ai.core.cognition.ModelExecutionMode.PARALLEL,
            com.opendroid.ai.core.cognition.ModelExecutionMode.COUNCIL
        )
        val offlineFallbackNeedsLocal = !isNetworkAvailable &&
            config.modelExecutionMode != com.opendroid.ai.core.cognition.ModelExecutionMode.MANUAL
        if (!usesLocalDirectly && !multiModelUsesLocal && !offlineFallbackNeedsLocal) return false
        // Avoid saturating RAM alongside Vulkan OmniVoice unless local model is primary or offline.
        if (!usesLocalDirectly && isNetworkAvailable) {
            val freeHeapMb = (Runtime.getRuntime().maxMemory() - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())) / (1024L * 1024L)
            if (freeHeapMb < 192L) return false
        }
        return runCatching { liteRTLMProvider.get().prewarmIfConfigured() }.getOrDefault(false)
    }

    private fun isConfigured(config: LLMConfig, providerName: String): Boolean {
        val provider = ProviderCatalog.canonicalName(providerName)
        if (ProviderCatalog.isOnDevice(provider)) return true
        return when (provider) {
            "Ollama" -> config.ollamaUrl.isNotBlank()
            "Copilot API" -> config.copilotUrl.isNotBlank()
            "Custom OpenAI Compatible" ->
                config.customEndpoints[provider].orEmpty().isNotBlank() &&
                    config.apiKeys[provider].orEmpty().isNotBlank()
            else -> {
                val model = config.selectedModelFor(provider)
                !ProviderCatalog.requiresApiKey(provider) ||
                    (provider == "Google Gemini" && model == "gemini-nano") ||
                    config.apiKeys[provider].orEmpty().isNotBlank()
            }
        }
    }

    private companion object {
        const val TAG = "LLMProviderFactory"
    }
}

/**
 * Stands in for a saved provider name this build doesn't know. Every call fails with
 * LLMError.ProviderUnrecognized before any network access, so no prompt reaches a
 * vendor the user didn't choose. Not wrapped: [WrappedLLMProvider] resolves the
 * provider's default model, which an unknown name doesn't have.
 */
private class UnknownProvider(override val name: String) : LLMProvider {
    override val availableModels: List<String> = emptyList()

    override suspend fun complete(request: LLMRequest): LLMResponse =
        throw LLMErrorMapper.providerUnrecognized(name, request.model.orEmpty())

    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        throw LLMErrorMapper.providerUnrecognized(name, request.model.orEmpty())
    }

    override suspend fun isAvailable(): Boolean = false
}

data class RetryRuntime(
    val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    val delayMillis: suspend (Long) -> Unit = { delay(it) },
    val jitterMillis: (Long) -> Long = { upperBound ->
        if (upperBound <= 0L) 0L else Random.nextLong(upperBound + 1L)
    }
)

class WrappedLLMProvider(
    private val delegate: LLMProvider,
    private val configProvider: suspend () -> LLMConfig,
    private val requestRewriter: (LLMRequest) -> LLMRequest = { it },
    private val retryRuntime: RetryRuntime = RetryRuntime(),
    private val userNameProvider: () -> String? = { null }
) : LLMProvider {
    override val name: String get() = delegate.name
    override val availableModels: List<String> get() = delegate.availableModels

    override suspend fun complete(request: LLMRequest): LLMResponse {
        val resolved = resolveRequest(request)
        val registrations = registerSecrets(resolved)
        return try {
            executeWithRetry(resolved) { delegate.complete(it) }
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        val resolved = resolveRequest(request)
        val registrations = registerSecrets(resolved)
        var attempt = 1
        var emitted = false
        // A failure thrown by our own collector (e.g. a Room write per chunk) is not the provider's.
        var collectorFailure: Throwable? = null
        val startedAt = retryRuntime.nowMillis()
        try {
            while (true) {
                try {
                    delegate.streamComplete(resolved).collect { chunk ->
                        if (chunk.isNotEmpty()) {
                            emitted = true
                            try {
                                emit(chunk)
                            } catch (throwable: Throwable) {
                                collectorFailure = throwable
                                throw throwable
                            }
                        }
                    }
                    if (!emitted) {
                        throw LLMErrorMapper.malformed(name, resolved.model.orEmpty(), transient = true)
                    }
                    break
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    if (throwable === collectorFailure) throw throwable
                    val failure = LLMErrorMapper.fromThrowable(name, resolved.model.orEmpty(), throwable)
                    val delayMillis = proposedDelayMillis(failure, attempt)
                    if (emitted || !shouldRetry(resolved, failure, attempt, startedAt, delayMillis)) throw failure
                    retryRuntime.delayMillis(delayMillis)
                    attempt++
                }
            }
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    override suspend fun isAvailable(): Boolean = delegate.isAvailable()

    private suspend fun resolveRequest(request: LLMRequest): LLMRequest {
        val config = configProvider()
        val provider = ProviderCatalog.canonicalName(name)
        val model = config.selectedModelFor(provider)
        val endpoint = when (provider) {
            "Custom OpenAI Compatible" -> config.customEndpoints[provider].orEmpty().trim()
            "Copilot API" -> config.copilotUrl.trim()
            "Ollama" -> config.ollamaUrl.trim()
            else -> config.customEndpoints[provider].orEmpty().trim()
        }
        val apiKey = config.apiKeys[provider].orEmpty()

        if (ProviderCatalog.requiresApiKey(provider) &&
            !(provider == "Google Gemini" && model == "gemini-nano") &&
            apiKey.isBlank()
        ) {
            throw LLMErrorMapper.authMissing(provider, model)
        }
        if (provider in setOf("Custom OpenAI Compatible", "Copilot API", "Ollama") && endpoint.isBlank()) {
            throw LLMErrorMapper.requestInvalid(provider, model)
        }

        val rewritten = requestRewriter(request)
        val ownerName = runCatching { userNameProvider() }.getOrNull()
        val enforcedPrompt = AmeIdentityCore.enforceIdentityPrompt(
            rawPrompt = rewritten.systemPrompt,
            activeProvider = provider,
            activeModel = model,
            userName = ownerName,
            compact = ProviderCatalog.isOnDevice(provider)
        )
        return rewritten.copy(
            systemPrompt = enforcedPrompt,
            model = model,
            providerConfig = ProviderRequestConfig(apiKey = apiKey, endpoint = endpoint)
        )
    }

    private suspend fun <T> executeWithRetry(
        request: LLMRequest,
        operation: suspend (LLMRequest) -> T
    ): T {
        var attempt = 1
        val startedAt = retryRuntime.nowMillis()
        while (true) {
            try {
                return operation(request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                val failure = LLMErrorMapper.fromThrowable(name, request.model.orEmpty(), throwable)
                val delayMillis = proposedDelayMillis(failure, attempt)
                if (!shouldRetry(request, failure, attempt, startedAt, delayMillis)) throw failure
                retryRuntime.delayMillis(delayMillis)
                attempt++
            }
        }
    }

    private fun shouldRetry(
        request: LLMRequest,
        failure: com.opendroid.ai.core.llm.error.LLMException,
        attempt: Int,
        startedAt: Long,
        proposedDelay: Long
    ): Boolean {
        if (request.retryPolicy == RetryPolicy.NONE || !failure.retryable || attempt >= MAX_ATTEMPTS) {
            return false
        }
        val elapsed = (retryRuntime.nowMillis() - startedAt).coerceAtLeast(0L)
        if (elapsed >= RETRY_WINDOW_MILLIS) return false
        return proposedDelay <= RETRY_WINDOW_MILLIS - elapsed
    }

    private fun proposedDelayMillis(
        failure: com.opendroid.ai.core.llm.error.LLMException,
        attempt: Int
    ): Long {
        failure.retryAfterMillis?.let { retryAfter ->
            val jitter = retryRuntime.jitterMillis(250L).coerceIn(0L, 250L)
            // Saturate: a wrapped negative delay would pass the retry window and retry at once.
            return if (retryAfter > Long.MAX_VALUE - jitter) Long.MAX_VALUE else retryAfter + jitter
        }
        val exponentialCap = min(500L shl (attempt - 1), 4_000L)
        return 250L + retryRuntime.jitterMillis(exponentialCap).coerceIn(0L, exponentialCap)
    }

    private fun registerSecrets(request: LLMRequest): List<AutoCloseable> = buildList {
        request.providerConfig?.apiKey?.takeIf(String::isNotBlank)?.let {
            add(SecretRegistry.register(it))
        }
        request.providerConfig?.endpoint?.takeIf(String::isNotBlank)?.let {
            add(SecretRegistry.register(it))
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_WINDOW_MILLIS = 30_000L
    }
}
