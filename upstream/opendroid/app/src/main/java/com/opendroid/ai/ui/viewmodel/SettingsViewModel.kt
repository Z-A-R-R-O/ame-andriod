package com.opendroid.ai.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OllamaTimeout
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.withActiveProvider
import com.opendroid.ai.data.models.withSelectedModel
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import javax.inject.Inject

import com.opendroid.ai.core.llm.ClaudeModelCatalog
import com.opendroid.ai.core.llm.ConnectionTestPlanner
import com.opendroid.ai.core.llm.ConnectionTestState
import com.opendroid.ai.core.llm.ImportLocalModelResult
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ModelFetchOutcome
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryPolicy
import com.opendroid.ai.core.llm.error.SecretRegistry
import com.opendroid.ai.data.models.resolveClaudeModelOrNull
import com.opendroid.ai.data.models.selectedModelFor
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.service.McpConfigStore
import com.opendroid.ai.core.settings.AppSettingsStore
import com.opendroid.ai.data.repository.ProviderCredentialPersistenceState
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import dagger.Lazy
import com.opendroid.ai.core.aora.AlwaysAliveHealthSnapshot
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import com.opendroid.ai.core.voice.AndroidWakeAudioSource
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.SherpaOnnxWakeEngine
import com.opendroid.ai.core.voice.WakeModelIntegrityValidator
import com.opendroid.ai.data.models.toWakeEngineConfig
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraExperienceController
import com.opendroid.ai.core.aora.AoraExperienceState
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.aora.AoraHardwareCapabilityReport
import com.opendroid.ai.core.aora.AoraProcessBridge
import com.opendroid.ai.core.aora.AoraStatusSnapshot
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.ui.lovq.LovqAssetStore
import com.opendroid.ai.core.voice.InstalledVoiceDescriptor
import com.opendroid.ai.core.voice.KokoroBackendMode
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.LocalVoiceCatalog
import com.opendroid.ai.core.voice.ModelDownloadProgress
import com.opendroid.ai.core.voice.OfflineKokoroTtsPort
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.ResonanceIdentityCatalog
import com.opendroid.ai.core.voice.SpeechLanguage
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechModelManager
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.core.voice.SpeechRecognitionQualityProfile
import com.opendroid.ai.core.voice.VoiceDownloadProgress
import com.opendroid.ai.core.voice.VoiceIdentityManager
import com.opendroid.ai.core.voice.VoiceIdentityProfile
import com.opendroid.ai.core.voice.VoiceModelAvailability
import com.opendroid.ai.core.voice.VoiceModelManager
import com.opendroid.ai.core.voice.VoiceOutputProvider
import com.opendroid.ai.core.voice.AliasNormalizationScope
import com.opendroid.ai.core.voice.PersonalDictionaryCategory
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.SpeechCorrectionLearner
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.ConfirmedExpressionPreference
import com.opendroid.ai.core.personality.ConversationalPacing
import com.opendroid.ai.core.personality.ExpressionPresetProfile
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.EmotionalPerformancePlanner
import com.opendroid.ai.core.voice.VoiceCapabilityRegistry
import kotlin.coroutines.coroutineContext

