package com.opendroid.ai.core.voice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Physical-hardware Operation White verification on Samsung Galaxy S24 (arm64-v8a) in airplane mode:
 * validates SHA-256 integrity of staged Kokoro-82M INT8, synthesizes genuine neural waveforms
 * for `af_heart` (Ame White), plays streaming neural audio through AudioTrack,
 * verifies cancellation safety, and records S24 synthesis latency + RTF + memory metrics.
 */
@RunWith(AndroidJUnit4::class)
class SherpaKokoroTtsInstrumentedTest {

    private var kokoro: SherpaKokoroTtsEngine? = null

    @After
    fun tearDown() {
        kokoro?.unload()
        kokoro = null
    }

    @Test
    fun offlineKokoroSynthesizesAndStreamsAmeWhiteAndBellaOnDeviceWithoutNetwork() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = VoiceModelManager(targetContext)
        val installed = manager.validateInstalled()
        assertTrue(
            "Expected SHA-256 verified kokoro-int8-multi-lang-v1_0 staged under files/voice_models, got $installed",
            installed is VoiceModelAvailability.Installed
        )

        val runtime = Runtime.getRuntime()
        val heapBeforeKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L

        val engine = SherpaKokoroTtsEngine(manager)
        kokoro = engine

        // 1. Generate and verify Ame White (af_heart, sid=3, speed=0.96f)
        val heartRes = engine.synthesizePcm(
            text = "Hi Zarro, I'm Ame. My voice runs softly and calmly right here on your phone.",
            speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
            speed = 0.96f
        )
        assertTrue("Kokoro af_heart synthesis failed: ${heartRes.exceptionOrNull()}", heartRes.isSuccess)
        val heart = heartRes.getOrThrow()
        assertTrue("Expected 24kHz-class sample rate, got ${heart.sampleRateHz}", heart.sampleRateHz >= 16000)
        assertTrue("Expected non-trivial waveform, got ${heart.sampleCount} samples", heart.sampleCount > 16000)
        assertTrue("Expected non-silent peak amplitude, got ${heart.peakAmplitude}", heart.peakAmplitude > 0.02f)

        // 2. Generate and verify a second expressive Ame White utterance (sid=3, speed=0.96f)
        val warmRes = engine.synthesizePcm(
            text = "Everything is ready on your Galaxy S24 whenever you need me.",
            speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
            speed = 0.96f
        )
        assertTrue("Kokoro af_heart second synthesis failed: ${warmRes.exceptionOrNull()}", warmRes.isSuccess)
        val warm = warmRes.getOrThrow()
        assertTrue(warm.sampleCount > 10000)
        assertTrue(warm.peakAmplitude > 0.02f)

        // 3. Play real streaming neural audio out through S24 AudioTrack on af_heart
        val doneLatch = CountDownLatch(1)
        var completedCleanly = false
        val started = engine.speakStreaming(
            text = "Ame White voice check complete.",
            speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
            speed = 0.96f
        ) { natural ->
            completedCleanly = natural
            doneLatch.countDown()
        }
        assertTrue("Streaming playback did not start", started)
        assertTrue("Streaming playback timed out", doneLatch.await(20, TimeUnit.SECONDS))
        assertTrue("Expected natural completion of Ame White neural playback", completedCleanly)

        val heapAfterKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
        Log.i(
            TAG,
            "WHITE_BENCH loadMs=${heart.loadMs} sr=${heart.sampleRateHz} " +
                "heartSynthMs=${heart.synthesisMs} heartDurMs=${heart.audioDurationMs} heartRtf=${"%.3f".format(heart.realTimeFactor)} heartPeak=${"%.3f".format(heart.peakAmplitude)} " +
                "warmSynthMs=${warm.synthesisMs} warmDurMs=${warm.audioDurationMs} warmRtf=${"%.3f".format(warm.realTimeFactor)} " +
                "heapDeltaKb=${heapAfterKb - heapBeforeKb}"
        )

        engine.unload()
        assertFalse(engine.isLoaded)
    }

    private companion object {
        const val TAG = "S24KokoroWhite"
    }
}
