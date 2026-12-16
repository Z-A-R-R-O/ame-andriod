package com.opendroid.ai.core.voice

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.opendroid.ai.core.llm.SseStreamHelper
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hardware S24 qualification benchmark for Operation FLASH x FLOW:
 * 1) Kokoro af_heart thread/runtime sweep on Galaxy S24 (threads = 2, 4, 6; cpu vs xnnpack).
 * 2) 30-turn end-to-end offline ASR + HTTP SSE AI + streaming neural TTS + AudioTrack benchmark
 *    reporting median and p95 latencies, playback underruns, thermal temp, and PSS memory.
 */
@RunWith(AndroidJUnit4::class)
class FlashFlowQualificationInstrumentedTest {

    @Test
    fun benchmarkKokoroAfHeartThreadingAndProvidersOnS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val voiceMgr = VoiceModelManager(context)
        val avail = voiceMgr.validateInstalled()
        assertTrue("Expected Kokoro installed on S24", avail is VoiceModelAvailability.Installed)
        val dir = (avail as VoiceModelAvailability.Installed).modelDir
        val lex = voiceMgr.resolveLexiconPaths(dir)
        val prompt = "Hi Zarro, I am Ame. Ready when you are, let us make today effortless."

        val candidates = listOf(
            2 to "cpu",
            4 to "cpu",
            6 to "cpu",
            4 to "xnnpack",
            6 to "xnnpack"
        )
        var bestRtf = Float.MAX_VALUE
        for ((threads, provider) in candidates) {
            val tLoad0 = SystemClock.elapsedRealtimeNanos()
            val tts = runCatching {
                OfflineTts(
                    assetManager = null,
                    config = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            kokoro = OfflineTtsKokoroModelConfig(
                                model = File(dir, "model.int8.onnx").absolutePath,
                                voices = File(dir, "voices.bin").absolutePath,
                                tokens = File(dir, "tokens.txt").absolutePath,
                                dataDir = File(dir, "espeak-ng-data").absolutePath,
                                lexicon = lex,
                                lang = "en",
                                dictDir = "",
                                lengthScale = 1.0f
                            ),
                            numThreads = threads,
                            debug = false,
                            provider = provider
                        ),
                        maxNumSentences = 1,
                        silenceScale = SherpaKokoroTtsEngine.DEFAULT_SILENCE_SCALE
                    )
                )
            }.getOrNull()
            if (tts == null) {
                Log.i(TAG, "KOKORO_SWEEP threads=$threads provider=$provider UNSUPPORTED")
                continue
            }
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad0) / 1_000_000L
            val sr = tts.sampleRate().coerceAtLeast(24000)
            tts.generateWithConfig("Ready.", GenerationConfig(silenceScale = 0.08f, speed = 0.96f, sid = 3))
            var firstNs = -1L
            val t0 = SystemClock.elapsedRealtimeNanos()
            val gen = tts.generateWithConfigAndCallback(
                prompt,
                GenerationConfig(silenceScale = 0.08f, speed = 0.96f, sid = 3)
            ) { chunk ->
                if (firstNs < 0L && chunk.isNotEmpty()) firstNs = SystemClock.elapsedRealtimeNanos()
                1
            }
            val t1 = SystemClock.elapsedRealtimeNanos()
            tts.release()

            val synthMs = (t1 - t0) / 1_000_000L
            val firstMs = if (firstNs > 0L) (firstNs - t0) / 1_000_000L else synthMs
            val durMs = (gen.samples.size * 1000L / sr).coerceAtLeast(1L)
            val rtf = synthMs.toFloat() / durMs.toFloat()
            if (rtf < bestRtf) bestRtf = rtf
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "KOKORO_SWEEP threads=%d provider=%s loadMs=%d firstMs=%d synthMs=%d durMs=%d rtf=%.3f pssKb=%d",
                    threads, provider, loadMs, firstMs, synthMs, durMs, rtf, Debug.getPss()
                )
            )
        }
        assertTrue("Expected valid Kokoro synthesis measurement", bestRtf < 10f)
    }

    @Test
    fun benchmarkThirtyTurnFlashFlowPipelineOnS24() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testAssets = instrumentation.context.assets

        val speechMgr = SpeechModelManager(context).apply { refreshAvailability() }
        val voiceMgr = VoiceModelManager(context).apply { refreshAvailability() }
        assertTrue(speechMgr.validateInstalledModel(SpeechModelId.ZIPFORMER_STREAMING_EN) is SpeechModelAvailability.Installed)
        assertTrue(speechMgr.validateInstalledModel(SpeechModelId.OMNILINGUAL_300M_INT8) is SpeechModelAvailability.Installed)
        assertTrue(voiceMgr.validateKittenInstalled() is VoiceModelAvailability.Installed)
        assertTrue(voiceMgr.validateInstalled() is VoiceModelAvailability.Installed)

        val enPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes())
        val hiPcm = readWav16k(testAssets.open("asr_eval/hi_01.wav").readBytes())
        val taPcm = readWav16k(testAssets.open("asr_eval/ta_01.wav").readBytes())
        val tlPcm = readWav16k(testAssets.open("asr_eval/tl_01.wav").readBytes())

        val denoiser = SherpaOnlineSpeechDenoiser(context).also { assertTrue(it.prepare().isSuccess) }
        val zipformer = SherpaStreamingZipformerEngine(speechMgr).also { assertTrue(it.ensureLoaded(2).isSuccess) }
        val omnilingual = SherpaWhisperDecoder(speechMgr, idleUnloadMs = 0L).also { assertTrue(it.ensureLoaded(SpeechModelId.OMNILINGUAL_300M_INT8, "", 4).isSuccess) }
        val tracer = VoicePipelineTracer()
        val ttsEngine = SherpaKokoroTtsEngine(voiceMgr, pipelineTracer = tracer)

        assertTrue(ttsEngine.ensureLoaded(TtsModelArchitecture.KITTEN_V0_8).isSuccess)

        // Lightweight loopback SSE server exercising real OkHttp + SseStreamHelper without unit-test deps.
        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverExec = Executors.newSingleThreadExecutor()
        val turnSeq = AtomicInteger(0)
        serverExec.execute {
            while (!serverSocket.isClosed) {
                val sock = runCatching { serverSocket.accept() }.getOrNull() ?: break
                runCatching {
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val tIdx = turnSeq.incrementAndGet()
                    val body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Got it Zarro, \"}]}}]}\n\n" +
                        "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"checking turn $tIdx right away.\"}]}}]}\n\n"
                    val payload = body.toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().apply {
                        write(hdr.toByteArray(Charsets.US_ASCII))
                        write(payload)
                        flush()
                    }
                    sock.close()
                }
            }
        }
        val localUrl = "http://127.0.0.1:${serverSocket.localPort}/stream"
        val okHttp = OkHttpClient()
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        val asrMsList = mutableListOf<Long>()
        val aiFirstTokMsList = mutableListOf<Long>()
        val aiFirstClauseMsList = mutableListOf<Long>()
        val ttsFirstAudioMsList = mutableListOf<Long>()
        val endpointToAudioMsList = mutableListOf<Long>()
        var totalUnderruns = 0
        var accurateAsrCount = 0
        val tempStartC = readBatteryTempC(context)

        try {
            val totalTurns = 30
            for (turn in 1..totalTurns) {
                val (pcm, lang, expectedSubstr) = when (turn % 5) {
                    0 -> Triple(tlPcm, "tl", "mag-aral")
                    4 -> Triple(hiPcm, "hi", "पढ़ने")
                    3 -> Triple(taPcm, "ta", "நினை")
                    else -> Triple(enPcm, "en", "calendar")
                }
                val profile = if (turn <= 20) KokoroVoiceProfile.AME_KITTEN_SPARK else KokoroVoiceProfile.AME_WHITE
                if (turn == 1 || turn == 21) {
                    // Warm up target TTS engine cleanly before turn timer (mirrors coordinator warmUp() on mic activation)
                    val targetArch = if (turn <= 20) TtsModelArchitecture.KITTEN_V0_8 else TtsModelArchitecture.KOKORO_82M
                    assertTrue(ttsEngine.ensureLoaded(targetArch).isSuccess)
                }

                val turnId = tracer.beginTurn(fromWake = false)
                tracer.markMicActivated(turnId)
                tracer.markFirstSpeechSample(turnId)
                tracer.markSpeechEndpoint(turnId)

                val tAsr0 = SystemClock.elapsedRealtimeNanos()
                denoiser.reset()
                val denoised = denoiser.processFrame(pcm) + denoiser.flush()
                val transcript = if (lang == "en") {
                    assertTrue(zipformer.ensureLoaded(2).isSuccess)
                    check(zipformer.startStream())
                    zipformer.acceptAudio(denoised)
                    PersonalVocabularyPostProcessor.formatStreamingTranscript(
                        zipformer.finishStream(), listOf("Ame", "Zarro")
                    )
                } else {
                    assertTrue(omnilingual.ensureLoaded(SpeechModelId.OMNILINGUAL_300M_INT8, lang, 4).isSuccess)
                    omnilingual.decode(denoised, lang).getOrThrow().text
                }
                val asrMs = (SystemClock.elapsedRealtimeNanos() - tAsr0) / 1_000_000L
                tracer.markFinalTranscript(turnId)
                if (transcript.contains(expectedSubstr, ignoreCase = true) ||
                    (lang == "ta" && transcript.contains("மனி"))
                ) {
                    accurateAsrCount += 1
                }

                val segmenter = SpokenClauseSegmenter()
                val session = ttsEngine.openStreamingSessionForProfile(
                    profile = profile,
                    speed = KokoroModelSpec.DEFAULT_SPEED,
                    onCompleted = {}
                )!!
                tracer.markAiRequestSubmitted(turnId)
                runBlocking {
                    val req = Request.Builder()
                        .url(localUrl)
                        .post("{}".toRequestBody(jsonMediaType))
                        .build()
                    SseStreamHelper.streamSseOrJsonFallback(
                        client = okHttp,
                        httpRequest = req,
                        onHttpError = { IllegalStateException("sse") },
                        extractSseDelta = SseStreamHelper::extractGeminiSseDelta,
                        extractFallbackJson = { "" },
                        emptyErrorMessage = "empty"
                    ).collect { chunk ->
                        tracer.markFirstAiToken()
                        for (clause in segmenter.appendDelta(chunk)) {
                            tracer.markFirstSpeakableClause()
                            session.enqueueClause(clause)
                        }
                    }
                    for (clause in segmenter.flush()) {
                        tracer.markFirstSpeakableClause()
                        session.enqueueClause(clause)
                    }
                    session.finish()
                    session.awaitCompletion(60_000L)
                }

                val snap = tracer.snapshot()!!
                asrMsList += asrMs
                aiFirstTokMsList += (snap.aiSubmitToFirstTokenMs ?: 0L)
                aiFirstClauseMsList += (snap.aiSubmitToFirstClauseMs ?: 0L)
                ttsFirstAudioMsList += (snap.clauseToFirstAudioMs ?: 0L)
                endpointToAudioMsList += (snap.endOfSpeechToPlaybackStartMs ?: 0L)
                totalUnderruns += snap.underrunCount
            }

            // Also measure 10 realistic live-streaming EN turns (32ms chunks denoised + Zipformer-decoded AS user speaks before endpoint)
            omnilingual.unload()
            assertTrue(ttsEngine.ensureLoaded(TtsModelArchitecture.KITTEN_V0_8).isSuccess)
            val enEndpointToPlayMs = mutableListOf<Long>()
            val enEndpointAsrMs = mutableListOf<Long>()
            val chunkSamples = 512 // 32ms frame @ 16kHz matching LiveMicSource
            for (i in 1..10) {
                val tid = tracer.beginTurn(fromWake = false)
                tracer.markMicActivated(tid)
                tracer.markFirstSpeechSample(tid)
                denoiser.reset()
                check(zipformer.startStream())
                var off = 0
                while (off < enPcm.size) {
                    val end = minOf(off + chunkSamples, enPcm.size)
                    val cleaned = denoiser.processFrame(enPcm.copyOfRange(off, end))
                    if (cleaned.isNotEmpty()) zipformer.acceptAudio(cleaned)
                    off = end
                }

                // Speech endpoint reached -> flush denoiser + finish streaming Zipformer -> FLASH -> Kitten
                tracer.markSpeechEndpoint(tid)
                val tEnd0 = SystemClock.elapsedRealtimeNanos()
                val tailCleaned = denoiser.flush()
                if (tailCleaned.isNotEmpty()) zipformer.acceptAudio(tailCleaned)
                val finalEn = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                    zipformer.finishStream(), listOf("Ame", "Zarro")
                )
                val epAsrMs = (SystemClock.elapsedRealtimeNanos() - tEnd0) / 1_000_000L
                tracer.markFinalTranscript(tid)
                assertTrue("Expected non-empty live streamed EN text: $finalEn", finalEn.contains("calendar", ignoreCase = true))

                val segmenter = SpokenClauseSegmenter()
                val session = ttsEngine.openStreamingSessionForProfile(
                    profile = KokoroVoiceProfile.AME_KITTEN_SPARK,
                    speed = KokoroModelSpec.DEFAULT_SPEED,
                    onCompleted = {}
                )!!
                tracer.markAiRequestSubmitted(tid)
                runBlocking {
                    val req = Request.Builder().url(localUrl).post("{}".toRequestBody(jsonMediaType)).build()
                    SseStreamHelper.streamSseOrJsonFallback(
                        client = okHttp, httpRequest = req, onHttpError = { IllegalStateException("sse") },
                        extractSseDelta = SseStreamHelper::extractGeminiSseDelta, extractFallbackJson = { "" }, emptyErrorMessage = "empty"
                    ).collect { chunk ->
                        tracer.markFirstAiToken()
                        for (c in segmenter.appendDelta(chunk)) { tracer.markFirstSpeakableClause(); session.enqueueClause(c) }
                    }
                    for (c in segmenter.flush()) { tracer.markFirstSpeakableClause(); session.enqueueClause(c) }
                    session.finish()
                    session.awaitCompletion(60_000L)
                }
                val s = tracer.snapshot()!!
                enEndpointAsrMs += epAsrMs
                enEndpointToPlayMs += (s.endOfSpeechToPlaybackStartMs ?: 0L)
            }

            val tempEndC = readBatteryTempC(context)
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "THIRTY_TURN_QUAL turns=30 accurateAsr=%d/30 " +
                        "asrMs[med=%d,p95=%d] ai1stTokMs[med=%d,p95=%d] ai1stClauseMs[med=%d,p95=%d] " +
                        "tts1stAudioMs[med=%d,p95=%d] endpointToPlayMs[med=%d,p95=%d] " +
                        "enStream10[epAsrMed=%d,epAsrP95=%d,e2pMed=%d,e2pP95=%d] " +
                        "underruns=%d pssKb=%d tempStartC=%.1f tempEndC=%.1f",
                    accurateAsrCount,
                    percentile(asrMsList, 50), percentile(asrMsList, 95),
                    percentile(aiFirstTokMsList, 50), percentile(aiFirstTokMsList, 95),
                    percentile(aiFirstClauseMsList, 50), percentile(aiFirstClauseMsList, 95),
                    percentile(ttsFirstAudioMsList, 50), percentile(ttsFirstAudioMsList, 95),
                    percentile(endpointToAudioMsList, 50), percentile(endpointToAudioMsList, 95),
                    percentile(enEndpointAsrMs, 50), percentile(enEndpointAsrMs, 95),
                    percentile(enEndpointToPlayMs, 50), percentile(enEndpointToPlayMs, 95),
                    totalUnderruns, Debug.getPss(), tempStartC, tempEndC
                )
            )
            assertTrue("Expected >= 25/30 accurate ASR hits, got $accurateAsrCount", accurateAsrCount >= 25)
        } finally {
            runCatching { serverSocket.close() }
            serverExec.shutdownNow()
            ttsEngine.unload()
            zipformer.unload()
            omnilingual.unload()
            denoiser.release()
        }
    }

    private fun percentile(values: List<Long>, p: Int): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val idx = ((p / 100.0) * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun readBatteryTempC(context: android.content.Context): Float {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return tenths / 10.0f
    }

    private fun readWav16k(bytes: ByteArray): FloatArray {
        val headerSize = 44
        if (bytes.size <= headerSize) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize).order(ByteOrder.LITTLE_ENDIAN)
        val count = (bytes.size - headerSize) / 2
        return FloatArray(count) { bb.short / 32768.0f }
    }

    private companion object {
        const val TAG = "FLASH_FLOW_QUAL"
    }
}
