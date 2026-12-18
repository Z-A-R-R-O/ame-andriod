package com.opendroid.ai.core.lovq

import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraExperienceReducer
import com.opendroid.ai.core.aora.AoraState
import com.opendroid.ai.core.aora.AoraStatusSnapshot
import com.opendroid.ai.core.aora.AoraTaskSnapshot
import com.opendroid.ai.core.aora.EdgeActivityLighting
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LovqArchitectureTest {

    @Test
    fun soulMotionCatalogIncludesAll40Presets12SoulAnd6PersonalityClips() {
        assertEquals(40, LovqCatalog.PRESETS.size)
        assertEquals(12, LovqCatalog.SOUL_CLIPS.values.count { !it.isPersonalityStory })
        assertEquals(6, LovqCatalog.SOUL_CLIPS.values.count { it.isPersonalityStory })
        assertEquals(9, LovqCatalog.SPEECH_EMOTIONS.size)
    }

    @Test
    fun blinkOpennessMatches240msContinuousEnvelope() {
        assertEquals(1f, LovqMath.blinkOpenness(-0.1f), 0.001f)
        assertTrue(LovqMath.blinkOpenness(0.05f) in 0.05f..0.95f)
        assertEquals(0f, LovqMath.blinkOpenness(0.11f), 0.001f)
        assertTrue(LovqMath.blinkOpenness(0.18f) in 0.05f..0.95f)
        assertEquals(1f, LovqMath.blinkOpenness(0.25f), 0.001f)
    }

    @Test
    fun motionEngineHandlesStatesTouchAndZeroBackgroundWork() {
        val engine = LovqMotionEngine(Random(7))
        assertTrue(engine.handleTouch("single"))
        val p1 = engine.step(0.03f)
        assertFalse(p1.activeClipLabel.isNullOrBlank())

        engine.setState(LovqState.LISTENING)
        val listenPose = engine.step(0.05f)
        assertEquals(LovqState.LISTENING, listenPose.state)

        engine.setState(LovqState.THINKING)
        repeat(6) { engine.step(0.05f) }
        val thinkPose = engine.step(0.05f)
        assertEquals(LovqState.THINKING, thinkPose.state)
        assertTrue("Expected thinking gaze right/up", thinkPose.gaze > 0.1f)

        val shared = LovqSharedController()
        assertFalse(shared.hasVisibleConsumers())
        val dormantPose = shared.stepFrameIfVisible()
        assertEquals(0f, dormantPose.open, 0.001f)
        shared.acquireSurface()
        assertTrue(shared.hasVisibleConsumers())
        shared.releaseSurface()
        assertFalse(shared.hasVisibleConsumers())
    }

    @Test
    fun liveVoiceClockRejectsStaleSessionsAndRespondsToBloomEmotion() {
        var now = 1_000L
        val clock = LiveVoiceClock { now }
        val s1 = clock.begin()
        val s2 = clock.begin()
        assertFalse("Stale session s1 must be rejected after s2 begins", clock.update(s1, 100L, 1L, 0.6f))
        assertTrue(clock.update(s2, 120L, 1L, 0.72f, viseme = LovqViseme.A))

        val sample = clock.sample()!!
        assertEquals(LovqViseme.A, sample.first)
        assertEquals(0.72f, sample.second, 0.01f)

        now += 350L // stale frame window exceeded -> mouth cleanly closes
        val stalledSample = clock.sample()!!
        assertEquals(LovqViseme.REST, stalledSample.first)
        assertEquals(0f, stalledSample.second, 0.001f)

        assertEquals("joyful", LovqCatalog.mapBloomToSpeechEmotion(TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY))
        assertEquals("concerned", LovqCatalog.mapBloomToSpeechEmotion(TentativeEmotion.WORRIED, AmePersonalityMode.CARING))
    }

    @Test
    fun experienceReducerEnforcesPriorityAndPreservesTasksAcrossPanelMinimize() {
        val tasks = listOf(AoraTaskSnapshot("t1", "Analyzing", startedAtMs = 10L))
        val cfg = AoraEdgeConfig()

        // Background task running with panel closed -> WORKING
        val working = AoraExperienceReducer.reduceActivity(
            voice = AudioSessionSnapshot(hasMicPermission = true, state = AudioSessionState.STANDBY),
            aora = AoraStatusSnapshot(state = AoraState.ZERO),
            tasks = tasks,
            panelOpen = false,
            pendingTransient = null,
            config = cfg
        )
        assertEquals(EdgeActivityLighting.WORKING, working)

        // Foreground speaking outranks background task while preserving tasks
        val speaking = AoraExperienceReducer.reduceActivity(
            voice = AudioSessionSnapshot(hasMicPermission = true, state = AudioSessionState.SPEAKING),
            aora = AoraStatusSnapshot(state = AoraState.SPEAKING),
            tasks = tasks,
            panelOpen = true,
            pendingTransient = null,
            config = cfg
        )
        assertEquals(EdgeActivityLighting.SPEAKING, speaking)

        // Idle & panel closed -> IDLE (zero perimeter animation)
        val idle = AoraExperienceReducer.reduceActivity(
            voice = AudioSessionSnapshot(hasMicPermission = true, state = AudioSessionState.DISABLED),
            aora = AoraStatusSnapshot(state = AoraState.DISABLED),
            tasks = emptyList(),
            panelOpen = false,
            pendingTransient = null,
            config = cfg
        )
        assertEquals(EdgeActivityLighting.IDLE, idle)

        // Warm follow-up ECHO window with closed panel -> subtle ECHO presence (non-animating perimeter)
        val echo = AoraExperienceReducer.reduceActivity(
            voice = AudioSessionSnapshot(hasMicPermission = true, state = AudioSessionState.STANDBY),
            aora = AoraStatusSnapshot(state = AoraState.ECHO),
            tasks = emptyList(),
            panelOpen = false,
            pendingTransient = null,
            config = cfg
        )
        assertEquals(EdgeActivityLighting.ECHO, echo)
        assertFalse(echo.animatesPerimeter)

        // DND / Power Saver suppresses background WORKING glow without dropping foreground voice
        val quietSuppressed = AoraExperienceReducer.reduceActivity(
            voice = AudioSessionSnapshot(hasMicPermission = true, state = AudioSessionState.STANDBY),
            aora = AoraStatusSnapshot(state = AoraState.ZERO),
            tasks = tasks,
            panelOpen = false,
            pendingTransient = null,
            config = cfg,
            dndQuietActive = true
        )
        assertEquals(EdgeActivityLighting.IDLE, quietSuppressed)
    }
}
