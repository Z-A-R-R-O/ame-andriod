package com.opendroid.ai.core.personality

import com.opendroid.ai.core.llm.ResponseFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloomUltraPersonalityTest {

    @Test
    fun `bloom ultra prompt directive integrates without duplicate headers across compact and full`() {
        val fullPrompt = AmeIdentityCore.buildSimpleConversationPrompt(
            autoModeLabel = "AUTO",
            relevantContext = "Owner is Zarro.",
            userName = "Zarro",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash"
        )
        assertTrue(fullPrompt.contains(BloomUltraPersonalityEngine.MARKER))
        assertTrue(fullPrompt.contains("Heeyyy"))
        assertTrue(fullPrompt.contains("Thank youuuu"))

        val stacked = "$fullPrompt\n\n$fullPrompt"
        val deduped = AmeIdentityCore.enforceIdentityPrompt(
            rawPrompt = stacked,
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash"
        )
        val firstIdIdx = deduped.indexOf("[${AmeIdentityCore.IDENTITY_VERSION}]")
        val secondIdIdx = deduped.indexOf("[${AmeIdentityCore.IDENTITY_VERSION}]", firstIdIdx + 1)
        assertEquals(-1, secondIdIdx)
        val firstBloomIdx = deduped.indexOf(BloomUltraPersonalityEngine.MARKER)
        val secondBloomIdx = deduped.indexOf(BloomUltraPersonalityEngine.MARKER, firstBloomIdx + 1)
        assertEquals(-1, secondBloomIdx)
    }

    @Test
    fun `sanitizeGeneratedResponse removes robotic openers and Amelia spelling while preserving JSON`() {
        val raw = "Certainly! As an AI language model, Amelia is happy to help. Awwww, what happened, Zarro?"
        val sanitized = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(raw)
        assertFalse(sanitized.startsWith("Certainly!"))
        assertFalse(sanitized.contains("Amelia"))
        assertTrue(sanitized.contains("Ameila"))
        assertTrue(sanitized.contains("Zarro"))

        val jsonPayload = """{"status":"ok","value":123}"""
        assertEquals(
            jsonPayload,
            BloomUltraPersonalityEngine.sanitizeGeneratedResponse(jsonPayload, responseFormat = ResponseFormat.JSON)
        )
    }

    @Test
    fun `validated response envelope separates expressive display from clean spoken text`() {
        val env = ValidatedResponseEnvelope.buildFrom(
            rawText = "Heeyyy Zarrooo! Check https://example.com and `adb devices`!",
            providerName = "Anthropic Claude",
            modelId = "claude-sonnet-4"
        )
        assertTrue(env.policyChecksPassed)
        assertTrue(env.displayText.contains("Heeyyy Zarrooo!"))
        assertFalse(env.spokenText.contains("https://"))
    }
}
