package com.opendroid.ai.core.voice

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Post-optimization Galaxy S24 hardware verification for Operation WHITE II:
 * exercises production [SherpaKokoroTtsEngine] decoupled producer-consumer streaming,
 * [SherpaSileroVad] FAST/BALANCED endpointing, and [SherpaWhisperDecoder] 4-thread inference.
 */
@RunWith(AndroidJUnit4::class)
class OperationWhite2BenchmarkInstrumentedTest {

    private var kokoro: SherpaKokoroTtsEngine? = null
    private var vad: SherpaSileroVad? = null
    private var decoder: SherpaWhisperDecoder? = null

    @After
    fun tearDown() {
        kokoro?.unload()
        kokoro = null
        vad?.release()
        vad = null
        decoder?.unload()
        decoder = null
    }

    @Test
    fun verifyUpgradedKokoroProducerConsumerPipelineOnS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tracer = VoicePipelineTracer()
        val manager = VoiceModelManager(context)
        val avail = manager.validateInstalled()
        assertTrue("Kokoro model must be staged: $avail", avail is VoiceModelAvailability.Installed)

        val engine = SherpaKokoroTtsEngine(manager, idleUnloadMs = 90_000L, pipelineTracer = tracer)
        kokoro = engine

        // Turn 1: Cold load + clause-streamed reply (two clauses overlapped via producer-consumer queue)
        tracer.beginTurn(fromWake = false)
        tracer.markAiRequestSubmitted()
        tracer.markFirstAiToken()
        tracer.markFirstSpeakableClause()

        val coldDone = CountDownLatch(1)
        var coldNatural = false
        val tCold0 = SystemClock.elapsedRealtimeNanos()
        var coldPlayStartNs = 0L
        val session1 = engine.openStreamingSession(
            speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
            speed = KokoroModelSpec.DEFAULT_SPEED,
            onPlaybackStarted = { coldPlayStartNs = SystemClock.elapsedRealtimeNanos() }
        ) { natural ->
            coldNatural = natural
            coldDone.countDown()
        }
        requireNotNull(session1)
        session1.enqueueClause("Got it, Zarro.")
        session1.enqueueClause("I checked your calendar and you are free after six.")
        session1.finish()
        assertTrue("Cold Kokoro session timed out", coldDone.await(45, TimeUnit.SECONDS))
        assertTrue("Expected natural completion on cold streaming session", coldNatural)
        val coldTotalMs = (SystemClock.elapsedRealtimeNanos() - tCold0) / 1_000_000L
        val coldPlayMs = if (coldPlayStartNs > 0L) (coldPlayStartNs - tCold0) / 1_000_000L else -1L
        val coldUnderruns = engine.lastUnderrunCount
        val coldSnap = tracer.snapshot()

        // Turn 2: Warm residency turn (0ms reload overhead, decoupled playback)
        tracer.beginTurn(fromWake = false)
        tracer.markAiRequestSubmitted()
        tracer.markFirstAiToken()
        tracer.markFirstSpeakableClause()

        val warmDone = CountDownLatch(1)
        var warmNatural = false
        val tWarm0 = SystemClock.elapsedRealtimeNanos()
        var warmPlayStartNs = 0L
        val session2 = engine.openStreamingSession(
            speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
            speed = KokoroModelSpec.DEFAULT_SPEED,
            onPlaybackStarted = { warmPlayStartNs = SystemClock.elapsedRealtimeNanos() }
        ) { natural ->
            warmNatural = natural
            warmDone.countDown()
        }
        requireNotNull(session2)
        session2.enqueueClause("Sure thing, setting it for eight.")
        session2.enqueueClause("Let me know if you need anything else.")
        session2.finish()
        assertTrue("Warm Kokoro session timed out", warmDone.await(45, TimeUnit.SECONDS))
        assertTrue("Expected natural completion on warm streaming session", warmNatural)
        val warmTotalMs = (SystemClock.elapsedRealtimeNanos() - tWarm0) / 1_000_000L
        val warmPlayMs = if (warmPlayStartNs > 0L) (warmPlayStartNs - tWarm0) / 1_000_000L else -1L
        val warmUnderruns = engine.lastUnderrunCount
        val warmSnap = tracer.snapshot()

