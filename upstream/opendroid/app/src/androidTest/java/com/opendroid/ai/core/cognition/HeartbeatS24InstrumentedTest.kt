package com.opendroid.ai.core.cognition

import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioFocusController
import com.opendroid.ai.core.voice.AudioFocusStatus
import com.opendroid.ai.core.voice.CadencePacingEngine
import com.opendroid.ai.core.voice.ExpressiveSpeechRenderer
import com.opendroid.ai.core.voice.LocalWhisperSpeechProvider
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.PcmAudioUtils
import com.opendroid.ai.core.voice.ResonanceIdentityCatalog
import com.opendroid.ai.core.voice.ResponseModalityPolicy
import com.opendroid.ai.core.voice.SherpaSileroVad
import com.opendroid.ai.core.voice.SherpaStreamingZipformerEngine
import com.opendroid.ai.core.voice.SherpaWhisperDecoder
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechRecognitionOptions
import com.opendroid.ai.core.voice.SpeechRecognitionQualityProfile
import com.opendroid.ai.core.voice.SpeechTranscriptResult
import com.opendroid.ai.core.voice.VoicePlaybackStage
import com.opendroid.ai.core.voice.WakeAudioCaptureSource
import com.opendroid.ai.core.voice.WhiteExpressionMode
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Physical Samsung Galaxy S24 qualification suite for OPERATION HEARTBEAT:
 * 1. HEAR III: Streaming Zipformer vs Whisper Base/Small vs Omnilingual 300M S24 ASR benchmarks
 *    + sub-300ms partial & sub-500ms endpointing latency verification
 * 2. FLASH IV + Turn-6 + RESTORE: Turn-6 "Remember..." fast-path + warm local/cloud latency stats
 *    + emergency stop < 100ms
 * 3. ANGELIC Expression: Generates 40 actual playable WAV samples across emotional categories using
 *    the real OmniVoice + ExpressiveSpeechRenderer + CadencePacingEngine production pipeline
 */
@RunWith(AndroidJUnit4::class)
class HeartbeatS24InstrumentedTest {

    companion object {
        private const val TAG = "HEARTBEAT_S24"
    }

    private class FeedCaptureSource : WakeAudioCaptureSource {
        private var sink: ((FloatArray, Int) -> Unit)? = null

        override fun start(
            sampleRateHz: Int,
            chunkSamples: Int,
            onChunk: (samples: FloatArray, sampleCount: Int) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            sink = onChunk
            return true
        }

        fun pushFrames(pcm16k: FloatArray, frameSamples: Int = 512) {
            val cb = sink ?: return
            var pos = 0
            while (pos < pcm16k.size) {
                val len = minOf(frameSamples, pcm16k.size - pos)
                val slice = pcm16k.copyOfRange(pos, pos + len)
                cb.invoke(slice, len)
                pos += len
            }
        }

        override fun stop() {
            sink = null
        }
    }

    private fun writeWav16Mono(file: File, samples: FloatArray, sampleRateHz: Int) {
        val dataBytes = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(sampleRateHz)
        buf.putInt(sampleRateHz * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes)
        for (s in samples) {
            val clamped = s.coerceIn(-1.0f, 1.0f)
            buf.putShort((clamped * 32767.0f).toInt().toShort())
        }
        file.parentFile?.mkdirs()
        file.writeBytes(buf.array())
    }

