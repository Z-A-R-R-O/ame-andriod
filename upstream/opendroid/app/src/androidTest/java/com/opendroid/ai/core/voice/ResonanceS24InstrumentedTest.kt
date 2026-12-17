package com.opendroid.ai.core.voice

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.cognition.NexusVoiceCommandRouter
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Physical Galaxy S24 verification for PHASE A — RESONANCE:
 * Exercises the real production Hilt singletons inside com.zarro.ame:
 * - Typed voice commands ("Can you speak?", "Read your last message.", "Stop speaking.")
 *   routing through AgentLoop -> AudioSessionCoordinator -> TextToSpeechEngine -> AudioTrack
 *   without requiring OpenDroidService or RECORD_AUDIO.
 * - Real clause streaming speech output (beginSpeechStream -> enqueueSpeechClause -> finishSpeechStream)
 *   producing actual SPEAKING playback onset on S24 hardware.
 * - Replay and immediate Stop Speaking cancellation + ResponseModalityPolicy suppression checks.
 */
@RunWith(AndroidJUnit4::class)
class ResonanceS24InstrumentedTest {

    companion object {
        private const val TAG = "RESONANCE_S24"
    }

    private suspend fun awaitStage(
        coordinator: AudioSessionCoordinator,
        timeoutMs: Long,
        predicate: (VoicePlaybackStatus) -> Boolean
    ): VoicePlaybackStatus? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val status = coordinator.playbackStatus.value
            if (predicate(status)) return status
            delay(25L)
        }
        return null
    }

    @Test
    fun realAgentVoiceCommandAndClauseStreamingSpeakAudiblyOnS24() = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(
            targetContext.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val agentLoop = entryPoint.agentLoop()
        val coordinator = entryPoint.audioCoordinator()
        val conversationRepo = entryPoint.conversationRepository()
        val settingsRepo = entryPoint.settingsRepository()

        val savedConfig = settingsRepo.llmConfig.first()
        val testSessionId = conversationRepo.createSession("__resonance_s24_qual__")
        try {
            settingsRepo.updateConfig {
                it.copy(
                    responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
                    voiceOutputMuted = false
                )
            }
            val modelsRoot = File(targetContext.filesDir, "voice_models")
            val omniPresent = File(modelsRoot, "omnivoice-gguf").exists()
            val kokoroPresent = File(modelsRoot, "kokoro-int8-multi-lang-v1_0").exists()
            Log.i(TAG, "S24 voice models staged: omnivoice=$omniPresent kokoro=$kokoroPresent")

            // 1. Typed owner command: "Can you speak?" -> real AgentLoop -> real AudioTrack playback
            val tCmdStart = SystemClock.elapsedRealtime()
            agentLoop.processQuery("Can you speak?", targetContext, explicitSessionId = testSessionId)

            val speakingStatus = awaitStage(coordinator, timeoutMs = 15_000L) {
                it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
            }
            assertNotNull("Expected VoicePlaybackStage.SPEAKING within 15s for 'Can you speak?'", speakingStatus)
            assertEquals("Unexpected voice failure: ${speakingStatus?.failureReason}", VoicePlaybackStage.SPEAKING, speakingStatus?.stage)
            val onsetCmdMs = SystemClock.elapsedRealtime() - tCmdStart
            val am = targetContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            Log.i(TAG, "COMMAND_SPEAK onsetMs=$onsetCmdMs backend='${speakingStatus?.backendLabel}' musicActive=${am.isMusicActive}")

            val doneStatus = awaitStage(coordinator, timeoutMs = 20_000L) {
                it.stage == VoicePlaybackStage.IDLE
            }
            assertNotNull("Expected playback to complete cleanly back to IDLE", doneStatus)
            assertTrue("Expected non-null lastSpokenMessageId", !doneStatus?.lastSpokenMessageId.isNullOrBlank())

            // Wait for AgentLoop state to settle back to Idle cleanly
            val settledDeadline = SystemClock.elapsedRealtime() + 3000L
            while (agentLoop.agentState.value is AgentState.Speaking && SystemClock.elapsedRealtime() < settledDeadline) {
                delay(20L)
            }
            assertTrue("Expected AgentLoop to leave Speaking state after playback finishes", agentLoop.agentState.value !is AgentState.Speaking)

            // 2. Clause streaming regression check through real TextToSpeechEngine -> S24 hardware
            val streamMsgId = UUID.randomUUID().toString()
            val tStreamStart = SystemClock.elapsedRealtime()
            val uttId = coordinator.beginSpeechStream(messageId = streamMsgId)
            assertTrue("beginSpeechStream must return utteranceId", uttId.isNotBlank())
            coordinator.enqueueSpeechClause(uttId, "Heeyyy Zarro!")
            coordinator.enqueueSpeechClause(uttId, "Short clause streaming is crystal clear now.")
            coordinator.finishSpeechStream(uttId)

            val streamSpeaking = awaitStage(coordinator, timeoutMs = 15_000L) {
                it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
            }
            assertNotNull("Expected streamed clauses to reach SPEAKING", streamSpeaking)
            assertEquals("Stream failure: ${streamSpeaking?.failureReason}", VoicePlaybackStage.SPEAKING, streamSpeaking?.stage)
            assertEquals(streamMsgId, streamSpeaking?.activeMessageId)
            val streamOnsetMs = SystemClock.elapsedRealtime() - tStreamStart
            Log.i(TAG, "STREAM_SPEAK onsetMs=$streamOnsetMs backend='${streamSpeaking?.backendLabel}'")

            // 3. Immediate Stop Speaking interruption check
            val tStopStart = SystemClock.elapsedRealtime()
            coordinator.stopSpeaking()
            val stoppedStatus = awaitStage(coordinator, timeoutMs = 2000L) {
                it.stage == VoicePlaybackStage.IDLE
            }
            val stopMs = SystemClock.elapsedRealtime() - tStopStart
            assertNotNull("Expected stopSpeaking() to return to IDLE promptly", stoppedStatus)
            Log.i(TAG, "STOP_SPEAK settleMs=$stopMs")

            // 4. Replay + TEXT_ONLY policy verification
            val replayId = coordinator.replayMessage(messageId = streamMsgId, text = "Replaying this reply for you.")
            assertTrue("replayMessage must succeed even after stop", replayId.isNotBlank())
            val replaySpeaking = awaitStage(coordinator, timeoutMs = 15_000L) {
                it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
            }
            assertEquals(VoicePlaybackStage.SPEAKING, replaySpeaking?.stage)
            coordinator.stopSpeaking()
            awaitStage(coordinator, timeoutMs = 2000L) { it.stage == VoicePlaybackStage.IDLE }

            assertEquals(
                false,
                NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                    policy = ResponseModalityPolicy.TEXT_ONLY,
                    muted = false,
                    inputWasVoice = false,
                    explicitSpeechRequested = false
                )
            )
            // Verify user & assistant messages were saved to the test chat cleanly
            val msgs = conversationRepo.getMessages(testSessionId).first()
            assertTrue(msgs.any { it.sender == ChatMessage.Sender.AGENT && it.text.contains("Voice playback is active") })
        } finally {
            coordinator.stopSpeaking()
            conversationRepo.deleteSession(testSessionId)
            settingsRepo.updateConfig { savedConfig }
        }
    }
}
