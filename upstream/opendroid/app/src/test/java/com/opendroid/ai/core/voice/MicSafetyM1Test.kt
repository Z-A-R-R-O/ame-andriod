package com.opendroid.ai.core.voice

import com.opendroid.ai.core.aora.DurableMicOffStore
import com.opendroid.ai.core.aora.MicSafetyState
import com.opendroid.ai.core.aora.MicStartDecision
import com.opendroid.ai.core.aora.SentinelMicStartPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MicSafetyM1Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingFakeAudioSource(
        private val startReturnValue: Boolean = true
    ) : WakeAudioCaptureSource {
        var started = false
        var startCount = 0
        var stopCount = 0
        var parkCount = 0
        var abortParkedCount = 0
        private var chunkCb: ((FloatArray, Int) -> Unit)? = null
        private var errorCb: ((String) -> Unit)? = null

        override fun start(
            sampleRateHz: Int,
            chunkSamples: Int,
            onChunk: (FloatArray, Int) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            startCount += 1
            if (!startReturnValue) {
                started = false
                return false
            }
            started = true
            chunkCb = onChunk
            errorCb = onError
            return true
        }

        fun pushChunk(samples: FloatArray) {
            chunkCb?.invoke(samples, samples.size)
        }

        fun pushError(message: String) {
            errorCb?.invoke(message)
        }

        override fun parkForImmediateHandoff() {
            parkCount += 1
            started = false
        }

        override fun abortParkedHandoff() {
            abortParkedCount += 1
        }

        override fun stop() {
            started = false
            stopCount += 1
        }
    }

    private class FakeKwsEngine : KeywordSpotterEngine {
        override var isInitialized: Boolean = false
        override var initDurationMs: Long = 1L
        var initCount = 0
        var nextMatchPhrase: String? = null
        var throwOnChunk: Throwable? = null

        override fun initialize(config: WakeEngineConfig): Result<Unit> {
            initCount += 1
            isInitialized = true
            return Result.success(Unit)
        }

        override fun acceptAudioChunk(samples: FloatArray, sampleCount: Int, sampleRateHz: Int): String? {
            throwOnChunk?.let { throw it }
            val hit = nextMatchPhrase
            nextMatchPhrase = null
            return hit
        }

        override fun resetStream() = Unit

        override fun release() {
            isInitialized = false
        }
    }

    // --- (1) Durable cross-process mic-off state ---

    @Test
    fun `durable mic off store defaults open when file absent and persists across fresh instances`() {
        val stateFile = File(tempFolder.root, "aora_mic_safety_state.v1")
        val writer = DurableMicOffStore(stateFile, clockMs = { 1000L })

        val initial = writer.readState()
        assertFalse(initial.micOff)
        assertFalse(initial.ambiguous)
        assertFalse(writer.isMicOff())

        assertTrue(writer.setMicOff(true, reason = "MIC_OFF_NOTIFICATION"))
        assertTrue(stateFile.exists())
        val leftoverTmp = tempFolder.root.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("No temporary files should remain after atomic commit", leftoverTmp.isEmpty())

        // Simulate cross-process / post-restart read with a brand-new instance.
        val otherProcessReader = DurableMicOffStore(stateFile)
        val persistedOff = otherProcessReader.readState()
        assertTrue(persistedOff.micOff)
        assertFalse(persistedOff.ambiguous)
        assertEquals("MIC_OFF_NOTIFICATION", persistedOff.reason)
        assertEquals(1000L, persistedOff.updatedAtMs)
        assertTrue(otherProcessReader.isMicOff())

        assertTrue(otherProcessReader.setMicOff(false, reason = "OWNER_REENABLED"))
        val reenabled = DurableMicOffStore(stateFile).readState()
        assertFalse(reenabled.micOff)
        assertFalse(reenabled.ambiguous)
    }

    @Test
    fun `durable mic off store fails closed on empty corrupt truncated or unreadable state`() {
        val stateFile = File(tempFolder.root, "aora_mic_safety_state.v1")
        val store = DurableMicOffStore(stateFile)

        // Empty file
        stateFile.writeText("")
        val emptyState = store.readState()
        assertTrue(emptyState.micOff)
        assertTrue(emptyState.ambiguous)
        assertTrue(store.isMicOff())

        // Truncated / malformed JSON
        stateFile.writeText("{\"micOff\":false")
        val truncatedState = store.readState()
        assertTrue(truncatedState.micOff)
        assertTrue(truncatedState.ambiguous)
        assertTrue(store.isMicOff())

        // Garbage bytes
        stateFile.writeText("not-json-at-all")
        val corruptState = store.readState()
        assertTrue(corruptState.micOff)
        assertTrue(corruptState.ambiguous)
        assertTrue(store.isMicOff())

        // Explicitly ambiguous JSON with micOff=false must still fail closed
        stateFile.writeText("""{"micOff":false,"ambiguous":true,"reason":"disk_check"}""")
        val ambiguousState = store.readState()
        assertTrue(ambiguousState.micOff)
        assertTrue(ambiguousState.ambiguous)
        assertTrue(store.isMicOff())

        // Directory at target path triggers unreadable fail-closed path
        val dirPath = tempFolder.newFolder("dir_as_state_file")
        val unreadableStore = DurableMicOffStore(dirPath)
        val unreadableState = unreadableStore.readState()
        assertTrue(unreadableState.micOff)
        assertTrue(unreadableState.ambiguous)
        assertTrue(unreadableStore.isMicOff())
    }

    // --- (2) Single microphone ownership guard / lease ---

    @Test
    fun `mic capture lease prevents double open and rejects stale token release`() {
        val manager = MicCaptureLeaseManager(clockMs = { 5000L })

        val wakeLease = manager.acquire("wake_standby")
        assertNotNull(wakeLease)
        assertTrue(manager.isHeld())
        assertEquals("wake_standby", manager.currentOwnerTag())

        // Second caller (turn capture) cannot double-open while wake holds lease
        assertNull(manager.acquire("turn_capture"))

        // Stale/wrong token cannot release wake's lease
        val forged = wakeLease!!.copy(token = wakeLease.token + 99L)
        assertFalse(manager.release(forged))
        assertTrue(manager.isHeld())
        assertEquals(wakeLease.token, manager.currentToken())

        // Correct release frees lease
        assertTrue(manager.release(wakeLease))
        assertFalse(manager.isHeld())
        assertNull(manager.currentOwnerTag())

        // Subsequent acquire succeeds
        val turnLease = manager.acquire("turn_capture")
        assertNotNull(turnLease)
        assertEquals("turn_capture", manager.currentOwnerTag())
    }

    @Test
    fun `mic capture lease transfer is atomic and invalidates previous owner token`() {
        val manager = MicCaptureLeaseManager()

        val wakeLease = manager.acquire("wake_standby")!!
        val parkedLease = manager.transfer(wakeLease, toOwnerTag = "wake_handoff_parked")
        assertNotNull(parkedLease)
        assertEquals("wake_handoff_parked", manager.currentOwnerTag())

        // Previous owner can no longer release or transfer
        assertFalse(manager.release(wakeLease))
        assertNull(manager.transfer(wakeLease, toOwnerTag = "rogue"))

        // Valid next transfer to turn capture
        val turnLease = manager.transfer(parkedLease, toOwnerTag = "turn_capture")
        assertNotNull(turnLease)
        assertEquals("turn_capture", manager.currentOwnerTag())
        assertFalse(manager.release(parkedLease))

        // Final release clears guard
        assertTrue(manager.release(turnLease))
        assertFalse(manager.isHeld())
    }

    @Test
    fun `concurrent lease acquire allows strictly one winner`() {
        val manager = MicCaptureLeaseManager()
        val threads = 8
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threads)
        val winners = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { idx ->
                pool.submit {
                    startLatch.await()
                    val lease = manager.acquire("caller_$idx")
                    if (lease != null) {
                        winners.incrementAndGet()
                    }
                    doneLatch.countDown()
                }
            }
            startLatch.countDown()
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, winners.get())
            assertTrue(manager.isHeld())
        } finally {
            pool.shutdownNow()
        }
    }

    // --- (3) Live permission revocation + process restart / boot policy ---

    @Test
    fun `sentinel start policy fails closed across mic off ambiguous permission and disabled states`() {
        assertEquals(
            MicStartDecision.DENY_AMBIGUOUS_STATE,
            SentinelMicStartPolicy.evaluate(
                micSafety = MicSafetyState(micOff = false, ambiguous = true),
                permissionGranted = true,
                alwaysAliveEnabled = true
            )
        )
        assertEquals(
            MicStartDecision.DENY_MIC_OFF,
            SentinelMicStartPolicy.evaluate(
                micSafety = MicSafetyState(micOff = true, ambiguous = false),
                permissionGranted = true,
                alwaysAliveEnabled = true
            )
        )
        assertEquals(
            MicStartDecision.DENY_PERMISSION_MISSING,
            SentinelMicStartPolicy.evaluate(
                micSafety = MicSafetyState(micOff = false, ambiguous = false),
                permissionGranted = false,
                alwaysAliveEnabled = true
            )
        )
        assertEquals(
            MicStartDecision.DENY_DISABLED,
            SentinelMicStartPolicy.evaluate(
                micSafety = MicSafetyState(micOff = false, ambiguous = false),
                permissionGranted = true,
                alwaysAliveEnabled = false
            )
        )
        assertEquals(
            MicStartDecision.ALLOW,
            SentinelMicStartPolicy.evaluate(
                micSafety = MicSafetyState(micOff = false, ambiguous = false),
                permissionGranted = true,
                alwaysAliveEnabled = true
            )
        )

        assertTrue(SentinelMicStartPolicy.shouldBlockForeverReason("Microphone permission revoked"))
        assertTrue(SentinelMicStartPolicy.shouldBlockForeverReason("Microphone is turned off"))
        assertTrue(SentinelMicStartPolicy.shouldBlockForeverReason("Mic safety state ambiguous"))
        assertTrue(SentinelMicStartPolicy.shouldBlockForeverReason("Capture disabled"))
        assertFalse(SentinelMicStartPolicy.shouldBlockForeverReason("AudioRecord transient read error"))
    }

    // --- (4) Fail-closed detector behavior ---

    @Test
    fun `detector blocks start before kws init or audio capture when mic is durably off`() {
        val audio = RecordingFakeAudioSource()
        val kws = FakeKwsEngine()
        var micOff = true
        val failures = mutableListOf<String>()

        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true },
            isMicOff = { micOff }
        )

        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertEquals(0, kws.initCount)
        assertEquals(0, audio.startCount)
        assertFalse(audio.started)
        assertEquals(listOf("Microphone is turned off"), failures)

        // Flip mic off mid-stream: must abort parked handoff and stop immediately (never park)
        micOff = false
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertTrue(audio.started)

        micOff = true
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES))
        assertFalse(audio.started)
        assertEquals(0, audio.parkCount)
        assertTrue(audio.abortParkedCount >= 1)
        assertTrue(audio.stopCount >= 1)
        assertEquals("Microphone is turned off", failures.last())
    }

    @Test
    fun `detector fails closed when permission or mic off check throws`() {
        val audio = RecordingFakeAudioSource()
        val kws = FakeKwsEngine()
        var throwMicOff = true
        var throwPermission = false
        val failures = mutableListOf<String>()

        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = {
                if (throwPermission) throw SecurityException("boom")
                true
            },
            isMicOff = {
                if (throwMicOff) throw IllegalStateException("corrupt")
                false
            }
        )

        // Exception in isMicOff on start -> fail closed
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertFalse(audio.started)
        assertEquals("Microphone is turned off", failures.last())

        // Exception in hasMicPermission on start -> fail closed
        throwMicOff = false
        throwPermission = true
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertFalse(audio.started)
        assertEquals("Microphone permission required", failures.last())

        // Exception mid-stream in isMicOff -> stop without parking
        throwPermission = false
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertTrue(audio.started)
        throwMicOff = true
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES))
        assertFalse(audio.started)
        assertEquals(0, audio.parkCount)
        assertTrue(audio.abortParkedCount >= 1)
        assertEquals("Microphone is turned off", failures.last())
    }

    @Test
    fun `permission revocation and inference errors abort handoff instead of parking AudioRecord`() {
        val audio = RecordingFakeAudioSource()
        val kws = FakeKwsEngine()
        var permissionGranted = true
        val failures = mutableListOf<String>()

        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { permissionGranted },
            isMicOff = { false }
        )

        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertTrue(audio.started)

        permissionGranted = false
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES))
        assertFalse(audio.started)
        assertEquals(0, audio.parkCount)
        assertTrue(audio.abortParkedCount >= 1)
        assertEquals("Microphone permission revoked", failures.last())

        // Inference error mid-stream also aborts handoff instead of parking
        permissionGranted = true
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertTrue(audio.started)
        kws.throwOnChunk = RuntimeException("native crash")
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES))
        assertFalse(audio.started)
        assertEquals(0, audio.parkCount)
        assertTrue(failures.last().contains("native crash"))

        // Valid wake trigger still parks for 0 ms handoff
        kws.throwOnChunk = null
        var wakes = 0
        detector.startListening(onWakeDetected = { wakes += 1 }, onFailure = { failures += it })
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES) { 0.2f })
        assertEquals(1, wakes)
        assertEquals(1, audio.parkCount)
    }

    @Test
    fun `silent audio source start failure fails closed and invokes failure callback`() {
        val audio = RecordingFakeAudioSource(startReturnValue = false)
        val kws = FakeKwsEngine()
        val failures = mutableListOf<String>()

        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true },
            isMicOff = { false }
        )

        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertFalse(audio.started)
        assertTrue(audio.stopCount >= 1)
        assertTrue(audio.abortParkedCount >= 1)
        assertEquals(listOf("Microphone capture failed to start"), failures)
    }
}