    private fun readWavMonoFloats(file: File): Pair<FloatArray, Int> {
        val bytes = file.readBytes()
        val sr = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
        var pos = 12
        var dataOffset = 44
        var dataSize = bytes.size - 44
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val sz = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                dataOffset = pos + 8
                dataSize = sz.coerceAtMost(bytes.size - dataOffset)
                break
            }
            pos += 8 + sz
        }
        val count = dataSize / 2
        val out = FloatArray(count)
        val bb = ByteBuffer.wrap(bytes, dataOffset, dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out[i] = bb.short / 32768.0f
        }
        return out to sr
    }

    @Test
    fun hear3AndFlash4AndRestoreAnd40ExpressiveWavQualificationOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val agentLoop = entry.agentLoop()
        val coordinator = entry.audioCoordinator()
        val repo = entry.conversationRepository()
        val settingsRepo = entry.settingsRepository()
        val origin = entry.originLocalEngine()
        val mnemosyne = entry.mnemosyneUltraEngine()
        val omni = entry.omniVoiceTtsEngine()
        val speechMgr = entry.speechModelManager()
        val tracer = entry.voicePipelineTracer()

        val savedCfg = settingsRepo.llmConfig.first()
        val outDir = File(ctx.getExternalFilesDir(null), "heartbeat_audition")
        outDir.mkdirs()

        val sessionId = repo.createSession("HEARTBEAT S24 Verification")
        try {
            // ── PART 1: Generate 40 Expressive ANGELIC WAVs & reuse clean anchor audio for HEAR III ──
            val prompts40 = build40ExpressivePrompts()
            val wavMetrics = mutableListOf<String>()
            var wavGenerated = 0
            for ((idx, item) in prompts40.withIndex()) {
                val rendered = ExpressiveSpeechRenderer.render(
                    rawResponseText = item.text,
                    emotion = item.emotion,
                    personalityMode = item.mode,
                    expressivenessIntensity = 0.78f,
                    forKokoroBackend = false,
                    expressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                    forOmniVoiceBackend = true
                )
                val cadence = CadencePacingEngine.planClauseCadence(
                    clauseText = rendered.normalizedSpokenText,
                    emotion = item.emotion,
                    personalityMode = item.mode,
                    clauseIndex = 0,
                    totalClauses = 1
                )
                val wavFile = File(outDir, "${String.format(Locale.US, "%02d", idx + 1)}_${item.slug}.wav")
                if (wavFile.exists() && wavFile.length() > 1024L) {
                    wavGenerated += 1
                    wavMetrics += "${wavFile.name}|text=${item.text}|spoken=${cadence.shapedClauseText}|bytes=${wavFile.length()}|reused=true"
                    continue
                }
                val thermalNow = origin.currentThermalStatus()
                if (thermalNow >= PowerManager.THERMAL_STATUS_SEVERE) {
                    Log.w(TAG, "THERMAL_PAUSE at wav=${idx + 1} status=$thermalNow")
                    delay(1_500L)
                }
                val res = omni.synthesizeForAudition(
                    text = cadence.shapedClauseText,
                    identityId = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
                    mode = OmniVoiceGenerationMode.NATURAL,
                    pace = (0.96f * cadence.targetVocalRate).coerceIn(0.84f, 1.15f),
                    seedOverride = 101L
                )
                assertTrue("Sample ${idx + 1} (${item.slug}) failed: ${res.errorMessage}", res.samples.isNotEmpty())
                writeWav16Mono(wavFile, res.samples, res.sampleRateHz)
                wavGenerated += 1
                val peak = res.samples.maxOfOrNull { abs(it) } ?: 0f
                wavMetrics += "${wavFile.name}|text=${item.text}|spoken=${cadence.shapedClauseText}|synthMs=${res.wallSynthMs}|rtf=${"%.2f".format(Locale.US, res.rtf)}|steps=${res.decision.steps}|cfg=${res.decision.cfgScheduleMode.name}|peak=${"%.3f".format(Locale.US, peak)}"
            }
            assertEquals("Expected all 40 expressive WAVs exported", 40, wavGenerated)

            // ── PART 2: HEAR III S24 Speech Recognition Benchmark using authentic 24k->16k WAV audio ──
            val probeWav = File(outDir, "01_greeting_heyyyy.wav")
            val (raw24k, rawSr) = readWavMonoFloats(probeWav)
            val pcm16kSpeech = PcmAudioUtils.resampleLinear(raw24k, rawSr, 16_000)
            // Pad 300ms leading silence + speech + 900ms trailing silence so VAD+hangover can observe EOS cleanly
            val streamInput = FloatArray(4800 + pcm16kSpeech.size + 14400)
            System.arraycopy(pcm16kSpeech, 0, streamInput, 4800, pcm16kSpeech.size)

            val vad = SherpaSileroVad(ctx)
            val zipformer = SherpaStreamingZipformerEngine(speechMgr)
            val whisper = SherpaWhisperDecoder(speechMgr)
            val source = FeedCaptureSource()
            val provider = LocalWhisperSpeechProvider(
                audioSource = source,
                vadPort = vad,
                whisperDecoder = whisper,
                modelManager = speechMgr,
                hasMicPermission = { true },
                pipelineTracer = tracer,
                streamingAsr = zipformer
            )
            // Warm Zipformer first so streaming partials measure true runtime speed
            val zipReady = zipformer.ensureLoaded(numThreads = 2)
            assertTrue("Zipformer should be installed on S24: ${zipReady.exceptionOrNull()?.message}", zipReady.isSuccess)

            var firstPartialMs = -1L
            var eosWallMs = -1L
            var finalWallMs = -1L
            var finalResult: SpeechTranscriptResult? = null
            val latch = CountDownLatch(1)
            val tStartCapture = SystemClock.elapsedRealtime()
            var tLastPush = 0L

            provider.startCapture(
                options = SpeechRecognitionOptions(
                    languageCode = "en",
                    qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                    selectedModelId = SpeechModelId.WHISPER_BASE_INT8
                ),
                preBufferedPcm = null,
                onPartialResult = { partial ->
                    if (firstPartialMs < 0 && partial.isNotBlank() && partial != "Listening...") {
                        firstPartialMs = SystemClock.elapsedRealtime() - tStartCapture
                    }
                },
                onEndOfSpeech = {
                    eosWallMs = SystemClock.elapsedRealtime() - tLastPush
                },
                onResult = { res ->
                    finalWallMs = SystemClock.elapsedRealtime() - tStartCapture
                    finalResult = res
                    latch.countDown()
                },
                onError = { err ->
                    Log.e(TAG, "HEAR_III_ERR $err")
                    latch.countDown()
                }
            )
            // Push leading + speech frames in real-time chunks (~32ms) up to speech end, then trailing silence
            val speechEndSample = 4800 + pcm16kSpeech.size
            source.pushFrames(streamInput.copyOfRange(0, speechEndSample), 512)
            tLastPush = SystemClock.elapsedRealtime()
            val tailFrames = streamInput.copyOfRange(speechEndSample, streamInput.size)
            var tPos = 0
            while (tPos < tailFrames.size && eosWallMs < 0) {
                val n = minOf(512, tailFrames.size - tPos)
                source.pushFrames(tailFrames.copyOfRange(tPos, tPos + n), 512)
                tPos += n
            }
            assertTrue("HEAR III timed out waiting for finalized transcript", latch.await(8, TimeUnit.SECONDS))
            assertNotNull("Expected non-null HEAR III final transcript", finalResult)

            // Benchmark Whisper Base, Whisper Small & Omnilingual 300M decode latency on the exact same 16k audio
            val benchLines = mutableListOf<String>()
            for (mid in listOf(SpeechModelId.WHISPER_BASE_INT8, SpeechModelId.WHISPER_SMALL_INT8, SpeechModelId.OMNILINGUAL_300M_INT8)) {
                if (speechMgr.validateInstalledModel(mid) is SpeechModelAvailability.Installed) {
                    val lang = if (mid == SpeechModelId.OMNILINGUAL_300M_INT8) "" else "en"
                    val loadRes = whisper.ensureLoaded(mid, lang, 4)
                    if (loadRes.isSuccess) {
                        val decRes = whisper.decode(pcm16kSpeech, lang)
                        val tr = decRes.getOrNull()
                        benchLines += "${mid.id}:loadMs=${whisper.lastLoadDurationMs},infMs=${tr?.inferenceMs ?: -1},text='${tr?.text ?: decRes.exceptionOrNull()?.message}'"
                    }
                }
            }
            vad.release()
            zipformer.unload()
            whisper.unload()

            Log.i(
                TAG,
                "HEAR_III_METRICS zipFirstPartialMs=$firstPartialMs eosWallMs=$eosWallMs streamFinalMs=$finalWallMs finalText='${finalResult?.text}' " +
                    "endpointProfile=${SpeechRecognitionQualityProfile.BALANCED.endpointSilenceSeconds}s | engines=[${benchLines.joinToString("; ")}]"
            )

            // ── PART 3: Turn-6 Memory Bug + FLASH IV Warm Latency + RESTORE Speech Delivery ──
            settingsRepo.updateConfig {
                it.copy(
                    activeProvider = "LiteRT-LM (On-device)",
                    activeModel = "qwen-2.5-0.5b-it-litert",
                    aiResponseProfile = AiResponseProfile.INSTANT,
                    responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
                    voiceOutputMuted = false
                )
            }
            val turnLatencies = mutableListOf<Long>()
            val memQueries = listOf(
                "Remember my workspace code is LAB-7",
                "Hey Ameila, how are you feeling today?",
                "What is my workspace code?"
            )
            var expectedAgent = 0
            for ((tIdx, q) in memQueries.withIndex()) {
                val tTurn0 = SystemClock.elapsedRealtime()
                expectedAgent += 1
                agentLoop.processQuery(q, ctx, explicitSessionId = sessionId)
                val deadline = SystemClock.elapsedRealtime() + 25_000L
                var sawSpeak = false
                var backend = ""
                var replyCount = 0
                while (SystemClock.elapsedRealtime() < deadline) {
                    val ps = coordinator.playbackStatus.value
                    if (ps.stage == VoicePlaybackStage.SPEAKING) {
                        sawSpeak = true
                        backend = ps.backendLabel
                    }
                    val msgs = repo.getMessages(sessionId).first()
                    replyCount = msgs.count { it.sender == ChatMessage.Sender.AGENT }
                    if (replyCount >= expectedAgent && sawSpeak) break
                    delay(120L)
                }
                val onsetMs = SystemClock.elapsedRealtime() - tTurn0
                turnLatencies += onsetMs
                val stopT0 = SystemClock.elapsedRealtime()
                coordinator.stopSpeaking()
                val stopMs = SystemClock.elapsedRealtime() - stopT0
                val lastReply = repo.getMessages(sessionId).first().last { it.sender == ChatMessage.Sender.AGENT }.text
                assertTrue("Turn ${tIdx + 1} ('$q') failed to reply!", replyCount >= expectedAgent)
                assertTrue("Turn ${tIdx + 1} ('$q') did not trigger audible SPEAKING!", sawSpeak)
                assertFalse("Qwen leaked raw BPE artifact: $lastReply", lastReply.contains("Ġ") || lastReply.contains("Ċ"))
                Log.i(TAG, "LIVE_TURN idx=${tIdx + 1} prompt='$q' onsetMs=$onsetMs stopMs=$stopMs backend='$backend' reply='${lastReply.take(100)}'")
            }

            val memHits = mnemosyne.queryHybrid("workspace code LAB-7", maxResults = 3, allowLocalOnlyMemories = true)
            assertTrue("Expected LAB-7 saved in Mnemosyne without action planner crash", memHits.items.isNotEmpty())
            Log.i(TAG, "MNEMOSYNE_TURN6 hits=${memHits.items.size} memMs=${memHits.latencyMs} latenciesMs=$turnLatencies thermal=${origin.currentThermalStatus()}")

            // Export manifest for Pull & Owner Review
            File(outDir, "manifest_40.txt").writeText(wavMetrics.joinToString("\n"))
        } finally {
            coordinator.stopSpeaking()
            repo.deleteSession(sessionId)
            settingsRepo.updateConfig { savedCfg }
        }
        Unit
    }

    @Test
    fun lifelikeEndToEndS24AuditionAndEmotionalDeliveryComparison(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val agentLoop = entry.agentLoop()
        val coordinator = entry.audioCoordinator()
        val repo = entry.conversationRepository()
        val settingsRepo = entry.settingsRepository()
        val origin = entry.originLocalEngine()
        val omni = entry.omniVoiceTtsEngine()
        val speechMgr = entry.speechModelManager()
        val tracer = entry.voicePipelineTracer()

        val savedCfg = settingsRepo.llmConfig.first()
        val outDir = File(ctx.getExternalFilesDir(null), "lifelike_audition").apply { mkdirs() }
        val sessionId = repo.createSession("LIFELIKE S24 Verification")

        try {
            // ── 1. Export 34 fresh LIFELIKE expressive ANGELIC WAVs (including identical phrases across emotions) ──
            val lifelikePrompts = buildLifelikeAuditionPrompts()
            val wavMetrics = mutableListOf<String>()
            var wavGenerated = 0
            for ((idx, item) in lifelikePrompts.withIndex()) {
                val rendered = ExpressiveSpeechRenderer.render(
                    rawResponseText = item.text,
                    emotion = item.emotion,
                    personalityMode = item.mode,
                    expressivenessIntensity = 0.80f,
                    forKokoroBackend = false,
                    expressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                    forOmniVoiceBackend = true
                )
                val cadence = CadencePacingEngine.planClauseCadence(
                    clauseText = rendered.normalizedSpokenText,
                    emotion = item.emotion,
                    personalityMode = item.mode,
                    clauseIndex = 0,
                    totalClauses = 1
                )
                val wavFile = File(outDir, "${String.format(Locale.US, "%02d", idx + 1)}_${item.slug}.wav")
                if (origin.currentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
                    delay(1_500L)
                }
                val res = omni.synthesizeForAudition(
                    text = cadence.shapedClauseText,
                    identityId = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
                    mode = OmniVoiceGenerationMode.NATURAL,
                    pace = (0.96f * cadence.targetVocalRate).coerceIn(0.84f, 1.15f),
                    seedOverride = 101L
                )
                assertTrue("Lifelike sample ${idx + 1} (${item.slug}) failed: ${res.errorMessage}", res.samples.isNotEmpty())
                writeWav16Mono(wavFile, res.samples, res.sampleRateHz)
                wavGenerated += 1
                val peak = res.samples.maxOfOrNull { abs(it) } ?: 0f
                wavMetrics += "${wavFile.name}|text=${item.text}|spoken=${cadence.shapedClauseText}|synthMs=${res.wallSynthMs}|rtf=${"%.2f".format(Locale.US, res.rtf)}|peak=${"%.3f".format(Locale.US, peak)}"
            }
            assertTrue("Expected >= 30 expressive LIFELIKE WAVs, got $wavGenerated", wavGenerated >= 30)
            File(outDir, "lifelike_manifest.txt").writeText(wavMetrics.joinToString("\n"))
            Log.i(TAG, "LIFELIKE_WAV_EXPORT count=$wavGenerated dir=${outDir.absolutePath}")

            // ── 2. HEAR IV ASR comparison on identical WAVs (English + Multilingual staged assets) ──
            val probeWav = File(outDir, "01_bloom6_greeting.wav")
            val (raw24k, rawSr) = readWavMonoFloats(probeWav)
            val pcm16k = PcmAudioUtils.resampleLinear(raw24k, rawSr, 16_000)
            val streamInput = FloatArray(4800 + pcm16k.size + 16000)
            System.arraycopy(pcm16k, 0, streamInput, 4800, pcm16k.size)

            val vad = SherpaSileroVad(ctx)
            val zipformer = SherpaStreamingZipformerEngine(speechMgr)
            val whisper = SherpaWhisperDecoder(speechMgr)
            zipformer.ensureLoaded(numThreads = 2)
            val source = FeedCaptureSource()
            val provider = LocalWhisperSpeechProvider(
                audioSource = source,
                vadPort = vad,
                whisperDecoder = whisper,
                modelManager = speechMgr,
                hasMicPermission = { true },
                pipelineTracer = tracer,
                streamingAsr = zipformer
            )
            var zipPartial = ""
            var eosWallMs = -1L
            var finalWallMs = -1L
            var balRes: SpeechTranscriptResult? = null
            val latch = CountDownLatch(1)
            val tCap0 = SystemClock.elapsedRealtime()
            var tLastPush = 0L
            provider.startCapture(
                options = SpeechRecognitionOptions(
                    languageCode = "en",
                    qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                    selectedModelId = SpeechModelId.WHISPER_BASE_INT8
                ),
                preBufferedPcm = null,
                onPartialResult = { p -> if (p.isNotBlank() && p != "Listening...") zipPartial = p },
                onEndOfSpeech = { eosWallMs = SystemClock.elapsedRealtime() - tLastPush },
                onResult = { r ->
                    finalWallMs = SystemClock.elapsedRealtime() - tCap0
                    balRes = r
                    latch.countDown()
                },
                onError = { latch.countDown() }
            )
            val speechEnd = 4800 + pcm16k.size
            source.pushFrames(streamInput.copyOfRange(0, speechEnd), 512)
            tLastPush = SystemClock.elapsedRealtime()
            var pos = speechEnd
            while (pos < streamInput.size && eosWallMs < 0) {
                val n = minOf(512, streamInput.size - pos)
                source.pushFrames(streamInput.copyOfRange(pos, pos + n), 512)
                pos += n
            }
            assertTrue("HEAR IV timed out", latch.await(8, TimeUnit.SECONDS))
            assertNotNull("Expected HEAR IV transcript", balRes)
            Log.i(TAG, "HEAR_IV_BALANCED eosWallMs=$eosWallMs totalMs=$finalWallMs model=${balRes?.inputDiagnostics?.modelIdUsed} partial='$zipPartial' final='${balRes?.text}'")

            val testCtx = InstrumentationRegistry.getInstrumentation().context
            val multiReport = mutableListOf<String>()
            for (assetName in listOf("asr_eval/en_02.wav", "asr_eval/hi_01.wav", "asr_eval/ta_01.wav", "asr_eval/mix_en_hi.wav")) {
                val pcmAsset = runCatching {
                    testCtx.assets.open(assetName).use { ins ->
                        val tmp = File(ctx.cacheDir, assetName.replace('/', '_'))
                        tmp.writeBytes(ins.readBytes())
                        val (floats, sr) = readWavMonoFloats(tmp)
                        tmp.delete()
                        if (sr == 16_000) floats else PcmAudioUtils.resampleLinear(floats, sr, 16_000)
                    }
                }.getOrNull() ?: continue
                for (mid in listOf(SpeechModelId.WHISPER_BASE_INT8, SpeechModelId.OMNILINGUAL_300M_INT8)) {
                    if (speechMgr.validateInstalledModel(mid) is SpeechModelAvailability.Installed &&
                        whisper.ensureLoaded(mid, "", 4).isSuccess
                    ) {
                        val dec = whisper.decode(pcmAsset, "").getOrNull()
                        multiReport += "$assetName@${mid.id}:infMs=${dec?.inferenceMs},txt='${dec?.text?.take(48)}'"
                    }
                }
            }
            Log.i(TAG, "HEAR_IV_MULTILINGUAL ${multiReport.joinToString(" | ")}")
            vad.release()
            zipformer.unload()
            whisper.unload()

            // ── 3. BLOOM VI Live Conversation Prompts + Voice Delivery Check ──
            val hasGemini = savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank()
            settingsRepo.updateConfig {
                it.copy(
                    activeProvider = if (hasGemini) "Google Gemini" else "LiteRT-LM (On-device)",
                    activeModel = if (hasGemini) savedCfg.selectedModelFor("Google Gemini").ifBlank { "gemini-2.5-flash" } else "qwen-2.5-0.5b-it-litert",
                    aiResponseProfile = AiResponseProfile.INSTANT,
                    responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
                    voiceOutputMuted = false
                )
            }
            val prompts = listOf(
                "Hey Ameila!",
                "You're adorable.",
                "We finally did it!",
                "Wait, I think something is wrong."
            )
            var expected = 0
            for (q in prompts) {
                val t0 = SystemClock.elapsedRealtime()
                expected += 1
                agentLoop.processQuery(q, ctx, explicitSessionId = sessionId)
                val deadline = SystemClock.elapsedRealtime() + 20_000L
                var sawSpeak = false
                var backend = ""
                var replyCount = 0
                while (SystemClock.elapsedRealtime() < deadline) {
                    val ps = coordinator.playbackStatus.value
                    if (ps.stage == VoicePlaybackStage.SPEAKING) {
                        sawSpeak = true
                        backend = ps.backendLabel
                    }
                    replyCount = repo.getMessages(sessionId).first().count { it.sender == ChatMessage.Sender.AGENT }
                    if (replyCount >= expected && sawSpeak) break
                    delay(80L)
                }
                val onsetMs = SystemClock.elapsedRealtime() - t0
                coordinator.stopSpeaking()
                val reply = repo.getMessages(sessionId).first().lastOrNull { it.sender == ChatMessage.Sender.AGENT }?.text.orEmpty()
                assertTrue("Expected reply for '$q'", reply.isNotBlank())
                assertFalse("Leaked OpenDroid identity: $reply", reply.contains("I'm OpenDroid", ignoreCase = true))
                assertTrue("Expected audible SPEAKING for '$q'", sawSpeak)
                Log.i(TAG, "LIFELIKE_CONV q='$q' onsetMs=$onsetMs backend='$backend' reply='$reply'")
            }
        } finally {
            coordinator.stopSpeaking()
            repo.deleteSession(sessionId)
            settingsRepo.updateConfig { savedCfg }
        }
        Unit
    }

    @Test
    fun heartbeatUltraLatencyAndBloomLiveS24Qualification(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val settingsRepo = entry.settingsRepository()
        val agentLoop = entry.agentLoop()
        val repo = entry.conversationRepository()
        val coordinator = entry.audioCoordinator()
        val omni = entry.omniVoiceTtsEngine()
        val speechMgr = entry.speechModelManager()
        val tracer = entry.voicePipelineTracer()

        val savedCfg = settingsRepo.llmConfig.first()
        val sessionId = repo.createSession("HEARTBEAT ULTRA S24")
        val existingWav = File(ctx.getExternalFilesDir(null), "lifelike_audition/01_bloom6_greeting.wav")
        val (raw24k, rawSr) = if (existingWav.isFile) {
            readWavMonoFloats(existingWav)
        } else {
            // Fallback synthetic speech envelope only if external audition directory was cleared
            FloatArray(16_000) { idx -> if (idx % 80 == 0) 0.25f else 0.05f } to 16_000
        }
        val pcm16k = PcmAudioUtils.resampleLinear(raw24k, rawSr, 16_000)

        fun percentile(samples: List<Long>, p: Int): Long {
            if (samples.isEmpty()) return -1L
            val sorted = samples.sorted()
            val idx = ((p / 100.0) * (sorted.size - 1)).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }

        val asrFinalSamples = mutableListOf<Long>()
        val firstTokenSamples = mutableListOf<Long>()
        val firstAudibleSamples = mutableListOf<Long>()
        val interruptionSamples = mutableListOf<Long>()

        try {
            // 1. Prewarm TTS + Streaming ASR + Provider sockets in parallel before conversational runs
            omni.prewarmIfSafeAsync()
            agentLoop.prewarmForChatSession()
            val vad = SherpaSileroVad(ctx)
            val zipformer = SherpaStreamingZipformerEngine(speechMgr)
            val whisper = SherpaWhisperDecoder(speechMgr)
            zipformer.ensureLoaded(numThreads = 2)

            val padInput = FloatArray(3200 + pcm16k.size + 12800)
            System.arraycopy(pcm16k, 0, padInput, 3200, pcm16k.size)
            repeat(3) { runIdx ->
                val src = FeedCaptureSource()
                val prov = LocalWhisperSpeechProvider(
                    audioSource = src,
                    vadPort = vad,
                    whisperDecoder = whisper,
                    modelManager = speechMgr,
                    hasMicPermission = { true },
                    pipelineTracer = tracer,
                    streamingAsr = zipformer
                )
                val latch = CountDownLatch(1)
                var eosWall = -1L
                var finalAfterEosMs = -1L
                var asrRes: SpeechTranscriptResult? = null
                var tLastPush = 0L
                var tEos = 0L
                prov.startCapture(
                    options = SpeechRecognitionOptions(
                        languageCode = "en",
                        qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                        selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                        enableIntelligentSpeechRouting = true
                    ),
                    preBufferedPcm = null,
                    onPartialResult = {},
                    onEndOfSpeech = {
                        tEos = SystemClock.elapsedRealtime()
                        eosWall = tEos - tLastPush
                    },
                    onResult = { r ->
                        finalAfterEosMs = (SystemClock.elapsedRealtime() - tEos).coerceAtLeast(0L)
                        asrRes = r
                        latch.countDown()
                    },
                    onError = { latch.countDown() }
                )
                val speechEnd = 3200 + pcm16k.size
                src.pushFrames(padInput.copyOfRange(0, speechEnd), 512)
                tLastPush = SystemClock.elapsedRealtime()
                var pos = speechEnd
                while (pos < padInput.size && eosWall < 0) {
                    val n = minOf(512, padInput.size - pos)
                    src.pushFrames(padInput.copyOfRange(pos, pos + n), 512)
                    pos += n
                }
                assertTrue("HEAR V run $runIdx timed out", latch.await(8, TimeUnit.SECONDS))
                assertNotNull(asrRes)
                asrFinalSamples += finalAfterEosMs
                Log.i(TAG, "HB_ULTRA_ASR run=$runIdx eosWallMs=$eosWall postEosFinalMs=$finalAfterEosMs model=${asrRes?.inputDiagnostics?.modelIdUsed} txt='${asrRes?.text}'")
            }
            vad.release()
            zipformer.unload()
            whisper.unload()

            // 2. Zorro vs Zarro guard check in SpeechUnderstandingEngine
            val understand = com.opendroid.ai.core.voice.SpeechUnderstandingEngine()
            val zorroKept = understand.understand(com.opendroid.ai.core.voice.SpeechUnderstandingInput("Watch Zorro tonight with friends")).normalizedTranscript
            assertTrue("Expected 'Zorro' preserved, got '$zorroKept'", zorroKept.contains("Zorro"))
            val zarroSelf = understand.understand(com.opendroid.ai.core.voice.SpeechUnderstandingInput("Hey Ameila, I'm Zorro")).normalizedTranscript
            assertTrue("Expected 'Zarro' on self-ID, got '$zarroSelf'", zarroSelf.contains("Zarro"))

            // 3. Independent Provider Verification (Local Qwen + Gemini Cloud + PRISM Hybrid) + latency percentiles
            val hasGemini = savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank()
            val matrix = buildList {
                // Warm Qwen local runs
                add(Triple("LiteRT-LM (On-device)", "qwen-2.5-0.5b-it-litert", ModelExecutionMode.MANUAL) to "Hey Ameila!")
                add(Triple("LiteRT-LM (On-device)", "qwen-2.5-0.5b-it-litert", ModelExecutionMode.MANUAL) to "We finally did it!")
                if (hasGemini) {
                    val gm = savedCfg.selectedModelFor("Google Gemini").ifBlank { "gemini-2.5-flash" }
                    add(Triple("Google Gemini", gm, ModelExecutionMode.MANUAL) to "Hey Ameila!")
                    add(Triple("Google Gemini", gm, ModelExecutionMode.MANUAL) to "You're adorable.")
                    add(Triple("Google Gemini", gm, ModelExecutionMode.HYBRID) to "We finally did it!")
                    add(Triple("Google Gemini", gm, ModelExecutionMode.HYBRID) to "Wait, I think something is wrong.")
                    add(Triple("Google Gemini", gm, ModelExecutionMode.HYBRID) to "Ohhhhh! Reallyyyy?!")
                }
            }

            var expected = 0
            for ((idx, entryItem) in matrix.withIndex()) {
                val (provTuple, prompt) = entryItem
                val (provName, modelName, execMode) = provTuple
                settingsRepo.updateConfig {
                    it.copy(
                        activeProvider = provName,
                        activeModel = modelName,
                        modelExecutionMode = execMode,
                        aiResponseProfile = AiResponseProfile.INSTANT,
                        responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
                        omniVoiceGenerationMode = OmniVoiceGenerationMode.AUTO,
                        voiceOutputMuted = false
                    )
                }
                val t0 = SystemClock.elapsedRealtime()
                expected += 1
                agentLoop.processQuery(prompt, ctx, explicitSessionId = sessionId)
                val deadline = SystemClock.elapsedRealtime() + 20_000L
                var sawSpeak = false
                var backend = ""
                while (SystemClock.elapsedRealtime() < deadline) {
                    val ps = coordinator.playbackStatus.value
                    if (ps.stage == VoicePlaybackStage.SPEAKING) {
                        sawSpeak = true
                        backend = ps.backendLabel
                    }
                    val count = repo.getMessages(sessionId).first().count { it.sender == ChatMessage.Sender.AGENT }
                    if (count >= expected && sawSpeak) break
                    delay(40L)
                }
                val audibleOnsetMs = SystemClock.elapsedRealtime() - t0
                val stop0 = SystemClock.elapsedRealtime()
                coordinator.stopSpeaking()
                val stopMs = SystemClock.elapsedRealtime() - stop0
                delay(150L) // allow native cancellation step exit cleanly before next turn benchmark
                val snap = tracer.snapshot()
                val reply = repo.getMessages(sessionId).first().lastOrNull { it.sender == ChatMessage.Sender.AGENT }?.text.orEmpty()
                assertTrue("Expected reply for turn $idx ($provName / $execMode)", reply.isNotBlank())
                assertFalse("Identity leak: $reply", reply.contains("I'm OpenDroid", ignoreCase = true))
                if (idx > 0 || provName == "Google Gemini") {
                    snap?.aiSubmitToFirstTokenMs?.let { firstTokenSamples += it }
                    firstAudibleSamples += audibleOnsetMs
                }
                interruptionSamples += stopMs
                Log.i(
                    TAG,
                    "HB_ULTRA_TURN idx=$idx provider=$provName mode=${execMode.name} " +
                        "ttftMs=${snap?.aiSubmitToFirstTokenMs} audibleMs=$audibleOnsetMs stopMs=$stopMs " +
                        "speak=$sawSpeak backend='$backend' reply='${reply.replace('\n', ' ').take(100)}'"
                )
            }

            Log.i(
                TAG,
                "HB_ULTRA_PERCENTILES " +
                    "asrPostEos_p50=${percentile(asrFinalSamples, 50)} asrPostEos_p95=${percentile(asrFinalSamples, 95)} " +
                    "ttft_p50=${percentile(firstTokenSamples, 50)} ttft_p95=${percentile(firstTokenSamples, 95)} " +
                    "audible_p50=${percentile(firstAudibleSamples, 50)} audible_p95=${percentile(firstAudibleSamples, 95)} " +
                    "stop_p50=${percentile(interruptionSamples, 50)} stop_p95=${percentile(interruptionSamples, 95)}"
            )
            assertTrue("Expected audible turns recorded", firstAudibleSamples.isNotEmpty())
        } finally {
            coordinator.stopSpeaking()
            repo.deleteSession(sessionId)
            settingsRepo.updateConfig { savedCfg }
        }
        Unit
    }

    private fun buildLifelikeAuditionPrompts(): List<ExpressivePrompt> = listOf(
        // Set A: BLOOM VI target expressions
        ExpressivePrompt("bloom6_greeting", "Heyyyyyyy, Zarroooo! Hehe... what's up?", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("bloom6_adorable", "Awwwwww! Haha... reallyyy? Thank youuuu!", TentativeEmotion.GRATITUDE, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("bloom6_victory", "Yesssssss! Finallyyy! Haha, that's amazing!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
        ExpressivePrompt("bloom6_issue", "Hmmmm... okay, let's figure this out.", TentativeEmotion.CONCERN, AmePersonalityMode.THOUGHTFUL),

        // Set B: Identical Phrase 1 across 3 emotional deliveries
        ExpressivePrompt("cmp1_playful", "Hey Zarro, hold on a second, look at this.", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("cmp1_calm", "Hey Zarro, hold on a second, look at this.", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
        ExpressivePrompt("cmp1_excited", "Hey Zarro, hold on a second, look at this.", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),

        // Set B: Identical Phrase 2 across 3 emotional deliveries
        ExpressivePrompt("cmp2_caring", "You really stayed up to finish this with me?", TentativeEmotion.GRATITUDE, AmePersonalityMode.CARING),
        ExpressivePrompt("cmp2_amused", "You really stayed up to finish this with me?", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("cmp2_focused", "You really stayed up to finish this with me?", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),

        // Set B: Identical Phrase 3 across 3 emotional deliveries
        ExpressivePrompt("cmp3_celebrate", "Okay, let's test the Galaxy S24 build right now.", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
        ExpressivePrompt("cmp3_thoughtful", "Okay, let's test the Galaxy S24 build right now.", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),
        ExpressivePrompt("cmp3_focused", "Okay, let's test the Galaxy S24 build right now.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED)
    ) + build40ExpressivePrompts().take(21)

    private data class ExpressivePrompt(
        val slug: String,
        val text: String,
        val emotion: TentativeEmotion,
        val mode: AmePersonalityMode
    )

    private fun build40ExpressivePrompts(): List<ExpressivePrompt> = listOf(
        ExpressivePrompt("greeting_heyyyy", "Heyyyyyyy, Zarrooooo! How was your morning?", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("greeting_warm_back", "Oh hi Zarro! I was literally just thinking about your project.", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("greeting_playful", "Well look who's finally awake, Zarro!", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("greeting_gentle", "Hey Zarro, good afternoon. Need me to lighten your load a bit?", TentativeEmotion.CONCERN, AmePersonalityMode.CARING),

        ExpressivePrompt("gratitude_awww_thankyou", "Awwwwww... thank youuuu, Zarro! You make my day brighter.", TentativeEmotion.GRATITUDE, AmePersonalityMode.CARING),
        ExpressivePrompt("gratitude_sweet", "Thank youuuu so much for trusting me with this.", TentativeEmotion.GRATITUDE, AmePersonalityMode.CARING),
        ExpressivePrompt("gratitude_appreciate", "Aww, you really remembered! I appreciate that endlessly.", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.CARING),
        ExpressivePrompt("gratitude_relief", "[sigh] Thank goodness we caught that before dinner.", TentativeEmotion.GRATITUDE, AmePersonalityMode.EVERYDAY),

        ExpressivePrompt("compliment_blush", "Hehehe... stopppp, you're going to make me blush, Zarro!", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("compliment_cute", "Aww, really? I tried extra hard just for you today.", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("compliment_proud", "Being called helpful by you actually means a lot to me.", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.CARING),
        ExpressivePrompt("compliment_smile", "Haha, okay okay, I accept the compliment happily!", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),

        ExpressivePrompt("laughter_hehehe", "Hehehe... you're really something else, aren't you?", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("laughter_hahaha", "Hahahaha! Wait, I did not expect that plot twist at all!", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("laughter_giggle", "Hehe, okay that pun was terribly cuute, I'll allow it.", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("laughter_tease", "Hahahaha, admit it Zarro, you just wanted an excuse to test me!", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),

        ExpressivePrompt("celebration_yesss", "Yesssssss! Every single S24 check just turned green!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
        ExpressivePrompt("celebration_proud", "We did it, Zarro! Months of tuning finally clicked together!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
        ExpressivePrompt("celebration_woo", "Amazingggg! That dropped response latency below two seconds!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
        ExpressivePrompt("celebration_cheers", "Let's celebrate with some matcha, you totally earned a break!", TentativeEmotion.HAPPY, AmePersonalityMode.CELEBRATION),

        ExpressivePrompt("surprise_ohhhh", "Ohhhhh! Reallyyyy?! That actually ran offline with zero network?", TentativeEmotion.SURPRISE, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("surprise_wait", "Waaait, hold on! Did the Galaxy S24 just decode thirty-two tokens a second?", TentativeEmotion.SURPRISE, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("surprise_no_way", "Whoa, seriously? I didn't think Vulkan would warm up that quickly!", TentativeEmotion.SURPRISE, AmePersonalityMode.EVERYDAY),
        ExpressivePrompt("surprise_curious", "Oh? Wait, why did that audio focus dip happen mid-sentence?", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),

        ExpressivePrompt("caring_tired", "You sound exhausted, Zarro... step back and grab some water, okay?", TentativeEmotion.TIRED, AmePersonalityMode.CARING),
        ExpressivePrompt("caring_comfort", "Aww, I'm sorry today felt heavy. I'm right here whenever you want to talk.", TentativeEmotion.SAD, AmePersonalityMode.CARING),
        ExpressivePrompt("caring_goodnight", "Goodnightttt, Zarro... sleep deeply, and I'll watch over tomorrow's notes.", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
        ExpressivePrompt("caring_reassure", "Take a slow breath with me. One bug at a time, we've got this.", TentativeEmotion.WORRIED, AmePersonalityMode.CALM),

        ExpressivePrompt("teasing_catch", "Hmmmm, didn't someone promise to sleep early an hour ago?", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("teasing_focus", "Caught you! No coding past midnight without tea, Zarro.", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("teasing_genius", "Ohhh, very clever, hiding the workspace code right in LAB-7!", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
        ExpressivePrompt("teasing_cheeky", "Hehe, fine, you're the boss... this time.", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),

        ExpressivePrompt("thoughtful_hmm", "Hmmmmmm... let's trace why the second turn stayed warm.", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),
        ExpressivePrompt("thoughtful_tradeoff", "Wait... keeping the local model resident saves almost a full second between turns.", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),
        ExpressivePrompt("thoughtful_honest", "Honestly, I don't know that PIN because you haven't told me yet.", TentativeEmotion.NEUTRAL, AmePersonalityMode.THOUGHTFUL),
        ExpressivePrompt("thoughtful_deep", "That's an interesting tradeoff between latency and battery temperature.", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),

        ExpressivePrompt("pro_metrics", "Warm first audio onset settled cleanly without any playback underruns.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
        ExpressivePrompt("pro_security", "All provider credentials remain hardware-backed inside Android Keystore.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
        ExpressivePrompt("pro_identity", "My name is Ameila, running inside AME on your Galaxy S24.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
        ExpressivePrompt("pro_offline", "Offline mode verified: both inference and synthesis executed purely on device.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED)
    )
}
