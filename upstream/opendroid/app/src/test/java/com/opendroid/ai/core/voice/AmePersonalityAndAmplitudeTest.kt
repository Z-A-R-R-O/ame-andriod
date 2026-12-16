package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmePersonalityAndAmplitudeTest {

    @Test
    fun `greeting uses stored user name without fabricating missing identity`() {
        assertEquals("Good morning, Zarro", AmePersonality.greeting("Zarro", 8))
        assertEquals("Good afternoon, Zarro", AmePersonality.greeting("  Zarro ", 14))
        assertEquals("Good evening", AmePersonality.greeting("", 19))
        assertEquals("Hello", AmePersonality.greeting(null, 23))
    }

    @Test
    fun `speech provider descriptions distinguish local offline from system network caveat`() {
        val systemSummary = AmePersonality.describeSpeechProvider(
            mode = SpeechProviderMode.SYSTEM,
            activeBackend = ActiveSpeechBackend.ANDROID_SYSTEM,
            localModelInstalled = false,
            allowCloudFallback = false
        )
        assertFalse(systemSummary.isStrictlyOffline)
        assertTrue(systemSummary.detailLine.contains("network", ignoreCase = true))

        val localSummary = AmePersonality.describeSpeechProvider(
            mode = SpeechProviderMode.LOCAL,
            activeBackend = ActiveSpeechBackend.LOCAL_WHISPER,
            localModelInstalled = true,
            allowCloudFallback = false
        )
        assertTrue(localSummary.isStrictlyOffline)
    }

    @Test
    fun `amplitude monitor reflects true PCM RMS energy and zeroes on silence or reset`() {
        val monitor = AudioAmplitudeMonitor()
        assertEquals(0f, monitor.rmsLevel.value, 0.0001f)

        val silence = FloatArray(160) { 0f }
        monitor.updateFromNormalizedPcm(silence, silence.size)
        assertEquals(0f, monitor.rmsLevel.value, 0.0001f)

        val tone = FloatArray(160) { 0.1f }
        monitor.updateFromNormalizedPcm(tone, tone.size)
        assertTrue(monitor.rmsLevel.value > 0.3f)

        monitor.reset()
        assertEquals(0f, monitor.rmsLevel.value, 0.0001f)
    }
}
