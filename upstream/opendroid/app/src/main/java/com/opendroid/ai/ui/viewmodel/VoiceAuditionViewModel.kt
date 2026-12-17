package com.opendroid.ai.ui.viewmodel

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.ActiveSpeechBackend
import com.opendroid.ai.core.voice.AsrConfidenceLevel
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.AuditionPrompt
import com.opendroid.ai.core.voice.AuditionRating
import com.opendroid.ai.core.voice.BlindAuditionSlot
import com.opendroid.ai.core.voice.ExpressionAssetLibrary
import com.opendroid.ai.core.voice.ExpressionCategoryPreview
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.RealMicAcceptancePrompt
import com.opendroid.ai.core.voice.RoutedSpeechRecognitionEngine
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingInput
import com.opendroid.ai.core.voice.TtsModelArchitecture
import com.opendroid.ai.core.voice.VoiceAuditionCatalog
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.core.voice.VoiceModelAvailability
import com.opendroid.ai.core.voice.VoiceModelManager
import com.opendroid.ai.core.voice.VoiceOutputProvider
import com.opendroid.ai.core.voice.WhiteExpressionMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max

data class LiveMicTestTrial(
    val id: Long,
    val expectedPromptId: String?,
    val expectedPhrase: String?,
    val estimatedWerPct: Float?,
    val modelLabel: String,
    val gtcrnEnabled: Boolean,
    val audioSourceLabel: String,
    val rawTranscript: String,
    val normalizedTranscript: String,
    val detectedLanguage: String,
    val inferenceMs: Long,
    val audioDurationMs: Long,
    val rmsDb: Float,
    val snrDb: Float,
    val vadSegments: Int,
    val usedSecondary: Boolean,
    val confidenceLevel: AsrConfidenceLevel,
    val markedAccurate: Boolean? = null
)