        Log.i(
            TAG,
            String.format(
                Locale.US,
                "FLOW_S24_VERIFY threads=%d loadMs=%d cold[firstAudio=%dms,playStart=%dms,total=%dms,underruns=%d] " +
                    "warm[firstAudio=%dms,playStart=%dms,total=%dms,underruns=%d] pssKb=%d",
                SherpaKokoroTtsEngine.optimalThreadCount(),
                engine.lastLoadDurationMs,
                coldSnap?.clauseToFirstAudioMs ?: -1L,
                coldPlayMs,
                coldTotalMs,
                coldUnderruns,
                warmSnap?.clauseToFirstAudioMs ?: -1L,
                warmPlayMs,
                warmTotalMs,
                warmUnderruns,
                Debug.getPss()
            )
        )
        assertTrue("Warm playback should start faster than cold ($warmPlayMs vs $coldPlayMs)", warmPlayMs < coldPlayMs)
    }

    @Test
    fun verifyUpgradedVadEndpointAndWhisper4ThreadsOnS24() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val testAssets = instrumentation.context.assets

        // Verify BALANCED endpointing triggers cleanly with only 650ms trailing silence (down from 1200ms)
        val silero = SherpaSileroVad(targetContext)
        vad = silero
        silero.configure(
            minSilenceDurationSec = SpeechRecognitionQualityProfile.BALANCED.endpointSilenceSeconds,
            speechThreshold = SherpaSileroVad.DEFAULT_SPEECH_THRESHOLD
        )
        assertTrue(silero.initialize().isSuccess)

        val enPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes())
        val padded650Ms = enPcm + FloatArray((16000 * 0.65f).toInt())
        var offset = 0
        val tVad0 = SystemClock.elapsedRealtimeNanos()
        while (offset + BundledVadSpec.WINDOW_SIZE_SAMPLES <= padded650Ms.size) {
            silero.acceptWaveform(padded650Ms.copyOfRange(offset, offset + BundledVadSpec.WINDOW_SIZE_SAMPLES))
            offset += BundledVadSpec.WINDOW_SIZE_SAMPLES
        }
        val emittedBeforeFlush = silero.hasSegment()
        val vadMs = (SystemClock.elapsedRealtimeNanos() - tVad0) / 1_000_000L
        assertTrue("Expected BALANCED (0.55s) Silero VAD to emit segment within 0.65s trailing silence", emittedBeforeFlush)

        // Verify 4-thread Whisper Base INT8 cold + warm decode with 160ms padding & max_tokens=32
        val manager = SpeechModelManager(targetContext)
        val whisper = SherpaWhisperDecoder(manager)
        decoder = whisper
        assertTrue(whisper.ensureLoaded(SpeechModelId.WHISPER_BASE_INT8, "", 4).isSuccess)
        val coldLoadMs = whisper.lastLoadDurationMs

        val cases = listOf(
            "asr_eval/en_02.wav",
            "asr_eval/ta_01.wav",
            "asr_eval/hi_01.wav",
            "asr_eval/tl_01.wav",
            "asr_eval/mix_en_hi.wav"
        )
        val outputs = cases.joinToString(" | ") { path ->
            val pcm = readWav16k(testAssets.open(path).readBytes())
            val res = whisper.decode(pcm, "").getOrThrow()
            val norm = PersonalVocabularyPostProcessor.apply(res.text, listOf("Ame", "Zarro"), stripLeadingWakePrefix = false)
            "$path[det=${res.detectedLanguage},infMs=${res.inferenceMs}]=$norm"
        }

        // Warm ensureLoaded check should be ~0ms
        val tWarm0 = SystemClock.elapsedRealtimeNanos()
        assertTrue(whisper.ensureLoaded(SpeechModelId.WHISPER_BASE_INT8, "", 4).isSuccess)
        val warmReuseMs = (SystemClock.elapsedRealtimeNanos() - tWarm0) / 1_000_000L

        Log.i(
            TAG,
            "HEAR_S24_VERIFY vadMs=$vadMs emittedBeforeFlush=$emittedBeforeFlush whisperLoadMs=$coldLoadMs " +
                "whisperWarmReuseMs=$warmReuseMs pssKb=${Debug.getPss()} :: $outputs"
        )
    }

    private fun readWav16k(bytes: ByteArray): FloatArray {
        val headerSize = 44
        if (bytes.size <= headerSize) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize).order(ByteOrder.LITTLE_ENDIAN)
        val count = (bytes.size - headerSize) / 2
        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = bb.short / 32768.0f
        }
        return out
    }

    private companion object {
        const val TAG = "WHITE2_BENCH"
    }
}
