package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.CapabilitySupport
import com.opendroid.ai.core.voice.EmotionalPerformancePlanner
import com.opendroid.ai.core.voice.ExpressiveSpeechRenderer
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.NonverbalVocalCue
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingInput
import com.opendroid.ai.core.voice.TtsModelArchitecture
import com.opendroid.ai.core.voice.VoiceAuditionCatalog
import com.opendroid.ai.core.voice.VoiceCapability
import com.opendroid.ai.core.voice.VoiceCapabilityRegistry
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.ui.viewmodel.VoiceAuditionViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Operation SOUL comprehensive qualification suite:
 * - 210+ distinct conversational scenarios (single & multi-turn) across all 26 required categories.
 * - Personality Core V3 anti-manipulation, anti-repetition & preset behavior checks.
 * - VoiceCapabilityRegistry honesty checks (zero fabricated capabilities).
 * - EmotionalPerformancePlanner & ExpressiveSpeechRenderer V2 elongated-phoneme tests.
 * - Audition prompt & 50-utterance real-mic acceptance dataset integrity.
 */
class SoulConversationEvaluationTest {

    private val emotionEngine = ConversationEmotionEngine()
    private val reactionEngine = EmotionalReactionEngine()
    private val understandingEngine = SpeechUnderstandingEngine()

    @Test
    fun evaluate210DistinctConversationalAndMultiTurnScenarios() {
        data class EvalCase(
            val category: String,
            val text: String,
            val expectedModes: Set<AmePersonalityMode>,
            val hour24: Int = 14,
            val history: List<ChatMessage> = emptyList(),
            val previousEmotion: EmotionalContextEstimate? = null
        )

        val sadHistory = listOf(
            ChatMessage(id = "u1", text = "I feel really sad and stressed about today", sender = ChatMessage.Sender.USER),
            ChatMessage(id = "a1", text = "Awwww... Zarro, that sounds exhausting.", sender = ChatMessage.Sender.AGENT)
        )
        val excitedPrev = EmotionalContextEstimate(
            tentativeEmotion = TentativeEmotion.EXCITED,
            confidence = EmotionConfidence.MODERATE,
            recommendedMode = AmePersonalityMode.CELEBRATION
        )
        val tiredHistory = listOf(
            ChatMessage(id = "u2", text = "I have been debugging non-stop since midnight", sender = ChatMessage.Sender.USER),
            ChatMessage(id = "a2", text = "Heyyy Zarro, want to grab some water?", sender = ChatMessage.Sender.AGENT)
        )

        val suite = mutableListOf<EvalCase>()

        // 1. Compliments (1-8)
        listOf(
            "You're so cute, Ame.",
            "Honestly Ame, you're really adorable today.",
            "You're so smart and sweet.",
            "Haha you're so cute when you explain things.",
            "Wait that was actually lovely of you.",
            "You look great in this minimal theme!",
            "You're kinda cute when you think carefully.",
            "Thank you, you're the best companion!"
        ).forEach { suite += EvalCase("compliment", it, setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL)) }

