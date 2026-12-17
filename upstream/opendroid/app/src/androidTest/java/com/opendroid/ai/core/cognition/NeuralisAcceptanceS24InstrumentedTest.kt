package com.opendroid.ai.core.cognition

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.ResponseModalityPolicy
import com.opendroid.ai.core.voice.VoicePlaybackStage
import com.opendroid.ai.core.voice.VoicePlaybackStatus
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * NEURALIS Section 02 — Real-World Conversational Acceptance Test on Samsung Galaxy S24.
 * Audits the live production Chat / AgentLoop / AudioSessionCoordinator / LiteRT-LM & configured
 * cloud providers inside com.zarro.ame before MNEMOSYNE ULTRA / REFLEX ULTRA expansion.
 */
@RunWith(AndroidJUnit4::class)
class NeuralisAcceptanceS24InstrumentedTest {

    companion object {
        private const val TAG = "NEURALIS_ACCEPT_S24"
    }

    private suspend fun awaitPlaybackStage(
        coordinator: AudioSessionCoordinator,
        timeoutMs: Long,
        predicate: (VoicePlaybackStatus) -> Boolean
    ): VoicePlaybackStatus? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val s = coordinator.playbackStatus.value
            if (predicate(s)) return s
            delay(25L)
        }
        return null
    }

    @Test
    fun realProductionConversationAuditionOfflineAndControlsOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val agentLoop = entry.agentLoop()
        val coordinator = entry.audioCoordinator()
        val repo = entry.conversationRepository()
        val settingsRepo = entry.settingsRepository()
        val origin = entry.originLocalEngine()

        val savedCfg = settingsRepo.llmConfig.first()
        val configuredCloudProviders = savedCfg.apiKeys
            .filterValues { it.isNotBlank() }
            .keys
            .map { ProviderCatalog.canonicalName(it) }
            .distinct()
        Log.i(
            TAG,
            "CONFIG activeProvider=${savedCfg.activeProvider} activeModel=${savedCfg.activeModel} " +
                "mode=${savedCfg.modelExecutionMode} configuredCloudKeys=$configuredCloudProviders " +
                "micPerm=${coordinator.snapshot.value.hasMicPermission} audioState=${coordinator.snapshot.value.state}"
        )

        val sessionId = repo.createSession("__neuralis_accept_s24__")
        try {
            // 1. Switch to offline ORIGIN Qwen2.5-0.5B and run FULL typed query -> AgentLoop -> BLOOM ULTRA -> RESONANCE -> ANGELIC
            settingsRepo.updateConfig {
                it.copy(
                    activeProvider = "LiteRT-LM (On-device)",
                    activeModel = "qwen-2.5-0.5b-it-litert",
                    modelExecutionMode = ModelExecutionMode.MANUAL,
                    aiResponseProfile = AiResponseProfile.INSTANT,
                    responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK,
                    voiceOutputMuted = false
                )
            }
            assertTrue("Expected Qwen2.5-0.5B ready on S24", origin.isAnyOriginModelReady())

            val tTurn0 = SystemClock.elapsedRealtime()
            agentLoop.processQuery("Hi Ameila, what is your name and this app?", ctx, explicitSessionId = sessionId)

            val speaking = awaitPlaybackStage(coordinator, 20_000L) {
                it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
            }
            assertNotNull("Expected typed offline chat turn to trigger SPEAKING", speaking)
            assertEquals("Unexpected voice error: ${speaking?.failureReason}", VoicePlaybackStage.SPEAKING, speaking?.stage)
            val onsetMs = SystemClock.elapsedRealtime() - tTurn0
            assertTrue("Expected ANGELIC signature voice active, got ${speaking?.backendLabel}", speaking!!.backendLabel.contains("ANGELIC") || speaking.backendLabel.contains("Kokoro"))

            val msgsAfterOffline = repo.getMessages(sessionId).first()
            val assistantReply = msgsAfterOffline.lastOrNull { it.sender == ChatMessage.Sender.AGENT }
            assertNotNull("Expected persisted AGENT reply", assistantReply)
            assertFalse("Reply must not identify as OpenDroid", assistantReply!!.text.contains("I'm OpenDroid", ignoreCase = true))
            Log.i(TAG, "OFFLINE_CHAT onsetMs=$onsetMs backend='${speaking.backendLabel}' reply='${assistantReply.text.take(140)}'")

            // 2. Stop + Replay + Mute controls
            coordinator.stopSpeaking()
            val idleAfterStop = awaitPlaybackStage(coordinator, 2500L) { it.stage == VoicePlaybackStage.IDLE }
            assertNotNull("Expected IDLE after stop", idleAfterStop)

            val replayId = coordinator.replayMessage(messageId = assistantReply.id, text = assistantReply.text)
            assertTrue("Replay must start cleanly", replayId.isNotBlank())
            val replaySpeaking = awaitPlaybackStage(coordinator, 15_000L) {
                it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
            }
            assertEquals(VoicePlaybackStage.SPEAKING, replaySpeaking?.stage)
            coordinator.stopSpeaking()
            awaitPlaybackStage(coordinator, 2500L) { it.stage == VoicePlaybackStage.IDLE }

            // 3. Mute suppresses automatic playback on a subsequent typed message
            settingsRepo.updateConfig { it.copy(voiceOutputMuted = true) }
            agentLoop.processQuery("Give a short goodnight message.", ctx, explicitSessionId = sessionId)
            val doneDeadline = SystemClock.elapsedRealtime() + 12_000L
            while (SystemClock.elapsedRealtime() < doneDeadline) {
                val count = repo.getMessages(sessionId).first().count { it.sender == ChatMessage.Sender.AGENT }
                if (count >= 2) break
                delay(100L)
            }
            delay(400L)
            assertEquals(VoicePlaybackStage.IDLE, coordinator.playbackStatus.value.stage)
            Log.i(TAG, "CONTROLS replay+stop+mute verified cleanly")

            // 4. Verify AudioSessionCoordinator microphone readiness & clean dictation lifecycle
            val micReady = coordinator.refreshMicPermission()
            assertTrue("Expected RECORD_AUDIO permission granted on S24", micReady)
            val micToken = coordinator.startDictation(
                onPartialResult = {},
                onResult = {},
                onError = { err -> Log.i(TAG, "MIC_DICTATION callback err=$err") }
            )
            assertNotNull("Expected dictation session token on S24", micToken)
            val stateDuringMic = coordinator.snapshot.value.state
            coordinator.cancelDictation(micToken)
            delay(150L)
            val stateAfterMicCancel = coordinator.snapshot.value.state
            Log.i(TAG, "MIC_LIFECYCLE micReady=$micReady token=$micToken during=$stateDuringMic afterCancel=$stateAfterMicCancel")

            // 5. If a real cloud provider credential exists on device, verify cloud turn + identity preservation + audible playback too
            if (configuredCloudProviders.isNotEmpty()) {
                val cloudName = configuredCloudProviders.first()
                val cloudModel = savedCfg.selectedModelFor(cloudName)
                    .ifBlank { "gemini-2.5-flash" }
                settingsRepo.updateConfig {
                    it.copy(
                        activeProvider = cloudName,
                        activeModel = cloudModel,
                        modelExecutionMode = ModelExecutionMode.MANUAL,
                        voiceOutputMuted = false,
                        responseModalityPolicy = ResponseModalityPolicy.ALWAYS_SPEAK
                    )
                }
                val tCloud0 = SystemClock.elapsedRealtime()
                agentLoop.processQuery("Hi Ameila! Reply in one warm sentence.", ctx, explicitSessionId = sessionId)
                val cloudSpeak = awaitPlaybackStage(coordinator, 25_000L) {
                    it.stage == VoicePlaybackStage.SPEAKING || it.stage == VoicePlaybackStage.FAILED
                }
                val cloudMsgs = repo.getMessages(sessionId).first()
                val lastCloudAgentMsg = cloudMsgs.lastOrNull { it.sender == ChatMessage.Sender.AGENT }
                val errState = agentLoop.chatError.value
                Log.i(
                    TAG,
                    "CLOUD_CHAT provider=$cloudName model=$cloudModel stage=${cloudSpeak?.stage} agentState=${agentLoop.agentState.value} " +
                        "chatErr='$errState' elapsedMs=${SystemClock.elapsedRealtime() - tCloud0} " +
                        "msgCount=${cloudMsgs.size} lastReply='${lastCloudAgentMsg?.text?.take(140)}'"
                )
                assertEquals("Expected cloud turn ($cloudName/$cloudModel) to trigger SPEAKING: $errState", VoicePlaybackStage.SPEAKING, cloudSpeak?.stage)
                assertNotNull("Expected persisted cloud AGENT reply", lastCloudAgentMsg)
                assertFalse("Cloud reply must not identify as OpenDroid", lastCloudAgentMsg!!.text.contains("I'm OpenDroid", ignoreCase = true))
                coordinator.stopSpeaking()
            } else {
                Log.i(TAG, "CLOUD_CHAT skipped cleanly (no real cloud API key configured on device)")
            }

            // 6. Verify prompt identity consistency across provider switch (Google Gemini vs LiteRT-LM)
            val p1 = AmeIdentityCore.buildSimpleConversationPrompt("AUTO", "Owner=Zarro", activeProvider = "Google Gemini", activeModel = "gemini-2.5-flash")
            val p2 = AmeIdentityCore.buildFastConversationPrompt("MANUAL", "Owner=Zarro", activeProvider = "LiteRT-LM (On-device)", activeModel = "qwen-2.5-0.5b-it-litert")
            assertTrue(p1.contains("Ameila") && p2.contains("Ameila"))
        } finally {
            coordinator.stopSpeaking()
            repo.deleteSession(sessionId)
            settingsRepo.updateConfig { savedCfg }
        }
        Unit
    }
}
