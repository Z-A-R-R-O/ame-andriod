package com.opendroid.ai.core.voice

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.R
import com.opendroid.ai.core.personality.AmeIdentityCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Physical-device verification for TRUE SELF II on Galaxy S24:
 * - Official naming (Product: AME, Personal identity: Ameila, she/her)
 * - Butterfly brand mark drawables & launcher resources load cleanly
 * - Acoustic Sherpa-ONNX wake word qualification including Ameila / Hey Ameila & zero false triggers
 * - Custom lexicon phonetic pronunciation (/əˈmeɪlə/) check via Sherpa Kokoro when voice weights are staged
 */
@RunWith(AndroidJUnit4::class)
class TrueSelf2S24InstrumentedTest {

    @Test
    fun appBrandingAndIdentityAssetsVerifyOnPhysicalDevice() {
        val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("AME", targetContext.getString(R.string.app_name))
        assertTrue(targetContext.getString(R.string.accessibility_service_desc).contains("Ameila"))
        assertTrue(targetContext.getString(R.string.accessibility_service_desc).contains("AME"))

        assertNotNull(ContextCompat.getDrawable(targetContext, R.drawable.ic_ame_butterfly))
        assertNotNull(ContextCompat.getDrawable(targetContext, R.drawable.ic_ame_butterfly_dark))
        assertNotNull(ContextCompat.getDrawable(targetContext, R.drawable.ic_ame_butterfly_light))
        assertNotNull(ContextCompat.getDrawable(targetContext, R.drawable.ic_launcher_monochrome))
        assertNotNull(ContextCompat.getDrawable(targetContext, R.drawable.ic_notification_ame))

        val prompt = AmeIdentityCore.buildIdentityHeader(userName = "Zarro", activeProvider = "Google Gemini")
        assertTrue(prompt.contains("You are Ameila"))
        assertTrue(prompt.contains("inside AME"))
    }

    @Test
    fun sherpaWakeQualifiesHeyAmeAndAmeilaPhoneticsWithZeroFalsePositivesOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val sherpa = SherpaOnnxWakeEngine(targetContext)

        try {
            assertTrue(
                sherpa.initialize(
                    WakeEngineConfig(
                        phraseMode = WakePhraseMode.HEY_AME,
                        pronunciation = WakePronunciation.AH_MEH,
                        sensitivity = WakeSensitivity.BALANCED,
                        numThreads = 2
                    )
                ).isSuccess
            )
            val heyAmePcm = readWav16k(testAssets.open("wake_eval/v1_pos_hey_ah_meh.wav").readBytes())
            sherpa.resetStream()
            val heyAmeMatch = feedAndFlush(sherpa, heyAmePcm)
            assertEquals("Hey_Ame", heyAmeMatch)

            for (neg in listOf("wake_eval/v1_neg_hey_amy.wav", "wake_eval/v1_neg_conversation.wav")) {
                sherpa.resetStream()
                val negPcm = readWav16k(testAssets.open(neg).readBytes())
                assertNull("Expected no false wake for $neg", feedAndFlush(sherpa, negPcm))
            }

            // Custom lexicon must include Ameila /əˈmeɪlə/
            val customLexicon = targetContext.assets.open("tts/lexicon-ame-custom.txt")
                .bufferedReader().use { it.readText() }
            assertTrue(customLexicon.contains("ameila ə m ˈ eɪ l ə"))

            val modelMgr = VoiceModelManager(targetContext)
            if (modelMgr.validateInstalled() is VoiceModelAvailability.Installed) {
                val kokoroEngine = SherpaKokoroTtsEngine(modelMgr)
                try {
                    val synthRes = kokoroEngine.synthesizePcm(
                        text = "Hey Ameila, what time is it?",
                        speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
                        // Matches qualify_ameila_phonetics_and_kws.py & ANGELIC 1.0x pace; 0.96x synthetic stretch borders KWS beam threshold.
                        speed = 1.0f
                    )
                    assertTrue("Kokoro synthesis failed: ${synthRes.exceptionOrNull()}", synthRes.isSuccess)
                    val synth = synthRes.getOrThrow()
                    assertTrue("Expected non-empty PCM samples", synth.sampleCount > 8000)

                    val downsampled = downsampleTo16k(synth.samples, synth.sampleRateHz)
                    assertTrue(
                        sherpa.initialize(
                            WakeEngineConfig(
                                phraseMode = WakePhraseMode.BOTH,
                                pronunciation = WakePronunciation.AH_MEH,
                                sensitivity = WakeSensitivity.BALANCED,
                                numThreads = 2
                            )
                        ).isSuccess
                    )
                    val padded = FloatArray(8000) + downsampled + FloatArray(8000)
                    sherpa.resetStream()
                    val ameilaWake = feedAndFlush(sherpa, padded)
                    Log.i("TrueSelf2S24", "S24 Kokoro Ameila wake check result=$ameilaWake samples=${synth.sampleCount}")
                    assertNotNull("Expected S24 KWS wake on synthesized 'Hey Ameila'", ameilaWake)
                } finally {
                    kokoroEngine.unload()
                }
            } else {
                Log.i("TrueSelf2S24", "Kokoro weights not installed on S24; lexicon asset check passed.")
            }
        } finally {
            sherpa.release()
        }
    }

    private fun feedAndFlush(sherpa: SherpaOnnxWakeEngine, pcm: FloatArray): String? {
        var offset = 0
        while (offset < pcm.size) {
            val len = minOf(WakeModelSpec.CHUNK_SAMPLES, pcm.size - offset)
            val slice = pcm.copyOfRange(offset, offset + len)
            val match = sherpa.acceptAudioChunk(slice, len, WakeModelSpec.SAMPLE_RATE_HZ)
            if (match != null) return match
            offset += len
        }
        return sherpa.flushTrailingSilence()
    }

    private fun downsampleTo16k(pcm: FloatArray, srcRateHz: Int): FloatArray {
        if (srcRateHz == 16000 || pcm.isEmpty()) return pcm
        val step = srcRateHz.toDouble() / 16000.0
        val outLen = ((pcm.size.toDouble()) / step).toInt().coerceAtLeast(1)
        return FloatArray(outLen) { idx ->
            val src = idx * step
            val i0 = src.toInt().coerceIn(0, pcm.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(pcm.lastIndex)
            val frac = (src - i0).toFloat()
            pcm[i0] * (1f - frac) + pcm[i1] * frac
        }
    }

    private fun readWav16k(bytes: ByteArray): FloatArray {
        val headerSize = 44
        if (bytes.size <= headerSize) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize).order(ByteOrder.LITTLE_ENDIAN)
        val count = (bytes.size - headerSize) / 2
        return FloatArray(count) { bb.short / 32768.0f }
    }
}
