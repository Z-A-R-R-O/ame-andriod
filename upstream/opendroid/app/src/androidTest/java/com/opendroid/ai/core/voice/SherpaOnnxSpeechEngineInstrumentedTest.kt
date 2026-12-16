package com.opendroid.ai.core.voice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real offline Sherpa-ONNX Silero VAD & multilingual Whisper INT8 instrumentation test
 * running on Android x86_64/arm64 with radios disabled.
 */
@RunWith(AndroidJUnit4::class)
class SherpaOnnxSpeechEngineInstrumentedTest {

    private var vad: SherpaSileroVad? = null
    private var decoder: SherpaWhisperDecoder? = null

    @After
    fun tearDown() {
        vad?.release()
        vad = null
        decoder?.unload()
        decoder = null
    }

    @Test
    fun bundledSileroVadInt8PassesIntegrityAndDetectsSpeechOffline() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets

        assertEquals(VadIntegrityResult.Valid, SpeechModelManager.validateBundledVadAsset(targetContext.assets))

        val tInit = System.nanoTime()
        val silero = SherpaSileroVad(targetContext)
        vad = silero
        val initRes = silero.initialize()
        assertTrue("Silero VAD init failed: ${initRes.exceptionOrNull()}", initRes.isSuccess)
        val vadInitMs = (System.nanoTime() - tInit) / 1_000_000L

        val speechPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes())
        // Append 1.5s silence so minSilenceDuration=1.2s emits a complete speech segment.
        val padded = speechPcm + FloatArray(24000)

        val tProc = System.nanoTime()
        var offset = 0
        while (offset + BundledVadSpec.WINDOW_SIZE_SAMPLES <= padded.size) {
            silero.acceptWaveform(padded.copyOfRange(offset, offset + BundledVadSpec.WINDOW_SIZE_SAMPLES))
            offset += BundledVadSpec.WINDOW_SIZE_SAMPLES
        }
        silero.flush()
        assertTrue("Expected Silero VAD to emit at least one speech segment", silero.hasSegment())
        val segment = silero.popSegmentSamples()
        assertNotNull(segment)
        assertTrue("Expected non-trivial speech samples", segment!!.size > 16000)
        val procMs = (System.nanoTime() - tProc) / 1_000_000L

        Log.i(TAG, "VAD_BENCH initMs=$vadInitMs procMs=$procMs segSamples=${segment.size}")
        silero.release()
        assertFalse(silero.isInitialized)
    }

    @Test
    fun offlineWhisperModelTranscribesPriorityLanguagesWithoutNetworkWhenStaged() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val testAssets = instrumentation.context.assets

        val manager = SpeechModelManager(targetContext)
        val modelId = SpeechModelId.entries.firstOrNull {
            manager.validateInstalledModel(it) is SpeechModelAvailability.Installed
        }
        assertNotNull(
            "Expected a SHA-256 verified Whisper model staged under files/speech_models for offline instrumentation verification",
            modelId
        )

        val targetModel = modelId!!
        val runtime = Runtime.getRuntime()
        val memBeforeKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L

        val whisper = SherpaWhisperDecoder(manager)
        decoder = whisper
        val loadRes = whisper.ensureLoaded(targetModel, "")
        assertTrue("Whisper load failed: ${loadRes.exceptionOrNull()}", loadRes.isSuccess)

        val cases = listOf(
            "asr_eval/en_02.wav" to "en",
            "asr_eval/ta_01.wav" to "ta",
            "asr_eval/hi_01.wav" to "hi",
            "asr_eval/tl_01.wav" to "tl",
            "asr_eval/mix_en_hi.wav" to ""
        )

        val outputs = mutableListOf<String>()
        for ((asset, expectedHint) in cases) {
            val pcm = readWav16k(testAssets.open(asset).readBytes())
            val res = whisper.decode(pcm, "")
            assertTrue("Decode failed for $asset: ${res.exceptionOrNull()}", res.isSuccess)
            val transcript = res.getOrThrow()
            assertTrue("Expected non-empty offline transcript for $asset", transcript.text.isNotBlank())
            outputs += "$asset[det=${transcript.detectedLanguage},infMs=${transcript.inferenceMs},durMs=${transcript.audioDurationMs},hint=$expectedHint]=${transcript.text}"
        }

        val memAfterKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
        Log.i(
            TAG,
            "ASR_BENCH model=${targetModel.id} loadMs=${whisper.lastLoadDurationMs} heapDeltaKb=${memAfterKb - memBeforeKb} :: " +
                outputs.joinToString(" | ")
        )

        whisper.unload()
        assertFalse(whisper.isLoaded)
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
        const val TAG = "SherpaSpeechInstrumented"
    }
}
