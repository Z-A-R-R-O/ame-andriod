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

    @Test
    fun `bloom ultra adapts across all 8 conversation categories without identity drift`() {
        val emotionEngine = ConversationEmotionEngine()
        val cfg = PersonalityProfileConfig(allowExpressiveSpelling = true, professionalMode = false)

        val scenarios = listOf(
            "Greetings" to "Hiiii Ameila! Good morning!",
            "Gratitude" to "Thank you so much for staying up to fix this with me!",
            "Playfulness" to "Haha okay okay you win, that was actually pretty clever!",
            "Caring" to "I'm exhausted and worried I won't finish before tomorrow.",
            "Humor" to "Wait did my build just fail on a missing semicolon lol",
            "Constructive disagreement" to "Should we ship without running the regression tests first?",
            "Technical explanation" to "Explain how Kotlin StateFlow conflates emissions during Room coroutine collection.",
            "Multi-turn continuation" to "Wait back to what we talked about earlier, should I drink more water first?"
        )

        var previous: EmotionalContextEstimate? = null
        val history = mutableListOf<com.opendroid.ai.data.models.ChatMessage>()
        for ((category, userText) in scenarios) {
            val estimate = emotionEngine.analyze(
                userText = userText,
                recentMessages = history,
                personalityConfig = cfg,
                previousEstimate = previous
            )
            previous = estimate
            history.add(com.opendroid.ai.data.models.ChatMessage(id = category, text = userText, sender = com.opendroid.ai.data.models.ChatMessage.Sender.USER))

            val prompt = AmeIdentityCore.buildSimpleConversationPrompt(
                autoModeLabel = "AUTO",
                relevantContext = "Category=$category",
                personalityConfig = cfg,
                emotionalContext = estimate,
                activeProvider = "Google Gemini",
                activeModel = "gemini-2.5-flash"
            )
            assertTrue("Missing Ameila identity for $category", prompt.contains("Ameila"))
            assertTrue("Missing BLOOM ULTRA directive for $category", prompt.contains(BloomUltraPersonalityEngine.MARKER))
            assertFalse("Must not leak OpenDroid self-naming", prompt.contains("I'm OpenDroid", ignoreCase = true))
        }
    }

    @Test
    fun `lifelike bloom6 style calibration preserves ellipses and gratitude chuckles while suppressing focus-mode elongation`() {
        val compactEveryday = AmeIdentityCore.buildFastConversationPrompt(
            autoModeLabel = "MANUAL",
            relevantContext = "Owner is Zarro.",
            userName = "Zarro",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash"
        )
        assertTrue(compactEveryday.contains("Heyyyyyyy, Zarroooo!"))
        assertTrue(compactEveryday.contains("Awwwwww! Haha... reallyyy? Thank youuuu!"))

        val focusedDirective = BloomUltraPersonalityEngine.composeUltraStyleDirective(
            personalityConfig = PersonalityProfileConfig(professionalMode = true),
            emotionalContext = null,
            understanding = null,
            reactionPlan = null,
            compact = true
        )
        assertFalse(focusedDirective.contains("Awwwwww! Haha"))
        assertTrue(focusedDirective.contains("standard spelling", ignoreCase = true))

        val withEllipsis = com.opendroid.ai.core.voice.SpokenTextPreparer.prepareForSpeech("Heyyyyyyy, Zarroooo! Hehe... what's up?")
        assertTrue("Expected natural '...' pause preserved, got: $withEllipsis", withEllipsis.contains("..."))

        val strippedFiller = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(
            "Heeyyy Zarro! Caught your note cleanly. I'm always ready to help you out!"
        )
        assertFalse("Unexpected stock trailing filler: $strippedFiller", strippedFiller.contains("always ready to help", ignoreCase = true))

        val omniGratitude = com.opendroid.ai.core.voice.ExpressiveSpeechRenderer.render(
            rawResponseText = "Awwwwww! Haha... reallyyy? Thank youuuu!",
            emotion = TentativeEmotion.GRATITUDE,
            personalityMode = AmePersonalityMode.CARING,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(omniGratitude.normalizedSpokenText.contains("Haha"))
        assertTrue(omniGratitude.normalizedSpokenText.contains("Awwww"))
        assertTrue(omniGratitude.normalizedSpokenText.contains("thank youuuu"))
    }
}
