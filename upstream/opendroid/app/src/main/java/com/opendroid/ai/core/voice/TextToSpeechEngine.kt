package com.opendroid.ai.core.voice

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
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

class TextToSpeechEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val client: OkHttpClient = OkHttpClient(),
    private val elevenLabsBaseUrl: String = "https://api.elevenlabs.io",
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val kokoroTts: OfflineKokoroTtsPort? = null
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
        var kokoroSession: KokoroStreamSession? = null,
        var routeDecided: Boolean = false,
        var useElevenLabs: Boolean = false,
        var useKokoro: Boolean = false,
        var useSupertonicTags: Boolean = false,
        var useChatterboxTags: Boolean = false,
        var finishedRequested: Boolean = false,
        val bufferedFallbackClauses: MutableList<String> = mutableListOf(),
        val pendingAndroidClauseIds: MutableSet<String> = mutableSetOf(),
        var androidClauseSeq: Int = 0
    )

    private val streamLock = Any()
    private var activeStream: ActiveStreamTurn? = null
    @Volatile
    private var activeEmotion: TentativeEmotion = TentativeEmotion.NEUTRAL
    @Volatile
    private var activePersonalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY
    @Volatile
    private var activeExpressiveness: Float = 0.65f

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
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                handleAndroidUtteranceDone(utteranceId.orEmpty())
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post {
                                handleAndroidUtteranceDone(utteranceId.orEmpty())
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
        val gen = generation.get()
        synchronized(streamLock) {
            activeStream?.kokoroSession?.abort()
            activeStream = ActiveStreamTurn(
                utteranceId = utteranceId,
                speechGeneration = gen
            )
        }
        return true
    }

    override fun enqueueSpeechClause(utteranceId: String, clauseText: String) {
        val rendered = ExpressiveSpeechRenderer.render(
            rawResponseText = clauseText,
            emotion = activeEmotion,
            personalityMode = activePersonalityMode,
            expressivenessIntensity = activeExpressiveness,
            forKokoroBackend = false // Kokoro engine applies custom pronunciations consistently on final enqueue
        )
        val prepared = rendered.normalizedSpokenText
        if (prepared.isBlank()) return

        val turn = synchronized(streamLock) {
            activeStream?.takeIf { it.utteranceId == utteranceId && !it.finishedRequested }
        } ?: return

        scope.launch {
            staleClipCleanup.join()
            if (generation.get() != turn.speechGeneration) return@launch

            val config = settingsRepository.llmConfig.first()
            var directKokoroSession: KokoroStreamSession? = null
            var queueAndroidClause: String? = null
            var androidClauseId: String? = null

            synchronized(streamLock) {
                if (activeStream !== turn || generation.get() != turn.speechGeneration) return@launch
                if (!turn.routeDecided) {
                    val detectedLang = SpokenTextPreparer.detectSpokenLanguageTag(prepared)
                    val wantElevenLabs = config.voiceOutputProvider != VoiceOutputProvider.LOCAL_ANDROID &&
                        config.voiceOutputProvider != VoiceOutputProvider.KOKORO_NEURAL &&
                        config.voiceOutputProvider != VoiceOutputProvider.CHATTERBOX_TURBO &&
                        config.voiceOutputProvider != VoiceOutputProvider.KITTEN_FAST &&
                        config.voiceOutputProvider != VoiceOutputProvider.SUPERTONIC_NEURAL &&
                        config.voiceOutputProvider != VoiceOutputProvider.POCKET_NEURAL &&
                        config.elevenLabsApiKey.isNotEmpty()
                    val resolvedNeuralProfile = if (!wantElevenLabs && detectedLang == null) {
                        resolveNeuralProfileForTurn(config, overrideProfile = null)
                    } else {
                        null
                    }
                    turn.routeDecided = true
                    turn.useElevenLabs = wantElevenLabs
                    if (resolvedNeuralProfile != null) {
                        val session = kokoroTts?.openStreamingSessionForProfile(
                            profile = resolvedNeuralProfile,
                            speed = config.ttsSpeechRate
                        ) { _ ->
                            synchronized(streamLock) {
                                if (activeStream === turn) activeStream = null
                            }
                            mainHandler.post {
                                if (generation.get() == turn.speechGeneration) {
                                    onCompletionListener?.invoke(turn.utteranceId)
                                }
                            }
                        }
                        if (session != null) {
                            turn.useKokoro = true
                            turn.useSupertonicTags = resolvedNeuralProfile.architecture == TtsModelArchitecture.SUPERTONIC_3
                            turn.useChatterboxTags = resolvedNeuralProfile.architecture == TtsModelArchitecture.CHATTERBOX_TURBO
                            turn.kokoroSession = session
                        }
                    }
                }

                when {
                    turn.useElevenLabs -> {
                        turn.bufferedFallbackClauses += prepared
                    }
                    turn.useKokoro && turn.kokoroSession != null -> {
                        directKokoroSession = turn.kokoroSession
                    }
                    else -> {
                        turn.androidClauseSeq += 1
                        val cid = "${turn.utteranceId}__c${turn.androidClauseSeq}"
                        turn.pendingAndroidClauseIds += cid
                        androidClauseId = cid
                        queueAndroidClause = prepared
                    }
                }
            }

            if (directKokoroSession != null) {
                val taggedOrPrepared = synchronized(streamLock) {
                    when {
                        turn.useChatterboxTags -> {
                            ExpressiveSpeechRenderer.render(
                                rawResponseText = clauseText,
                                emotion = activeEmotion,
                                personalityMode = activePersonalityMode,
                                expressivenessIntensity = (activeExpressiveness * config.personalityProfile.vocalExpressiveness).coerceIn(0f, 1f),
                                forKokoroBackend = false,
                                enableNativeExpressionTags = false,
                                allowSustainedPhonemes = false,
                                enableChatterboxTags = true
                            ).normalizedSpokenText.ifBlank { prepared }
                        }
                        turn.useSupertonicTags -> {
                            ExpressiveSpeechRenderer.render(
                                rawResponseText = clauseText,
                                emotion = activeEmotion,
                                personalityMode = activePersonalityMode,
                                expressivenessIntensity = activeExpressiveness,
                                forKokoroBackend = false,
                                enableNativeExpressionTags = true
                            ).normalizedSpokenText.ifBlank { prepared }
                        }
                        else -> prepared
                    }
                }
                directKokoroSession.enqueueClause(taggedOrPrepared)
            }
            val aClause = queueAndroidClause
            val aId = androidClauseId
            if (aClause != null && aId != null) {
                speakSingleAndroidClause(aClause, aId, config, turn.speechGeneration)
            }
        }
    }

    override fun finishSpeechStream(utteranceId: String) {
        val turn = synchronized(streamLock) {
            activeStream?.takeIf { it.utteranceId == utteranceId }
        } ?: run {
            mainHandler.post { onCompletionListener?.invoke(utteranceId) }
            return
        }

        scope.launch {
            if (generation.get() != turn.speechGeneration) return@launch
            var kokoroSession: KokoroStreamSession? = null
            var elevenLabsText: String? = null
            var completeNow = false

            synchronized(streamLock) {
                if (activeStream !== turn || generation.get() != turn.speechGeneration) return@launch
                turn.finishedRequested = true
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
                    turn.useKokoro && turn.kokoroSession != null -> {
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

            if (completeNow) {
                mainHandler.post {
                    if (generation.get() == turn.speechGeneration) {
                        onCompletionListener?.invoke(turn.utteranceId)
                    }
                }
                return@launch
            }

            if (kokoroSession != null) {
                kokoroSession?.finish()
                return@launch
            }

            val elText = elevenLabsText
            if (elText != null) {
                val config = settingsRepository.llmConfig.first()
                try {
                    val ok = playElevenLabsTts(
                        text = elText,
                        apiKey = config.elevenLabsApiKey,
                        voiceId = config.elevenLabsVoiceId.ifEmpty { "21m00Tcm4TlvDq8ikWAM" },
                        utteranceId = turn.utteranceId,
                        speechGeneration = turn.speechGeneration
                    )
                    if (!ok && generation.get() == turn.speechGeneration) {
                        speakSingleAndroidClause(elText, turn.utteranceId, config, turn.speechGeneration)
                    }
                } catch (_: Exception) {
                    if (generation.get() == turn.speechGeneration) {
                        speakSingleAndroidClause(elText, turn.utteranceId, config, turn.speechGeneration)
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
    ) {
        if (!isInitialized && generation.get() == speechGeneration) {
            val ready = withTimeoutOrNull(1500L) {
                ensureLocalTtsCreated().await()
            } ?: false
            if (!ready && generation.get() == speechGeneration) {
                mainHandler.post { handleAndroidUtteranceDone(clauseUtteranceId) }
                return
            }
        }
        if (isInitialized && generation.get() == speechGeneration) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                tts?.let { engine ->
                    engine.setSpeechRate(config.ttsSpeechRate.coerceIn(0.6f, 1.8f))
                    engine.setPitch(config.ttsSpeechPitch.coerceIn(0.6f, 1.6f))
                }
                val result = tts?.speak(clause, TextToSpeech.QUEUE_ADD, null, clauseUtteranceId)
                if (result != TextToSpeech.SUCCESS && generation.get() == speechGeneration) {
                    handleAndroidUtteranceDone(clauseUtteranceId)
                }
            }
        }
    }

    private fun handleAndroidUtteranceDone(completedId: String) {
        if (completedId.isBlank()) return
        var streamCompleteId: String? = null
        synchronized(streamLock) {
            val turn = activeStream
            if (turn != null && turn.pendingAndroidClauseIds.remove(completedId)) {
                if (turn.finishedRequested && turn.pendingAndroidClauseIds.isEmpty() && !turn.useKokoro) {
                    streamCompleteId = turn.utteranceId
                    activeStream = null
                }
                if (streamCompleteId == null) return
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
        voiceOverrideName: String?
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
            val config = settingsRepository.llmConfig.first()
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
                config.voiceOutputProvider != VoiceOutputProvider.KITTEN_FAST &&
                config.voiceOutputProvider != VoiceOutputProvider.SUPERTONIC_NEURAL &&
                config.voiceOutputProvider != VoiceOutputProvider.POCKET_NEURAL &&
                apiKey.isNotEmpty()

            if (tryElevenLabs) {
                try {
                    val success = playElevenLabsTts(preparedText, apiKey, voiceId, utteranceId, speechGeneration)
                    if (success) return@launch
                } catch (_: Exception) {
                    // Fallback to local Kokoro / Android TTS if ElevenLabs fails or is offline
                }
            }

            // Primary Offline Signature Voice: Kokoro-82M (Ame White) or Fast KittenTTS v0.8
            val targetProfile = if (!isExplicitAndroidPreview && detectedLang == null) {
                resolveNeuralProfileForTurn(config, requestedKokoroProfile)
            } else {
                null
            }

            if (targetProfile != null && kokoroTts != null && generation.get() == speechGeneration) {
                val capProfile = VoiceCapabilityRegistry.resolveForProfile(targetProfile)
                val perfPlan = EmotionalPerformancePlanner.plan(
                    rawText = rawText,
                    emotion = activeEmotion,
                    personalityMode = activePersonalityMode,
                    expressivenessIntensity = (activeExpressiveness * config.personalityProfile.vocalExpressiveness).coerceIn(0f, 1f),
                    capabilityProfile = capProfile
                )
                val neuralText = perfPlan.spokenText.ifBlank { preparedText }
                val effectiveSpeed = (config.ttsSpeechRate *
                    config.personalityProfile.conversationalPacing.rateBias *
                    perfPlan.recommendedRateMultiplier).coerceIn(0.75f, 1.30f)
                val played = kokoroTts.speakStreamingForProfile(
                    text = neuralText,
                    profile = targetProfile,
                    speed = effectiveSpeed
                ) { _ ->
                    mainHandler.post {
                        if (generation.get() == speechGeneration) {
                            onCompletionListener?.invoke(utteranceId)
                        }
                    }
                }
                if (played) return@launch
            }

            // Lazy-init local Android TTS only when needed, avoiding eager IPC binding at startup.
            if (!isInitialized && generation.get() == speechGeneration) {
                val ready = withTimeoutOrNull(1500L) {
                    ensureLocalTtsCreated().await()
                } ?: false
                if (!ready && generation.get() == speechGeneration) {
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
                    val result = tts?.speak(preparedText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                    if (result != TextToSpeech.SUCCESS && generation.get() == speechGeneration) {
                        onCompletionListener?.invoke(utteranceId)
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
                        player.setOnCompletionListener { finishClip(player, utteranceId) }
                        player.setOnErrorListener { _, _, _ ->
                            finishClip(player, utteranceId)
                            true
                        }
                        player.start()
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

    private fun finishClip(player: MediaPlayer, utteranceId: String) {
        synchronized(playerLock) {
            if (mediaPlayer === player) releasePlayerLocked()
        }
        mainHandler.post {
            onCompletionListener?.invoke(utteranceId)
        }
    }

    private fun releasePlayerLocked() {
        mediaPlayer?.release()
        mediaPlayer = null
        currentClip?.delete()
        currentClip = null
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
        val hasChatterbox = tts.isArchitectureAvailable(TtsModelArchitecture.CHATTERBOX_TURBO)
        val hasKitten = tts.isArchitectureAvailable(TtsModelArchitecture.KITTEN_V0_8)
        val hasSupertonic = tts.isArchitectureAvailable(TtsModelArchitecture.SUPERTONIC_3)
        val hasPocket = tts.isArchitectureAvailable(TtsModelArchitecture.POCKET_TTS)
        return when (config.voiceOutputProvider) {
            VoiceOutputProvider.CHATTERBOX_TURBO -> when {
                hasChatterbox -> if (configured.architecture == TtsModelArchitecture.CHATTERBOX_TURBO) configured else KokoroVoiceProfile.CHATTERBOX_AME_SYNTH
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                else -> null
            }
            VoiceOutputProvider.KITTEN_FAST -> when {
                hasKitten -> if (configured.architecture == TtsModelArchitecture.KITTEN_V0_8) configured else KokoroVoiceProfile.AME_KITTEN_SPARK
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                else -> null
            }
            VoiceOutputProvider.SUPERTONIC_NEURAL -> when {
                hasSupertonic -> if (configured.architecture == TtsModelArchitecture.SUPERTONIC_3) configured else KokoroVoiceProfile.SUPERTONIC_F1
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                else -> null
            }
            VoiceOutputProvider.POCKET_NEURAL -> when {
                hasPocket -> if (configured.architecture == TtsModelArchitecture.POCKET_TTS) configured else KokoroVoiceProfile.POCKET_LOONA
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                else -> null
            }
            VoiceOutputProvider.KOKORO_NEURAL -> when {
                hasKokoro -> if (configured.architecture == TtsModelArchitecture.KOKORO_82M) configured else KokoroVoiceProfile.AME_WHITE
                else -> null
            }
            VoiceOutputProvider.AUTO -> when {
                tts.isArchitectureAvailable(configured.architecture) -> configured
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                hasPocket -> KokoroVoiceProfile.POCKET_LOONA
                hasSupertonic -> KokoroVoiceProfile.SUPERTONIC_F1
                hasKitten -> KokoroVoiceProfile.AME_KITTEN_SPARK
                else -> null
            }
            VoiceOutputProvider.ELEVENLABS -> when {
                tts.isArchitectureAvailable(configured.architecture) -> configured
                hasKokoro -> KokoroVoiceProfile.AME_WHITE
                hasKitten -> KokoroVoiceProfile.AME_KITTEN_SPARK
                else -> null
            }
            VoiceOutputProvider.LOCAL_ANDROID -> null
        }
    }

    override fun warmUp() {
        val tts = kokoroTts ?: return
        scope.launch {
            val config = settingsRepository.llmConfig.first()
            val targetProfile = resolveNeuralProfileForTurn(config, overrideProfile = null)
            if (targetProfile != null) {
                tts.warmUp(targetProfile.architecture)
            }
        }
    }

    /** Silences speech in progress and drops any ElevenLabs clip still being fetched. */
    override fun stop() {
        generation.incrementAndGet()
        inFlightCall?.cancel()
        scope.coroutineContext.cancelChildren()
        synchronized(streamLock) {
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
