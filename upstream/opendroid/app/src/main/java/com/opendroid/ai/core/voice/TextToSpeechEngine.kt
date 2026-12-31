package com.opendroid.ai.core.voice

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TextToSpeechEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val client: OkHttpClient = OkHttpClient(),
    private val elevenLabsBaseUrl: String = "https://api.elevenlabs.io",
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val kokoroTts: OfflineKokoroTtsPort? = null,
    private val expressionAssetLibrary: ExpressionAssetLibrary? = null
) : TextToSpeech.OnInitListener, TextToSpeechPort {

    private var tts: TextToSpeech? = null
    @Volatile private var isInitialized = false
    private val ttsLock = Any()
    private var initDeferred: CompletableDeferred<Boolean>? = null
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Bumped by stop(). A speak() started under an older generation must not play
    // anything, including the local fallback, once its fetch or playback unwinds.
    private val generation = AtomicLong()
    @Volatile private var inFlightCall: Call? = null

    // The player and the cached clip it plays are replaced and released together.
    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var currentClip: File? = null

    private data class ActiveStreamTurn(
        val utteranceId: String,
        val speechGeneration: Long,
        val opMutex: Mutex = Mutex(),
        val pendingEnqueueJobs: MutableList<CompletableDeferred<Unit>> = mutableListOf(),
        var kokoroSession: KokoroStreamSession? = null,
        var routeDecided: Boolean = false,
        var useElevenLabs: Boolean = false,
        var useOmniVoice: Boolean = false,
        var useKokoro: Boolean = false,
        var finishedRequested: Boolean = false,
        var playbackStartedNotified: Boolean = false,
        var emittedFirstClause: Boolean = false,
        var fallbackDispatched: Boolean = false,
        var streamedExpressionCount: Int = 0,
        val bufferedFallbackClauses: MutableList<String> = mutableListOf(),
        val pendingAndroidClauseIds: MutableSet<String> = mutableSetOf(),
        val clauseTextByAndroidClauseId: MutableMap<String, String> = mutableMapOf(),
        var androidClauseSeq: Int = 0
    )

    private val streamLock = Any()
    private var activeStream: ActiveStreamTurn? = null
    private val androidUtteranceGenerations = mutableMapOf<String, Long>()
    @Volatile
    private var playbackStartedListener: ((utteranceId: String, backendLabel: String) -> Unit)? = null
    @Volatile
    private var clausePlaybackListener: ((utteranceId: String, clauseText: String) -> Unit)? = null
    @Volatile
    private var failureListener: ((utteranceId: String, reason: String) -> Unit)? = null

    override fun setPlaybackStartedListener(listener: ((utteranceId: String, backendLabel: String) -> Unit)?) {
        playbackStartedListener = listener
    }

    override fun setClausePlaybackListener(listener: ((utteranceId: String, clauseText: String) -> Unit)?) {
        clausePlaybackListener = listener
    }

    override fun setFailureListener(listener: ((utteranceId: String, reason: String) -> Unit)?) {
        failureListener = listener
    }

    private fun notifyPlaybackStarted(
        utteranceId: String,
        backendLabel: String,
        expectedGeneration: Long = generation.get()
    ) {
        mainHandler.post {
            if (generation.get() == expectedGeneration) {
                playbackStartedListener?.invoke(utteranceId, backendLabel)
            }
        }
    }

    private fun notifyClausePlaybackStarted(
        utteranceId: String,
        clauseText: String,
        expectedGeneration: Long = generation.get()
    ) {
        val clean = clauseText.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            if (generation.get() == expectedGeneration) {
                clausePlaybackListener?.invoke(utteranceId, clean)
            }
        }
    }

    private fun notifyFailure(
        utteranceId: String,
        reason: String,
        expectedGeneration: Long = generation.get()
    ) {
        mainHandler.post {
            if (generation.get() == expectedGeneration) {
                failureListener?.invoke(utteranceId, reason)
            }
        }
    }
    @Volatile
    private var activeEmotion: TentativeEmotion = TentativeEmotion.NEUTRAL
    @Volatile
    private var activePersonalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY
    @Volatile
    private var activeExpressiveness: Float = 0.65f
    @Volatile
    private var expressionModeOverride: WhiteExpressionMode? = null

    override fun setExpressionModeOverride(mode: WhiteExpressionMode?) {
        expressionModeOverride = mode
    }

    override fun setDeliveryContext(
        emotion: TentativeEmotion,
        personalityMode: AmePersonalityMode,
        expressivenessIntensity: Float
    ) {
        activeEmotion = emotion
        activePersonalityMode = personalityMode
        activeExpressiveness = expressivenessIntensity.coerceIn(0f, 1f)
    }

    // deleteOnExit never runs on Android, so clips from earlier processes are still here.
    // speak() waits for this so it cannot delete a clip that is about to play.
    private val staleClipCleanup = scope.launch { deleteCachedClips() }

    @Volatile
    private var cachedConfig: LLMConfig? = null

    init {
        scope.launch {
            settingsRepository.llmConfig.collect { cfg ->
                cachedConfig = cfg
            }
        }
    }

    private suspend fun fastConfig(): LLMConfig =
        cachedConfig ?: settingsRepository.llmConfig.first().also { cachedConfig = it }

    /** Called on the main thread with the id speak() returned, when that utterance ends. */
    override var onCompletionListener: ((utteranceId: String) -> Unit)? = null

    private fun ensureLocalTtsCreated(): CompletableDeferred<Boolean> {
        synchronized(ttsLock) {
            val existing = initDeferred
            if (existing != null) return existing
            val deferred = CompletableDeferred<Boolean>()
            initDeferred = deferred
            val createAction = {
                if (tts == null) {
                    val instance = TextToSpeech(context, this)
                    instance.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            val startedId = utteranceId.orEmpty()
                            if (startedId.isNotBlank()) {
                                val (resolvedId, clauseText, expectedGen) = synchronized(streamLock) {
                                    val gen = androidUtteranceGenerations[startedId]
                                    val t = activeStream?.takeIf { startedId in it.pendingAndroidClauseIds }
                                    if (t != null) {
                                        Triple(t.utteranceId, t.clauseTextByAndroidClauseId[startedId], gen ?: t.speechGeneration)
                                    } else {
                                        Triple(startedId, null, gen)
                                    }
                                }
                                if (expectedGen == null || generation.get() != expectedGen) return
                                notifyPlaybackStarted(resolvedId, "Android TTS", expectedGen)
                                clauseText?.let { notifyClausePlaybackStarted(resolvedId, it, expectedGen) }
                            }
                        }
                        override fun onDone(utteranceId: String?) {
                            val doneId = utteranceId.orEmpty()
                            val expectedGen = synchronized(streamLock) { androidUtteranceGenerations[doneId] }
                            mainHandler.post {
                                handleAndroidUtteranceDone(doneId, expectedGen)
                            }
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            val stoppedId = utteranceId.orEmpty()
                            if (stoppedId.isNotBlank()) {
                                synchronized(streamLock) {
                                    androidUtteranceGenerations.remove(stoppedId)
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            val errId = utteranceId.orEmpty()
                            val expectedGen = synchronized(streamLock) { androidUtteranceGenerations[errId] }
                            mainHandler.post {
                                handleAndroidUtteranceDone(errId, expectedGen)
                            }
                        }
                    })
                    tts = instance
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                createAction()
            } else {
                mainHandler.post(createAction)
            }
            return deferred
        }
    }

    override fun onInit(status: Int) {
        var success = false
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale.getDefault())
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                isInitialized = true
                success = true
            }
        }
        initDeferred?.complete(success)
    }

    fun getAvailableLocalVoices(): List<String> =
        tts?.voices
            ?.asSequence()
            ?.filter { !it.isNetworkConnectionRequired && !it.features.orEmpty().contains("notInstalled") }
            ?.map { it.name }
            ?.sorted()
            ?.toList()
            ?: emptyList()

    override suspend fun listInstalledLocalVoices(): List<InstalledVoiceDescriptor> {
        if (!isInitialized) {
            val ready = withTimeoutOrNull(1800L) {
                ensureLocalTtsCreated().await()
            } ?: false
            if (!ready) return emptyList()
        }
        val enginePkg = runCatching { tts?.defaultEngine }.getOrNull().orEmpty().ifBlank { "android.speech.tts" }
        val rawVoices = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            tts?.voices.orEmpty().toList()
        }
        val installedOffline = rawVoices
            .filter { voice ->
                !voice.isNetworkConnectionRequired &&
                    !voice.features.orEmpty().contains("notInstalled")
            }
            .map { voice ->
                val tag = voice.locale?.toLanguageTag().orEmpty()
                InstalledVoiceDescriptor(
                    name = voice.name,
                    enginePackage = enginePkg,
                    localeTag = tag,
                    displayLabel = LocalVoiceCatalog.friendlyDisplayName(voice.name, tag),
                    quality = voice.quality,
                    latency = voice.latency,
                    isNetworkRequired = voice.isNetworkConnectionRequired,
                    isInstalled = true,
                    isProposedDefault = false
                )
            }

        val proposedDefaultName = LocalVoiceCatalog.selectBestVoice(
            voices = installedOffline,
            userPreferredVoiceName = ""
        )?.name

        val priorityIndex = LocalVoiceCatalog.PROPOSED_LOCAL_PRIORITY
            .withIndex()
            .associate { it.value to it.index }

        return installedOffline
            .map { desc -> desc.copy(isProposedDefault = desc.name == proposedDefaultName) }
            .sortedWith(
                compareBy<InstalledVoiceDescriptor>(
                    { priorityIndex[it.name] ?: Int.MAX_VALUE },
                    { !it.localeTag.startsWith("en", ignoreCase = true) },
                    { it.name.endsWith("-language") },
                    { it.localeTag },
                    { it.name }
                )
            )
    }

    /**
     * Speaks [text] and returns [utteranceId], which [onCompletionListener] receives when
     * this utterance, and not some other one, finishes.
     */
    override fun speak(text: String, utteranceId: String): String =
        executeSpeak(
            rawText = text,
            utteranceId = utteranceId,
            forceLocal = false,
            voiceOverrideName = null
        )

    override fun beginSpeechStream(utteranceId: String): Boolean {
        val gen = generation.incrementAndGet()
        inFlightCall?.cancel()
        kokoroTts?.stop()
        tts?.stop()
        synchronized(playerLock) { releasePlayerLocked() }
        synchronized(streamLock) {
            androidUtteranceGenerations.clear()
            activeStream?.kokoroSession?.abort()
            activeStream = ActiveStreamTurn(
                utteranceId = utteranceId,
                speechGeneration = gen
            )
        }
        return true
    }

    override fun enqueueSpeechClause(utteranceId: String, clauseText: String) {
        val cleanedProbe = SpokenTextPreparer.prepareForSpeech(clauseText)
        if (cleanedProbe.isBlank()) return

        val taskDone = CompletableDeferred<Unit>()
        val turn = synchronized(streamLock) {
            activeStream?.takeIf { it.utteranceId == utteranceId && !it.finishedRequested }?.also { t ->
                t.pendingEnqueueJobs += taskDone
            }
        } ?: return

        scope.launch {
            try {
                turn.opMutex.withLock {
                    staleClipCleanup.join()
                    if (generation.get() != turn.speechGeneration) return@withLock

                    val config = fastConfig()
                    var directNeuralSession: KokoroStreamSession? = null
                    var isOmniVoiceTurn = false
                    var queueAndroidClause: String? = null
                    var androidClauseId: String? = null

                    val onTurnCompleted: (Boolean) -> Unit = { natural ->
                        val fallbackTextToSpeak: String? = synchronized(streamLock) {
                            val shouldFallback = !natural &&
                                !turn.playbackStartedNotified &&
                                !turn.fallbackDispatched &&
                                generation.get() == turn.speechGeneration &&
                                turn.useOmniVoice &&
                                turn.bufferedFallbackClauses.isNotEmpty()
                            if (shouldFallback) {
                                turn.fallbackDispatched = true
                                val joined = turn.bufferedFallbackClauses.joinToString(" ").trim()
                                if (activeStream === turn) activeStream = null
                                joined.takeIf { it.isNotBlank() }
                            } else {
                                if (activeStream === turn) activeStream = null
                                null
                            }
                        }
                        if (fallbackTextToSpeak != null) {
                            executeSpeak(
                                rawText = fallbackTextToSpeak,
                                utteranceId = turn.utteranceId,
                                forceLocal = false,
                                voiceOverrideName = null,
                                forceKokoroFallback = true
                            )
                        } else {
                            mainHandler.post {
                                if (generation.get() == turn.speechGeneration) {
                                    if (!natural && !turn.playbackStartedNotified) {
                                        failureListener?.invoke(turn.utteranceId, "Speech synthesis interrupted or thermal-paused")
                                    }
                                    onCompletionListener?.invoke(turn.utteranceId)
                                }
                            }
                        }
                    }

                    synchronized(streamLock) {
                        if (activeStream !== turn || generation.get() != turn.speechGeneration) return@withLock
                        if (!turn.routeDecided) {
                            val detectedLang = SpokenTextPreparer.detectSpokenLanguageTag(cleanedProbe)
                            val wantElevenLabs = config.voiceOutputProvider != VoiceOutputProvider.LOCAL_ANDROID &&
                                config.voiceOutputProvider != VoiceOutputProvider.KOKORO_NEURAL &&
                                config.voiceOutputProvider != VoiceOutputProvider.OMNIVOICE_ADAPTIVE &&
                                config.elevenLabsApiKey.isNotEmpty()
                            val wantOmniVoice = !wantElevenLabs &&
                                detectedLang == null &&
                                (kokoroTts?.isOmniVoiceReadyForTurn(config) == true)
                            val resolvedNeuralProfile = if (!wantElevenLabs && !wantOmniVoice && detectedLang == null) {
                                resolveNeuralProfileForTurn(config, overrideProfile = null)
                            } else {
                                null
                            }
                            turn.routeDecided = true
                            turn.useElevenLabs = wantElevenLabs
                            if (wantOmniVoice) {
                                val ovSession = kokoroTts.openOmniVoiceTurnSession(
                                    identityId = config.omniVoiceIdentityId,
                                    speed = config.ttsSpeechRate,
                                    explicitMode = null,
                                    preferLowLatency = config.aiResponseProfile == com.opendroid.ai.data.models.AiResponseProfile.INSTANT &&
                                        config.omniVoiceGenerationMode == OmniVoiceGenerationMode.AUTO,
                                    onPlaybackStarted = {
                                        turn.playbackStartedNotified = true
                                        notifyPlaybackStarted(turn.utteranceId, "ANGELIC (OmniVoice)")
                                    },
                                    onCompleted = onTurnCompleted
                                )
                                if (ovSession != null) {
                                    turn.useOmniVoice = true
                                    turn.kokoroSession = ovSession
                                    ovSession.setOnClauseAudioStartListener { startedClause ->
                                        notifyClausePlaybackStarted(turn.utteranceId, startedClause)
                                    }
                                }
                            }
                            if (!turn.useOmniVoice && resolvedNeuralProfile != null) {
                                val session = kokoroTts?.openStreamingSessionForProfile(
                                    profile = resolvedNeuralProfile,
                                    speed = config.ttsSpeechRate,
                                    onPlaybackStarted = {
                                        turn.playbackStartedNotified = true
                                        notifyPlaybackStarted(turn.utteranceId, "Kokoro White")
                                    },
                                    onCompleted = onTurnCompleted
                                )
                                if (session != null) {
                                    turn.useKokoro = true
                                    turn.kokoroSession = session
                                    session.setOnClauseAudioStartListener { startedClause ->
                                        notifyClausePlaybackStarted(turn.utteranceId, startedClause)
                                    }
                                }
                            }
                            if (!turn.useOmniVoice && !turn.useKokoro && !wantElevenLabs && detectedLang == null) {
                                // Response-boundary fallback to Kokoro White if OmniVoice yielded at turn start.
                                val fallbackProfile = resolveNeuralProfileForTurn(config, overrideProfile = null)
                                if (fallbackProfile != null) {
                                    val session = kokoroTts?.openStreamingSessionForProfile(
                                        profile = fallbackProfile,
                                        speed = config.ttsSpeechRate,
                                        onPlaybackStarted = {
                                            turn.playbackStartedNotified = true
                                            notifyPlaybackStarted(turn.utteranceId, "Kokoro White")
                                        },
                                        onCompleted = onTurnCompleted
                                    )
                                    if (session != null) {
                                        turn.useKokoro = true
                                        turn.kokoroSession = session
                                        session.setOnClauseAudioStartListener { startedClause ->
                                            notifyClausePlaybackStarted(turn.utteranceId, startedClause)
                                        }
                                    }
                                }
                            }
                        }

                        when {
                            turn.useElevenLabs -> {
                                val rendered = ExpressiveSpeechRenderer.render(
                                    rawResponseText = clauseText,
                                    emotion = activeEmotion,
                                    personalityMode = activePersonalityMode,
                                    expressivenessIntensity = activeExpressiveness,
                                    forKokoroBackend = false
                                )
                                if (rendered.normalizedSpokenText.isNotBlank()) {
                                    turn.bufferedFallbackClauses += rendered.normalizedSpokenText
                                }
                            }
                            turn.useOmniVoice && turn.kokoroSession != null -> {
                                isOmniVoiceTurn = true
                                directNeuralSession = turn.kokoroSession
                                val cleanRecovery = ExpressiveSpeechRenderer.render(
                                    rawResponseText = clauseText,
                                    emotion = activeEmotion,
                                    personalityMode = activePersonalityMode,
                                    expressivenessIntensity = activeExpressiveness,
                                    forKokoroBackend = false,
                                    forOmniVoiceBackend = true
                                ).displayedText
                                if (cleanRecovery.isNotBlank()) {
                                    turn.bufferedFallbackClauses += cleanRecovery
                                }
                            }
                            turn.useKokoro && turn.kokoroSession != null -> {
                                isOmniVoiceTurn = false
                                directNeuralSession = turn.kokoroSession
                            }
                            else -> {
                                val rendered = ExpressiveSpeechRenderer.render(
                                    rawResponseText = clauseText,
                                    emotion = activeEmotion,
                                    personalityMode = activePersonalityMode,
                                    expressivenessIntensity = activeExpressiveness,
                                    forKokoroBackend = false
                                )
                                if (rendered.normalizedSpokenText.isNotBlank()) {
                                    turn.androidClauseSeq += 1
                                    val cid = "${turn.utteranceId}__c${turn.androidClauseSeq}"
                                    turn.pendingAndroidClauseIds += cid
                                    turn.clauseTextByAndroidClauseId[cid] = rendered.normalizedSpokenText
                                    androidClauseId = cid
                                    queueAndroidClause = rendered.normalizedSpokenText
                                }
                            }
                        }
                    }

                    if (directNeuralSession != null) {
                        val effectiveMode = expressionModeOverride ?: if (config.personalityProfile.hybridExpressionsEnabled) {
                            WhiteExpressionMode.WHITE_ALIVE_HYBRID
                        } else {
                            WhiteExpressionMode.ENHANCED_PROSODY
                        }
                        if (isOmniVoiceTurn) {
                            val isFirstClause = synchronized(streamLock) {
                                val first = !turn.emittedFirstClause
                                turn.emittedFirstClause = true
                                first
                            }
                            val omniRendered = ExpressiveSpeechRenderer.render(
                                rawResponseText = clauseText,
                                emotion = activeEmotion,
                                personalityMode = activePersonalityMode,
                                expressivenessIntensity = activeExpressiveness,
                                forKokoroBackend = false,
                                expressionMode = effectiveMode,
                                forOmniVoiceBackend = true
                            )
                            if (omniRendered.normalizedSpokenText.isNotBlank()) {
                                val cadence = CadencePacingEngine.planClauseCadence(
                                    clauseText = omniRendered.normalizedSpokenText,
                                    emotion = activeEmotion,
                                    personalityMode = activePersonalityMode,
                                    clauseIndex = if (isFirstClause) 0 else 1,
                                    totalClauses = 2,
                                    profileConfig = config.personalityProfile
                                )
                                if (!isFirstClause && config.personalityProfile.naturalPausesEnabled && cadence.prePauseMs >= EmotionalAudioComposer.MIN_PAUSE_MS) {
                                    directNeuralSession.enqueueSilenceMs(cadence.prePauseMs)
                                }
                                directNeuralSession.enqueueClause(cadence.shapedClauseText, cadence.targetVocalRate)
                                if (config.personalityProfile.naturalPausesEnabled && cadence.postPauseMs >= EmotionalAudioComposer.MIN_PAUSE_MS) {
                                    directNeuralSession.enqueueSilenceMs(cadence.postPauseMs.coerceAtMost(140))
                                }
                            }
                        } else {
                            val canEmitExpression = synchronized(streamLock) {
                                turn.streamedExpressionCount < EmotionalAudioComposer.MAX_EXPRESSIONS_PER_TURN
                            }
                            val clauseProfile = config.personalityProfile.copy(
                                vocalExpressiveness = (activeExpressiveness * config.personalityProfile.vocalExpressiveness).coerceIn(0f, 1f),
                                hybridExpressionsEnabled = config.personalityProfile.hybridExpressionsEnabled && canEmitExpression
                            )
                            val clausePlan = EmotionalAudioComposer.composePlan(
                                rawResponseText = clauseText,
                                emotion = activeEmotion,
                                personalityMode = activePersonalityMode,
                                profileConfig = clauseProfile,
                                mode = effectiveMode,
                                capabilityProfile = VoiceCapabilityRegistry.resolveForProfile(
                                    KokoroVoiceProfile.fromId(config.voiceProfileId),
                                    hybridExpressionsEnabled = effectiveMode == WhiteExpressionMode.WHITE_ALIVE_HYBRID
                                )
                            )
                            val emitted = EmotionalAudioComposer.streamPlanIntoSession(
                                plan = clausePlan,
                                session = directNeuralSession,
                                assetLibrary = expressionAssetLibrary,
                                isCancelled = { generation.get() != turn.speechGeneration }
                            )
                            if (emitted.isNotEmpty()) {
                                synchronized(streamLock) {
                                    turn.streamedExpressionCount += emitted.size
                                }
                            }
                        }
                    }
                    val aClause = queueAndroidClause
                    val aId = androidClauseId
                    if (aClause != null && aId != null) {
                        val startedOk = speakSingleAndroidClause(aClause, aId, config, turn.speechGeneration)
                        if (startedOk && !turn.playbackStartedNotified) {
                            turn.playbackStartedNotified = true
                            notifyPlaybackStarted(turn.utteranceId, "Android TTS Fallback")
                        } else if (!startedOk && !turn.playbackStartedNotified) {
                            notifyFailure(turn.utteranceId, "Local Android TTS unavailable")
                        }
                    }
                }
            } finally {
                taskDone.complete(Unit)
            }
        }
    }

    override fun finishSpeechStream(utteranceId: String) {
        val (turn, priorEnqueues) = synchronized(streamLock) {
            val t = activeStream?.takeIf { it.utteranceId == utteranceId }
            if (t == null) {
                null to emptyList()
            } else {
                t.finishedRequested = true
                t to t.pendingEnqueueJobs.toList()
            }
        }
        if (turn == null) {
            return
        }

        scope.launch {
            // Serialize strictly AFTER every queued enqueueSpeechClause coroutine finishes routing & queuing,
            // preventing premature activeStream clearing and silent clause drops on fast/short replies.
            for (job in priorEnqueues) {
                job.await()
            }
            if (generation.get() != turn.speechGeneration) return@launch
            var kokoroSession: KokoroStreamSession? = null
            var elevenLabsText: String? = null
            var completeNow = false

            turn.opMutex.withLock {
                synchronized(streamLock) {
                    if (activeStream !== turn || generation.get() != turn.speechGeneration) return@launch
                    when {
                        turn.useElevenLabs -> {
                            val joined = turn.bufferedFallbackClauses.joinToString(" ").trim()
                            if (joined.isNotEmpty()) {
                                elevenLabsText = joined
                            } else {
                                completeNow = true
                                activeStream = null
                            }
                        }
                        (turn.useKokoro || turn.useOmniVoice) && turn.kokoroSession != null -> {
                            kokoroSession = turn.kokoroSession
                        }
                        else -> {
                            if (turn.pendingAndroidClauseIds.isEmpty()) {
                                completeNow = true
                                activeStream = null
                            }
                        }
                    }
                }
            }

            if (completeNow) {
                mainHandler.post {
                    if (generation.get() == turn.speechGeneration) {
                        onCompletionListener?.invoke(turn.utteranceId)
                    }
                }
                return@launch
            }

            if (kokoroSession != null) {
                kokoroSession.finish()
                return@launch
            }

            val elText = elevenLabsText
            if (elText != null) {
                val config = fastConfig()
                try {
                    val ok = playElevenLabsTts(
                        text = elText,
                        apiKey = config.elevenLabsApiKey,
                        voiceId = config.elevenLabsVoiceId.ifEmpty { "21m00Tcm4TlvDq8ikWAM" },
                        utteranceId = turn.utteranceId,
                        speechGeneration = turn.speechGeneration
                    )
                    if (ok) {
                        notifyPlaybackStarted(turn.utteranceId, "ElevenLabs")
                    } else if (generation.get() == turn.speechGeneration) {
                        val fallbackOk = speakSingleAndroidClause(elText, turn.utteranceId, config, turn.speechGeneration)
                        if (fallbackOk) {
                            notifyPlaybackStarted(turn.utteranceId, "Android TTS Fallback")
                        } else {
                            notifyFailure(turn.utteranceId, "Speech output engine unavailable")
                        }
                    }
                } catch (_: Exception) {
                    if (generation.get() == turn.speechGeneration) {
                        val fallbackOk = speakSingleAndroidClause(elText, turn.utteranceId, config, turn.speechGeneration)
                        if (fallbackOk) {
                            notifyPlaybackStarted(turn.utteranceId, "Android TTS Fallback")
                        } else {
                            notifyFailure(turn.utteranceId, "Speech output engine unavailable")
                        }
                    }
                } finally {
                    synchronized(streamLock) {
                        if (activeStream === turn) activeStream = null
                    }
                }
            }
        }
    }

    private suspend fun speakSingleAndroidClause(
        clause: String,
        clauseUtteranceId: String,
        config: com.opendroid.ai.data.models.LLMConfig,
        speechGeneration: Long
    ): Boolean {
        if (!isInitialized && generation.get() == speechGeneration) {
            val ready = withTimeoutOrNull(1500L) {
                ensureLocalTtsCreated().await()
            } ?: false
            if (!ready && generation.get() == speechGeneration) {
                mainHandler.post { handleAndroidUtteranceDone(clauseUtteranceId) }
                return false
            }
        }
        if (isInitialized && generation.get() == speechGeneration) {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                tts?.let { engine ->
                    engine.setSpeechRate(config.ttsSpeechRate.coerceIn(0.6f, 1.8f))
                    engine.setPitch(config.ttsSpeechPitch.coerceIn(0.6f, 1.6f))
                }
                val result = synchronized(streamLock) {
                    if (generation.get() != speechGeneration) return@synchronized TextToSpeech.ERROR
                    androidUtteranceGenerations[clauseUtteranceId] = speechGeneration
                    tts?.speak(clause, TextToSpeech.QUEUE_ADD, null, clauseUtteranceId)
                }
                if (result != TextToSpeech.SUCCESS) {
                    synchronized(streamLock) { androidUtteranceGenerations.remove(clauseUtteranceId) }
                    if (generation.get() == speechGeneration) {
                        handleAndroidUtteranceDone(clauseUtteranceId, speechGeneration)
                    }
                    false
                } else {
                    true
                }
            }
        }
        return false
    }

    private fun handleAndroidUtteranceDone(completedId: String, expectedGeneration: Long? = null) {
        if (completedId.isBlank()) return
        var streamCompleteId: String? = null
        synchronized(streamLock) {
            val recordedGen = androidUtteranceGenerations.remove(completedId)
            val callbackGen = expectedGeneration ?: recordedGen
            if (callbackGen != null && generation.get() != callbackGen) {
                return
            }
            val turn = activeStream
            if (turn != null && turn.pendingAndroidClauseIds.remove(completedId)) {
                if (generation.get() != turn.speechGeneration) {
                    return
                }
                if (turn.finishedRequested && turn.pendingAndroidClauseIds.isEmpty() && !turn.useKokoro && !turn.useOmniVoice) {
                    streamCompleteId = turn.utteranceId
                    activeStream = null
                }
                if (streamCompleteId == null) return
            } else if (callbackGen == null) {
                return
            }
        }
        onCompletionListener?.invoke(streamCompleteId ?: completedId)
    }

    override fun speakLocalPreview(text: String, voiceName: String?, utteranceId: String): String =
        executeSpeak(
            rawText = text,
            utteranceId = utteranceId,
            forceLocal = true,
            voiceOverrideName = voiceName
        )

    private fun executeSpeak(
        rawText: String,
        utteranceId: String,
        forceLocal: Boolean,
        voiceOverrideName: String?,
        forceKokoroFallback: Boolean = false
    ): String {
        val rendered = ExpressiveSpeechRenderer.render(
            rawResponseText = rawText,
            emotion = activeEmotion,
            personalityMode = activePersonalityMode,
            expressivenessIntensity = activeExpressiveness,
            forKokoroBackend = false
        )
        val preparedText = rendered.normalizedSpokenText
        val speechGeneration = generation.get()
        if (preparedText.isBlank()) {
            mainHandler.post {
                if (generation.get() == speechGeneration) {
                    onCompletionListener?.invoke(utteranceId)
                }
            }
            return utteranceId
        }

        scope.launch {
            staleClipCleanup.join()
            val config = fastConfig()
            val apiKey = config.elevenLabsApiKey
            val voiceId = config.elevenLabsVoiceId.ifEmpty { "21m00Tcm4TlvDq8ikWAM" }
            val detectedLang = SpokenTextPreparer.detectSpokenLanguageTag(preparedText)
            val requestedOverride = voiceOverrideName?.trim().orEmpty()
            val requestedKokoroProfile = KokoroVoiceProfile.entries.firstOrNull {
                it.id == requestedOverride || it.speakerKey == requestedOverride
            }
            val isExplicitAndroidPreview = requestedOverride.isNotEmpty() && requestedKokoroProfile == null

            val tryElevenLabs = !forceLocal &&
                !isExplicitAndroidPreview &&
                config.voiceOutputProvider != VoiceOutputProvider.LOCAL_ANDROID &&
                config.voiceOutputProvider != VoiceOutputProvider.KOKORO_NEURAL &&
                config.voiceOutputProvider != VoiceOutputProvider.OMNIVOICE_ADAPTIVE &&
                apiKey.isNotEmpty()

            if (tryElevenLabs) {
                try {
                    val success = playElevenLabsTts(preparedText, apiKey, voiceId, utteranceId, speechGeneration)
                    if (success) return@launch
                } catch (_: Exception) {
                    // Fallback to local neural / Android TTS if ElevenLabs fails or is offline
                }
            }

            // Primary Next-Gen Adaptive Voice: OmniVoice Vulkan GPU (response-boundary safe)
            if (!forceKokoroFallback &&
                !isExplicitAndroidPreview &&
                requestedKokoroProfile == null &&
                detectedLang == null &&
                kokoroTts != null &&
                kokoroTts.isOmniVoiceReadyForTurn(config) &&
                generation.get() == speechGeneration
            ) {
                val effectiveMode = expressionModeOverride ?: if (config.personalityProfile.hybridExpressionsEnabled) {
                    WhiteExpressionMode.WHITE_ALIVE_HYBRID
                } else {
                    WhiteExpressionMode.ENHANCED_PROSODY
                }
                val turnProfile = config.personalityProfile.copy(
                    vocalExpressiveness = (activeExpressiveness * config.personalityProfile.vocalExpressiveness).coerceIn(0f, 1f)
                )
                val omniPlan = EmotionalAudioComposer.composePlan(
                    rawResponseText = rawText,
                    emotion = activeEmotion,
                    personalityMode = activePersonalityMode,
                    profileConfig = turnProfile,
                    mode = effectiveMode,
                    capabilityProfile = VoiceCapabilityRegistry.OMNIVOICE_ADAPTIVE
                )
                var omniStarted = false
                val omniSession = kokoroTts.openOmniVoiceTurnSession(
                    identityId = config.omniVoiceIdentityId,
                    speed = config.ttsSpeechRate,
                    explicitMode = null,
                    preferLowLatency = config.aiResponseProfile == com.opendroid.ai.data.models.AiResponseProfile.INSTANT &&
                        config.omniVoiceGenerationMode == OmniVoiceGenerationMode.AUTO,
                    onPlaybackStarted = {
                        omniStarted = true
                        notifyPlaybackStarted(utteranceId, "ANGELIC (OmniVoice)")
                    }
                ) { natural ->
                    if (!natural && !omniStarted && generation.get() == speechGeneration) {
                        executeSpeak(
                            rawText = rawText,
                            utteranceId = utteranceId,
                            forceLocal = forceLocal,
                            voiceOverrideName = voiceOverrideName,
                            forceKokoroFallback = true
                        )
                    } else {
                        mainHandler.post {
                            if (generation.get() == speechGeneration) {
                                if (!natural) {
                                    notifyFailure(utteranceId, "ANGELIC synthesis aborted or thermal-blocked")
                                }
                                onCompletionListener?.invoke(utteranceId)
                            }
                        }
                    }
                }
                if (omniSession != null) {
                    EmotionalAudioComposer.streamPlanIntoSession(
                        plan = omniPlan,
                        session = omniSession,
                        assetLibrary = null,
                        isCancelled = { generation.get() != speechGeneration }
                    )
                    if (generation.get() == speechGeneration) {
                        omniSession.finish()
                    } else {
                        omniSession.abort()
                    }
                    return@launch
                }
            }

            // Primary Offline Signature Voice: Kokoro-82M (Ame White) or Fast KittenTTS v0.8
            val targetProfile = if (!isExplicitAndroidPreview && detectedLang == null) {
                resolveNeuralProfileForTurn(config, requestedKokoroProfile)
            } else {
                null
            }

            if (targetProfile != null && kokoroTts != null && generation.get() == speechGeneration) {
                val effectiveMode = expressionModeOverride ?: if (config.personalityProfile.hybridExpressionsEnabled) {
                    WhiteExpressionMode.WHITE_ALIVE_HYBRID
                } else {
                    WhiteExpressionMode.ENHANCED_PROSODY
                }
                val capProfile = VoiceCapabilityRegistry.resolveForProfile(
                    profile = targetProfile,
                    hybridExpressionsEnabled = effectiveMode == WhiteExpressionMode.WHITE_ALIVE_HYBRID
                )
                val turnProfile = config.personalityProfile.copy(
                    vocalExpressiveness = (activeExpressiveness * config.personalityProfile.vocalExpressiveness).coerceIn(0f, 1f)
                )
                val compositionPlan = EmotionalAudioComposer.composePlan(
                    rawResponseText = rawText,
                    emotion = activeEmotion,
                    personalityMode = activePersonalityMode,
                    profileConfig = turnProfile,
                    mode = effectiveMode,
                    capabilityProfile = capProfile
                )
                val baseRateBias = if (effectiveMode == WhiteExpressionMode.ORIGINAL_WHITE ||
                    config.personalityProfile.cadenceEnabled
                ) {
                    1.0f
                } else {
                    config.personalityProfile.conversationalPacing.rateBias
                }
                val effectiveSpeed = (config.ttsSpeechRate * baseRateBias).coerceIn(0.75f, 1.30f)
                val session = kokoroTts.openStreamingSessionForProfile(
                    profile = targetProfile,
                    speed = effectiveSpeed,
                    onPlaybackStarted = {
                        notifyPlaybackStarted(utteranceId, "Kokoro White")
                    }
                ) { natural ->
                    mainHandler.post {
                        if (generation.get() == speechGeneration) {
                            if (!natural) {
                                notifyFailure(utteranceId, "Kokoro White synthesis aborted")
                            }
                            onCompletionListener?.invoke(utteranceId)
                        }
                    }
                }
                if (session != null) {
                    EmotionalAudioComposer.streamPlanIntoSession(
                        plan = compositionPlan,
                        session = session,
                        assetLibrary = expressionAssetLibrary,
                        isCancelled = { generation.get() != speechGeneration }
                    )
                    if (generation.get() == speechGeneration) {
                        session.finish()
                    } else {
                        session.abort()
                    }
                    return@launch
                }
            }

            // Lazy-init local Android TTS only when needed, avoiding eager IPC binding at startup.
            if (!isInitialized && generation.get() == speechGeneration) {
                val ready = withTimeoutOrNull(1500L) {
                    ensureLocalTtsCreated().await()
                } ?: false
                if (!ready && generation.get() == speechGeneration) {
                    notifyFailure(utteranceId, "Android TTS unavailable")
                    mainHandler.post {
                        if (generation.get() == speechGeneration) {
                            onCompletionListener?.invoke(utteranceId)
                        }
                    }
                    return@launch
                }
            }

            // Local fallback — must run on main thread. Not after stop(): a cancelled
            // ElevenLabs fetch fails, and must not turn into local speech.
            if (isInitialized && generation.get() == speechGeneration) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    tts?.let { engine ->
                        engine.setSpeechRate(config.ttsSpeechRate.coerceIn(0.6f, 1.8f))
                        engine.setPitch(config.ttsSpeechPitch.coerceIn(0.6f, 1.6f))
                        val enginePkg = runCatching { engine.defaultEngine }.getOrNull().orEmpty()
                        val descriptors = engine.voices.orEmpty().map { v ->
                            val tag = v.locale?.toLanguageTag().orEmpty()
                            InstalledVoiceDescriptor(
                                name = v.name,
                                enginePackage = enginePkg,
                                localeTag = tag,
                                displayLabel = tag,
                                quality = v.quality,
                                latency = v.latency,
                                isNetworkRequired = v.isNetworkConnectionRequired,
                                isInstalled = !v.features.orEmpty().contains("notInstalled")
                            )
                        }
                        val requestedOverride = voiceOverrideName?.trim().orEmpty()
                        val chosen = if (requestedOverride.isNotEmpty()) {
                            descriptors.firstOrNull { it.name == requestedOverride && it.isInstalled && !it.isNetworkRequired }
                        } else {
                            LocalVoiceCatalog.selectBestVoice(
                                voices = descriptors,
                                userPreferredVoiceName = config.ttsPreferredVoiceName,
                                detectedLanguageTag = SpokenTextPreparer.detectSpokenLanguageTag(preparedText)
                            )
                        }
                        chosen?.let { desc ->
                            engine.voices?.firstOrNull { it.name == desc.name }?.let { v ->
                                engine.voice = v
                            }
                        }
                    }
                    val result = synchronized(streamLock) {
                        if (generation.get() != speechGeneration) return@synchronized TextToSpeech.ERROR
                        androidUtteranceGenerations[utteranceId] = speechGeneration
                        tts?.speak(preparedText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                    }
                    if (result == TextToSpeech.SUCCESS) {
                        notifyPlaybackStarted(utteranceId, "Android TTS Fallback", speechGeneration)
                    } else {
                        synchronized(streamLock) { androidUtteranceGenerations.remove(utteranceId) }
                        if (generation.get() == speechGeneration) {
                            notifyFailure(utteranceId, "Android TTS failed (code=$result)", speechGeneration)
                            onCompletionListener?.invoke(utteranceId)
                        }
                    }
                }
            } else if (generation.get() == speechGeneration) {
                mainHandler.post {
                    if (generation.get() == speechGeneration) {
                        onCompletionListener?.invoke(utteranceId)
                    }
                }
            }
        }
        return utteranceId
    }

    private fun playElevenLabsTts(
        text: String,
        apiKey: String,
        voiceId: String,
        utteranceId: String,
        speechGeneration: Long
    ): Boolean {
        val url = "$elevenLabsBaseUrl/v1/text-to-speech/$voiceId"
        val escapedText = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        val jsonPayload = """
            {
              "text": "$escapedText",
              "model_id": "eleven_monolingual_v1",
              "voice_settings": {
                "stability": 0.5,
                "similarity_boost": 0.75
              }
            }
        """.trimIndent()

        val request = Request.Builder()
            .url(url)
            .addHeader("xi-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(jsonPayload.toRequestBody("application/json".toMediaType()))
            .build()

        if (generation.get() != speechGeneration) return true
        val call = client.newCall(request)
        inFlightCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) return false

                val clip = File.createTempFile(CLIP_PREFIX, CLIP_SUFFIX, context.cacheDir)
                try {
                    FileOutputStream(clip).use { fos ->
                        response.body.byteStream().copyTo(fos)
                    }
                } catch (e: Exception) {
                    clip.delete()
                    throw e
                }

                synchronized(playerLock) {
                    if (generation.get() != speechGeneration) {
                        clip.delete()
                        return true
                    }
                    // Replacing a clip mid-play releases it, which fires no completion.
                    releasePlayerLocked()
                    val player = MediaPlayer()
                    mediaPlayer = player
                    currentClip = clip
                    try {
                        player.setDataSource(clip.absolutePath)
                        player.prepare()
                        player.setOnCompletionListener { finishClip(player, utteranceId, speechGeneration) }
                        player.setOnErrorListener { _, _, _ ->
                            finishClip(player, utteranceId, speechGeneration)
                            true
                        }
                        player.start()
                        notifyPlaybackStarted(utteranceId, "ElevenLabs", speechGeneration)
                    } catch (e: Exception) {
                        releasePlayerLocked()
                        throw e
                    }
                }
                return true
            }
        } finally {
            if (inFlightCall === call) inFlightCall = null
        }
    }

    private fun finishClip(player: MediaPlayer, utteranceId: String, speechGeneration: Long) {
        synchronized(playerLock) {
            if (mediaPlayer === player) releasePlayerLocked()
        }
        mainHandler.post {
            if (generation.get() == speechGeneration) {
                onCompletionListener?.invoke(utteranceId)
            }
        }
    }

    private fun releasePlayerLocked() {
        val player = mediaPlayer
        mediaPlayer = null
        val clip = currentClip
        currentClip = null
        if (player != null) {
            runCatching { player.release() }
        }
        clip?.delete()
    }

    private fun deleteCachedClips() {
        context.cacheDir.listFiles { file ->
            file.name.startsWith(CLIP_PREFIX) && file.name.endsWith(CLIP_SUFFIX)
        }?.forEach { it.delete() }
    }

    private fun resolveNeuralProfileForTurn(
        config: com.opendroid.ai.data.models.LLMConfig,
        overrideProfile: KokoroVoiceProfile?
    ): KokoroVoiceProfile? {
        val tts = kokoroTts ?: return null
        if (config.voiceOutputProvider == VoiceOutputProvider.LOCAL_ANDROID) return null
        if (overrideProfile != null) {
            return overrideProfile.takeIf { tts.isArchitectureAvailable(it.architecture) }
        }
        val configured = KokoroVoiceProfile.fromId(config.voiceProfileId)
        val hasKokoro = tts.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)
        return when (config.voiceOutputProvider) {
            VoiceOutputProvider.KOKORO_NEURAL,
            VoiceOutputProvider.AUTO,
            VoiceOutputProvider.OMNIVOICE_ADAPTIVE,
            VoiceOutputProvider.ELEVENLABS -> if (hasKokoro) configured else null
            VoiceOutputProvider.LOCAL_ANDROID -> null
        }
    }

    override fun supportsFocusPauseResume(): Boolean = synchronized(streamLock) {
        activeStream?.useOmniVoice == true || activeStream?.useKokoro == true || activeStream?.kokoroSession != null
    }

    override fun pauseForTransientFocus(): Boolean =
        kokoroTts?.pausePlayback() ?: false

    override fun resumeAfterTransientFocus(): Boolean =
        kokoroTts?.resumePlayback() ?: false

    override fun setTransientDucking(ducked: Boolean) {
        kokoroTts?.setTransientDucking(ducked)
    }

    override fun warmUp() {
        val tts = kokoroTts ?: return
        scope.launch {
            val config = fastConfig()
            if (config.omniVoicePredictivePrewarm && tts.isOmniVoiceReadyForTurn(config)) {
                tts.warmUp(TtsModelArchitecture.OMNIVOICE_GGUF)
                return@launch
            }
            tts.warmUpSmart(config.voiceOutputProvider)
        }
    }

    /** Silences speech in progress and drops any ElevenLabs clip still being fetched. */
    override fun stop() {
        generation.incrementAndGet()
        inFlightCall?.cancel()
        scope.coroutineContext.cancelChildren()
        synchronized(streamLock) {
            androidUtteranceGenerations.clear()
            activeStream?.kokoroSession?.abort()
            activeStream = null
        }
        kokoroTts?.stop()
        tts?.stop()
        synchronized(playerLock) { releasePlayerLocked() }
    }

    override fun destroy() {
        generation.incrementAndGet()
        inFlightCall?.cancel()
        scope.cancel()
        synchronized(streamLock) {
            androidUtteranceGenerations.clear()
            activeStream?.kokoroSession?.abort()
            activeStream = null
        }
        initDeferred?.complete(false)
        initDeferred = null
        isInitialized = false
        kokoroTts?.unload()
        tts?.shutdown()
        tts = null
        synchronized(playerLock) { releasePlayerLocked() }
    }

    private companion object {
        const val CLIP_PREFIX = "elevenlabs_"
        const val CLIP_SUFFIX = ".mp3"
    }
}
