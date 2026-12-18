package com.opendroid.ai.core.aora

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.voice.AudioFocusController
import com.opendroid.ai.core.voice.AudioFocusStatus
import com.opendroid.ai.core.voice.AudioRoute
import com.opendroid.ai.core.voice.AudioRouteMonitor
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.KeywordSpotterEngine
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.MicPermissionChecker
import com.opendroid.ai.core.voice.SpeechRecognitionPort
import com.opendroid.ai.core.voice.TextToSpeechPort
import com.opendroid.ai.core.voice.ThermalZone
import com.opendroid.ai.core.voice.WakeAudioCaptureSource
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakeKeywordCatalog
import com.opendroid.ai.core.voice.WakeModelSpec
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AoraArchitectureTest {

    @Test
    fun energyVadGateSkipsQuietRoomAndReplaysPreGateHistoryOnSpeechOnset() {
        val gate = AoraEnergyVadGate(
            preGateFrames = 5,
            hangoverFrames = 4,
            minSpeechRms = 0.0055f,
            snrGateRatio = 2.0f
        )

        var skipped = 0
        // 20 frames (2 seconds) of quiet ambient room (~0.001 RMS)
        val quiet = FloatArray(1600) { i -> 0.001f * sin(2.0 * PI * 180.0 * i / 16000.0).toFloat() }
        repeat(20) {
            val out = gate.processFrame(quiet, quiet.size)
            if (out.isEmpty()) skipped += 1
        }
        assertEquals("Expected all 20 quiet frames skipped in ZERO standby", 20, skipped)

        // Sudden speech onset -> must replay 5 pre-gate frames + current = 6 frames!
        val speech = FloatArray(1600) { i -> 0.08f * sin(2.0 * PI * 440.0 * i / 16000.0).toFloat() }
        val onsetOut = gate.processFrame(speech, speech.size)
        assertEquals("Expected 500ms pre-gate history + onset frame", 6, onsetOut.size)

        // Reset leaves zero retained frames
        gate.reset()
        val afterReset = gate.processFrame(quiet, quiet.size)
        assertTrue(afterReset.isEmpty())
    }

    @Test
    fun strictSignalVerifierBlocksShortTransientOnAmeWhileAllowingMultiSyllableAndClearSpeech() {
        val impulseSpike = FloatArray(1600) { i -> if (i < 80) 0.012f else 0.0005f }
        val transientOutcome = AoraStrictSignalVerifier.verify(
            matchedTag = "@Ame",
            samples = impulseSpike,
            sampleCount = impulseSpike.size,
            noiseFloorRms = 0.002f,
            consecutiveActiveFrames = 1,
            vadGateActive = true
        )
        assertFalse("Transient single-frame impulse on standalone @Ame must be rejected", transientOutcome.accepted)

        val sustainedSpeech = FloatArray(1600) { i -> 0.05f * sin(2.0 * PI * 320.0 * i / 16000.0).toFloat() }
        val validAmeOutcome = AoraStrictSignalVerifier.verify(
            matchedTag = "@Ame",
            samples = sustainedSpeech,
            sampleCount = sustainedSpeech.size,
            noiseFloorRms = 0.002f,
            consecutiveActiveFrames = 3,
            vadGateActive = true
        )
        assertTrue("Sustained clear speech for @Ame should pass", validAmeOutcome.accepted)

        val softProfile = OwnerVoiceProfile(
            meanZeroCrossingRate = 0.04f,
            meanRms = 0.05f,
            calibratedSampleCount = 5
        )
        val highPitchNoise = FloatArray(1600) { i -> 0.04f * sin(2.0 * PI * 6400.0 * i / 16000.0).toFloat() }
        val speakerGuardOutcome = AoraStrictSignalVerifier.verify(
            matchedTag = "@Ame",
            samples = highPitchNoise,
            sampleCount = highPitchNoise.size,
            noiseFloorRms = 0.002f,
            consecutiveActiveFrames = 3,
            vadGateActive = true,
            speakerProfile = softProfile,
            enableSpeakerGuard = true
        )
        assertFalse("Optional owner vocal guard rejects mismatched ZCR when enabled", speakerGuardOutcome.accepted)
    }

    @Test
    fun localWakeDetectorVadGateAndEchoGuardWorkWithoutDroppingGenuineTriggers() {
        val fakeAudio = object : WakeAudioCaptureSource {
            var cb: ((FloatArray, Int) -> Unit)? = null
            override fun start(
                sampleRateHz: Int,
                chunkSamples: Int,
                onChunk: (FloatArray, Int) -> Unit,
                onError: (String) -> Unit
            ): Boolean {
                cb = onChunk
                return true
            }
            override fun stop() { cb = null }
        }
        val fakeKws = object : KeywordSpotterEngine {
            override var isInitialized: Boolean = false
            override val initDurationMs: Long = 5L
            var acceptedFrames = 0
            var tagToReturn: String? = "@Hey_Ameila"
            var framesUntilMatch = 10

            override fun initialize(config: WakeEngineConfig): Result<Unit> {
                isInitialized = true
                return Result.success(Unit)
            }
            override fun acceptAudioChunk(samples: FloatArray, sampleCount: Int, sampleRateHz: Int): String? {
                acceptedFrames += 1
                return if (acceptedFrames >= framesUntilMatch) tagToReturn else null
            }
            override fun resetStream() {}
            override fun release() { isInitialized = false }
        }

        val detector = LocalWakeWordDetector(
            audioSource = fakeAudio,
            kwsEngine = fakeKws,
            hasMicPermission = { true },
            initialConfig = WakeEngineConfig(phraseMode = WakePhraseMode.BOTH),
            vadGateEnabled = true,
            signalVerificationEnabled = true
        )

        var wakeCount = 0
        detector.startListening(onWakeDetected = { wakeCount += 1 })

        // Push 10 quiet frames -> 0 ONNX frames executed!
        val quiet = FloatArray(1600) { 0.0005f }
        repeat(10) { fakeAudio.cb?.invoke(quiet, quiet.size) }
        assertEquals(0, fakeKws.acceptedFrames)
        assertEquals(100, detector.aoraMetrics.value.vadSilenceSkipPercent)

        // Enable self-output playback (AME speaking) -> voiced echo must not trigger wake
        val speech = FloatArray(1600) { i -> 0.05f * sin(2.0 * PI * 350.0 * i / 16000.0).toFloat() }
        detector.setSelfOutputPlaybackActive(true)
        repeat(4) { fakeAudio.cb?.invoke(speech, speech.size) }
        assertEquals(0, wakeCount)
        assertTrue(detector.aoraMetrics.value.suppressedEchoCount > 0)

        // Disable self playback & feed genuine spoken wake -> pre-gate replays 5 frames + voiced triggers match
        detector.setSelfOutputPlaybackActive(false)
        fakeKws.framesUntilMatch = 1
        fakeAudio.cb?.invoke(speech, speech.size)
        assertEquals(1, wakeCount)
        val tail = detector.consumeLastWakeAudioTail()
        assertTrue("Expected 300ms tail handoff up to 4800 samples", tail != null && tail.isNotEmpty() && tail.size <= 4800)
        detector.destroy()
    }

    @Test
    fun wakeKeywordCatalogCoversAllSixSimultaneousAoraPhrasesIncludingElongated() {
        val linesBoth = WakeKeywordCatalog.buildKeywordLines(
            WakeEngineConfig(phraseMode = WakePhraseMode.BOTH, pronunciation = WakePronunciation.AH_MEH)
        )
        assertTrue(linesBoth.any { it.endsWith("@Hey_Ameila") })
        assertTrue(linesBoth.any { it.endsWith("@Ameila") })
        assertTrue(linesBoth.any { it.endsWith("@Hey_Ame") })
        assertTrue(linesBoth.any { it.endsWith("@Ame") })
        // Check elongated variants exist (AA1 endings for Ameilaa / Hey Ameilaa)
        assertTrue(linesBoth.any { it.contains("AA1") && it.endsWith("@Hey_Ameila") })
        assertTrue(linesBoth.any { it.contains("AA1") && it.endsWith("@Ameila") })
    }

    @Test
    fun adaptiveEchoPolicyScalesDownUnderThermalAndLowBattery() {
        val fgWarm = AoraAdaptiveEchoPolicy.computeCooldownMs(
            enabled = true,
            recentTurnsCount = 4,
            availableRamMb = 3_500L,
            batteryPct = 70,
            batterySaverActive = false,
            thermalZone = ThermalZone.COOL,
            inForegroundApp = true
        )
        assertEquals(35_000L, fgWarm)

        val criticalThermal = AoraAdaptiveEchoPolicy.computeCooldownMs(
            enabled = true,
            recentTurnsCount = 4,
            availableRamMb = 3_500L,
            batteryPct = 70,
            batterySaverActive = false,
            thermalZone = ThermalZone.HOT,
            inForegroundApp = true
        )
        assertEquals(0L, criticalThermal)

        val lowBatt = AoraAdaptiveEchoPolicy.computeCooldownMs(
            enabled = true,
            recentTurnsCount = 2,
            availableRamMb = 3_500L,
            batteryPct = 14,
            batterySaverActive = false,
            thermalZone = ThermalZone.COOL,
            inForegroundApp = true
        )
        assertEquals(0L, lowBatt)
    }

    @Test
    fun coordinatorDrivesFullCanonicalAoraLifecycleTransitions() {
        var delayedCallback: (() -> Unit)? = null
        var prewarmCount = 0
        var ttsWarmCount = 0
        var speechResultCb: ((String) -> Unit)? = null
        var wakeDetectCb: (() -> Unit)? = null
        var selfEchoFlag = false

        val fakeWake = object : com.opendroid.ai.core.voice.WakeWordEnginePort {
            override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
                wakeDetectCb = onWakeDetected
            }
            override fun stopListening() { wakeDetectCb = null }
            override fun consumeLastWakeAudioTail(): FloatArray = FloatArray(1600) { 0.04f }
            override fun setSelfOutputPlaybackActive(active: Boolean) { selfEchoFlag = active }
            override fun destroy() {}
        }
        val fakeSpeech = object : SpeechRecognitionPort {
            override fun prewarm() { prewarmCount += 1 }
            override fun startListening(
                onResult: (String) -> Unit,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onError: (String) -> Unit
            ) {
                speechResultCb = onResult
            }
            override fun stopListening() {}
            override fun cancel() {}
            override fun destroy() {}
        }
        val fakeTts = object : TextToSpeechPort {
            override var onCompletionListener: ((String) -> Unit)? = null
            override fun warmUp() { ttsWarmCount += 1 }
            override fun speak(text: String, utteranceId: String): String = utteranceId
            override fun stop() {}
            override fun destroy() {}
        }

        var now = 10_000L
        val coord = AudioSessionCoordinator(
            wakeWordEngine = fakeWake,
            speechEngine = fakeSpeech,
            ttsEngine = fakeTts,
            audioFocusController = object : AudioFocusController {
                override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit) = true
                override fun abandonFocus() {}
            },
            audioRouteMonitor = object : AudioRouteMonitor {
                override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
                override fun stop() {}
            },
            micPermissionChecker = MicPermissionChecker { true },
            clockMs = { now },
            delayedTurnScheduler = { _, action -> delayedCallback = action }
        )

        assertEquals(AoraState.DISABLED, coord.aoraSnapshot.value.state)
        coord.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coord.setWakeWordEnabled(true)
        assertEquals(AoraState.ZERO, coord.aoraSnapshot.value.state)

        // Fire wake -> IGNITION warms ASR + TTS in parallel & opens LISTENING immediately!
        wakeDetectCb?.invoke()
        assertTrue(prewarmCount >= 1 && ttsWarmCount >= 1)
        assertEquals(AoraState.LISTENING, coord.aoraSnapshot.value.state)

        // User finishes speaking -> THINKING -> SPEAKING (selfEchoFlag must become true!)
        speechResultCb?.invoke("what's my schedule")
        assertEquals(AoraState.THINKING, coord.aoraSnapshot.value.state)

        coord.speak("You're all clear today, Zarro.")
        assertEquals(AoraState.SPEAKING, coord.aoraSnapshot.value.state)
        assertTrue(selfEchoFlag)

        // Complete playback -> enters ECHO warm window, then scheduled timeout settles into ZERO!
        val uid = coord.playbackStatus.value.activeUtteranceId!!
        coord.onTtsPlaybackFinished(uid, resourcesReleased = true)
        assertFalse(selfEchoFlag)
        assertEquals(AoraState.ECHO, coord.aoraSnapshot.value.state)

        now += 30_000L
        delayedCallback?.invoke()
        assertEquals(AoraState.ZERO, coord.aoraSnapshot.value.state)

        // Temporary suspend & recovery
        coord.setAoraTempSuspended(true)
        assertEquals(AoraState.SUSPENDED, coord.aoraSnapshot.value.state)
        coord.setAoraTempSuspended(false)
        assertEquals(AoraState.ZERO, coord.aoraSnapshot.value.state)
    }
}
