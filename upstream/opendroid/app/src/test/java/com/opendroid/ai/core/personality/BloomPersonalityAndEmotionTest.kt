package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.ExpressiveSpeechRenderer
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingInput
import com.opendroid.ai.data.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloomPersonalityAndEmotionTest {

    private val emotionEngine = ConversationEmotionEngine()
    private val understandingEngine = SpeechUnderstandingEngine()

    @Test
    fun evaluate105EmotionalAndConversationalScenarios() {
        data class Scenario(
            val category: String,
            val text: String,
            val expectedEmotion: TentativeEmotion,
            val expectedMode: AmePersonalityMode,
            val hour24: Int = 14,
            val history: List<ChatMessage> = emptyList(),
            val expectAmbiguous: Boolean? = null
        )

        val sadTurnHistory = listOf(
            ChatMessage(id = "h1", text = "I feel sad and overwhelmed about tomorrow's exam", sender = ChatMessage.Sender.USER)
        )

        val scenarios = listOf(
            // Casual greetings (1-10)
            Scenario("greeting", "Hey Ame", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Hiiii Ame!", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Good morning!", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY, hour24 = 9),
            Scenario("greeting", "Yo what's up?", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Hello!", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Heyyy!!", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("greeting", "Hey there, good afternoon", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Hey Ame, are you around?", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Hi! How are you doing?", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("greeting", "Sup Ame", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),

            // Achievements & Celebrations (11-22)
            Scenario("celebration", "Yes!! I passed my finals!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "I got the job offer!!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "We finally did it, it compiled on the first run!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "I aced my presentation today!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Won first place in the hackathon!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Yessss, the audio bug is fixed!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Woohoo I nailed that interview!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Just got promoted!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Victory!! Zero underruns!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Celebrate with me, I passed!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("celebration", "Awesome, today has been a great day!", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            Scenario("celebration", "I feel amazing right now!", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),

            // Sadness (23-32)
            Scenario("sadness", "I feel really sad today.", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "Feeling so down today", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "Everything feels lonely tonight", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "I'm so disappointed in myself", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "I feel awful after what happened", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "I'm heartbroken about the news", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "Honest truth, I feel like crying", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "I feel hurt by their comment", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "Just feeling upset and quiet", TentativeEmotion.SAD, AmePersonalityMode.CARING),
            Scenario("sadness", "Feeling depressed and stuck lately", TentativeEmotion.SAD, AmePersonalityMode.CARING),

            // Exam stress & Worried (33-42)
            Scenario("exam_stress", "I have an exam tomorrow and haven't slept", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "I'm so stressed about my exams", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "Feeling anxious about the viva", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "I'm really worried I'll forget everything", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "So overwhelmed with this deadline", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "Nervous about results coming out", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "Panicking a little about physics tomorrow", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "I'm scared I won't finish on time", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "The stress is getting to me tonight", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("exam_stress", "Honestly afraid of messing up", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),

            // Frustration & Sarcasm (43-56)
            Scenario("frustration", "Ugh this keeps failing over and over", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),
            Scenario("frustration", "I'm so frustrated with Android permissions", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),
            Scenario("frustration", "Annoyed that my alarm didn't ring", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED),
            Scenario("frustration", "Wtf why is it broken again?!", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),
            Scenario("frustration", "This stupid bug won't go away", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED),
            Scenario("frustration", "Irritated with slow builds today", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED),
            Scenario("sarcasm", "Oh great, another crash right when I hit save", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED, expectAmbiguous = true),
            Scenario("sarcasm", "Just great, it failed again", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM, expectAmbiguous = true),
            Scenario("sarcasm", "Yay another bug, just what I wanted", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED, expectAmbiguous = true),
            Scenario("sarcasm", "Yeah right, totally fine while everything burns", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM, expectAmbiguous = true),
            Scenario("sarcasm", "Wonderful, the server is broken again", TentativeEmotion.FRUSTRATED, AmePersonalityMode.FOCUSED, expectAmbiguous = true),
            Scenario("frustration", "Ughhh nothing is working", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),
            Scenario("frustration", "I'm angry they changed the deadline last minute", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),
            Scenario("frustration", "Seriously keeps failing every single test", TentativeEmotion.FRUSTRATED, AmePersonalityMode.CALM),

            // Playful arguments, jokes, teasing, affection (57-72)
            Scenario("playful", "Hehe admit it, I'm smarter than you", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Haha you actually fell for that!", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "I'm only teasing you, relax lol", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Bet you can't answer this riddle", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Roast my messy sleep schedule", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Okay smarty, just kidding haha", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Lmao wait did that really happen", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "You're joking right hehe", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("affectionate", "Thanks Ame, you're the best companion", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY),
            Scenario("affectionate", "Appreciate you sticking around tonight", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY),
            Scenario("affectionate", "Thank you so much for explaining calmly", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY),
            Scenario("affectionate", "Wait that's actually sweet of you", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY),
            Scenario("playful", "Heyyy Ame, tell me something funny haha", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("playful", "Dare you to guess my favorite snack", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Scenario("affectionate", "You're kinda cute when you think", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY),
            Scenario("playful", "Lol stop agreeing with me blindly", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),

            // Goodnight & Tiredness (73-82)
            Scenario("goodnight", "Goodnight Ame, see you tomorrow", TentativeEmotion.TIRED, AmePersonalityMode.CALM, hour24 = 23),
            Scenario("goodnight", "Goodnighttt Zarro signing off", TentativeEmotion.TIRED, AmePersonalityMode.CALM, hour24 = 0),
            Scenario("goodnight", "Time for bed, sleepy now", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("tired", "I'm so exhausted after coding all day", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("tired", "Totally burnt out tonight", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("tired", "Long day, zero energy left", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("tired", "Can't sleep at 2am", TentativeEmotion.TIRED, AmePersonalityMode.CALM, hour24 = 2),
            Scenario("tired", "Hey Ame still awake", TentativeEmotion.TIRED, AmePersonalityMode.CALM, hour24 = 1),
            Scenario("tired", "So drained today", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("goodnight", "Going to sleep now", TentativeEmotion.TIRED, AmePersonalityMode.CALM),

            // Technical work & Focused tasks (83-94)
            Scenario("tech", "Check why gradle compile is failing", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Open calendar and check my schedule", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Set an alarm for 6:30 am", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Debug this Python loop for me", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Inspect git commit status", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Compare Kotlin coroutine dispatchers", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Enable Bluetooth headphones", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Analyze this SQL query performance", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Check battery telemetry", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("tech", "Review my pull request changes", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Scenario("curious", "Why does the sky turn orange at dusk?", TentativeEmotion.CURIOUS, AmePersonalityMode.EVERYDAY),
            Scenario("curious", "How does Kokoro pronounce my name?", TentativeEmotion.CURIOUS, AmePersonalityMode.EVERYDAY),

            // Ambiguous, Memory, Multilingual, Constructive Correction, Multi-Turn Continuity (95-105)
            Scenario("ambiguous", "Hmm.", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY, expectAmbiguous = true),
            Scenario("ambiguous", "Okay.", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY, expectAmbiguous = true),
            Scenario("ambiguous", "Fine then", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY, expectAmbiguous = true),
            Scenario("multi_turn", "What should I do now?", TentativeEmotion.TIRED, AmePersonalityMode.CALM, history = sadTurnHistory, expectAmbiguous = true),
            Scenario("multi_turn", "Yeah maybe.", TentativeEmotion.TIRED, AmePersonalityMode.CALM, history = sadTurnHistory, expectAmbiguous = true),
            Scenario("multilingual", "Vanakkam, romba tired ah iruku today", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            Scenario("multilingual", "Haan bhai exam tomorrow stressed hun", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Scenario("multilingual", "Kamusta po, I passed!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Scenario("correction", "I always think local AI never needs permissions, right?", TentativeEmotion.CURIOUS, AmePersonalityMode.EVERYDAY),
            Scenario("memory", "Remember last Tuesday I told you I prefer quiet nights", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY),
            Scenario("correction_asr", "No Ame, I said Zarro not Zara", TentativeEmotion.NEUTRAL, AmePersonalityMode.EVERYDAY)
        )

        assertTrue("Expected at least 100 scenarios, got ${scenarios.size}", scenarios.size >= 100)
        val mismatches = mutableListOf<String>()
        scenarios.forEachIndexed { idx, s ->
            val understanding = understandingEngine.understand(SpeechUnderstandingInput(rawTranscript = s.text))
            val result = emotionEngine.analyze(
                userText = understanding.normalizedTranscript,
                understanding = understanding,
                recentMessages = s.history,
                hourOfDay24 = s.hour24
            )
            if (s.expectedEmotion != result.tentativeEmotion) {
                mismatches += "Scenario #$idx (${s.category}) '${s.text}' emotion expected=${s.expectedEmotion} actual=${result.tentativeEmotion}"
            }
            if (s.expectedMode != result.recommendedMode) {
                mismatches += "Scenario #$idx (${s.category}) '${s.text}' mode expected=${s.expectedMode} actual=${result.recommendedMode}"
            }
            s.expectAmbiguous?.let { expectedAmb ->
                if (expectedAmb != result.isAmbiguous) {
                    mismatches += "Scenario #$idx ambiguity expected=$expectedAmb actual=${result.isAmbiguous}"
                }
            }
        }
        assertTrue("Scenario mismatches:\n${mismatches.joinToString("\n")}", mismatches.isEmpty())
    }

    @Test
    fun expressiveSpeechRenderer_preservesDisplayAndPronunciationsAndStripsTags() {
        val targetPhrases = listOf(
            "Heyyy, Zarrooo!" to "Zah-roo",
            "Awww, what happened?" to "Aww,",
            "Hmmmm, let me think." to "Hmm,",
            "Yessss! We finally did it!" to "Yes!",
            "Ohhh, now I understand." to "Oh,",
            "Hehe, really?" to "Hehe,",
            "Goodnighttt, Zarro." to "Goodnight, Zah-roo."
        )

        targetPhrases.forEach { (raw, expectedSubstring) ->
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = raw,
                emotion = TentativeEmotion.HAPPY,
                personalityMode = AmePersonalityMode.PLAYFUL,
                forKokoroBackend = true
            )
            assertEquals("Original chat text preserved cleanly", raw, rendered.displayedText)
            assertTrue(
                "Expected normalized spoken text '${rendered.normalizedSpokenText}' to contain '$expectedSubstring'",
                rendered.normalizedSpokenText.contains(expectedSubstring)
            )
            // Ensure zero 3-letter run remains in spoken text
            assertFalse(
                "Spoken text '${rendered.normalizedSpokenText}' must not contain triple repeated letters",
                Regex("""(\p{L})\1{2,}""").containsMatchIn(rendered.normalizedSpokenText)
            )
        }

        // Verify internal emotion tags are never spoken aloud!
        val withTags = "[caring] (softly) Heyyy Zarro, <pause/> I'm here for you."
        val stripped = ExpressiveSpeechRenderer.render(
            rawResponseText = withTags,
            emotion = TentativeEmotion.SAD,
            personalityMode = AmePersonalityMode.CARING,
            forKokoroBackend = true
        )
        assertFalse(stripped.displayedText.contains("[caring]"))
        assertFalse(stripped.normalizedSpokenText.contains("softly"))
        assertFalse(stripped.normalizedSpokenText.contains("caring"))
        assertTrue(stripped.metadata.strippedInternalTagCount >= 3)
        assertTrue(stripped.normalizedSpokenText.contains("Zah-roo"))
    }

    @Test
    fun personalityCoreV2_injectsCorePrinciplesModesAndRespectsProfessionalMode() {
        val proConfig = PersonalityProfileConfig(professionalMode = true)
        val proEmotion = emotionEngine.analyze(
            userText = "Heyyy haha!",
            personalityConfig = proConfig
        )
        assertEquals(AmePersonalityMode.FOCUSED, proEmotion.recommendedMode)

        val fastPrompt = AmeIdentityCore.buildFastConversationPrompt(
            autoModeLabel = "AUTO",
            relevantContext = "Zarro is preparing an exam.",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash",
            personalityConfig = PersonalityProfileConfig(
                expressionIntensity = 0.8f,
                playfulness = 0.6f,
                responseLengthPreference = ResponseLengthPreference.CONCISE,
                emojiPreference = EmojiPreference.NONE
            ),
            emotionalContext = EmotionalContextEstimate(
                tentativeEmotion = TentativeEmotion.WORRIED,
                confidence = EmotionConfidence.MODERATE,
                recommendedMode = AmePersonalityMode.CARING
            )
        )
        assertTrue(fastPrompt.contains(AmeIdentityCore.IDENTITY_VERSION))
        assertTrue(fastPrompt.contains("ZARRO FIRST. ALWAYS. ZARRO FIRST."))
        assertTrue(fastPrompt.contains("Mode=CARING"))
        assertTrue(fastPrompt.contains("Do not use emojis."))
        assertTrue(fastPrompt.contains("gemini-2.5-flash via Google Gemini"))
        assertTrue(fastPrompt.contains("OpenDroid (Apache License 2.0)"))
    }
}
