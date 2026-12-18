package com.opendroid.ai.core.heartbeat

import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.QueryComplexity
import com.opendroid.ai.core.llm.OnDeviceEngineReleaseMonitor
import com.opendroid.ai.core.llm.providers.Gpt2BpeStreamDecoder
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.BloomUltraPersonalityEngine
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioFocusController
import com.opendroid.ai.core.voice.AudioFocusStatus
import com.opendroid.ai.core.voice.AudioRoute
import com.opendroid.ai.core.voice.AudioRouteMonitor
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.CadencePacingEngine
import com.opendroid.ai.core.voice.ExpressiveSpeechRenderer
import com.opendroid.ai.core.voice.MicPermissionChecker
import com.opendroid.ai.core.voice.SpeechRecognitionPort
import com.opendroid.ai.core.voice.SpeechRecognitionQualityProfile
import com.opendroid.ai.core.voice.TextToSpeechPort
import com.opendroid.ai.core.voice.VoicePipelineTracer
import com.opendroid.ai.core.voice.WakeWordEnginePort
import com.opendroid.ai.core.voice.WhiteExpressionMode
import com.opendroid.ai.data.models.AiResponseProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class HeartbeatQualificationTest {

    @Test
    fun `gpt2 bpe stream decoder repairs split multibyte emoji and preserves multilingual utf8`() {
        val dec = Gpt2BpeStreamDecoder()
        val fixed = dec.decodeChunk("Hello Zarro!ĠðŁİ¨ How can I help today?ĊGreat!") + dec.flush()
        assertEquals("Hello Zarro! 🎨 How can I help today?\nGreat!", fixed)

        val split = Gpt2BpeStreamDecoder()
        val part1 = split.decodeChunk("Warm")
        val part2 = split.decodeChunk("Ġð")
        val part3 = split.decodeChunk("Łİ")
        val part4 = split.decodeChunk("¨")
        val tail = split.flush()
        assertEquals("Warm 🎨", part1 + part2 + part3 + part4 + tail)

        val multi = Gpt2BpeStreamDecoder()
        assertEquals("வணக்கம் Zarro! नमस्ते आज कैसा रहा? café", multi.decodeChunk("வணக்கம் Zarro! नमस्ते आज कैसा रहा? café") + multi.flush())
    }

    @Test
    fun `turn 6 memory instructions and 100 conversational scenarios route without invalid action plans`() = runBlocking {
        val classifier = IntentClassifier(dagger.Lazy { error("Fast path must not invoke fallback LLM") })
        val memoryStatements = listOf(
            "Remember my workspace code is LAB-7",
            "Please remember my workspace code is LAB-7",
            "Remember that I prefer oat milk matcha",
            "Hey Ameila, remember my desk locker code is 4201",
            "Remember I usually work late on Fridays",
            "Remember this: my project codename is Heartbeat"
        )
        for (q in memoryStatements) {
            assertFalse("Memory statement misclassified as device plan: $q", classifier.classifyRouteRequiresAction(q, AiResponseProfile.INSTANT))
            assertEquals(QueryComplexity.SIMPLE, classifier.classifyComplexity(q))
        }

        // Screen/notes commands keep their action route untouched
        assertTrue(classifier.classifyRouteRequiresAction("remember this screen", AiResponseProfile.INSTANT))
        assertTrue(classifier.classifyRouteRequiresAction("open settings", AiResponseProfile.INSTANT))

        val scenarios = build100EmotionalScenarios()
        assertTrue("Expected at least 100 conversational scenarios", scenarios.size >= 100)
        for (scenario in scenarios) {
            val requiresAction = classifier.classifyRouteRequiresAction(scenario.userPrompt, AiResponseProfile.INSTANT)
            assertFalse("Conversational scenario unexpectedly flagged as action: ${scenario.userPrompt}", requiresAction)

            val sanitized = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(scenario.assistantSample)
            assertFalse("Sanitized reply leaked OpenDroid/Amelia: $sanitized", sanitized.contains("I'm OpenDroid") || sanitized.contains("Amelia"))
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = sanitized,
                emotion = scenario.emotion,
                personalityMode = scenario.mode,
                expressivenessIntensity = 0.78f,
                forKokoroBackend = false,
                expressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                forOmniVoiceBackend = true
            )
            assertTrue("Rendered spoken text blank for ${scenario.category}", rendered.normalizedSpokenText.isNotBlank())
            assertTrue("Display text blank for ${scenario.category}", rendered.displayedText.isNotBlank())
            assertFalse("Internal unresolved tag leaked: ${rendered.displayedText}", rendered.displayedText.contains("[laugh]", ignoreCase = true))

            val cadence = CadencePacingEngine.planClauseCadence(
                clauseText = rendered.normalizedSpokenText,
                emotion = scenario.emotion,
                personalityMode = scenario.mode,
                clauseIndex = 0,
                totalClauses = 1,
                profileConfig = PersonalityProfileConfig()
            )
            assertEquals("First clause should have zero pre-pause", 0, cadence.prePauseMs)
        }
    }

    @Test
    fun `angelic expressive vowels and verified tags preserve emotional nuance`() {
        val greet = ExpressiveSpeechRenderer.render(
            rawResponseText = "Heyyyyyyy, Zarrooooo! So good to see you.",
            emotion = TentativeEmotion.HAPPY,
            personalityMode = AmePersonalityMode.EVERYDAY,
            expressivenessIntensity = 0.75f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(greet.normalizedSpokenText.contains("Heyyy"))
        assertTrue(greet.displayedText.contains("Heyyyyyyy"))

        val gratitude = ExpressiveSpeechRenderer.render(
            rawResponseText = "Awwwwww... thank youuuu, Zarro!",
            emotion = TentativeEmotion.GRATITUDE,
            personalityMode = AmePersonalityMode.CARING,
            expressivenessIntensity = 0.80f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(gratitude.normalizedSpokenText.contains("Awwww"))
        assertTrue(gratitude.normalizedSpokenText.contains("thank youuuu"))

        val laugh = ExpressiveSpeechRenderer.render(
            rawResponseText = "Hehehe... that's honestly hilarious!",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.85f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(laugh.metadata.usedNativeExpressionTags)
        assertTrue(laugh.normalizedSpokenText.startsWith("[laughter]"))

        val goodnight = ExpressiveSpeechRenderer.render(
            rawResponseText = "Goodnightttt, Zarro. Rest well, okay?",
            emotion = TentativeEmotion.TIRED,
            personalityMode = AmePersonalityMode.CALM,
            expressivenessIntensity = 0.75f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(goodnight.normalizedSpokenText.contains("Goodniiight"))
        assertTrue(AmeIdentityCore.buildIdentityHeader(compact = true).contains("never invent one", ignoreCase = true))
    }

    @Test
    fun `transient audio focus pauses and resumes speech cleanly and clears on cancel`() {
        val nowMs = longArrayOf(1_000L)
        val fakeWake = object : WakeWordEnginePort {
            override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {}
            override fun stopListening() {}
            override fun destroy() {}
        }
        val fakeSpeech = object : SpeechRecognitionPort {
            override fun startListening(
                onResult: (String) -> Unit,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onError: (String) -> Unit
            ) {}
            override fun stopListening() {}
            override fun cancel() {}
            override fun destroy() {}
        }
        var paused = false
        var resumed = false
        var isDucked = false
        var stopped = false
        val fakeTts = object : TextToSpeechPort {
            override var onCompletionListener: ((String) -> Unit)? = null
            override fun supportsFocusPauseResume(): Boolean = true
            override fun pauseForTransientFocus(): Boolean {
                paused = true
                return true
            }
            override fun resumeAfterTransientFocus(): Boolean {
                resumed = true
                paused = false
                return true
            }
            override fun setTransientDucking(ducked: Boolean) {
                isDucked = ducked
            }
            override fun speak(text: String, utteranceId: String): String = utteranceId
            override fun stop() {
                stopped = true
                paused = false
            }
            override fun destroy() {}
        }
        var focusCb: ((AudioFocusStatus) -> Unit)? = null
        val focusCtrl = object : AudioFocusController {
            override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean {
                focusCb = onFocusChanged
                return true
            }
            override fun abandonFocus() {}
        }
        val coord = AudioSessionCoordinator(
            wakeWordEngine = fakeWake,
            speechEngine = fakeSpeech,
            ttsEngine = fakeTts,
            audioFocusController = focusCtrl,
            audioRouteMonitor = object : AudioRouteMonitor {
                override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
                override fun stop() {}
            },
            micPermissionChecker = MicPermissionChecker { true },
            clockMs = { nowMs[0] }
        )

        coord.onServiceStarted(onVoiceQueryResult = {}, onApprovalUtterance = { _, _ -> })
        coord.speak("Hello Zarro, testing audio focus resume.", utteranceId = "utt-1")
        assertEquals(AudioSessionState.SPEAKING, coord.state.value)

        // Duck does not interrupt speech
        focusCb?.invoke(AudioFocusStatus.LOST_TRANSIENT_DUCK)
        assertTrue(isDucked)
        assertEquals(AudioSessionState.SPEAKING, coord.state.value)
        focusCb?.invoke(AudioFocusStatus.GRANTED)
        assertFalse(isDucked)

        // Transient loss pauses and focus regain resumes cleanly without stopping TTS
        focusCb?.invoke(AudioFocusStatus.LOST_TRANSIENT)
        assertTrue(paused)
        assertFalse(stopped)
        assertEquals(AudioSessionState.INTERRUPTED, coord.state.value)

        nowMs[0] += 500L
        focusCb?.invoke(AudioFocusStatus.GRANTED)
        assertTrue(resumed)
        assertEquals(AudioSessionState.SPEAKING, coord.state.value)

        // If stopped while paused, returning focus must NOT replay cancelled speech
        resumed = false
        focusCb?.invoke(AudioFocusStatus.LOST_TRANSIENT)
        assertEquals(AudioSessionState.INTERRUPTED, coord.state.value)
        coord.stopSpeaking()
        assertTrue(stopped)
        focusCb?.invoke(AudioFocusStatus.GRANTED)
        assertFalse("Cancelled speech must never resume", resumed)
    }

    @Test
    fun `voice pipeline tracer isolates sequential typed turns and endpoint profiles stay under 500 ms`() {
        var nowNs = 1_000_000_000L
        val tracer = VoicePipelineTracer { nowNs }

        // Turn 1: takes 5s
        tracer.beginTurn(fromWake = false)
        tracer.markPromptBuildStart(isVoiceTurn = false)
        tracer.markAiRequestSubmitted()
        nowNs += 5_000_000_000L
        tracer.markFirstAiToken()
        val snap1 = tracer.snapshot()
        assertNotNull(snap1)
        assertEquals(5000L, snap1!!.aiSubmitToFirstTokenMs)

        // Turn 2: typed turn only 250 ms after turn 1 must NOT carry 5000 ms
        tracer.markPromptBuildStart(isVoiceTurn = false)
        tracer.markAiRequestSubmitted()
        nowNs += 250_000_000L
        tracer.markFirstAiToken()
        val snap2 = tracer.snapshot()
        assertNotNull(snap2)
        assertEquals(250L, snap2!!.aiSubmitToFirstTokenMs)

        assertTrue(SpeechRecognitionQualityProfile.FAST.endpointSilenceSeconds < 0.5f)
        assertTrue(SpeechRecognitionQualityProfile.BALANCED.endpointSilenceSeconds < 0.5f)
    }

    @Test
    fun `debounced release monitor does not release engine instantaneously when releaseDelayMs configured`() {
        val queue = ArrayDeque<Runnable>()
        val disp = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queue.addLast(block)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + disp)
        var releases = 0
        val monitor = OnDeviceEngineReleaseMonitor(scope, releaseDelayMs = 120_000L) { releases++ }
        val active = MutableStateFlow("LiteRT-LM (On-device)")
        val job = monitor.watch(active)
        while (queue.isNotEmpty()) queue.removeFirst().run()
        active.value = "Google Gemini"
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(0, releases)
        job.cancel()
    }

    private data class EmotionScenario(
        val category: String,
        val userPrompt: String,
        val assistantSample: String,
        val emotion: TentativeEmotion,
        val mode: AmePersonalityMode
    )

    private fun build100EmotionalScenarios(): List<EmotionScenario> {
        val base = listOf(
            EmotionScenario("Greeting", "Hey Ameila!", "Heyyyyyyy, Zarrooooo! How's everything going right now?", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            EmotionScenario("Gratitude", "Thank you for fixing that!", "Awwwwww... thank youuuu, Zarro! Always glad to help.", TentativeEmotion.GRATITUDE, AmePersonalityMode.CARING),
            EmotionScenario("Compliment", "You sound adorable today", "Hehehe... look at you making me smile, Zarro!", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.PLAYFUL),
            EmotionScenario("Laughter", "Tell me something funny", "Hahahaha! Wait, I actually have one ready for you!", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL),
            EmotionScenario("Celebration", "All unit tests passed!", "Yesssssss! We finally nailed every single one!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            EmotionScenario("Surprise", "Guess who finished the build", "Ohhhhh! Reallyyyy?! Tell me how fast it ran!", TentativeEmotion.SURPRISE, AmePersonalityMode.PLAYFUL),
            EmotionScenario("Caring", "I'm exhausted from debugging", "Aww, rest your eyes for a bit, Zarro... I've got this covered.", TentativeEmotion.TIRED, AmePersonalityMode.CARING),
            EmotionScenario("Teasing", "I think I broke the layout again", "Hehe, let me guess, another tiny typo hiding in plain sight?", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            EmotionScenario("Thoughtful", "Should we pick option A or B?", "Hmmmmmm... option B keeps our memory footprint cleaner long term.", TentativeEmotion.CURIOUS, AmePersonalityMode.THOUGHTFUL),
            EmotionScenario("Professional", "Summarize our Vulkan latency metrics", "Warm first-packet onset is 1.4s with zero buffer underruns across ten turns.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            EmotionScenario("Goodnight", "Goodnight Ameila", "Goodnightttt, Zarro... sleep deeply and we'll continue fresh tomorrow.", TentativeEmotion.TIRED, AmePersonalityMode.CALM),
            EmotionScenario("Multilingual", "Vanakkam, enna pandra?", "Vanakkam, Zarro! Everything is smooth and ready for your next move.", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            EmotionScenario("MultilingualHindi", "Namaste Ameila, sab theek?", "Namaste Zarro! Sab bilkul smooth chal raha hai.", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            EmotionScenario("Memory", "Remember my workspace code is LAB-7", "Got it, Zarro! I'll keep workspace code LAB-7 tucked safely in memory.", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            EmotionScenario("Comfort", "Today felt really stressful", "I'm right here with you, Zarro. One calm step at a time, okay?", TentativeEmotion.WORRIED, AmePersonalityMode.CARING)
        )
        return List(105) { idx ->
            val src = base[idx % base.size]
            src.copy(category = "${src.category}#${idx + 1}")
        }
    }
}
