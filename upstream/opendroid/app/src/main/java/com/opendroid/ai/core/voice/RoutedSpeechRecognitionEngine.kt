package com.opendroid.ai.core.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantLock

/**
 * Selects and orchestrates speech recognition providers (`AUTO`, `LOCAL`, `CLOUD`, `SYSTEM`)
 * cleanly behind [SpeechRecognitionPort], preserving single-mic ownership and session tokens.
 */
class RoutedSpeechRecognitionEngine(
    private val localProvider: SpeechRecognitionProvider,
    private val cloudProvider: SpeechRecognitionProvider,
    private val systemProvider: SpeechRecognitionPort,
    private val isSystemProviderAvailable: () -> Boolean = { true },
    private val optionsProvider: () -> SpeechRecognitionOptions = { SpeechRecognitionOptions() }
) : SpeechRecognitionPort {

    private val lock = ReentrantLock()
    private var activeProvider: SpeechRecognitionProvider? = null
    private var usingSystemProvider = false
    private var pendingWakePreRoll: FloatArray? = null
    private var pendingListeningPolicy: ListeningPolicy? = null
    private var activeSessionId = 0L

    private val _diagnostics = MutableStateFlow(SpeechDiagnostics())
    val diagnostics: StateFlow<SpeechDiagnostics> = _diagnostics.asStateFlow()

    private val _lastTranscriptResult = MutableStateFlow<SpeechTranscriptResult?>(null)
    val lastTranscriptResult: StateFlow<SpeechTranscriptResult?> = _lastTranscriptResult.asStateFlow()

    override fun prewarm() {
        if (!VoiceSubsystemPolicy.VOICE_ENABLED) return
        (localProvider as? LocalWhisperSpeechProvider)?.prewarmStreamingCompanion()
    }

    override fun setNextListeningPolicy(policy: ListeningPolicy) {
        lock.lock()
        try {
            pendingListeningPolicy = policy
        } finally {
            lock.unlock()
        }
    }

    override fun acceptWakePreRoll(pcm16k: FloatArray?) {
        lock.lock()
        try {
            pendingWakePreRoll?.fill(0f)
            pendingWakePreRoll = pcm16k
        } finally {
            lock.unlock()
        }
    }

    /**
     * Resolves which concrete backend will execute under [options], enforcing LOCAL strictness
     * (never sending audio to cloud when LOCAL is chosen) and explicit consent for CLOUD.
     */
    fun selectBackend(options: SpeechRecognitionOptions): Result<ActiveSpeechBackend> = when (options.mode) {
        SpeechProviderMode.LOCAL -> {
            if (localProvider.isAvailable(options)) {
                Result.success(ActiveSpeechBackend.LOCAL_WHISPER)
            } else {
                Result.failure(IllegalStateException(localProvider.unavailableReason(options)))
            }
        }
        SpeechProviderMode.CLOUD -> {
            if (cloudProvider.isAvailable(options)) {
                Result.success(ActiveSpeechBackend.CLOUD_WHISPER)
            } else {
                Result.failure(IllegalStateException(cloudProvider.unavailableReason(options)))
            }
        }
        SpeechProviderMode.SYSTEM -> {
            if (isSystemProviderAvailable()) {
                Result.success(ActiveSpeechBackend.ANDROID_SYSTEM)
            } else {
                Result.failure(IllegalStateException("Android SpeechRecognizer unavailable on this device"))
            }
        }
        SpeechProviderMode.AUTO -> when {
            localProvider.isAvailable(options) -> Result.success(ActiveSpeechBackend.LOCAL_WHISPER)
            cloudProvider.isAvailable(options) -> Result.success(ActiveSpeechBackend.CLOUD_WHISPER)
            isSystemProviderAvailable() -> Result.success(ActiveSpeechBackend.ANDROID_SYSTEM)
            else -> Result.failure(
                IllegalStateException(
                    "No speech provider available (${localProvider.unavailableReason(options)})"
                )
            )
        }
    }

    override fun startListening(
        onResult: (String) -> Unit,
        onPartialResult: (String) -> Unit,
        onEndOfSpeech: () -> Unit,
        onError: (String) -> Unit
    ) {
        val options = optionsProvider()
        val resolution = selectBackend(options)
        if (resolution.isFailure) {
            clearWakePreRoll()
            val msg = resolution.exceptionOrNull()?.message ?: "Speech provider unavailable"
            _diagnostics.value = _diagnostics.value.copy(
                activeBackend = ActiveSpeechBackend.NONE,
                lastError = msg
            )
            onError(msg)
            return
        }

        val chosenBackend = resolution.getOrThrow()
        val preRoll: FloatArray?
        val policyOverride: ListeningPolicy?
        val sessionId: Long

        lock.lock()
        try {
            preRoll = pendingWakePreRoll
            pendingWakePreRoll = null
            policyOverride = pendingListeningPolicy
            pendingListeningPolicy = null
            cancelActiveInternalLocked()
            activeSessionId += 1L
            sessionId = activeSessionId

            when (chosenBackend) {
                ActiveSpeechBackend.LOCAL_WHISPER -> {
                    activeProvider = localProvider
                    usingSystemProvider = false
                }
                ActiveSpeechBackend.CLOUD_WHISPER -> {
                    activeProvider = cloudProvider
                    usingSystemProvider = false
                }
                ActiveSpeechBackend.ANDROID_SYSTEM -> {
                    activeProvider = null
                    usingSystemProvider = true
                    preRoll?.fill(0f) // System SpeechRecognizer cannot ingest pre-buffered PCM
                }
                ActiveSpeechBackend.NONE -> Unit
            }
        } finally {
            lock.unlock()
        }

        _diagnostics.value = _diagnostics.value.copy(
            activeBackend = chosenBackend,
            lastError = null
        )

        if (chosenBackend == ActiveSpeechBackend.ANDROID_SYSTEM) {
            systemProvider.startListening(
                onResult = { raw ->
                    if (sessionId != activeSessionId) return@startListening
                    val normalized = PersonalVocabularyPostProcessor.apply(
                        rawText = raw,
                        customVocabulary = options.customVocabulary,
                        personalDictionary = options.personalDictionary,
                        learnedCorrections = options.learnedCorrections
                    )
                    val sysResult = SpeechTranscriptResult(
                        text = normalized,
                        originalRawText = raw,
                        detectedLanguage = options.languageCode.ifEmpty { "system" },
                        backendUsed = ActiveSpeechBackend.ANDROID_SYSTEM
                    )
                    _lastTranscriptResult.value = sysResult
                    _diagnostics.value = _diagnostics.value.copy(
                        activeBackend = ActiveSpeechBackend.NONE,
                        lastDetectedLanguage = sysResult.detectedLanguage
                    )
                    onResult(normalized)
                },
                onPartialResult = { partial ->
                    if (sessionId == activeSessionId) onPartialResult(partial)
                },
                onEndOfSpeech = {
                    if (sessionId == activeSessionId) onEndOfSpeech()
                },
                onError = { err ->
                    if (sessionId != activeSessionId) return@startListening
                    _diagnostics.value = _diagnostics.value.copy(
                        activeBackend = ActiveSpeechBackend.NONE,
                        lastError = err
                    )
                    onError(err)
                }
            )
            return
        }

        val provider = when (chosenBackend) {
            ActiveSpeechBackend.LOCAL_WHISPER -> localProvider
            ActiveSpeechBackend.CLOUD_WHISPER -> cloudProvider
            else -> return
        }
        val effectiveOptions = if (policyOverride != null) {
            options.copy(listeningPolicy = policyOverride)
        } else {
            options
        }
        provider.startCapture(
            options = effectiveOptions,
            preBufferedPcm = preRoll,
            onPartialResult = { partial ->
                if (sessionId == activeSessionId) onPartialResult(partial)
            },
            onEndOfSpeech = {
                if (sessionId == activeSessionId) onEndOfSpeech()
            },
            onResult = { result ->
                if (sessionId != activeSessionId) return@startCapture
                _lastTranscriptResult.value = result
                _diagnostics.value = _diagnostics.value.copy(
                    activeBackend = ActiveSpeechBackend.NONE,
                    lastDetectedLanguage = result.detectedLanguage,
                    lastInferenceMs = result.inferenceMs,
                    lastAudioDurationMs = result.audioDurationMs,
                    lastError = null,
                    lastInputDiagnostics = result.inputDiagnostics,
                    lastConfidenceSignal = result.confidenceSignal
                )
                onResult(result.text)
            },
            onError = { err ->
                if (sessionId != activeSessionId) return@startCapture
                _diagnostics.value = _diagnostics.value.copy(
                    activeBackend = ActiveSpeechBackend.NONE,
                    lastError = err
                )
                onError(err)
            }
        )
    }

    override fun stopListening() {
        val provider: SpeechRecognitionProvider?
        val sys: Boolean
        lock.lock()
        try {
            provider = activeProvider
            sys = usingSystemProvider
        } finally {
            lock.unlock()
        }
        if (sys) {
            systemProvider.stopListening()
        } else {
            provider?.stopCapture()
        }
    }

    override fun cancel() {
        lock.lock()
        try {
            activeSessionId += 1L
            cancelActiveInternalLocked()
        } finally {
            lock.unlock()
        }
        _diagnostics.value = _diagnostics.value.copy(activeBackend = ActiveSpeechBackend.NONE)
    }

    override fun destroy() {
        cancel()
        localProvider.releaseResources()
        cloudProvider.releaseResources()
        systemProvider.destroy()
    }

    private fun clearWakePreRoll() {
        lock.lock()
        try {
            pendingWakePreRoll?.fill(0f)
            pendingWakePreRoll = null
        } finally {
            lock.unlock()
        }
    }

    private fun cancelActiveInternalLocked() {
        pendingWakePreRoll?.fill(0f)
        pendingWakePreRoll = null
        pendingListeningPolicy = null
        activeProvider?.cancel()
        activeProvider = null
        if (usingSystemProvider) {
            systemProvider.cancel()
            usingSystemProvider = false
        }
    }
}
