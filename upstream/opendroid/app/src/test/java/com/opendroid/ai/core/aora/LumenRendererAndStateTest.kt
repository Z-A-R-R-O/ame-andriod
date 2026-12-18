package com.opendroid.ai.core.aora

import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LumenRendererAndStateTest {

    @Test
    fun standbyReadyAndEchoAreCompletelyInvisibleWithZeroFrameCallbacks() {
        val cfg = AoraEdgeConfig()
        for (state in listOf(EdgeActivityLighting.IDLE, EdgeActivityLighting.READY, EdgeActivityLighting.ECHO)) {
            val frame = LumenRenderer.computeFrame(
                activity = state,
                elapsedMs = 200L,
                smoothedAudioAmp = 0.8f,
                vadActive = true,
                config = cfg,
                reducedMotion = false
            )
            assertTrue("Expected $state to be invisible at rest", frame.isInvisible)
            assertFalse("Expected zero continuous frame loop for $state", frame.needsContinuousFrames)
        }
    }

    @Test
    fun wakeFlashRisesCinematicallyAndDecaysToInvisibleWithoutEndlessLoop() {
        val cfg = AoraEdgeConfig(wakeFlashIntensityPct = 95)
        val attackFrame = LumenRenderer.computeFrame(
            activity = EdgeActivityLighting.WAKE_VERIFIED,
            elapsedMs = 70L,
            smoothedAudioAmp = 0f,
            vadActive = false,
            config = cfg,
            reducedMotion = false
        )
        assertTrue(attackFrame.coreAlpha > 0.65f)
        assertTrue(attackFrame.glowAlpha > 0.65f)
        assertTrue(attackFrame.needsContinuousFrames)

        val finishedFrame = LumenRenderer.computeFrame(
            activity = EdgeActivityLighting.WAKE_VERIFIED,
            elapsedMs = LumenRenderer.WAKE_FLASH_DURATION_MS + 10L,
            smoothedAudioAmp = 0f,
            vadActive = false,
            config = cfg,
            reducedMotion = false
        )
        assertTrue("Wake flash must settle completely after duration", finishedFrame.isInvisible)
        assertFalse(finishedFrame.needsContinuousFrames)
    }

    @Test
    fun listeningAndSpeakingReactToAudioAmplitudeSmoothly() {
        val cfg = AoraEdgeConfig(lightingPct = 80, audioSensitivity = 1.5f)
        val smoother = LumenSignalSmoother()
        val quietAmp = smoother.updateAudio(0.01f, cfg.audioSensitivity, vadActive = false)
        val quietListen = LumenRenderer.computeFrame(EdgeActivityLighting.LISTENING, 300L, quietAmp, false, cfg, false)

        val loudAmp = smoother.updateAudio(0.85f, cfg.audioSensitivity, vadActive = true)
        val loudListen = LumenRenderer.computeFrame(EdgeActivityLighting.LISTENING, 320L, loudAmp, true, cfg, false)
        assertTrue("Loud VAD speech must produce stronger perimeter luminance", loudListen.coreAlpha > quietListen.coreAlpha)

        val speakQuiet = LumenRenderer.computeFrame(EdgeActivityLighting.SPEAKING, 300L, 0.05f, false, cfg, false)
        val speakLoud = LumenRenderer.computeFrame(EdgeActivityLighting.SPEAKING, 320L, 0.90f, false, cfg, false)
        assertTrue("Speaking playback amplitude must drive perimeter luminance", speakLoud.coreAlpha > speakQuiet.coreAlpha)
    }

    @Test
    fun thinkingWorkingLearningApprovalCompleteErrorAndInterruptedBehaveCorrectly() {
        val cfg = AoraEdgeConfig()
        val t0 = LumenRenderer.computeFrame(EdgeActivityLighting.THINKING, 0L, 0f, false, cfg, false)
        val t1 = LumenRenderer.computeFrame(EdgeActivityLighting.THINKING, 750L, 0f, false, cfg, false)
        assertNotNull(t0.travelHeadFraction)
        assertNotNull(t1.travelHeadFraction)
        assertTrue("Thinking segment must advance around perimeter", t1.travelHeadFraction != t0.travelHeadFraction)

        val working = LumenRenderer.computeFrame(EdgeActivityLighting.WORKING, 600L, 0f, false, cfg, false)
        assertNotNull(working.travelHeadFraction)
        assertTrue(working.travelAlpha < t0.travelAlpha)

        val learning = LumenRenderer.computeFrame(EdgeActivityLighting.LEARNING, 1600L, 0f, false, cfg, false)
        assertNull(learning.travelHeadFraction)
        assertTrue(learning.coreAlpha > 0.1f && learning.needsContinuousFrames)

        val approval = LumenRenderer.computeFrame(EdgeActivityLighting.APPROVAL_REQUIRED, 750L, 0f, false, cfg, false)
        assertTrue(approval.coreAlpha > 0.25f)

        val doneEnd = LumenRenderer.computeFrame(EdgeActivityLighting.COMPLETE, LumenRenderer.COMPLETE_FLASH_DURATION_MS + 5L, 0f, false, cfg, false)
        assertTrue(doneEnd.isInvisible)
        assertFalse(doneEnd.needsContinuousFrames)

        val errPulse1 = LumenRenderer.computeFrame(EdgeActivityLighting.ERROR, 190L, 0f, false, cfg, false)
        val errEnd = LumenRenderer.computeFrame(EdgeActivityLighting.ERROR, LumenRenderer.ERROR_PULSE_DURATION_MS + 5L, 0f, false, cfg, false)
        assertTrue(errPulse1.coreAlpha > 0.2f)
        assertTrue(errEnd.isInvisible)

        val intMid = LumenRenderer.computeFrame(EdgeActivityLighting.INTERRUPTED, 80L, 0f, false, cfg, false)
        val intEnd = LumenRenderer.computeFrame(EdgeActivityLighting.INTERRUPTED, LumenRenderer.INTERRUPTED_DECAY_DURATION_MS + 5L, 0f, false, cfg, false)
        assertTrue(intMid.coreAlpha > 0f)
        assertTrue(intEnd.isInvisible)
    }

    @Test
    fun reducedMotionAndPerStateTogglesRespectOwnerConfiguration() {
        val cfg = AoraEdgeConfig(
            edgeThinkingLightingEnabled = false,
            edgeLearningLightingEnabled = false
        )
        val blockedThinking = LumenRenderer.computeFrame(EdgeActivityLighting.THINKING, 400L, 0f, false, cfg, false)
        assertTrue(blockedThinking.isInvisible)

        val blockedLearning = LumenRenderer.computeFrame(EdgeActivityLighting.LEARNING, 400L, 0f, false, cfg, false)
        assertTrue(blockedLearning.isInvisible)

        val reducedListen = LumenRenderer.computeFrame(EdgeActivityLighting.LISTENING, 400L, 0.5f, true, AoraEdgeConfig(reducedMotion = true), true)
        assertFalse(reducedListen.isInvisible)
        assertFalse("Reduced motion must not schedule continuous frame callbacks", reducedListen.needsContinuousFrames)

        val clamped = AoraEdgeConfig(strokeThicknessDp = 9.0f, glowSoftnessPct = 200, audioSensitivity = 9.0f).normalized()
        assertEquals(2.4f, clamped.strokeThicknessDp, 0.001f)
        assertEquals(100, clamped.glowSoftnessPct)
        assertEquals(2.5f, clamped.audioSensitivity, 0.001f)
    }

    @Test
    fun reducerHonorsLumenPriorityAndQuietBatterySuppression() {
        val baseVoice = AudioSessionSnapshot(hasMicPermission = true, emergencyStopped = false, state = AudioSessionState.STANDBY)
        val aoraStandby = AoraStatusSnapshot(state = AoraState.ZERO)
        val cfg = AoraEdgeConfig()

        // Approval outranks listening/working
        val approval = AoraExperienceReducer.reduceActivity(
            voice = baseVoice.copy(state = AudioSessionState.LISTENING),
            aora = aoraStandby,
            tasks = listOf(AoraTaskSnapshot("t1", "Task")),
            panelOpen = true,
            pendingTransient = null,
            config = cfg,
            hasPendingApproval = true
        )
        assertEquals(EdgeActivityLighting.APPROVAL_REQUIRED, approval)

        // Mentor active triggers LEARNING when idle
        val learning = AoraExperienceReducer.reduceActivity(
            voice = baseVoice,
            aora = aoraStandby,
            tasks = emptyList(),
            panelOpen = false,
            pendingTransient = null,
            config = cfg,
            activeMentorSessions = 1
        )
        assertEquals(EdgeActivityLighting.LEARNING, learning)

        // DND suppresses background WORKING and LEARNING cleanly
        val suppressedUnderDnd = AoraExperienceReducer.reduceActivity(
            voice = baseVoice,
            aora = aoraStandby,
            tasks = listOf(AoraTaskSnapshot("t1", "Task")),
            panelOpen = false,
            pendingTransient = null,
            config = cfg,
            dndQuietActive = true,
            activeMentorSessions = 1
        )
        assertEquals(EdgeActivityLighting.IDLE, suppressedUnderDnd)

        // Thinking perimeter activates ONLY when agentThinking is true (never on sub-5ms REFLEX handoff)
        val noSpuriousThinking = AoraExperienceReducer.reduceActivity(
            voice = baseVoice.copy(state = AudioSessionState.THINKING),
            aora = aoraStandby,
            tasks = emptyList(),
            panelOpen = true,
            pendingTransient = null,
            config = cfg,
            agentThinking = false
        )
        assertEquals(EdgeActivityLighting.TRANSCRIBING, noSpuriousThinking)

        val genuineThinking = AoraExperienceReducer.reduceActivity(
            voice = baseVoice.copy(state = AudioSessionState.THINKING),
            aora = aoraStandby,
            tasks = emptyList(),
            panelOpen = true,
            pendingTransient = null,
            config = cfg,
            agentThinking = true
        )
        assertEquals(EdgeActivityLighting.THINKING, genuineThinking)
    }
}
