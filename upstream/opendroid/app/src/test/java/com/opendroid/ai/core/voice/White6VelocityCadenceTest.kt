package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class White6VelocityCadenceTest {

    @Test
    fun spokenClauseSegmenterPreservesEmotionalPhraseUnityAndFollowUpCoherence() {
        val segmenter = SpokenClauseSegmenter()

        // Short excited exclamation under 14 chars stays linked with its follow-up thought
        val firstPass = segmenter.appendDelta("Awww! That actually worked ")
        assertTrue("Expected short interjection 'Awww!' to stay cohesive with following phrase, got $firstPass", firstPass.isEmpty())

        val flushed = firstPass + segmenter.flush()
        assertEquals(listOf("Awww! That actually worked"), flushed)

        // Single-word interjection like 'Wait!' stays bonded unless standalone long phrase
        val s2 = SpokenClauseSegmenter()
        val d1 = s2.appendDelta("Wait! Don't close that tab yet.")
        val all2 = d1 + s2.flush()
        assertEquals(1, all2.size)
        assertTrue(all2.first().contains("Wait!"))
    }

    @Test
    fun cadencePacingEngineSlowsForComfortSoftensBangsAndQuickensExcitement() {
        val comfort = CadencePacingEngine.planClauseCadence(
            clauseText = "I'm right here — take your time!",
            emotion = TentativeEmotion.TIRED,
            personalityMode = AmePersonalityMode.CARING,
            clauseIndex = 0,
            totalClauses = 2,
            profileConfig = PersonalityProfileConfig(cadenceEnabled = true, naturalPausesEnabled = true)
        )
        assertTrue("Comfort pace must slow noticeably below 0.96x, got ${comfort.targetVocalRate}", comfort.targetVocalRate < 0.96f)
        assertFalse("Comfort text softens abrupt dash", comfort.shapedClauseText.contains("—"))
        assertFalse("Comfort text softens sharp exclamation mark", comfort.shapedClauseText.contains("!"))
        assertTrue("Comfort post pause should breathe nicely", comfort.postPauseMs >= 150)

        val excited = CadencePacingEngine.planClauseCadence(
            clauseText = "Yesss, we finally did it!",
            emotion = TentativeEmotion.EXCITED,
            personalityMode = AmePersonalityMode.CELEBRATION,
            clauseIndex = 0,
            totalClauses = 2,
            profileConfig = PersonalityProfileConfig(cadenceEnabled = true, naturalPausesEnabled = true)
        )
        assertTrue("Excited pace should gently lift above 1.02x, got ${excited.targetVocalRate}", excited.targetVocalRate > 1.02f)
        assertTrue("Excited inter-clause gap stays crisp", excited.postPauseMs <= 80)

        val steady = CadencePacingEngine.planClauseCadence(
            clauseText = "I'm right here!",
            emotion = TentativeEmotion.TIRED,
            personalityMode = AmePersonalityMode.CARING,
            clauseIndex = 0,
            totalClauses = 1,
            profileConfig = PersonalityProfileConfig(cadenceEnabled = false)
        )
        assertEquals(1.0f, steady.targetVocalRate, 0.001f)
        assertEquals(0, steady.prePauseMs)
        assertEquals(0, steady.postPauseMs)
    }

    @Test
    fun cadenceAudioTimeScalerChangesDurationWhilePreservingPitchWithinTolerance() {
        val sr = 24_000
        val freqHz = 220.0
        val durationSec = 1.0
        val input = FloatArray((sr * durationSec).toInt()) { i ->
            (0.6 * sin(2.0 * PI * freqHz * i / sr)).toFloat()
        }

        val slower = CadenceAudioTimeScaler.applyPitchPreservingRate(input, sr, 0.90f)
        val faster = CadenceAudioTimeScaler.applyPitchPreservingRate(input, sr, 1.09f)

        assertTrue("Slower 0.90x output must be longer (${slower.size} vs ${input.size})", slower.size > input.size)
        assertTrue("Faster 1.09x output must be shorter (${faster.size} vs ${input.size})", faster.size < input.size)

        fun estimateHz(pcm: FloatArray): Double {
            var crossings = 0
            val start = (sr * 0.15).toInt()
            val end = (pcm.size - sr * 0.15).toInt().coerceAtLeast(start + 1)
            for (i in (start + 1) until end) {
                if (pcm[i - 1] <= 0f && pcm[i] > 0f) crossings += 1
            }
            val spanSec = (end - start).toDouble() / sr
            return crossings / spanSec
        }

        val slowerHz = estimateHz(slower)
        val fasterHz = estimateHz(faster)
        assertTrue("WSOLA slow must preserve pitch near 220 Hz, got $slowerHz", abs(slowerHz - freqHz) < 8.0)
        assertTrue("WSOLA fast must preserve pitch near 220 Hz, got $fasterHz", abs(fasterHz - freqHz) < 8.0)
    }

    @Test
    fun emotionalAudioComposerRespectsCadenceForEnhancedProsodyAndOriginalWhiteBaseline() {
        val enhanced = EmotionalAudioComposer.composePlan(
            rawResponseText = "Hey Zarro, you had a long day. Get some rest now.",
            emotion = TentativeEmotion.WORRIED,
            personalityMode = AmePersonalityMode.CARING,
            profileConfig = PersonalityProfileConfig(
                hybridExpressionsEnabled = false,
                cadenceEnabled = true,
                naturalPausesEnabled = true
            ),
            mode = WhiteExpressionMode.ENHANCED_PROSODY
        )
        val speechRates = enhanced.events.filterIsInstance<AudioComposerEvent.Speech>().map { it.speedMultiplier }
        assertTrue("ENHANCED_PROSODY with CADENCE must modulate vocal rate", speechRates.any { it < 0.96f })

        val baseline = EmotionalAudioComposer.composePlan(
            rawResponseText = "Hey Zarro, you had a long day. Get some rest now.",
            emotion = TentativeEmotion.WORRIED,
            personalityMode = AmePersonalityMode.CARING,
            profileConfig = PersonalityProfileConfig(
                hybridExpressionsEnabled = false,
                cadenceEnabled = true,
                naturalPausesEnabled = true
            ),
            mode = WhiteExpressionMode.ORIGINAL_WHITE
        )
        assertTrue(
            "ORIGINAL_WHITE must keep flat 1.0f rate without pauses",
            baseline.events.all { it is AudioComposerEvent.Speech && abs(it.speedMultiplier - 1.0f) < 0.001f }
        )
    }

    @Test
    fun pipelineTracerSeparatesCachedReactionFromFirstMeaningfulSpeechAndTracksTenStages() {
        var nowNs = 1_000_000_000L
        val tracer = VoicePipelineTracer(nanoClock = { nowNs })

        val turn = tracer.beginTurn(fromWake = true)
        nowNs += 25_000_000L
        tracer.markMicActivated(turn)
        nowNs += 120_000_000L
        tracer.markFirstSpeechSample(turn)
        nowNs += 500_000_000L
        tracer.markLastUserSpeech(turn)
        nowNs += 180_000_000L
        tracer.markSpeechEndpoint(turn)
        tracer.markAsrInit(cold = false, durationMs = 12L, turnId = turn)
        nowNs += 95_000_000L
        tracer.markFinalTranscript(turn)
        nowNs += 5_000_000L
        tracer.markPromptBuildStart()
        nowNs += 15_000_000L
        tracer.markAiRequestSubmitted(turn)
        nowNs += 240_000_000L
        tracer.markFirstAiToken()
        nowNs += 60_000_000L
        tracer.markFirstSpeakableClause()
        tracer.markTtsInit(cold = false, durationMs = 8L)
        nowNs += 10_000_000L
        tracer.markTtsSynthStart()

        // Cached expression asset plays FIRST while Kokoro GPU synthesizes clause 1:
        nowNs += 25_000_000L
        tracer.markCachedReactionPlaybackStart()

        val midSnap = tracer.snapshot()
        assertNotNull(midSnap)
        assertNotNull("Cached reaction timestamp must be populated", midSnap!!.cachedReactionPlaybackMs)
        assertNull(
            "Cached reaction audio MUST NOT masquerade as firstMeaningfulSpeechPlaybackMs",
            midSnap.firstMeaningfulSpeechPlaybackMs
        )

        // Now actual first Kokoro GPU PCM arrives and starts playback:
        nowNs += 110_000_000L
        tracer.markFirstGeneratedAudio()
        nowNs += 15_000_000L
        tracer.markMeaningfulSpeechPlaybackStart()
        nowNs += 450_000_000L
        tracer.markPlaybackCompleted(underruns = 0)
        tracer.recordCancellationMs(14L)

        val finalSnap = tracer.snapshot()!!
        assertEquals(25L, finalSnap.wakeToMicMs)
        assertEquals(120L, finalSnap.micToFirstSpeechMs)
        assertEquals(180L, finalSnap.lastSpeechToEndpointMs)
        assertEquals(95L, finalSnap.asrDecodeMs)
        assertEquals(15L, finalSnap.promptBuildMs)
        assertEquals(240L, finalSnap.aiSubmitToFirstTokenMs)
        assertEquals(300L, finalSnap.aiSubmitToFirstClauseMs)
        assertEquals(135L, finalSnap.ttsSynthStartToFirstPcmMs)
        assertEquals(35L, finalSnap.cachedReactionPlaybackMs)
        assertEquals(575L, finalSnap.firstMeaningfulSpeechPlaybackMs)
        assertEquals(14L, finalSnap.cancellationResponseMs)
        assertEquals(0, finalSnap.underrunCount)
    }

    @Test
    fun velocityProfilesAndZarroCustomPronunciationStayConsistent() {
        assertEquals(4, VelocityPerformanceProfile.INSTANT.targetSteps)
        assertEquals(8, VelocityPerformanceProfile.EVERYDAY.targetSteps)
        assertEquals(16, VelocityPerformanceProfile.EXPRESSIVE.targetSteps)
        assertEquals(32, VelocityPerformanceProfile.ULTRA.targetSteps)

        val rendered = ExpressiveSpeechRenderer.render(
            rawResponseText = "Hey Zarro! Ready for your math study?",
            forKokoroBackend = true
        )
        assertTrue(
            "Zarro custom pronunciation 'Zah-roh' must remain preserved after CADENCE rendering",
            rendered.normalizedSpokenText.contains("Zah-roh")
        )
    }
}