@HiltViewModel
class SettingsViewModel private constructor(
    @ApplicationContext private val context: Context,
    val settingsRepository: SettingsRepository,
    val notificationDao: com.opendroid.ai.data.db.dao.NotificationDao,
    private val llmProviderFactory: Lazy<com.opendroid.ai.core.llm.LLMProviderFactory>,
    private val modelFetcher: Lazy<com.opendroid.ai.core.llm.ModelFetcher>,
    val modelRepository: com.opendroid.ai.data.repository.ModelRepository,
    private val okHttpClient: OkHttpClient,
    private val providerCredentialStore: ProviderCredentialStore,
    private val appSettingsStore: AppSettingsStore,
    private val mcpConfigStore: McpConfigStore,
    private val speechModelManager: SpeechModelManager?,
    private val voiceModelManager: VoiceModelManager?,
    private val audioCoordinator: AudioSessionCoordinator?,
    private val voiceIdentityManager: VoiceIdentityManager?,
    private val offlineKokoroTtsPort: OfflineKokoroTtsPort?,
    val lovqController: LovqSharedController? = null,
    val lovqAssetStore: LovqAssetStore? = null,
    private val aoraExperienceController: AoraExperienceController? = null,
    @Suppress("UNUSED_PARAMETER") hasSpeechManager: Boolean
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        notificationDao: com.opendroid.ai.data.db.dao.NotificationDao,
        llmProviderFactory: Lazy<com.opendroid.ai.core.llm.LLMProviderFactory>,
        modelFetcher: Lazy<com.opendroid.ai.core.llm.ModelFetcher>,
        modelRepository: com.opendroid.ai.data.repository.ModelRepository,
        okHttpClient: OkHttpClient,
        providerCredentialStore: ProviderCredentialStore,
        appSettingsStore: AppSettingsStore,
        mcpConfigStore: McpConfigStore,
        speechModelManager: SpeechModelManager,
        voiceModelManager: VoiceModelManager,
        audioCoordinator: AudioSessionCoordinator,
        voiceIdentityManager: VoiceIdentityManager,
        offlineKokoroTtsPort: OfflineKokoroTtsPort,
        lovqController: LovqSharedController,
        lovqAssetStore: LovqAssetStore,
        aoraExperienceController: AoraExperienceController
    ) : this(
        context = context,
        settingsRepository = settingsRepository,
        notificationDao = notificationDao,
        llmProviderFactory = llmProviderFactory,
        modelFetcher = modelFetcher,
        modelRepository = modelRepository,
        okHttpClient = okHttpClient,
        providerCredentialStore = providerCredentialStore,
        appSettingsStore = appSettingsStore,
        mcpConfigStore = mcpConfigStore,
        speechModelManager = speechModelManager,
        voiceModelManager = voiceModelManager,
        audioCoordinator = audioCoordinator,
        voiceIdentityManager = voiceIdentityManager,
        offlineKokoroTtsPort = offlineKokoroTtsPort,
        lovqController = lovqController,
        lovqAssetStore = lovqAssetStore,
        aoraExperienceController = aoraExperienceController,
        hasSpeechManager = true
    )

    constructor(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        notificationDao: com.opendroid.ai.data.db.dao.NotificationDao,
        llmProviderFactory: Lazy<com.opendroid.ai.core.llm.LLMProviderFactory>,
        modelFetcher: Lazy<com.opendroid.ai.core.llm.ModelFetcher>,
        modelRepository: com.opendroid.ai.data.repository.ModelRepository,
        okHttpClient: OkHttpClient,
        providerCredentialStore: ProviderCredentialStore,
        appSettingsStore: AppSettingsStore,
        mcpConfigStore: McpConfigStore
    ) : this(
        context = context,
        settingsRepository = settingsRepository,
        notificationDao = notificationDao,
        llmProviderFactory = llmProviderFactory,
        modelFetcher = modelFetcher,
        modelRepository = modelRepository,
        okHttpClient = okHttpClient,
        providerCredentialStore = providerCredentialStore,
        appSettingsStore = appSettingsStore,
        mcpConfigStore = mcpConfigStore,
        speechModelManager = null,
        voiceModelManager = null,
        audioCoordinator = null,
        voiceIdentityManager = null,
        offlineKokoroTtsPort = null,
        hasSpeechManager = false
    )

    val speechModelAvailability: StateFlow<Map<SpeechModelId, SpeechModelAvailability>> =
        speechModelManager?.availability ?: MutableStateFlow(emptyMap())

    val speechDownloadProgress: StateFlow<ModelDownloadProgress?> =
        speechModelManager?.downloadProgress ?: MutableStateFlow(null)

    private val _speechModelError = MutableStateFlow<String?>(null)
    val speechModelError: StateFlow<String?> = _speechModelError.asStateFlow()

    val voiceModelAvailability: StateFlow<VoiceModelAvailability> =
        voiceModelManager?.availability ?: MutableStateFlow(VoiceModelAvailability.NotInstalled)

    val voiceDownloadProgress: StateFlow<VoiceDownloadProgress?> =
        voiceModelManager?.downloadProgress ?: MutableStateFlow(null)

    val liteRtGpuAvailability: StateFlow<VoiceModelAvailability> =
        voiceModelManager?.liteRtGpuAvailability ?: MutableStateFlow(VoiceModelAvailability.NotInstalled)

    val liteRtDownloadProgress: StateFlow<VoiceDownloadProgress?> =
        voiceModelManager?.liteRtDownloadProgress ?: MutableStateFlow(null)

    val omniVoiceAvailability: StateFlow<VoiceModelAvailability> =
        voiceModelManager?.omniVoiceAvailability ?: MutableStateFlow(VoiceModelAvailability.NotInstalled)

    val omniVoiceDownloadProgress: StateFlow<VoiceDownloadProgress?> =
        voiceModelManager?.omniVoiceDownloadProgress ?: MutableStateFlow(null)

    private val _voiceIdentities = MutableStateFlow(
        voiceIdentityManager?.listProfiles() ?: ResonanceIdentityCatalog.CANDIDATES
    )
    val voiceIdentities: StateFlow<List<VoiceIdentityProfile>> = _voiceIdentities.asStateFlow()

    val aoraSnapshot: StateFlow<AoraStatusSnapshot> =
        audioCoordinator?.aoraSnapshot ?: MutableStateFlow(AoraStatusSnapshot()).asStateFlow()

    val aoraExperience: StateFlow<AoraExperienceState> =
        aoraExperienceController?.experience ?: MutableStateFlow(AoraExperienceState()).asStateFlow()

    private val _aoraHardwareReport = MutableStateFlow(AoraHardwareCapabilityAudit.inspect(context))
    val aoraHardwareReport: StateFlow<AoraHardwareCapabilityReport> = _aoraHardwareReport.asStateFlow()

    private val _alwaysAliveHealth = MutableStateFlow(AlwaysAliveHealthStore.read(context))
    val alwaysAliveHealth: StateFlow<AlwaysAliveHealthSnapshot> = _alwaysAliveHealth.asStateFlow()

    private val _wakeTestStatus = MutableStateFlow<String?>(null)
    val wakeTestStatus: StateFlow<String?> = _wakeTestStatus.asStateFlow()

    private val _isRunningWakeTest = MutableStateFlow(false)
    val isRunningWakeTest: StateFlow<Boolean> = _isRunningWakeTest.asStateFlow()

    private val _liveDiagnosticEnabled = MutableStateFlow(false)
    val liveDiagnosticEnabled: StateFlow<Boolean> = _liveDiagnosticEnabled.asStateFlow()

    private val _liveTestMetrics = MutableStateFlow<com.opendroid.ai.core.aora.AoraEnergyMetrics?>(null)
    val liveTestMetrics: StateFlow<com.opendroid.ai.core.aora.AoraEnergyMetrics?> = _liveTestMetrics.asStateFlow()

    val omniVoiceDiagnostics: String
        get() = offlineKokoroTtsPort?.omniVoiceDiagnostics().orEmpty().ifBlank { "Standby" }

    private val _voiceModelError = MutableStateFlow<String?>(null)
    val voiceModelError: StateFlow<String?> = _voiceModelError.asStateFlow()

    private val _availableLocalVoices = MutableStateFlow<List<InstalledVoiceDescriptor>>(emptyList())
    val availableLocalVoices: StateFlow<List<InstalledVoiceDescriptor>> = _availableLocalVoices.asStateFlow()

    private val _previewingVoiceKey = MutableStateFlow<String?>(null)
    val previewingVoiceKey: StateFlow<String?> = _previewingVoiceKey.asStateFlow()

    private val _huggingFaceToken = MutableStateFlow("")
    val huggingFaceToken: StateFlow<String> = _huggingFaceToken

    private val _huggingFaceValidationStatus = MutableStateFlow("Token Required")
    val huggingFaceValidationStatus: StateFlow<String> = _huggingFaceValidationStatus

    private val _huggingFaceLastVerified = MutableStateFlow("Never")
    val huggingFaceLastVerified: StateFlow<String> = _huggingFaceLastVerified

    private val _localImportStatus = MutableStateFlow<String?>(null)
    val localImportStatus: StateFlow<String?> = _localImportStatus

    private val _llmConfig = MutableStateFlow(LLMConfig())
    val llmConfig: StateFlow<LLMConfig> = _llmConfig

    private val configSaver = OptimisticConfigSaver(
        uiConfig = _llmConfig,
        persist = { update -> settingsRepository.updateConfig(update) },
        readStored = { settingsRepository.llmConfig.first() }
    )

    private val _modelsLoading = MutableStateFlow(false)
    val modelsLoading: StateFlow<Boolean> = _modelsLoading

    /**
     * Why the model list is not the provider's live catalog — a missing key, or
     * a failed lookup. Null once a list has been fetched successfully. The app
     * ships no hardcoded model names to fall back on, so this is what the user
     * sees instead of a list that silently went stale.
     */
    private val _modelFetchNotice = MutableStateFlow<String?>(null)
    val modelFetchNotice: StateFlow<String?> = _modelFetchNotice.asStateFlow()

    private val _connectionResults =
        MutableStateFlow<Map<String, ConnectionTestState>>(emptyMap())
    val connectionResults: StateFlow<Map<String, ConnectionTestState>> = _connectionResults.asStateFlow()

    private val _connectionBatchProgress = MutableStateFlow<ConnectionTestState.Testing?>(null)
    val connectionBatchProgress: StateFlow<ConnectionTestState.Testing?> =
        _connectionBatchProgress.asStateFlow()

    private var connectionTestJob: Job? = null
    private val apiKeyUpdateJobs = mutableMapOf<String, Job>()
    private val modelSelectionJobs = mutableMapOf<String, Job>()
    /** Model picks still inside their debounce, by provider; a provider switch writes them at once. */
    private val pendingModelSelections = mutableMapOf<String, String>()
    private var elevenLabsApiKeyJob: Job? = null
    private var elevenLabsVoiceIdJob: Job? = null
    private var ollamaUrlJob: Job? = null
    private var ollamaTimeoutJob: Job? = null
    private var copilotUrlJob: Job? = null
    private var customEndpointJob: Job? = null

    private var isLoaded = false

    val providerCredentialRecoveryState = providerCredentialStore.recoveryState
    val providerCredentialPersistenceState = settingsRepository.providerCredentialPersistenceState
    val mcpConfigRecoveryState = mcpConfigStore.recoveryState

    private val _mcpResetFailed = MutableStateFlow(false)
    val mcpResetFailed: StateFlow<Boolean> = _mcpResetFailed

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // The MCP server only reads its secrets when a request arrives; check now so a lost
            // key is reported here even before anything connects.
            runCatching { mcpConfigStore.refreshRecoveryState() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            providerCredentialStore.migrateLegacyCredentials()
            val token = when (
                val result = providerCredentialStore.read(ProviderCredentialId.HuggingFaceToken)
            ) {
                is CredentialStoreResult.Success -> result.value.orEmpty()
                CredentialStoreResult.CredentialsMustBeReentered,
                CredentialStoreResult.StorageUnavailable -> ""
            }
            val lastVerified =
                appSettingsStore.huggingFaceLastVerified() ?: "Never"
            withContext(Dispatchers.Main.immediate) {
                _huggingFaceToken.value = token
                _huggingFaceLastVerified.value = lastVerified
                if (token.isNotBlank()) {
                    _huggingFaceValidationStatus.value = "Token Required"
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.llmConfig.collect { config ->
                if (!isLoaded) {
                    _llmConfig.value = config
                    isLoaded = true
                } else {
                    _llmConfig.value = config.copy(
                        apiKeys = _llmConfig.value.apiKeys,
                        customEndpoints = _llmConfig.value.customEndpoints,
                        elevenLabsApiKey = _llmConfig.value.elevenLabsApiKey,
                        elevenLabsVoiceId = _llmConfig.value.elevenLabsVoiceId,
                        ollamaUrl = _llmConfig.value.ollamaUrl,
                        ollamaTimeoutSeconds = _llmConfig.value.ollamaTimeoutSeconds,
                        copilotUrl = _llmConfig.value.copilotUrl
                    )
                }
            }
        }
        viewModelScope.launch {
            providerCredentialStore.recoveryState.collect { state ->
                if (state == ProviderCredentialRecoveryState.CredentialsMustBeReentered) {
                    // An already hydrated in-memory snapshot must not become a credential
                    // fallback after direct-store recovery begins.
                    _huggingFaceToken.value = ""
                    _llmConfig.value = _llmConfig.value.copy(
                        apiKeys = emptyMap(),
                        elevenLabsApiKey = ""
                    )
                }
            }
        }
        viewModelScope.launch {
            // Wait for initial config loading
            settingsRepository.llmConfig.first()
            refreshModels(force = false)
        }
    }

    fun updateHuggingFaceToken(token: String) {
        _huggingFaceToken.value = token
        _huggingFaceValidationStatus.value = "Token Required"
        viewModelScope.launch(Dispatchers.IO) {
            if (token.isBlank()) {
                providerCredentialStore.remove(ProviderCredentialId.HuggingFaceToken)
            } else {
                providerCredentialStore.write(ProviderCredentialId.HuggingFaceToken, token)
            }
        }
    }

    fun removeHuggingFaceToken() {
        _huggingFaceToken.value = ""
        _huggingFaceValidationStatus.value = "Token Required"
        _huggingFaceLastVerified.value = "Never"
        viewModelScope.launch(Dispatchers.IO) {
            providerCredentialStore.remove(ProviderCredentialId.HuggingFaceToken)
            clearHuggingFaceVerificationMetadata()
        }
    }

    /** Discards the unreadable MCP access token and endpoints so MCP clients can pair again. */
    fun resetMcpConfigForReentry() {
        viewModelScope.launch(Dispatchers.IO) {
            _mcpResetFailed.value = runCatching { mcpConfigStore.resetForReentry() }.isFailure
        }
    }

    /** Removes only unavailable provider credential records so the user can enter new values. */
    fun resetProviderCredentialsForReentry() {
        viewModelScope.launch(Dispatchers.IO) {
            if (settingsRepository.resetProviderCredentialsForReentry() is CredentialStoreResult.Success) {
                withContext(Dispatchers.Main.immediate) {
                    _huggingFaceToken.value = ""
                    _huggingFaceValidationStatus.value = "Token Required"
                    _llmConfig.value = _llmConfig.value.copy(
                        apiKeys = emptyMap(),
                        elevenLabsApiKey = ""
                    )
                }
            }
        }
    }

    fun validateHuggingFaceToken() {
        val token = _huggingFaceToken.value
        if (token.isBlank()) {
            _huggingFaceValidationStatus.value = "Token Required"
            return
        }

        _huggingFaceValidationStatus.value = "Verifying..."
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val request = Request.Builder()
                .url("https://huggingface.co/api/whoami-v2")
                .header("Authorization", "Bearer $token")
                .build()

            try {
                okHttpClient.newCall(request).execute().use { response ->
                    if (response.code == 200) {
                        _huggingFaceValidationStatus.value = "Valid"
                        val sdf = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
                        val dateStr = "Today " + sdf.format(java.util.Date())
                        _huggingFaceLastVerified.value = dateStr
                        if (!appSettingsStore.setHuggingFaceLastVerified(dateStr)) {
                            // The in-memory value still reflects this verification; only the
                            // persisted timestamp is stale, so surface it in the log rather than
                            // interrupting a successful token check.
                            android.util.Log.w(
                                "SettingsViewModel",
                                "Failed to persist Hugging Face verification timestamp"
                            )
                        }
                    } else if (response.code == 401) {
                        _huggingFaceValidationStatus.value = "Invalid"
                    } else {
                        _huggingFaceValidationStatus.value = "Unable to verify"
                    }
                }
            } catch (e: Exception) {
                _huggingFaceValidationStatus.value = "Unable to verify"
            }
        }
    }

    fun importLocalModel(modelId: String, uri: android.net.Uri) {
        _localImportStatus.value = "Importing..."
        viewModelScope.launch {
            // Repository already switches to Dispatchers.IO; yield so "Importing..." can paint first.
            when (val result = modelRepository.importLocalModel(modelId, uri)) {
                is ImportLocalModelResult.Success ->
                    _localImportStatus.value = "Success"
                is ImportLocalModelResult.Failure ->
                    _localImportStatus.value = result.reason
            }
        }
    }

    fun importCustomLocalModel(uri: android.net.Uri) {
        _localImportStatus.value = "Importing..."
        viewModelScope.launch {
            when (val result = modelRepository.importCustomLocalModel(uri)) {
                is ImportLocalModelResult.Success ->
                    _localImportStatus.value = "Success"
                is ImportLocalModelResult.Failure ->
                    _localImportStatus.value = result.reason
            }
        }
    }

    fun clearImportStatus() {
        _localImportStatus.value = null
    }

    fun refreshModels(force: Boolean = false) {
        viewModelScope.launch {
            try {
                val config = _llmConfig.value
                val provider = config.activeProvider

                // Migrate a legacy Claude selection regardless of cache state, so a
                // migratable ID is never left persisted or treated as absent below.
                // Live-fetched IDs (present in modelCache) are trusted the same as
                // catalog entries — see resolveClaudeModelOrNull.
                val isClaude = provider == "Anthropic Claude"
                val claudeResolved = if (isClaude) config.resolveClaudeModelOrNull(config.activeModel) else null
                val activeModel = if (isClaude) {
                    if (claudeResolved != null && claudeResolved != config.activeModel) {
                        updateActiveModel(claudeResolved, provider)
                    }
                    claudeResolved ?: config.activeModel
                } else {
                    config.activeModel
                }
                // Catalog+cache reject this ID: re-fetch so auto-selection can move
                // onto a live model (or the catalog default) rather than leave a
                // hand-edited / attacker-controlled string persisted.
                val unsupportedClaudeModel = isClaude && config.activeModel.isNotBlank() && claudeResolved == null

                // Check cache time limit (1 hour) unless forced
                val lastFetch = config.lastModelFetch[provider] ?: 0L
                val cacheExists = config.modelCache[provider]?.isNotEmpty() == true
                val cacheExpired = System.currentTimeMillis() - lastFetch > 60 * 60 * 1000

                if (force || !cacheExists || cacheExpired || unsupportedClaudeModel) {
                    _modelsLoading.value = true
                    when (val outcome = modelFetcher.get().fetchModels(provider)) {
                        is ModelFetchOutcome.Success -> {
                            _modelFetchNotice.value = null
                            val models = outcome.models
                            try {
                                settingsRepository.saveModelCache(provider, models)
                            } catch (e: Exception) {
                                android.util.Log.e("SettingsViewModel", "Failed to save model cache: ${e.message}", e)
                            }
                            // Local state must include the fresh list before any
                            // withSelectedModel call: selection trusts modelCache,
                            // and the DataStore collect may lag behind this coroutine.
                            _llmConfig.value = _llmConfig.value.copy(
                                modelCache = _llmConfig.value.modelCache + (provider to models),
                                lastModelFetch = _llmConfig.value.lastModelFetch +
                                    (provider to System.currentTimeMillis())
                            )

                            // The live list is authoritative: a selection the provider
                            // no longer serves is replaced. A previously untrusted ID
                            // that now appears in the fetch is kept (it came from
                            // Anthropic), not forced onto the catalog default.
                            val modelExists = models.any { it.id == activeModel }
                            if (!modelExists || activeModel.isBlank()) {
                                val providerDefault = if (provider == "Anthropic Claude") {
                                    models.find { it.id == ClaudeModelCatalog.defaultModelId }
                                } else {
                                    null
                                }
                                val recommended = providerDefault
                                    ?: models.find { it.isRecommended }
                                    ?: models.firstOrNull()
                                // The fetch may finish after a provider switch, so name
                                // the provider it was for rather than the active one.
                                recommended?.let {
                                    updateActiveModel(it.id, provider)
                                }
                            }
                        }
                        // Neither non-success state writes the cache: no timestamp is
                        // stamped, so the next visit retries instead of treating an
                        // empty or unverified list as fresh.
                        is ModelFetchOutcome.NeedsCredentials -> {
                            _modelFetchNotice.value = outcome.message
                        }
                        is ModelFetchOutcome.Failed -> {
                            android.util.Log.e("SettingsViewModel", "Failed to fetch models for $provider: ${outcome.message}")
                            _modelFetchNotice.value = outcome.message
                        }
                    }
                    _modelsLoading.value = false
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to refresh models: ${e.message}", e)
                _modelsLoading.value = false
            }
        }
    }

    fun updateActiveProvider(provider: String) {
        val updated = _llmConfig.value.withActiveProvider(provider)
        _llmConfig.value = updated
        // Only jobs still in their debounce are cancelled; one already saving is left to finish.
        val pendingPicks = pendingModelSelections.toMap()
        pendingModelSelections.clear()
        pendingPicks.keys.forEach { modelSelectionJobs.remove(it)?.cancel() }
        val pickUpdates = pendingPicks.map { (pickedFor, model) -> selectedModelUpdate(pickedFor, model) }
        viewModelScope.launch {
            try {
                // One write for the picks and the switch: a separate pick write would suspend
                // first and let a later switch save before this one.
                val saved = configSaver.save(
                    revert = { stored ->
                        copy(
                            activeProvider = stored.activeProvider,
                            activeModel = stored.activeModel,
                            selectedModels = if (pickUpdates.isEmpty()) selectedModels else stored.selectedModels
                        )
                    }
                ) { current ->
                    pickUpdates.fold(current) { config, applyPick -> applyPick(config) }
                        .withActiveProvider(provider)
                }
                if (saved) refreshModels(force = false)
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to update active provider: ${e.message}", e)
            }
        }
    }

    /**
     * Selects [model] for [provider], the active one unless a caller picked for another.
     * The save is debounced, and is always written for [provider]: the user may switch
     * provider before it runs.
     */
    fun updateActiveModel(model: String, provider: String = _llmConfig.value.activeProvider) {
        val updated = _llmConfig.value.withSelectedModel(provider, model)
        _llmConfig.value = updated
        modelSelectionJobs[provider]?.cancel()
        pendingModelSelections[provider] = model
        modelSelectionJobs[provider] = viewModelScope.launch {
            try {
                delay(1000)
                pendingModelSelections.remove(provider)
                persistSelectedModel(provider, model)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update active model: ${e.message}", e)
                }
            }
        }
    }

    private suspend fun persistSelectedModel(provider: String, model: String) {
        configSaver.save(
            revert = { stored -> copy(activeModel = stored.activeModel, selectedModels = stored.selectedModels) },
            update = selectedModelUpdate(provider, model)
        )
    }

    /** The stored-config edit that records [model] as [provider]'s pick. */
    private fun selectedModelUpdate(provider: String, model: String): (LLMConfig) -> LLMConfig {
        // Prefer this session's in-memory Claude/live list for the provider
        // if DataStore has not absorbed refreshModels yet.
        val memoryModels = _llmConfig.value.modelCache[provider]
        return { current ->
            val baseConfig = if (!memoryModels.isNullOrEmpty()) {
                current.copy(modelCache = current.modelCache + (provider to memoryModels))
            } else {
                current
            }
            val withSelection = baseConfig.withSelectedModel(provider, model)
            if (com.opendroid.ai.core.llm.ProviderCatalog.canonicalName(provider) == "LiteRT-LM (On-device)") {
                withSelection.copy(
                    preferredOriginModelId = model,
                    explicitOriginModelLock = true,
                    originGemma4Migrated = true
                )
            } else {
                withSelection
            }
        }
    }

    /**
     * Stores an explicit planning fallback allowlist. No provider is inferred
     * from credentials alone; the list is the user's authorization boundary.
     */
    fun updateFallbackProvider(providerName: String, enabled: Boolean) {
        val provider = ProviderCatalog.canonicalName(providerName)
        val updated = _llmConfig.value.fallbackProviders.toMutableList().apply {
            if (enabled) add(provider) else removeAll { it == provider }
        }.distinct()
        _llmConfig.value = _llmConfig.value.copy(fallbackProviders = updated)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(fallbackProviders = stored.fallbackProviders) }
            ) { current ->
                current.copy(fallbackProviders = updated)
            }
        }
    }

    fun updateApiKey(providerName: String, key: String) {
        val keys = _llmConfig.value.apiKeys.toMutableMap()
        keys[providerName] = key
        _llmConfig.value = _llmConfig.value.copy(apiKeys = keys)
        
        apiKeyUpdateJobs[providerName]?.cancel()
        apiKeyUpdateJobs[providerName] = viewModelScope.launch {
            try {
                delay(1000)
                val saved = configSaver.save(
                    revert = { stored -> copy(apiKeys = apiKeys.withEntryFrom(stored.apiKeys, providerName)) }
                ) { current ->
                    val currentKeys = current.apiKeys.toMutableMap()
                    currentKeys[providerName] = key
                    current.copy(apiKeys = currentKeys)
                }
                if (saved && providerName == _llmConfig.value.activeProvider) {
                    refreshModels(force = true)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update API Key: ${e.message}", e)
                }
            }
        }
    }

    fun updateElevenLabsApiKey(key: String) {
        _llmConfig.value = _llmConfig.value.copy(elevenLabsApiKey = key)
        elevenLabsApiKeyJob?.cancel()
        elevenLabsApiKeyJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(elevenLabsApiKey = stored.elevenLabsApiKey) }
                ) { current ->
                    current.copy(elevenLabsApiKey = key)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update ElevenLabs API Key: ${e.message}", e)
                }
            }
        }
    }

    fun updateElevenLabsVoiceId(voiceId: String) {
        _llmConfig.value = _llmConfig.value.copy(elevenLabsVoiceId = voiceId)
        elevenLabsVoiceIdJob?.cancel()
        elevenLabsVoiceIdJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(elevenLabsVoiceId = stored.elevenLabsVoiceId) }
                ) { current ->
                    current.copy(elevenLabsVoiceId = voiceId)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update ElevenLabs Voice ID: ${e.message}", e)
                }
            }
        }
    }

    fun updateOllamaUrl(url: String) {
        _llmConfig.value = _llmConfig.value.copy(ollamaUrl = url)
        ollamaUrlJob?.cancel()
        ollamaUrlJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(ollamaUrl = stored.ollamaUrl) }
                ) { current ->
                    current.copy(ollamaUrl = url)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Ollama URL: ${e.message}", e)
                }
            }
        }
    }

    /** Out-of-range values are clamped rather than rejected, so a half-typed number still saves. */
    fun updateOllamaTimeout(seconds: Int) {
        val clamped = OllamaTimeout.clamp(seconds)
        _llmConfig.value = _llmConfig.value.copy(ollamaTimeoutSeconds = clamped)
        ollamaTimeoutJob?.cancel()
        ollamaTimeoutJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(ollamaTimeoutSeconds = stored.ollamaTimeoutSeconds) }
                ) { current ->
                    current.copy(ollamaTimeoutSeconds = clamped)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Ollama timeout: ${e.message}", e)
                }
            }
        }
    }

    fun updateCopilotUrl(url: String) {
        _llmConfig.value = _llmConfig.value.copy(copilotUrl = url)
        copilotUrlJob?.cancel()
        copilotUrlJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored -> copy(copilotUrl = stored.copilotUrl) }
                ) { current ->
                    current.copy(copilotUrl = url)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update Copilot URL: ${e.message}", e)
                }
            }
        }
    }

    fun updateCustomEndpoint(providerName: String, url: String) {
        val endpoints = _llmConfig.value.customEndpoints.toMutableMap()
        endpoints[providerName] = url
        _llmConfig.value = _llmConfig.value.copy(customEndpoints = endpoints)
        
        customEndpointJob?.cancel()
        customEndpointJob = viewModelScope.launch {
            try {
                delay(1000)
                configSaver.save(
                    revert = { stored ->
                        copy(customEndpoints = customEndpoints.withEntryFrom(stored.customEndpoints, providerName))
                    }
                ) { current ->
                    val currentEndpoints = current.customEndpoints.toMutableMap()
                    currentEndpoints[providerName] = url
                    current.copy(customEndpoints = currentEndpoints)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    android.util.Log.e("SettingsViewModel", "Failed to update custom endpoint: ${e.message}", e)
                }
            }
        }
    }

    fun testConnection(providerName: String) {
        connectionTestJob?.cancel()
        clearInFlightConnectionState()
        connectionTestJob = viewModelScope.launch {
            runConnectionTest(providerName, index = 1, total = 1)
        }
    }

    fun testAllConfigured() {
        connectionTestJob?.cancel()
        clearInFlightConnectionState()
        connectionTestJob = viewModelScope.launch {
            val snapshot = _llmConfig.value
            val providers = ConnectionTestPlanner.configuredProviders(snapshot)
            providers.forEachIndexed { index, providerName ->
                if (!coroutineContext.isActive) return@launch
                _connectionBatchProgress.value = ConnectionTestState.Testing(
                    provider = providerName,
                    index = index + 1,
                    total = providers.size
                )
                runConnectionTest(providerName, index = index + 1, total = providers.size)
            }
            _connectionBatchProgress.value = null
        }
    }

    fun cancelConnectionTests() {
        connectionTestJob?.cancel()
        connectionTestJob = null
        clearInFlightConnectionState()
    }

    /**
     * Resets everything a cancelled test run would otherwise leave dangling: the batch
     * progress banner ("Testing X of Y") and any provider row still stuck at Testing.
     * Cancelled in-flight providers return to their terminal not-tested presentation
     * rather than being mislabeled as failures.
     */
    private fun clearInFlightConnectionState() {
        _connectionBatchProgress.value = null
        val results = _connectionResults.value
        if (results.values.any { it is ConnectionTestState.Testing }) {
            _connectionResults.value = results.filterValues { it !is ConnectionTestState.Testing }
        }
    }

    private suspend fun runConnectionTest(providerName: String, index: Int, total: Int) {
        val provider = ProviderCatalog.canonicalName(providerName)
        val snapshot = _llmConfig.value
        val model = snapshot.selectedModelFor(provider)
        val now = System.currentTimeMillis()
        val gap = ConnectionTestPlanner.configurationGap(snapshot, provider)
        if (gap != null) {
            publishConnectionResult(ConnectionTestPlanner.stamp(gap, now))
            return
        }

        publishConnectionResult(ConnectionTestState.Testing(provider, index, total))
        val candidateKey = snapshot.apiKeys[provider].orEmpty()
        val candidateEndpoint = when (provider) {
            "Ollama" -> snapshot.ollamaUrl
            "Copilot API" -> snapshot.copilotUrl
            else -> snapshot.customEndpoints[provider].orEmpty()
        }
        val registrations = buildList {
            if (candidateKey.isNotBlank()) add(SecretRegistry.register(candidateKey))
            if (candidateEndpoint.isNotBlank()) add(SecretRegistry.register(candidateEndpoint))
        }
        try {
            // Flush the on-screen key and endpoint first: the provider reads the saved
            // config, which lags typing by the save debounce.
            settingsRepository.updateConfig { current ->
                ConnectionTestPlanner.withCandidateConnection(current, snapshot, provider)
            }
            val factory = llmProviderFactory.get()
            val llmProvider = factory.getProviderByName(provider)
            val request = LLMRequest(
                systemPrompt = "You are a speed test server. Respond with 'pong'.",
                messages = listOf(
                    ChatMessage(id = "1", text = "ping", sender = ChatMessage.Sender.USER)
                ),
                responseFormat = ResponseFormat.TEXT,
                retryPolicy = RetryPolicy.NONE
            )
            val response = llmProvider.complete(request)
            val connected = ConnectionTestPlanner.success(
                provider = provider,
                model = response.model.ifBlank { model },
                latencyMs = response.latencyMs,
                testedAtMillis = System.currentTimeMillis()
            )
            publishConnectionResult(connected)
            val updatedBenchmarks = _llmConfig.value.latencyBenchmarks.toMutableMap()
            updatedBenchmarks[provider] = connected.latencyMs
            _llmConfig.value = _llmConfig.value.copy(latencyBenchmarks = updatedBenchmarks)
            configSaver.save(
                revert = { stored ->
                    copy(latencyBenchmarks = latencyBenchmarks.withEntryFrom(stored.latencyBenchmarks, provider))
                }
            ) { current ->
                current.copy(
                    latencyBenchmarks = current.latencyBenchmarks + (provider to connected.latencyMs)
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            publishConnectionResult(
                ConnectionTestPlanner.fromException(
                    provider = provider,
                    model = model,
                    throwable = e,
                    testedAtMillis = System.currentTimeMillis()
                )
            )
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    private fun publishConnectionResult(state: ConnectionTestState) {
        val provider = when (state) {
            is ConnectionTestState.Idle -> return
            is ConnectionTestState.Testing -> state.provider
            is ConnectionTestState.Connected -> state.provider
            is ConnectionTestState.Failed -> state.provider
            is ConnectionTestState.ConfigMissing -> state.provider
        }
        _connectionResults.value = _connectionResults.value + (provider to state)
    }

    fun setAutoMode(mode: AutoMode) {
        _llmConfig.value = _llmConfig.value.copy(autoMode = mode, autoConfirmPlans = mode == AutoMode.YOLO)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(autoMode = stored.autoMode, autoConfirmPlans = stored.autoConfirmPlans) }
            ) { current ->
                current.copy(autoMode = mode, autoConfirmPlans = mode == AutoMode.YOLO)
            }
        }
    }

    /** Removes one grant. Writes the RESOLVED map minus the action, so the
     *  first revoke also materializes the seeded defaults (a revoked default
     *  must never come back on the next read). */
    fun revokeGrant(action: String) {
        val updated = _llmConfig.value.effectiveGrantedActions() - action
        _llmConfig.value = _llmConfig.value.copy(grantedActions = updated)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(grantedActions = stored.grantedActions) }
            ) { current ->
                current.copy(grantedActions = current.effectiveGrantedActions() - action)
            }
        }
    }

    fun updateMultiAgentMode(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(multiAgentModeEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(multiAgentModeEnabled = stored.multiAgentModeEnabled) }
            ) { current ->
                current.copy(multiAgentModeEnabled = enabled)
            }
        }
    }

    fun updateShowFloatingButton(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(showFloatingButton = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(showFloatingButton = stored.showFloatingButton) }
            ) { current ->
                current.copy(showFloatingButton = enabled)
            }
        }
    }

    fun updateWakePhraseMode(mode: com.opendroid.ai.core.voice.WakePhraseMode) {
        _llmConfig.value = _llmConfig.value.copy(wakePhraseMode = mode)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(wakePhraseMode = stored.wakePhraseMode) }
            ) { current ->
                current.copy(wakePhraseMode = mode)
            }
        }
    }

    fun updateWakePronunciation(pronunciation: com.opendroid.ai.core.voice.WakePronunciation) {
        _llmConfig.value = _llmConfig.value.copy(wakePronunciation = pronunciation)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(wakePronunciation = stored.wakePronunciation) }
            ) { current ->
                current.copy(wakePronunciation = pronunciation)
            }
        }
    }

    fun updateWakeCustomPhonemes(phonemes: String) {
        val cleaned = phonemes.trim()
        _llmConfig.value = _llmConfig.value.copy(wakeCustomPhonemes = cleaned)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(wakeCustomPhonemes = stored.wakeCustomPhonemes) }
            ) { current ->
                current.copy(wakeCustomPhonemes = cleaned)
            }
        }
    }

    fun updateWakeSensitivity(sensitivity: com.opendroid.ai.core.voice.WakeSensitivity) {
        _llmConfig.value = _llmConfig.value.copy(wakeSensitivity = sensitivity)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(wakeSensitivity = stored.wakeSensitivity) }
            ) { current ->
                current.copy(wakeSensitivity = sensitivity)
            }
        }
    }

    fun updateWakeCooldownMs(cooldownMs: Long) {
        val clamped = cooldownMs.coerceIn(500L, 10_000L)
        _llmConfig.value = _llmConfig.value.copy(wakeCooldownMs = clamped)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(wakeCooldownMs = stored.wakeCooldownMs) }
            ) { current ->
                current.copy(wakeCooldownMs = clamped)
            }
        }
    }

    fun updatePlayWakeGreeting(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(playWakeGreeting = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(playWakeGreeting = stored.playWakeGreeting) }
            ) { current ->
                current.copy(playWakeGreeting = enabled)
            }
        }
    }

    fun updateAoraIsolatedSentinel(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(aoraIsolatedSentinel = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraIsolatedSentinel = stored.aoraIsolatedSentinel) }
            ) { current ->
                current.copy(aoraIsolatedSentinel = enabled)
            }
        }
    }

    fun updateAoraAllowScreenOffStandby(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(aoraAllowScreenOffStandby = enabled)
        audioCoordinator?.setAoraScreenOffStandby(enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraAllowScreenOffStandby = stored.aoraAllowScreenOffStandby) }
            ) { current ->
                current.copy(aoraAllowScreenOffStandby = enabled)
            }
        }
    }

    fun updateAoraTempSuspended(suspended: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(aoraTempSuspended = suspended)
        audioCoordinator?.setAoraTempSuspended(suspended, "user_toggle")
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraTempSuspended = stored.aoraTempSuspended) }
            ) { current ->
                current.copy(aoraTempSuspended = suspended)
            }
        }
    }

    fun updateAoraAdaptiveEchoEnabled(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(aoraAdaptiveEchoEnabled = enabled)
        audioCoordinator?.setAoraAdaptiveEchoEnabled(enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraAdaptiveEchoEnabled = stored.aoraAdaptiveEchoEnabled) }
            ) { current ->
                current.copy(aoraAdaptiveEchoEnabled = enabled)
            }
        }
    }

    fun updateAoraSpeakerGuardEnabled(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(aoraSpeakerGuardEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraSpeakerGuardEnabled = stored.aoraSpeakerGuardEnabled) }
            ) { current ->
                current.copy(aoraSpeakerGuardEnabled = enabled)
            }
        }
    }

    fun triggerImmediateAoraMicShutdown() {
        _llmConfig.value = _llmConfig.value.copy(showFloatingButton = true, aoraTempSuspended = false)
        audioCoordinator?.emergencyStop()
        viewModelScope.launch {
            configSaver.save(
                revert = { stored ->
                    copy(
                        showFloatingButton = stored.showFloatingButton,
                        aoraTempSuspended = stored.aoraTempSuspended
                    )
                }
            ) { current ->
                current.copy(showFloatingButton = true, aoraTempSuspended = false)
            }
        }
    }

    fun refreshAoraHardwareReport() {
        val hw = AoraHardwareCapabilityAudit.inspect(context)
        _aoraHardwareReport.value = hw
        _alwaysAliveHealth.value = AlwaysAliveHealthStore.read(context)
        val pss = AoraProcessBridge.querySentinelProcessPssMb(context)
        audioCoordinator?.updateAoraEnvironmentState(
            isDefaultAssistant = hw.isDefaultAssistant,
            ignoringBatteryOptimizations = hw.ignoringBatteryOptimizations,
            batteryLevelPct = hw.batteryPct,
            sentinelPssMb = pss
        )
        aoraExperienceController?.refreshOverlayPermission()
    }

    fun setAlwaysAliveEnabled(enabled: Boolean) {
        val cur = _llmConfig.value
        val nextPhraseMode = if (enabled) com.opendroid.ai.core.voice.WakePhraseMode.BOTH else cur.wakePhraseMode
        _llmConfig.value = cur.copy(
            showFloatingButton = !enabled,
            aoraIsolatedSentinel = true,
            aoraTempSuspended = false,
            wakePhraseMode = nextPhraseMode
        )
        AlwaysAliveHealthStore.syncPreferences(
            context = context,
            alwaysAliveEnabled = enabled,
            allowScreenOffStandby = cur.aoraAllowScreenOffStandby,
            phraseModeName = nextPhraseMode.name,
            sensitivityName = cur.wakeSensitivity.name,
            pronunciationName = cur.wakePronunciation.name
        )
        AlwaysAliveHealthStore.recordEvent(
            context,
            event = if (enabled) "ALWAYS_ALIVE_ENABLED (All 6 Phrases)" else "ALWAYS_ALIVE_DISABLED",
            clearMicError = enabled
        )
        if (enabled) {
            runCatching { com.opendroid.ai.core.service.OpenDroidService.start(context) }
        } else {
            com.opendroid.ai.core.service.AoraSentinelService.stop(context)
        }
        viewModelScope.launch {
            configSaver.save(
                revert = { stored ->
                    copy(
                        showFloatingButton = stored.showFloatingButton,
                        aoraIsolatedSentinel = stored.aoraIsolatedSentinel,
                        aoraTempSuspended = stored.aoraTempSuspended,
                        wakePhraseMode = stored.wakePhraseMode
                    )
                }
            ) { stored ->
                stored.copy(
                    showFloatingButton = !enabled,
                    aoraIsolatedSentinel = true,
                    aoraTempSuspended = false,
                    wakePhraseMode = if (enabled) com.opendroid.ai.core.voice.WakePhraseMode.BOTH else stored.wakePhraseMode
                )
            }
            refreshAoraHardwareReport()
        }
    }

    fun setLiveDiagnosticMode(enabled: Boolean) {
        _liveDiagnosticEnabled.value = enabled
        com.opendroid.ai.core.service.AoraSentinelService.setLiveDiagMode(context, enabled)
        if (enabled) {
            refreshAoraHardwareReport()
        }
    }

    fun runLiveWakeWordTest() {
        if (_isRunningWakeTest.value) return
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!micOk) {
            _wakeTestStatus.value = "Blocked: grant Microphone permission to run wake test."
            return
        }
        _isRunningWakeTest.value = true
        _liveDiagnosticEnabled.value = true
        _wakeTestStatus.value = "Pausing :aora sentinel & initializing Sherpa-ONNX 3M KWS..."
        viewModelScope.launch(Dispatchers.IO) {
            val curCfg = _llmConfig.value
            val wasSuspended = curCfg.aoraTempSuspended
            val cfg = curCfg.toWakeEngineConfig()
            val testDetector = LocalWakeWordDetector(
                context = context,
                kwsEngine = SherpaOnnxWakeEngine(context),
                audioSource = AndroidWakeAudioSource(context),
                initialConfig = cfg,
                vadGateEnabled = true,
                signalVerificationEnabled = true
            )
            val telemetryJob = launch {
                testDetector.aoraMetrics.collect { m ->
                    _liveTestMetrics.value = m
                }
            }
            try {
                // Pause isolated :aora sentinel cleanly so AudioRecord does not contend across processes!
                audioCoordinator?.setAoraTempSuspended(true, "live_wake_test")
                com.opendroid.ai.core.service.AoraSentinelService.pause(context)
                delay(280L)
                val startMs = System.currentTimeMillis()
                val latch = java.util.concurrent.CountDownLatch(1)
                var failureMsg: String? = null
                testDetector.startListening(
                    onWakeDetected = { latch.countDown() },
                    onFailure = { reason ->
                        failureMsg = reason
                        latch.countDown()
                    }
                )
                val dInit = testDetector.diagnostics.value
                if (!dInit.modelReady) {
                    _wakeTestStatus.value = "Init failed: ${failureMsg ?: dInit.lastError ?: "model assets missing"}"
                    return@launch
                }
                _wakeTestStatus.value = "Listening 8s (${cfg.phraseMode.label}) — say any phrase cleanly..."
                val triggered = latch.await(8, java.util.concurrent.TimeUnit.SECONDS)
                val dEnd = testDetector.diagnostics.value
                val mEnd = testDetector.currentAoraMetrics()
                _wakeTestStatus.value = when {
                    failureMsg != null -> "Mic capture failed: $failureMsg"
                    triggered && !dEnd.lastDetectedPhrase.isNullOrBlank() -> {
                        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        "Triggered ${dEnd.lastDetectedPhrase} in ${elapsed}ms (RMS=${"%.4f".format(dEnd.lastWakeRms)}, SNR=${"%.2f".format(dEnd.lastWakeSnrRatio)})"
                    }
                    else -> "Captured ${mEnd.totalFramesCaptured} frames (KWS fed=${mEnd.kwsFramesExecuted}, lastRms=${"%.4f".format(mEnd.lastFrameRms)}, peak=${"%.4f".format(mEnd.peakAmplitude)}) — no match (${mEnd.lastRejectionReason ?: "adjust sensitivity or speak clearly"})."
                }
            } finally {
                telemetryJob.cancel()
                testDetector.destroy()
                _liveTestMetrics.value = null
                audioCoordinator?.setAoraTempSuspended(wasSuspended, "live_wake_test_done")
                val latest = _llmConfig.value
                if (!latest.showFloatingButton && !wasSuspended) {
                    com.opendroid.ai.core.service.AoraSentinelService.startOrConfigure(
                        context = context,
                        config = latest.toWakeEngineConfig(),
                        speakerGuard = latest.aoraSpeakerGuardEnabled
                    )
                }
                _isRunningWakeTest.value = false
                refreshAoraHardwareReport()
            }
        }
    }

    fun updateAoraEdgeConfig(config: AoraEdgeConfig) {
        val normalized = config.normalized()
        _llmConfig.value = _llmConfig.value.copy(aoraEdgeConfig = normalized)
        val intent = android.content.Intent(context, com.opendroid.ai.core.aora.AoraEdgeOverlayService::class.java)
        if (normalized.enabled && com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit.canDrawOverlays(context)) {
            runCatching { context.startService(intent) }
        } else {
            runCatching { context.stopService(intent) }
        }
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aoraEdgeConfig = stored.aoraEdgeConfig) }
            ) { current ->
                current.copy(aoraEdgeConfig = normalized)
            }
        }
    }

    fun resetAoraEdgeConfig() {
        updateAoraEdgeConfig(AoraEdgeConfig())
    }

    fun openEdgePanel() {
        aoraExperienceController?.setPanelOpen(true)
    }

    fun updateSpeechProviderMode(mode: SpeechProviderMode) {
        _llmConfig.value = _llmConfig.value.copy(speechProviderMode = mode)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechProviderMode = stored.speechProviderMode) }
            ) { current ->
                current.copy(speechProviderMode = mode)
            }
        }
    }

    fun updateSpeechLanguageCode(code: String) {
        val normalized = code.trim().lowercase()
        _llmConfig.value = _llmConfig.value.copy(speechLanguageCode = normalized)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechLanguageCode = stored.speechLanguageCode) }
            ) { current ->
                current.copy(speechLanguageCode = normalized)
            }
        }
    }

    fun revokeRememberedLaunchAction(scopedKey: String) {
        val target = scopedKey.trim()
        if (target.isEmpty()) return
        val updatedMap = _llmConfig.value.rememberedLaunchActions.filterKeys { !it.equals(target, ignoreCase = true) }
        _llmConfig.value = _llmConfig.value.copy(rememberedLaunchActions = updatedMap)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(rememberedLaunchActions = stored.rememberedLaunchActions) }
            ) { current ->
                current.copy(
                    rememberedLaunchActions = current.rememberedLaunchActions.filterKeys {
                        !it.equals(target, ignoreCase = true)
                    }
                )
            }
        }
    }

    fun clearRememberedLaunchActions() {
        _llmConfig.value = _llmConfig.value.copy(rememberedLaunchActions = emptyMap())
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(rememberedLaunchActions = stored.rememberedLaunchActions) }
            ) { current ->
                current.copy(rememberedLaunchActions = emptyMap())
            }
        }
    }

    fun updateSpeechModelId(modelId: SpeechModelId) {
        _llmConfig.value = _llmConfig.value.copy(speechModelId = modelId)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechModelId = stored.speechModelId) }
            ) { current ->
                current.copy(speechModelId = modelId)
            }
        }
    }

    fun updateSpeechQualityProfile(profile: SpeechRecognitionQualityProfile) {
        _llmConfig.value = _llmConfig.value.copy(speechQualityProfile = profile)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechQualityProfile = stored.speechQualityProfile) }
            ) { current ->
                current.copy(speechQualityProfile = profile)
            }
        }
    }

    fun updateAllowCloudSpeechFallback(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(allowCloudSpeechFallback = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(allowCloudSpeechFallback = stored.allowCloudSpeechFallback) }
            ) { current ->
                current.copy(allowCloudSpeechFallback = enabled)
            }
        }
    }

    fun updateEnableNeuralNoiseSuppression(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(enableNeuralNoiseSuppression = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(enableNeuralNoiseSuppression = stored.enableNeuralNoiseSuppression) }
            ) { current ->
                current.copy(enableNeuralNoiseSuppression = enabled)
            }
        }
    }

    fun updateEnableIntelligentSpeechRouting(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(enableIntelligentSpeechRouting = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(enableIntelligentSpeechRouting = stored.enableIntelligentSpeechRouting) }
            ) { current ->
                current.copy(enableIntelligentSpeechRouting = enabled)
            }
        }
    }

    fun updateContinuousConversationEnabled(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(continuousConversationEnabled = enabled)
        audioCoordinator?.setContinuousConversationEnabled(enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(continuousConversationEnabled = stored.continuousConversationEnabled) }
            ) { current ->
                current.copy(continuousConversationEnabled = enabled)
            }
        }
    }

    fun updateAiResponseProfile(profile: com.opendroid.ai.data.models.AiResponseProfile) {
        _llmConfig.value = _llmConfig.value.copy(aiResponseProfile = profile)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(aiResponseProfile = stored.aiResponseProfile) }
            ) { current ->
                current.copy(aiResponseProfile = profile)
            }
        }
    }

    fun updateSpeechCustomVocabulary(rawTerms: String) {
        val list = rawTerms.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        _llmConfig.value = _llmConfig.value.copy(speechCustomVocabulary = list)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechCustomVocabulary = stored.speechCustomVocabulary) }
            ) { current ->
                current.copy(speechCustomVocabulary = list)
            }
        }
    }

    fun updateVoiceInputSourceMode(mode: VoiceInputSourceMode) {
        _llmConfig.value = _llmConfig.value.copy(voiceInputSourceMode = mode)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(voiceInputSourceMode = stored.voiceInputSourceMode) }
            ) { current ->
                current.copy(voiceInputSourceMode = mode)
            }
        }
    }

    fun updateSpeechCorrectionLearningEnabled(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(speechCorrectionLearningEnabled = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(speechCorrectionLearningEnabled = stored.speechCorrectionLearningEnabled) }
            ) { current ->
                current.copy(speechCorrectionLearningEnabled = enabled)
            }
        }
    }

    fun upsertPersonalDictionaryEntry(
        canonicalTerm: String,
        rawAliases: String,
        category: PersonalDictionaryCategory,
        phoneticHint: String = "",
        scope: AliasNormalizationScope = AliasNormalizationScope.ALWAYS,
        entryId: String? = null
    ) {
        val aliases = rawAliases.split(",").map { it.trim() }.filter { it.isNotBlank() }
        val updated = SpeechCorrectionLearner.upsertDictionaryEntry(
            existing = PersonalDictionaryDefaults.resolveEntries(_llmConfig.value.personalDictionary),
            canonicalTerm = canonicalTerm,
            aliases = aliases,
            category = category,
            phoneticHint = phoneticHint,
            scope = scope,
            entryId = entryId
        )
        _llmConfig.value = _llmConfig.value.copy(personalDictionary = updated)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personalDictionary = stored.personalDictionary) }
            ) { current ->
                val base = PersonalDictionaryDefaults.resolveEntries(current.personalDictionary)
                current.copy(
                    personalDictionary = SpeechCorrectionLearner.upsertDictionaryEntry(
                        existing = base,
                        canonicalTerm = canonicalTerm,
                        aliases = aliases,
                        category = category,
                        phoneticHint = phoneticHint,
                        scope = scope,
                        entryId = entryId
                    )
                )
            }
        }
    }

    fun deletePersonalDictionaryEntry(entryId: String) {
        val currentList = PersonalDictionaryDefaults.resolveEntries(_llmConfig.value.personalDictionary)
        val filtered = currentList.filterNot { it.id == entryId }
        _llmConfig.value = _llmConfig.value.copy(personalDictionary = filtered)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personalDictionary = stored.personalDictionary) }
            ) { current ->
                val base = PersonalDictionaryDefaults.resolveEntries(current.personalDictionary)
                current.copy(personalDictionary = base.filterNot { it.id == entryId })
            }
        }
    }

    fun clearLearnedSpeechCorrections() {
        _llmConfig.value = _llmConfig.value.copy(learnedSpeechCorrections = emptyList())
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(learnedSpeechCorrections = stored.learnedSpeechCorrections) }
            ) { current ->
                current.copy(learnedSpeechCorrections = emptyList())
            }
        }
    }

    fun updatePersonalityProfile(transform: (PersonalityProfileConfig) -> PersonalityProfileConfig) {
        val next = transform(_llmConfig.value.personalityProfile).let { profile ->
            profile.copy(
                expressionIntensity = profile.expressionIntensity.coerceIn(0f, 1f),
                playfulness = profile.playfulness.coerceIn(0f, 1f),
                warmth = profile.warmth.coerceIn(0f, 1f),
                charm = profile.charm.coerceIn(0f, 1f),
                vocalExpressiveness = profile.vocalExpressiveness.coerceIn(0f, 1f)
            )
        }
        _llmConfig.value = _llmConfig.value.copy(personalityProfile = next)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(personalityProfile = stored.personalityProfile) }
            ) { current ->
                transform(current.personalityProfile).let { p ->
                    current.copy(
                        personalityProfile = p.copy(
                            expressionIntensity = p.expressionIntensity.coerceIn(0f, 1f),
                            playfulness = p.playfulness.coerceIn(0f, 1f),
                            warmth = p.warmth.coerceIn(0f, 1f),
                            charm = p.charm.coerceIn(0f, 1f),
                            vocalExpressiveness = p.vocalExpressiveness.coerceIn(0f, 1f)
                        )
                    )
                }
            }
        }
    }

    fun applyExpressionPreset(preset: ExpressionPresetProfile) {
        updatePersonalityProfile { it.withPreset(preset) }
    }

    fun addConfirmedExpressionPreference(category: String, summary: String) {
        val cleanSummary = summary.trim().take(120)
        if (cleanSummary.isEmpty()) return
        val entry = ConfirmedExpressionPreference(
            category = category.trim().ifEmpty { "Style" },
            summary = cleanSummary,
            enabled = true
        )
        updatePersonalityProfile { cur ->
            val dedup = cur.confirmedPreferences.filterNot {
                it.summary.equals(cleanSummary, ignoreCase = true)
            }
            cur.copy(confirmedPreferences = (listOf(entry) + dedup).take(12))
        }
    }

    fun toggleConfirmedExpressionPreference(prefId: String) {
        updatePersonalityProfile { cur ->
            cur.copy(
                confirmedPreferences = cur.confirmedPreferences.map {
                    if (it.id == prefId) it.copy(enabled = !it.enabled) else it
                }
            )
        }
    }

    fun deleteConfirmedExpressionPreference(prefId: String) {
        updatePersonalityProfile { cur ->
            cur.copy(confirmedPreferences = cur.confirmedPreferences.filterNot { it.id == prefId })
        }
    }

    fun clearConfirmedExpressionPreferences() {
        updatePersonalityProfile { cur -> cur.copy(confirmedPreferences = emptyList()) }
    }

    fun previewExpressiveSpeech() {
        val profile = _llmConfig.value.personalityProfile
        val sample = when {
            profile.professionalMode || profile.expressionPreset == ExpressionPresetProfile.SUBTLE ->
                "Hello Zarro. Everything is set up cleanly and ready whenever you want to begin."
            profile.expressionPreset == ExpressionPresetProfile.HIGHLY_EXPRESSIVE || profile.playfulness >= 0.7f ->
                "Awwwwww! Haha... thank youuuu, Zarrooo! Ohhh, I'm wide awake and ready when you are!"
            else ->
                "Heyyy, Zarrooo! I'm right here listening whenever you want to talk."
        }
        val mode = when {
            profile.professionalMode -> AmePersonalityMode.FOCUSED
            profile.playfulness >= 0.55f -> AmePersonalityMode.PLAYFUL
            else -> profile.preferredDefaultMode
        }
        val activeProfile = KokoroVoiceProfile.fromId(_llmConfig.value.voiceProfileId)
        val plan = EmotionalPerformancePlanner.plan(
            rawText = sample,
            emotion = if (profile.professionalMode) TentativeEmotion.FOCUSED else TentativeEmotion.HAPPY,
            personalityMode = mode,
            expressivenessIntensity = profile.vocalExpressiveness,
            capabilityProfile = VoiceCapabilityRegistry.resolveForProfile(activeProfile)
        )
        audioCoordinator?.setExpressionModeOverride(null)
        audioCoordinator?.setSpeechDeliveryContext(
            emotion = if (profile.professionalMode) TentativeEmotion.FOCUSED else TentativeEmotion.HAPPY,
            personalityMode = mode,
            expressivenessIntensity = profile.vocalExpressiveness
        )
        audioCoordinator?.previewLocalVoice(
            voiceName = _llmConfig.value.voiceProfileId,
            sampleText = if (profile.hybridExpressionsEnabled) {
                "Hehe, ${plan.spokenText.ifBlank { sample }}"
            } else {
                plan.spokenText.ifBlank { sample }
            }
        )
    }

    fun updateVoiceOutputProvider(provider: VoiceOutputProvider) {
        _llmConfig.value = _llmConfig.value.copy(voiceOutputProvider = provider)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(voiceOutputProvider = stored.voiceOutputProvider) }
            ) { current ->
                current.copy(voiceOutputProvider = provider)
            }
        }
    }

    fun updateTtsSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.6f, 1.6f)
        _llmConfig.value = _llmConfig.value.copy(ttsSpeechRate = clamped)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(ttsSpeechRate = stored.ttsSpeechRate) }
            ) { current ->
                current.copy(ttsSpeechRate = clamped)
            }
        }
    }

    fun updateTtsSpeechPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.6f, 1.5f)
        _llmConfig.value = _llmConfig.value.copy(ttsSpeechPitch = clamped)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(ttsSpeechPitch = stored.ttsSpeechPitch) }
            ) { current ->
                current.copy(ttsSpeechPitch = clamped)
            }
        }
    }

    fun downloadSpeechModel(modelId: SpeechModelId, consentConfirmed: Boolean) {
        val mgr = speechModelManager ?: return
        _speechModelError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val res = mgr.downloadModel(modelId, consentConfirmed)
            if (res.isFailure) {
                _speechModelError.value = res.exceptionOrNull()?.message ?: "Download failed"
            }
        }
    }

    fun cancelSpeechModelDownload() {
        speechModelManager?.cancelDownload()
    }

    fun deleteSpeechModel(modelId: SpeechModelId) {
        speechModelManager?.deleteModel(modelId)
        _speechModelError.value = null
    }

    fun refreshVoiceState() {
        viewModelScope.launch(Dispatchers.IO) {
            voiceModelManager?.refreshAvailability()
            voiceIdentityManager?.listProfiles()?.let { _voiceIdentities.value = it }
            val installedVoices = runCatching { audioCoordinator?.getInstalledLocalVoices().orEmpty() }.getOrDefault(emptyList())
            _availableLocalVoices.value = installedVoices
        }
        viewModelScope.launch {
            audioCoordinator?.snapshot?.collect { snap ->
                if (snap.state != AudioSessionState.SPEAKING && _previewingVoiceKey.value != null) {
                    _previewingVoiceKey.value = null
                }
            }
        }
    }

    fun downloadKokoroVoiceModel(consentConfirmed: Boolean) {
        val mgr = voiceModelManager ?: return
        _voiceModelError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val res = mgr.downloadKokoroModel(consentConfirmed)
            if (res.isFailure) {
                _voiceModelError.value = res.exceptionOrNull()?.message ?: "Voice download failed"
            }
        }
    }

    fun cancelKokoroVoiceDownload() {
        voiceModelManager?.cancelActiveDownload()
    }

    fun deleteKokoroVoiceModel() {
        voiceModelManager?.deleteModel()
        _voiceModelError.value = null
    }

    fun cleanupObsoleteVoiceModels(onResult: ((Long) -> Unit)? = null) {
        val mgr = voiceModelManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val bytesFreed = mgr.cleanupObsoleteExperimentalModels()
            mgr.refreshAvailability()
            if (onResult != null) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    onResult(bytesFreed)
                }
            }
        }
    }

    fun downloadLiteRtGpuVoiceModel(consentConfirmed: Boolean) {
        val mgr = voiceModelManager ?: return
        _voiceModelError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val res = mgr.downloadLiteRtGpuModel(consentConfirmed)
            if (res.isFailure) {
                _voiceModelError.value = res.exceptionOrNull()?.message ?: "GPU voice download failed"
            }
        }
    }

    fun deleteLiteRtGpuVoiceModel() {
        voiceModelManager?.deleteLiteRtModel()
        _voiceModelError.value = null
    }

    fun downloadOmniVoiceVoiceModels(consentConfirmed: Boolean, useLowMemoryQ4: Boolean = false) {
        val mgr = voiceModelManager ?: return
        _voiceModelError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val res = mgr.downloadOmniVoiceModels(consentConfirmed, useLowMemoryQ4)
            if (res.isFailure) {
                _voiceModelError.value = res.exceptionOrNull()?.message ?: "OmniVoice download failed"
            }
        }
    }

    fun deleteOmniVoiceVoiceModels() {
        voiceModelManager?.deleteOmniVoiceModels()
        _voiceModelError.value = null
    }

    fun updateOmniVoiceIdentity(identityId: String) {
        val chosen = voiceIdentityManager?.selectActiveIdentity(identityId)
            ?: ResonanceIdentityCatalog.findById(identityId)
        voiceIdentityManager?.listProfiles()?.let { _voiceIdentities.value = it }
        _llmConfig.value = _llmConfig.value.copy(
            omniVoiceIdentityId = chosen.identityId,
            angelicIdentityMigrated = true
        )
        viewModelScope.launch {
            configSaver.save(
                revert = { stored ->
                    copy(
                        omniVoiceIdentityId = stored.omniVoiceIdentityId,
                        angelicIdentityMigrated = stored.angelicIdentityMigrated
                    )
                }
            ) { current ->
                current.copy(
                    omniVoiceIdentityId = chosen.identityId,
                    angelicIdentityMigrated = true
                )
            }
        }
    }

    fun updateOmniVoiceGenerationMode(mode: OmniVoiceGenerationMode) {
        _llmConfig.value = _llmConfig.value.copy(omniVoiceGenerationMode = mode)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(omniVoiceGenerationMode = stored.omniVoiceGenerationMode) }
            ) { current ->
                current.copy(omniVoiceGenerationMode = mode)
            }
        }
    }

    fun updateOmniVoiceThermalAutoAdapt(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(omniVoiceThermalAutoAdapt = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(omniVoiceThermalAutoAdapt = stored.omniVoiceThermalAutoAdapt) }
            ) { current ->
                current.copy(omniVoiceThermalAutoAdapt = enabled)
            }
        }
    }

    fun updateOmniVoicePredictivePrewarm(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(omniVoicePredictivePrewarm = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(omniVoicePredictivePrewarm = stored.omniVoicePredictivePrewarm) }
            ) { current ->
                current.copy(omniVoicePredictivePrewarm = enabled)
            }
        }
    }

    fun previewActiveVoiceIdentity() {
        val cfg = _llmConfig.value
        val key = if (offlineKokoroTtsPort?.isOmniVoiceReadyForTurn(cfg) == true) {
            cfg.omniVoiceIdentityId
        } else {
            KokoroVoiceProfile.AME_WHITE.id
        }
        if (_previewingVoiceKey.value == key) {
            stopVoicePreview()
            return
        }
        _previewingVoiceKey.value = key
        if (key == KokoroVoiceProfile.AME_WHITE.id) {
            previewVoiceOption(key)
            return
        }
        audioCoordinator?.stopSpeaking()
        audioCoordinator?.speak("Hey Zarro! I'm Ame, right here whenever you want to talk.")
    }

    fun updateKokoroBackendMode(mode: KokoroBackendMode) {
        _llmConfig.value = _llmConfig.value.copy(kokoroBackendMode = mode)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(kokoroBackendMode = stored.kokoroBackendMode) }
            ) { current ->
                current.copy(kokoroBackendMode = mode)
            }
        }
    }

    fun updateVoiceProfileId(profileId: String) {
        val normalized = KokoroVoiceProfile.fromId(profileId).id
        _llmConfig.value = _llmConfig.value.copy(voiceProfileId = normalized)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(voiceProfileId = stored.voiceProfileId) }
            ) { current ->
                current.copy(voiceProfileId = normalized)
            }
        }
    }

    fun updatePreferredTtsVoice(voiceName: String) {
        val trimmed = voiceName.trim()
        _llmConfig.value = _llmConfig.value.copy(ttsPreferredVoiceName = trimmed)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(ttsPreferredVoiceName = stored.ttsPreferredVoiceName) }
            ) { current ->
                current.copy(ttsPreferredVoiceName = trimmed)
            }
        }
    }

    fun previewVoiceOption(voiceKeyOrName: String, sampleText: String = LocalVoiceCatalog.DEFAULT_PREVIEW_SAMPLE) {
        val coord = audioCoordinator ?: return
        _previewingVoiceKey.value = voiceKeyOrName
        coord.previewLocalVoice(voiceName = voiceKeyOrName, sampleText = sampleText)
    }

    fun stopVoicePreview() {
        _previewingVoiceKey.value = null
        audioCoordinator?.stopSpeaking()
    }

    fun updateDarkMode(enabled: Boolean) {
        _llmConfig.value = _llmConfig.value.copy(isDarkMode = enabled)
        viewModelScope.launch {
            configSaver.save(
                revert = { stored -> copy(isDarkMode = stored.isDarkMode) }
            ) { current ->
                current.copy(isDarkMode = enabled)
            }
        }
    }

    // ── On-Device Model Lifecycle Management ──

    val allModels = modelRepository.allModelsFlow.stateIn(
        scope = viewModelScope,
        started = kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val storageInfo = modelRepository.getStorageInfoFlow().stateIn(
        scope = viewModelScope,
        started = kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
        initialValue = com.opendroid.ai.data.repository.ModelRepository.StorageInfo(0L, 0L, 0L)
    )

    fun isCellularNetwork(): Boolean {
        return try {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                connectivityManager.isActiveNetworkMetered
        } catch (_: Exception) {
            false
        }
    }

    fun downloadModel(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.startDownload(it)
            }
        }
    }

    fun pauseDownload(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.pauseDownload(it)
            }
        }
    }

    fun resumeDownload(modelId: String) {
        viewModelScope.launch {
            val spec = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            spec?.let {
                modelRepository.resumeDownload(it)
            }
        }
    }

    fun cancelDownload(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            if (catalog != null) {
                modelRepository.cancelDownload(catalog)
            } else if (com.opendroid.ai.core.llm.OnDeviceModelRegistry.isCustomId(modelId)) {
                modelRepository.cancelDownload(
                    com.opendroid.ai.core.llm.OnDeviceModelRegistry.customSpec(
                        id = modelId,
                        displayName = modelId,
                        modelFilename = "model.litertlm"
                    )
                )
            }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            if (catalog != null) {
                modelRepository.delete(catalog)
            } else if (com.opendroid.ai.core.llm.OnDeviceModelRegistry.isCustomId(modelId)) {
                modelRepository.delete(
                    com.opendroid.ai.core.llm.OnDeviceModelRegistry.customSpec(
                        id = modelId,
                        displayName = modelId,
                        modelFilename = "model.litertlm"
                    )
                )
            }
        }
    }

    fun loadModel(modelId: String) {
        viewModelScope.launch {
            val catalog = com.opendroid.ai.core.llm.OnDeviceModelRegistry.findById(modelId)
            val spec = catalog
                ?: modelRepository.resolveLiteRTSpec(modelId)
            spec?.let {
                modelRepository.load(it)
                // load() already switches the active on-device provider + model
            }
        }
    }

    fun deleteUnusedModels() {
        viewModelScope.launch {
            modelRepository.deleteUnusedModels()
        }
    }

    private fun clearHuggingFaceVerificationMetadata() {
        // Invoked only from the IO dispatcher because the commit is synchronous.
        if (!appSettingsStore.setHuggingFaceLastVerified(null)) {
            // The in-memory value is already reset to "Never"; only the persisted timestamp
            // survives, so surface it in the log rather than failing the token removal.
            android.util.Log.w(
                "SettingsViewModel",
                "Failed to clear persisted Hugging Face verification timestamp"
            )
        }
    }
}
