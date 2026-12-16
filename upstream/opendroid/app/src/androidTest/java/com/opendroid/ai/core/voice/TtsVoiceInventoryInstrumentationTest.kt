package com.opendroid.ai.core.voice

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Enumerates genuinely installed Android TTS engines & local/network Voice metadata on device.
 */
@RunWith(AndroidJUnit4::class)
class TtsVoiceInventoryInstrumentationTest {

    @Test
    fun enumerateInstalledAndroidTtsVoices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val enginesToInspect = listOf<String?>(null, "com.google.android.tts", "com.samsung.SMT")
        var anyInitialized = false

        for (pkg in enginesToInspect) {
            val latch = CountDownLatch(1)
            var initStatus = TextToSpeech.ERROR
            var ttsRef: TextToSpeech? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                ttsRef = if (pkg == null) {
                    TextToSpeech(context) { st ->
                        initStatus = st
                        latch.countDown()
                    }
                } else {
                    TextToSpeech(context, { st ->
                        initStatus = st
                        latch.countDown()
                    }, pkg)
                }
            }
            latch.await(6, TimeUnit.SECONDS)
            val engineLabel = pkg ?: "DEFAULT(${ttsRef?.defaultEngine})"
            Log.i(TAG, "ENGINE=$engineLabel status=$initStatus defaultVoice=${ttsRef?.defaultVoice?.name}")
            if (initStatus == TextToSpeech.SUCCESS) {
                anyInitialized = true
                val voices = ttsRef?.voices.orEmpty()
                    .filter { v ->
                        val lang = v.locale.language.lowercase()
                        lang in setOf("en", "ta", "hi", "fil", "tl") || v == ttsRef?.defaultVoice
                    }
                    .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.toLanguageTag() }, { -it.quality }, { it.name }))
                for (v in voices) {
                    Log.i(
                        TAG,
                        "VOICE engine=${pkg ?: ttsRef?.defaultEngine} name=${v.name} locale=${v.locale.toLanguageTag()} " +
                            "quality=${v.quality} latency=${v.latency} net=${v.isNetworkConnectionRequired} features=${v.features}"
                    )
                }
            }
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                ttsRef?.shutdown()
            }
        }
        assertTrue("Expected at least one Android TTS engine to initialize on device", anyInitialized)
    }

    private companion object {
        const val TAG = "S24TtsInventory"
    }
}