@HiltViewModel
class VoiceAuditionViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val voiceModelManager: VoiceModelManager,
    private val audioCoordinator: AudioSessionCoordinator,
    private val routedSpeechEngine: RoutedSpeechRecognitionEngine,
    private val expressionAssetLibrary: ExpressionAssetLibrary
) : ViewModel() {

    val config: StateFlow<LLMConfig> = settingsRepository.llmConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), LLMConfig())

    private val _selectedPrompt = MutableStateFlow(VoiceAuditionCatalog.PROMPTS.first())
    val selectedPrompt: StateFlow<AuditionPrompt> = _selectedPrompt.asStateFlow()

    private val _customPromptText = MutableStateFlow("")
    val customPromptText: StateFlow<String> = _customPromptText.asStateFlow()

    private val _useExpressiveRendering = MutableStateFlow(true)
    val useExpressiveRendering: StateFlow<Boolean> = _useExpressiveRendering.asStateFlow()

    private val _auditionIntensity = MutableStateFlow(0.75f)
    val auditionIntensity: StateFlow<Float> = _auditionIntensity.asStateFlow()

    private val _auditionMode = MutableStateFlow(AmePersonalityMode.PLAYFUL)
    val auditionMode: StateFlow<AmePersonalityMode> = _auditionMode.asStateFlow()

    private val _blindDeck = MutableStateFlow<List<BlindAuditionSlot>>(emptyList())
    val blindDeck: StateFlow<List<BlindAuditionSlot>> = _blindDeck.asStateFlow()

    private val _revealIdentities = MutableStateFlow(false)
    val revealIdentities: StateFlow<Boolean> = _revealIdentities.asStateFlow()

    private val _ratings = MutableStateFlow<Map<String, AuditionRating>>(emptyMap())
    val ratings: StateFlow<Map<String, AuditionRating>> = _ratings.asStateFlow()

    private val _activeAuditionCode = MutableStateFlow<String?>(null)
    val activeAuditionCode: StateFlow<String?> = _activeAuditionCode.asStateFlow()

    private val _preferredWinnerCode = MutableStateFlow<String?>(null)
    val preferredWinnerCode: StateFlow<String?> = _preferredWinnerCode.asStateFlow()

    private val _appliedStatusMessage = MutableStateFlow<String?>(null)
    val appliedStatusMessage: StateFlow<String?> = _appliedStatusMessage.asStateFlow()

    private val _selectedMicPromptIndex = MutableStateFlow(0)
    val selectedMicPromptIndex: StateFlow<Int> = _selectedMicPromptIndex.asStateFlow()

    private val _isRecordingLiveMic = MutableStateFlow(false)
    val isRecordingLiveMic: StateFlow<Boolean> = _isRecordingLiveMic.asStateFlow()

    private val _liveMicPartial = MutableStateFlow("")
    val liveMicPartial: StateFlow<String> = _liveMicPartial.asStateFlow()

    private val _liveMicTrials = MutableStateFlow<List<LiveMicTestTrial>>(emptyList())
    val liveMicTrials: StateFlow<List<LiveMicTestTrial>> = _liveMicTrials.asStateFlow()

    private val _liveMicError = MutableStateFlow<String?>(null)
    val liveMicError: StateFlow<String?> = _liveMicError.asStateFlow()

    private val _selectedCategoryId = MutableStateFlow<String?>(null)
    val selectedCategoryId: StateFlow<String?> = _selectedCategoryId.asStateFlow()

    val assetCount: Int
        get() = expressionAssetLibrary.listAssets().size

    private var activeDictationToken: Long? = null
    private var activeAuditionStartMs: Long = 0L
    private val understandingEngine = SpeechUnderstandingEngine()

    init {
        refreshDeck()
        viewModelScope.launch {
            audioCoordinator.snapshot.collect { snap ->
                if (snap.state != AudioSessionState.SPEAKING && _activeAuditionCode.value != null) {
                    val finishedCode = _activeAuditionCode.value
                    val totalMs = (SystemClock.elapsedRealtime() - activeAuditionStartMs).coerceAtLeast(0L)
                    if (finishedCode != null) {
                        val existing = _ratings.value[finishedCode] ?: AuditionRating(finishedCode)
                        _ratings.value = _ratings.value + (finishedCode to existing.copy(lastLatencyMs = totalMs))
                    }
                    _activeAuditionCode.value = null
                }
            }
        }
    }

    fun refreshDeck(shuffleSeed: Int = (System.currentTimeMillis() % 10_000L).toInt()) {
        viewModelScope.launch(Dispatchers.IO) {
            voiceModelManager.refreshAvailability()
            val hasKokoro = voiceModelManager.validateLiteRtGpuInstalled() is VoiceModelAvailability.Installed ||
                voiceModelManager.validateLiteRtCpuInstalled() is VoiceModelAvailability.Installed ||
                voiceModelManager.validateInstalled() is VoiceModelAvailability.Installed

            val available = VoiceAuditionCatalog.AUDITION_CANDIDATES.filter { profile ->
                profile.architecture == TtsModelArchitecture.KOKORO_82M && hasKokoro
            }
            _blindDeck.value = VoiceAuditionCatalog.buildBlindDeck(available, shuffleSeed = shuffleSeed)
        }
    }

    fun selectPrompt(prompt: AuditionPrompt) {
        _selectedPrompt.value = prompt
    }

    fun updateCustomPromptText(text: String) {
        _customPromptText.value = text
    }

    fun toggleExpressiveRendering(enabled: Boolean) {
        _useExpressiveRendering.value = enabled
    }

    fun updateAuditionIntensity(intensity: Float) {
        _auditionIntensity.value = intensity.coerceIn(0f, 1f)
    }

    fun updateAuditionMode(mode: AmePersonalityMode) {
        _auditionMode.value = mode
    }

    fun updateSpeakingPace(rate: Float) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(ttsSpeechRate = rate.coerceIn(0.75f, 1.30f)) }
        }
    }

    fun toggleRevealIdentities(reveal: Boolean) {
        _revealIdentities.value = reveal
    }

    fun selectMicPromptIndex(index: Int) {
        val bounded = index.coerceIn(0, VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS.lastIndex)
        _selectedMicPromptIndex.value = bounded
    }

    fun updatePersonalityProfile(transform: (PersonalityProfileConfig) -> PersonalityProfileConfig) {
        viewModelScope.launch {
            settingsRepository.updateConfig { cur ->
                val updated = transform(cur.personalityProfile)
                cur.copy(
                    personalityProfile = updated.copy(
                        warmth = updated.warmth.coerceIn(0f, 1f),
                        charm = updated.charm.coerceIn(0f, 1f),
                        playfulness = updated.playfulness.coerceIn(0f, 1f),
                        expressionIntensity = updated.expressionIntensity.coerceIn(0f, 1f),
                        vocalExpressiveness = updated.vocalExpressiveness.coerceIn(0f, 1f),
                        laughterFrequency = updated.laughterFrequency.coerceIn(0f, 1f)
                    )
                )
            }
        }
    }

    fun auditionCategoryPreview(preview: ExpressionCategoryPreview) {
        _selectedCategoryId.value = preview.id
        _customPromptText.value = ""
        _auditionMode.value = preview.personalityMode
        _activeAuditionCode.value = preview.id
        activeAuditionStartMs = SystemClock.elapsedRealtime()
        audioCoordinator.setSpeechDeliveryContext(
            emotion = preview.emotion,
            personalityMode = preview.personalityMode,
            expressivenessIntensity = _auditionIntensity.value
        )
        audioCoordinator.setExpressionModeOverride(WhiteExpressionMode.WHITE_ALIVE_HYBRID)
        audioCoordinator.previewLocalVoice(
            voiceName = KokoroVoiceProfile.AME_WHITE.id,
            sampleText = preview.samplePhrase
        )
    }

    fun auditionSlot(slot: BlindAuditionSlot) {
        if (_activeAuditionCode.value == slot.blindCode) {
            stopAudition()
            return
        }
        val phrase = _customPromptText.value.trim().ifEmpty { _selectedPrompt.value.text }
        _activeAuditionCode.value = slot.blindCode
        activeAuditionStartMs = SystemClock.elapsedRealtime()
        val emotion = when (_auditionMode.value) {
            AmePersonalityMode.CARING -> TentativeEmotion.AFFECTIONATE
            AmePersonalityMode.CELEBRATION -> TentativeEmotion.EXCITED
            AmePersonalityMode.PLAYFUL -> TentativeEmotion.PLAYFUL
            AmePersonalityMode.CALM -> TentativeEmotion.CALM
            AmePersonalityMode.THOUGHTFUL -> TentativeEmotion.THOUGHTFUL
            else -> TentativeEmotion.HAPPY
        }
        audioCoordinator.setSpeechDeliveryContext(
            emotion = emotion,
            personalityMode = _auditionMode.value,
            expressivenessIntensity = _auditionIntensity.value
        )
        audioCoordinator.setExpressionModeOverride(slot.expressionMode)
        audioCoordinator.previewLocalVoice(
            voiceName = slot.profile.id,
            sampleText = phrase
        )
    }

    fun stopAudition() {
        audioCoordinator.setExpressionModeOverride(null)
        audioCoordinator.stopSpeaking()
        _activeAuditionCode.value = null
    }

    fun setRating(blindCode: String, stars: Int) {
        val current = _ratings.value[blindCode] ?: AuditionRating(blindCode)
        _ratings.value = _ratings.value + (blindCode to current.copy(stars = stars.coerceIn(1, 5)))
    }

    fun selectPreferredWinner(blindCode: String) {
        _preferredWinnerCode.value = blindCode
        _appliedStatusMessage.value = null
    }

    fun applyChosenVoiceAsDefault(slot: BlindAuditionSlot) {
        viewModelScope.launch {
            val nextProvider = VoiceOutputProvider.KOKORO_NEURAL
            audioCoordinator.setExpressionModeOverride(null)
            settingsRepository.updateConfig { cur ->
                cur.copy(
                    voiceOutputProvider = nextProvider,
                    voiceProfileId = slot.profile.id,
                    personalityProfile = cur.personalityProfile.copy(
                        hybridExpressionsEnabled = slot.expressionMode == WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                        naturalPausesEnabled = slot.expressionMode != WhiteExpressionMode.ORIGINAL_WHITE,
                        cadenceEnabled = slot.expressionMode != WhiteExpressionMode.ORIGINAL_WHITE
                    )
                )
            }
            _appliedStatusMessage.value = "Saved ${slot.profile.displayName} (${slot.expressionMode.label}) as active."
        }
    }

    fun updateSpeechModel(modelId: SpeechModelId) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(speechModelId = modelId) }
        }
    }

    fun updateGtcrn(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(enableNeuralNoiseSuppression = enabled) }
        }
    }

    fun updateAudioSourceMode(mode: VoiceInputSourceMode) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(voiceInputSourceMode = mode) }
        }
    }

    fun updateSpeechLanguage(code: String) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(speechLanguageCode = code) }
        }
    }

    fun startOrStopLiveMicTrial() {
        if (_isRecordingLiveMic.value) {
            val token = activeDictationToken
            activeDictationToken = null
            audioCoordinator.cancelDictation(token)
            _isRecordingLiveMic.value = false
            return
        }
        _liveMicError.value = null
        _liveMicPartial.value = "Listening..."
        _isRecordingLiveMic.value = true

        val currentCfg = config.value
        val activeScriptPrompt: RealMicAcceptancePrompt =
            VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS[_selectedMicPromptIndex.value]
        activeDictationToken = audioCoordinator.startDictation(
            onPartialResult = { partial ->
                _liveMicPartial.value = partial
            },
            onResult = { finalText ->
                _isRecordingLiveMic.value = false
                _liveMicPartial.value = ""
                activeDictationToken = null

                val res = routedSpeechEngine.lastTranscriptResult.value
                val rawText = res?.originalRawText?.ifBlank { finalText } ?: finalText
                val understood = understandingEngine.understand(
                    SpeechUnderstandingInput(
                        rawTranscript = rawText,
                        alternativeTranscript = res?.alternativeText,
                        detectedLanguage = res?.detectedLanguage.orEmpty(),
                        preferredLanguage = currentCfg.speechLanguageCode,
                        confidenceSignal = res?.confidenceSignal,
                        personalDictionary = PersonalDictionaryDefaults.resolveEntries(currentCfg.personalDictionary),
                        learnedCorrections = currentCfg.learnedSpeechCorrections,
                        legacyCustomVocabulary = currentCfg.speechCustomVocabulary
                    )
                )
                val diag = res?.inputDiagnostics
                val werPct = computeWordErrorRatePct(
                    reference = activeScriptPrompt.expectedPhrase,
                    hypothesis = understood.normalizedTranscript
                )
                val trial = LiveMicTestTrial(
                    id = System.currentTimeMillis(),
                    expectedPromptId = activeScriptPrompt.id,
                    expectedPhrase = activeScriptPrompt.expectedPhrase,
                    estimatedWerPct = werPct,
                    modelLabel = diag?.modelIdUsed?.ifBlank { currentCfg.speechModelId.id } ?: currentCfg.speechModelId.id,
                    gtcrnEnabled = diag?.neuralDenoiserActive ?: currentCfg.enableNeuralNoiseSuppression,
                    audioSourceLabel = diag?.audioSourceLabel?.ifBlank { currentCfg.voiceInputSourceMode.label }
                        ?: currentCfg.voiceInputSourceMode.label,
                    rawTranscript = rawText,
                    normalizedTranscript = understood.normalizedTranscript,
                    detectedLanguage = res?.detectedLanguage.orEmpty(),
                    inferenceMs = res?.inferenceMs ?: 0L,
                    audioDurationMs = res?.audioDurationMs ?: 0L,
                    rmsDb = diag?.rmsDb ?: Float.NEGATIVE_INFINITY,
                    snrDb = diag?.estimatedSnrDb ?: 0f,
                    vadSegments = diag?.vadSegmentCount ?: 0,
                    usedSecondary = res?.usedSecondaryPass ?: false,
                    confidenceLevel = res?.confidenceSignal?.level ?: AsrConfidenceLevel.UNKNOWN
                )
                _liveMicTrials.value = listOf(trial) + _liveMicTrials.value.take(59)
            },
            onError = { err ->
                _isRecordingLiveMic.value = false
                _liveMicPartial.value = ""
                activeDictationToken = null
                _liveMicError.value = err
            }
        )
    }

    fun markTrialAccuracy(trialId: Long, accurate: Boolean) {
        _liveMicTrials.value = _liveMicTrials.value.map {
            if (it.id == trialId) it.copy(markedAccurate = accurate) else it
        }
    }

    fun clearLiveMicTrials() {
        _liveMicTrials.value = emptyList()
    }

    companion object {
        fun computeWordErrorRatePct(reference: String, hypothesis: String): Float {
            val clean = { s: String ->
                s.lowercase()
                    .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                    .trim()
                    .split(Regex("""\s+"""))
                    .filter { it.isNotEmpty() }
            }
            val r = clean(reference)
            val h = clean(hypothesis)
            if (r.isEmpty()) return if (h.isEmpty()) 0f else 100f
            val dp = Array(r.size + 1) { IntArray(h.size + 1) }
            for (i in 0..r.size) dp[i][0] = i
            for (j in 0..h.size) dp[0][j] = j
            for (i in 1..r.size) {
                for (j in 1..h.size) {
                    val cost = if (r[i - 1] == h[j - 1]) 0 else 1
                    dp[i][j] = minOf(
                        dp[i - 1][j] + 1,
                        dp[i][j - 1] + 1,
                        dp[i - 1][j - 1] + cost
                    )
                }
            }
            return ((dp[r.size][h.size].toFloat() / max(1, r.size).toFloat()) * 100f)
                .coerceIn(0f, 200f)
        }
    }
}