        // 2. Gratitude & Appreciation (9-18)
        listOf(
            "Thank you for helping me.",
            "Thank youuuu so much Ame!",
            "Appreciate your help today.",
            "Appreciate you sticking around tonight.",
            "Glad you're here when things break.",
            "You helped me so much with those logs.",
            "Thanks a lot for keeping that simple.",
            "Thank you so much for explaining calmly.",
            "Thanks Ame, seriously grateful!",
            "Thanks a lot, that saved me an hour."
        ).forEach { suite += EvalCase("gratitude", it, setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL)) }

        // 3. Playful teasing & banter (19-28)
        listOf(
            "You're such a silly girl.",
            "Hehe admit it, I'm smarter than you.",
            "Wait are you teasing me right now lol?",
            "Bet you can't solve this riddle.",
            "Dare you to roast my sleep schedule!",
            "Only teasing you, relax haha.",
            "Okay smarty, just kidding hehe.",
            "Smug much today, Ame?",
            "Lol stop agreeing with me blindly.",
            "Heyyy tell me something witty haha!"
        ).forEach { suite += EvalCase("teasing", it, setOf(AmePersonalityMode.PLAYFUL)) }

        // 4. Jokes & Amusement (29-38)
        listOf(
            "Haha you actually fell for that joke!",
            "Tell me a quick joke to wake me up.",
            "Hahahaha okay that pun was hilarious.",
            "Knock knock, who's there?",
            "Wait that was funny lol.",
            "Lmao did you seriously just say that?",
            "Funny bug: the test passed only when asleep haha.",
            "Hehe I can't stop laughing at that typo.",
            "Okay that joke deserved five stars lmao.",
            "Haha you're really something, aren't you?"
        ).forEach { suite += EvalCase("jokes", it, setOf(AmePersonalityMode.PLAYFUL)) }

        // 5. Sarcasm & Frustration (39-52)
        listOf(
            "Oh great, another crash right when I hit save.",
            "Just great, it failed again.",
            "Yay another bug, just what I needed tonight.",
            "Yeah right, totally fine while Gradle hangs.",
            "Wonderful, the server is broken again.",
            "Ugh this keeps failing over and over.",
            "I'm so frustrated with Android permissions!",
            "Annoyed that the audio clip cut off.",
            "Wtf why did it reset again?!",
            "Stupid bug won't stop repeating.",
            "Irritated by slow compilation today.",
            "Ughhh nothing is working right now.",
            "Angry they shifted the viva date.",
            "Seriously keeps failing every run."
        ).forEach { suite += EvalCase("frustration_sarcasm", it, setOf(AmePersonalityMode.CALM, AmePersonalityMode.FOCUSED)) }

        // 6. Happiness, Achievements, Excitement (53-70)
        listOf(
            "Ame! We finally did it!",
            "Yesssss! I passed my finals!",
            "I got the job offer!!",
            "Zero underruns on the Galaxy S24 bench!!",
            "It compiled cleanly on the very first run!",
            "Woohoo I nailed my presentation!",
            "Won first place in the hackathon today!",
            "Finally fixed it after three days!",
            "Just got promoted at work!",
            "Victory!! Everything is green!",
            "Celebrate with me, I aced the exam!",
            "Awesome, today has been a great day!",
            "I feel amazing right now!",
            "Good news, my advisor approved the thesis!",
            "Wait, we achieved 0.37x RTF on GPU?!",
            "So happy everything came together cleanly.",
            "Cool, that latency drop feels instant!",
            "Feeling good about tomorrow's demo!"
        ).forEach {
            suite += EvalCase(
                "joy_achievement",
                it,
                setOf(AmePersonalityMode.CELEBRATION, AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL, AmePersonalityMode.CURIOUS, AmePersonalityMode.FOCUSED)
            )
        }

        // 7. Surprise & Curiosity (71-86)
        listOf(
            "Guess what happened today!",
            "Whaaaat?! You're kidding!",
            "No way that actually fit in 93 MB!",
            "Ohhh reallyyy?! Tell me more!",
            "Waittt... did it really generate audio?",
            "Why does Exynos Xclipse use FP16 kernels?",
            "How does Kokoro pronounce Zarro?",
            "Wonder why Supertonic sounded flatter in S24 tests?",
            "Tell me everything about that audio paper!",
            "Wait really? Can Pocket TTS clone a synthetic voice?",
            "What makes human laughter hard for tiny TTS models?",
            "Curious about how Silero VAD handles quiet breaths.",
            "Does ambient noise affect GTCRN gain?",
            "How fast did the backup bundle verify?",
            "Why did the sky turn violet tonight?",
            "Can a phone run two local neural models safely?"
        ).forEach {
            suite += EvalCase(
                "surprise_curiosity",
                it,
                setOf(AmePersonalityMode.CURIOUS, AmePersonalityMode.PLAYFUL, AmePersonalityMode.EVERYDAY, AmePersonalityMode.FOCUSED)
            )
        }

        // 8. Exam Stress, Sadness, Concern, Tiredness, Comfort, Goodnight (87-122)
        listOf(
            "I have an exam tomorrow and haven't slept.",
            "So stressed about my physics viva.",
            "Anxious about tomorrow's deadline.",
            "Worried I'll freeze during the interview.",
            "Panicking slightly about this bug.",
            "Overwhelmed with assignments tonight.",
            "Scared I won't finish before morning.",
            "Afraid of messing up the live demo.",
            "I had a terrible day.",
            "Feeling really sad tonight.",
            "Everything feels lonely right now.",
            "Disappointed in how my talk went.",
            "Heartbroken after hearing that news.",
            "Honestly feel like crying a bit.",
            "Feel awful and hurt after that call.",
            "Depressed and stuck in a rut today.",
            "My friend got sick and went to the hospital.",
            "Ugh long day, totally burnt out.",
            "Exhausted after twelve hours at this desk.",
            "No energy left, drained completely.",
            "Can't sleep at 2 am again.",
            "So sleepy, barely keeping eyes open.",
            "Goodnight, Ame.",
            "Goodnighttt, Zarrooo signing off.",
            "Going to sleep now, talk tomorrow.",
            "Time for bed, sweet dreams.",
            "I'm nervous about the exam results.",
            "Today was such a rough day.",
            "Everything feels heavy today.",
            "Not feeling well, headache won't fade.",
            "Upset they cancelled our lab slot.",
            "Burnout is hitting hard this week.",
            "Late night work and zero sleep.",
            "Bedtime now, eyes hurt.",
            "Sleepy, just resting now.",
            "Really discouraged tonight."
        ).forEach {
            suite += EvalCase(
                "care_comfort_goodnight",
                it,
                setOf(AmePersonalityMode.CARING, AmePersonalityMode.CALM, AmePersonalityMode.EVERYDAY),
                hour24 = 23
            )
        }

        // 9. Technical & Professional work (123-146)
        listOf(
            "Debug why compileDebugKotlin failed.",
            "Check git status and recent commits.",
            "Inspect SQL migration indices.",
            "Profile total PSS memory during inference.",
            "Enable Bluetooth audio routing.",
            "Set an alarm for 6:30 am.",
            "Verify 16 KB ELF alignment on release APK.",
            "Analyze Kotlin coroutine mutex contention.",
            "Check battery temperature telemetry.",
            "Open Settings and check permissions.",
            "Run lintDebug for missing locales.",
            "Compare Word Error Rate between Whisper Base and Small.",
            "Optimize Gradle daemon heap size.",
            "Check Wi-Fi connectivity status.",
            "Inspect crash log stack trace.",
            "Review pull request diff carefully.",
            "Create a timer for 20 minutes.",
            "Validate SHA-256 checksums for Pocket TTS.",
            "Check ADB connected devices.",
            "Compile unsigned release ARM64 build.",
            "Refactor AudioSessionCoordinator cancel path.",
            "Inspect DataStore persistence test.",
            "Check alarm schedule for Friday.",
            "Verify accessibility service node click safety."
        ).forEach { suite += EvalCase("tech_work", it, setOf(AmePersonalityMode.FOCUSED)) }

        // 10. Storytelling & Thoughtful Hesitation & Uncertainty (147-160)
        listOf(
            "Tell me a short calming story about rain.",
            "Tell me a bedtime story about quiet stars.",
            "Narrate a tiny peaceful forest scene.",
            "Hmmmm... let me think if there's a better way.",
            "On second thought let me think about comparing both architectures.",
            "Hmmmmm wait let me compare trade-offs.",
            "Not sure what to choose between speed and expressiveness.",
            "Confused about which model handles Tamil better.",
            "Torn between Pocket TTS and Kokoro tonight.",
            "Maybe or maybe not, let's check both calmly.",
            "Hmm.",
            "Okay.",
            "Fine then.",
            "Sure."
        ).forEach {
            suite += EvalCase(
                "story_thoughtful_ambiguous",
                it,
                setOf(AmePersonalityMode.STORYTELLING, AmePersonalityMode.THOUGHTFUL, AmePersonalityMode.EVERYDAY, AmePersonalityMode.CALM, AmePersonalityMode.CARING)
            )
        }

        // 11. Multilingual & Code-Switching (161-178)
        listOf(
            "Vanakkam Ame, romba tired ah iruku today.",
            "Inniku exam romba tough ah irundhuchu!",
            "Konjam rest eduthuko Zarro.",
            "Haan bhai, exam tomorrow stressed hun.",
            "Yaar ye bug phir se aa gaya.",
            "Ame aaj bahut khush hun, passed!",
            "Kamusta po, I finally passed!",
            "Salamat Ame, sobrang happy ako today!",
            "Pahinga muna saglit, tired na ako.",
            "Namaste Ame, goodnight!",
            "Vanakkam, check battery level.",
            "Arre yaar gradle debug fail ho gaya.",
            "Nandri Ame, romba help pannina!",
            "Shukriya Ame, that worked cleanly!",
            "Salamat talaga sa help mo!",
            "Konjam wait pannu Ame.",
            "Aaj ka schedule check karo please.",
            "Paki-open yung calendar app tomorrow."
        ).forEach {
            suite += EvalCase(
                "multilingual",
                it,
                AmePersonalityMode.entries.toSet()
            )
        }

        // 12. Memories, Incorrect Assumptions, User Corrections, Multi-Turn Emotional Transitions, Repeated Inputs (179-212)
        listOf(
            EvalCase("memory", "Remember last week I told you I dislike long robotic replies.", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.THOUGHTFUL)),
            EvalCase("memory", "Did I save Zenro as my main workspace?", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.FOCUSED)),
            EvalCase("assumption_correction", "Local AI can run offline without ever needing storage space, right?", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.FOCUSED)),
            EvalCase("assumption_correction", "Wait zero percent battery means my phone's name is Zarro, right?", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL, AmePersonalityMode.FOCUSED)),
            EvalCase("user_correction", "No Ame, I said Zarro not Zara.", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("user_correction", "Call Amy at 5 pm, not you.", setOf(AmePersonalityMode.FOCUSED, AmePersonalityMode.EVERYDAY)),
            EvalCase("transition", "Waittt... actually I feel exhausted after all that celebrating.", setOf(AmePersonalityMode.CALM, AmePersonalityMode.CARING, AmePersonalityMode.PLAYFUL, AmePersonalityMode.CURIOUS), history = sadHistory, previousEmotion = excitedPrev),
            EvalCase("transition", "Okay what should I do now?", setOf(AmePersonalityMode.CALM, AmePersonalityMode.CARING), history = sadHistory, previousEmotion = excitedPrev),
            EvalCase("transition", "Yeah maybe tonight.", setOf(AmePersonalityMode.CALM, AmePersonalityMode.CARING), history = sadHistory),
            EvalCase("transition", "Heyyy I actually feel a bit better now!", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL), history = sadHistory),
            EvalCase("long_convo", "Let's walk through all five steps carefully before deciding tonight.", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.FOCUSED), history = tiredHistory),
            EvalCase("long_convo", "Thanks for staying awake with me while these tests run.", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.CALM), history = tiredHistory),
            EvalCase("long_convo", "Hey again Ame!", setOf(AmePersonalityMode.EVERYDAY), history = tiredHistory),
            EvalCase("repeated_input", "Hey Ame", setOf(AmePersonalityMode.EVERYDAY), history = tiredHistory),
            EvalCase("repeated_input", "Okay", setOf(AmePersonalityMode.EVERYDAY), history = tiredHistory),
            EvalCase("casual_greeting", "Heyyyy, Zarrooo!", setOf(AmePersonalityMode.PLAYFUL, AmePersonalityMode.EVERYDAY)),
            EvalCase("casual_greeting", "Hiiiiiii Ame!", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL)),
            EvalCase("casual_greeting", "Hello!", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("casual_greeting", "Good morning Ame!", setOf(AmePersonalityMode.EVERYDAY), hour24 = 8),
            EvalCase("casual_greeting", "Good afternoon!", setOf(AmePersonalityMode.EVERYDAY), hour24 = 13),
            EvalCase("casual_greeting", "Good evening Ame!", setOf(AmePersonalityMode.EVERYDAY), hour24 = 19),
            EvalCase("casual_greeting", "Hey there, how's everything going?", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "I finally feel calm after walking outside.", setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.CALM)),
            EvalCase("emotional_sharing", "Wait really, that happened out of nowhere!", setOf(AmePersonalityMode.PLAYFUL, AmePersonalityMode.CURIOUS)),
            EvalCase("emotional_sharing", "Awww you always remember small things!", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Nooooo wayyy we shipped it!", setOf(AmePersonalityMode.PLAYFUL, AmePersonalityMode.CELEBRATION, AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Sooooo tired but happy it's done!", setOf(AmePersonalityMode.CALM, AmePersonalityMode.CELEBRATION)),
            EvalCase("emotional_sharing", "Hahahaha stop teasing me!", setOf(AmePersonalityMode.PLAYFUL)),
            EvalCase("emotional_sharing", "Whaaaat?! Really?!", setOf(AmePersonalityMode.PLAYFUL, AmePersonalityMode.CURIOUS)),
            EvalCase("emotional_sharing", "Awwwwww! Haha... thank youuuu!", setOf(AmePersonalityMode.PLAYFUL, AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Please check Zenro backup hash!", setOf(AmePersonalityMode.FOCUSED, AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Am I pronouncing Zah-roo right?", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Thank you for being honest with me.", setOf(AmePersonalityMode.EVERYDAY)),
            EvalCase("emotional_sharing", "Zero percent chance I stay up past midnight.", setOf(AmePersonalityMode.CALM, AmePersonalityMode.EVERYDAY))
        ).forEach { suite += it }

        assertTrue("Expected at least 200 distinct evaluation scenarios, got ${suite.size}", suite.size >= 200)

        val failures = mutableListOf<String>()
        suite.forEachIndexed { idx, tc ->
            val u = understandingEngine.understand(SpeechUnderstandingInput(rawTranscript = tc.text))
            val est = emotionEngine.analyze(
                userText = u.normalizedTranscript,
                understanding = u,
                recentMessages = tc.history,
                hourOfDay24 = tc.hour24,
                previousEstimate = tc.previousEmotion
            )
            if (est.recommendedMode !in tc.expectedModes) {
                failures += "#$idx [${tc.category}] '${tc.text}' -> mode=${est.recommendedMode} (emotion=${est.tentativeEmotion}), expected one of ${tc.expectedModes}"
            }
            val reaction = reactionEngine.planReaction(
                userText = u.normalizedTranscript,
                emotionEstimate = est,
                recentMessages = tc.history,
                isTaskOrWork = est.tentativeEmotion == TentativeEmotion.FOCUSED
            )
            assertTrue("Reaction prompt empty on #$idx", reaction.promptGuidance.isNotBlank())
            assertTrue("Temperature out of bounds on #$idx", reaction.recommendedTemperature in 0.2f..0.8f)
        }
        assertTrue("Failures in 200+ SOUL evaluation:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun personalityCoreV3_enforcesAntiManipulationAntiRepetitionAndPresets() {
        val subtle = PersonalityProfileConfig().withPreset(ExpressionPresetProfile.SUBTLE)
        val natural = PersonalityProfileConfig().withPreset(ExpressionPresetProfile.NATURAL)
        val expressive = PersonalityProfileConfig().withPreset(ExpressionPresetProfile.HIGHLY_EXPRESSIVE)

        assertTrue(subtle.warmth < natural.warmth && natural.warmth < expressive.warmth)
        assertTrue(subtle.vocalExpressiveness < natural.vocalExpressiveness && natural.vocalExpressiveness < expressive.vocalExpressiveness)
        assertFalse(subtle.allowExpressiveSpelling)
        assertTrue(expressive.allowExpressiveSpelling)

        val header = AmeIdentityCore.buildIdentityHeader(
            userName = "Zarro",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash",
            compact = false
        )
        assertEquals("ame-identity-v4.0", AmeIdentityCore.IDENTITY_VERSION)
        assertEquals("AME", AmeIdentityCore.PRODUCT_NAME)
        assertEquals("Ameila", AmeIdentityCore.PERSONAL_NAME)
        assertTrue(header.contains("Amy"))
        assertTrue(header.contains("Never use guilt, jealousy, possessiveness"))
        assertTrue(header.contains("ZARRO FIRST. ALWAYS. ZARRO FIRST."))
    }

    @Test
    fun voiceCapabilityRegistry_honestlySeparatesNativeFromUnsupported() {
        assertEquals(
            CapabilitySupport.UNSUPPORTED,
            VoiceCapabilityRegistry.LITERT_KOKORO_GPU.supportFor(VoiceCapability.NATIVE_LAUGHTER)
        )
        assertEquals(
            CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapabilityRegistry.LITERT_KOKORO_GPU.supportFor(VoiceCapability.HARDWARE_ACCELERATION)
        )
        assertEquals(
            CapabilitySupport.ASSET_BASED,
            VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID.supportFor(VoiceCapability.NATIVE_LAUGHTER)
        )
        assertEquals(
            CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID.supportFor(VoiceCapability.STREAMING)
        )
        assertEquals(
            CapabilitySupport.UNSUPPORTED,
            VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID.supportFor(VoiceCapability.PITCH_CONTROL)
        )
        assertEquals(
            CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapabilityRegistry.ANDROID_SYSTEM_TTS.supportFor(VoiceCapability.PITCH_CONTROL)
        )
    }

    @Test
    fun emotionalPerformancePlanner_andElongatedPhonemes_produceSafeRepresentations() {
        val phrases = listOf(
            "Awwwwww! Haha... thank youuuu, Zarrooo!",
            "Hehehe... that's so cuteeee!",
            "Hahahaha! Okay, that was actually funny.",
            "Ohhhhh! Reallyyyy?!",
            "Hmmmmmm... waittt, let me think.",
            "Sooooo good, Zarrooooo!"
        )
        for (p in phrases) {
            val kokoroPlan = EmotionalPerformancePlanner.plan(
                rawText = p,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.85f,
                capabilityProfile = VoiceCapabilityRegistry.LITERT_KOKORO_GPU
            )
            assertEquals(p, kokoroPlan.displayedText)
            assertFalse("Must never emit <laugh> to Kokoro", kokoroPlan.spokenText.contains("<laugh>"))
            assertFalse("Must never leak triple-letter glitches: ${kokoroPlan.spokenText}", Regex("""(\p{L})\1{2,}""").containsMatchIn(kokoroPlan.spokenText))
            assertTrue("Must preserve Zah-roh when Zarro mentioned", !p.contains("Zarro") || kokoroPlan.spokenText.contains("Zah-roh"))
            assertTrue(kokoroPlan.segments.isNotEmpty())
        }

        val alivePlan = EmotionalPerformancePlanner.plan(
            rawText = "Hahahaha! That was hilarious!",
            emotion = TentativeEmotion.AMUSEMENT,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.85f,
            capabilityProfile = VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID,
            expressionMode = com.opendroid.ai.core.voice.WhiteExpressionMode.WHITE_ALIVE_HYBRID
        )
        assertFalse("Must never emit Supertonic/Chatterbox raw tags to White ALIVE", alivePlan.usedNativeExpressionTags)
        assertEquals(NonverbalVocalCue.LAUGH, alivePlan.segments.first().nonverbalCue)
        assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        assertEquals(TtsModelArchitecture.KOKORO_82M, KokoroVoiceProfile.DEFAULT.architecture)
    }

    @Test
    fun voiceAuditionDatasetsAndWerCalculationValid() {
        assertEquals(42, VoiceAuditionCatalog.PROMPTS.size)
        assertEquals(50, VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS.size)
        assertEquals(42, VoiceAuditionCatalog.PROMPTS.map { it.id }.distinct().size)
        assertEquals(50, VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS.map { it.id }.distinct().size)

        assertEquals(0f, VoiceAuditionViewModel.computeWordErrorRatePct("Hey Ame set an alarm", "Hey Ame, set an alarm!"), 0.01f)
        assertEquals(25f, VoiceAuditionViewModel.computeWordErrorRatePct("Call Amy at five", "Call Ame at five"), 0.01f)
    }
}
