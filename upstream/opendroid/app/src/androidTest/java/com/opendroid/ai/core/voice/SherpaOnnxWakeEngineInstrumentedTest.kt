package com.opendroid.ai.core.voice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Genuine on-device Sherpa-ONNX KWS inference instrumentation test executed offline on x86_64/arm64.
 */
@RunWith(AndroidJUnit4::class)
class SherpaOnnxWakeEngineInstrumentedTest {

    private var engine: SherpaOnnxWakeEngine? = null

    @After
    fun tearDown() {
        engine?.release()
        engine = null
    }

    @Test
    fun bundledModelChecksumsAreValidAndTokensCoverTargetPhonemes() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val result = WakeModelIntegrityValidator.validateFromAssets(targetContext.assets)
        assertTrue("Expected valid bundled KWS assets, got $result", result is ModelIntegrityResult.Valid)

        val validTokens = (result as ModelIntegrityResult.Valid).validTokens
        for (mode in WakePhraseMode.entries) {
            for (pron in listOf(WakePronunciation.AH_MEH, WakePronunciation.AH_MAY, WakePronunciation.AY_MEE)) {
                val lines = WakeKeywordCatalog.buildKeywordLines(
                    WakeEngineConfig(phraseMode = mode, pronunciation = pron)
                )
                val bad = WakeKeywordCatalog.validateKeywordTokens(lines, validTokens)
                assertTrue("Invalid tokens for $mode/$pron: $bad", bad.isEmpty())
            }
        }
    }

    @Test
    fun offlineSherpaOnnxDetectsHeyAmeAndRejectsHardNegativesWithoutNetwork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testAssets = instrumentation.context.assets
        val targetContext = instrumentation.targetContext

        val runtime = Runtime.getRuntime()
        val memBeforeKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L

        val sherpa = SherpaOnnxWakeEngine(targetContext)
        engine = sherpa

        val initResult = sherpa.initialize(
            WakeEngineConfig(
                phraseMode = WakePhraseMode.HEY_AME,
                pronunciation = WakePronunciation.AH_MEH,
                sensitivity = WakeSensitivity.BALANCED,
                numThreads = 2
            )
        )
        assertTrue("Sherpa-ONNX init failed: ${initResult.exceptionOrNull()}", initResult.isSuccess)
        assertTrue(sherpa.isInitialized)

        val positiveResults = mutableListOf<Pair<String, String?>>()
        val frameTimesMs = mutableListOf<Double>()

        val detectLatenciesMs = mutableListOf<Double>()
        for (asset in listOf("wake_eval/v0_pos_hey_ah_meh.wav", "wake_eval/v1_pos_hey_ah_meh.wav")) {
            val pcm = readWav16k(testAssets.open(asset).readBytes())
            sherpa.resetStream()
            val tStart = System.nanoTime()
            val match = streamChunksAndMeasure(sherpa, pcm, frameTimesMs)
            detectLatenciesMs += (System.nanoTime() - tStart) / 1_000_000.0
            positiveResults += asset to match
        }

        // Negative fixtures: similar sounding "Amy" / "Hey Amy", normal conversation, silence, white noise
        val negativeResults = mutableListOf<Pair<String, String?>>()
        for (asset in listOf("wake_eval/v0_neg_amy.wav", "wake_eval/v1_neg_hey_amy.wav", "wake_eval/v1_neg_conversation.wav")) {
            val pcm = readWav16k(testAssets.open(asset).readBytes())
            sherpa.resetStream()
            negativeResults += asset to streamChunksAndMeasure(sherpa, pcm, frameTimesMs)
        }
        sherpa.resetStream()
        negativeResults += "synthetic_silence_3s" to streamChunksAndMeasure(sherpa, FloatArray(48000), frameTimesMs)
        val rng = Random(42)
        val whiteNoise = FloatArray(48000) { ((rng.nextFloat() * 2f) - 1f) * 0.05f }
        sherpa.resetStream()
        negativeResults += "synthetic_noise_3s" to streamChunksAndMeasure(sherpa, whiteNoise, frameTimesMs)
        val tone = FloatArray(32000) { i -> (sin(2.0 * PI * 440.0 * i / 16000.0) * 0.1).toFloat() }
        sherpa.resetStream()
        negativeResults += "synthetic_440hz_tone" to streamChunksAndMeasure(sherpa, tone, frameTimesMs)

        // Also evaluate standalone "Ame" phrase mode cleanly on ah-meh clip
        sherpa.initialize(
            WakeEngineConfig(
                phraseMode = WakePhraseMode.AME_ONLY,
                pronunciation = WakePronunciation.AH_MEH,
                sensitivity = WakeSensitivity.BALANCED,
                numThreads = 2
            )
        )
        val standalonePcm = readWav16k(testAssets.open("wake_eval/v1_pos_ah_meh_1.wav").readBytes())
        val standaloneMatch = streamChunksAndMeasure(sherpa, standalonePcm, frameTimesMs)

        val memAfterKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
        val avgFrameMs = if (frameTimesMs.isNotEmpty()) frameTimesMs.average() else 0.0
        val peakFrameMs = frameTimesMs.maxOrNull() ?: 0.0
        val avgDetectProcessingMs = if (detectLatenciesMs.isNotEmpty()) detectLatenciesMs.average() else 0.0
        Log.i(
            TAG,
            "KWS_BENCH initMs=${sherpa.initDurationMs} avg100msFrameMs=${"%.2f".format(avgFrameMs)} " +
                "peakFrameMs=${"%.2f".format(peakFrameMs)} avgClipProcessingMs=${"%.2f".format(avgDetectProcessingMs)} " +
                "heapDeltaKb=${memAfterKb - memBeforeKb} " +
                "heyAmeHits=${positiveResults.count { it.second != null }}/${positiveResults.size} " +
                "standaloneAme=$standaloneMatch negFalsePos=${negativeResults.count { it.second != null }}/${negativeResults.size}"
        )

        for ((clip, matched) in positiveResults) {
            assertNotNull("Expected Hey Ame trigger for $clip", matched)
            assertEquals("Hey_Ame", matched)
        }
        assertNotNull("Expected standalone Ame trigger for v1_pos_ah_meh_1.wav", standaloneMatch)
        assertEquals("Ame", standaloneMatch)
        for ((negClip, matched) in negativeResults) {
            assertNull("Unexpected false wake on negative fixture $negClip: $matched", matched)
        }

        // Release and verify deterministic teardown
        sherpa.release()
        assertFalse(sherpa.isInitialized)
    }

    private fun streamChunksAndMeasure(
        sherpa: SherpaOnnxWakeEngine,
        pcm: FloatArray,
        frameTimesMs: MutableList<Double>
    ): String? {
        var offset = 0
        while (offset < pcm.size) {
            val len = minOf(WakeModelSpec.CHUNK_SAMPLES, pcm.size - offset)
            val slice = pcm.copyOfRange(offset, offset + len)
            val t0 = System.nanoTime()
            val match = sherpa.acceptAudioChunk(slice, len, WakeModelSpec.SAMPLE_RATE_HZ)
            val dtMs = (System.nanoTime() - t0) / 1_000_000.0
            frameTimesMs += dtMs
            if (match != null) return match
            offset += len
        }
        return sherpa.flushTrailingSilence()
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
        const val TAG = "SherpaWakeInstrumented"
    }
}
