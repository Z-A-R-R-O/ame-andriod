package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TurnLifecycleM1Test {

    private class FakeClock(var nowMs: Long = 10_000L) {
        fun advance(ms: Long) {
            nowMs += ms
        }
    }

    private class FakeScheduler(private val clock: FakeClock) {
        data class Scheduled(val fireAtMs: Long, val action: () -> Unit)

        val tasks = mutableListOf<Scheduled>()

        val scheduler: (Long, () -> Unit) -> Unit = { delayMs, action ->
            tasks += Scheduled(fireAtMs = clock.nowMs + delayMs, action = action)
        }

        fun runDue() {
            val due = tasks.filter { it.fireAtMs <= clock.nowMs }.toList()
            tasks.removeAll(due)
            due.forEach { it.action() }
        }
    }

    private class FakeWakeEngine : WakeWordEnginePort {
        var active = false
        var startCount = 0
        var stopCount = 0
        var lastOnWake: (() -> Unit)? = null
        var lastOnFailure: ((String) -> Unit)? = null
        val allOnWake = mutableListOf<() -> Unit>()
        val allOnFailure = mutableListOf<((String) -> Unit)>()

        override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
            active = true
            startCount += 1
            lastOnWake = onWakeDetected
            lastOnFailure = onFailure
            allOnWake += onWakeDetected
            allOnFailure += onFailure
        }

        override fun stopListening() {
            active = false
            stopCount += 1
        }

        override fun destroy() {
            stopListening()
        }
    }

    private class FakeSpeechEngine : SpeechRecognitionPort {
        var active = false
        var startCount = 0
        var cancelCount = 0

        data class Callbacks(
            val onResult: (String) -> Unit,
            val onPartial: (String) -> Unit,
            val onEndOfSpeech: () -> Unit,
            val onError: (String) -> Unit
        )

        val sessions = mutableListOf<Callbacks>()

        override fun startListening(
            onResult: (String) -> Unit,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onError: (String) -> Unit
        ) {
            active = true
            startCount += 1
            sessions += Callbacks(onResult, onPartialResult, onEndOfSpeech, onError)
        }

        override fun stopListening() {
            active = false
        }

        override fun cancel() {
            active = false
            cancelCount += 1
        }

        override fun destroy() {
            cancel()
        }
    }

    private class FakeTtsEngine : TextToSpeechPort {
        override var onCompletionListener: ((String) -> Unit)? = null
        var onStartedListener: ((String, String) -> Unit)? = null
        var onClauseListener: ((String, String) -> Unit)? = null
        var onFailureListener: ((String, String) -> Unit)? = null

        var stopCount = 0
        var speakCount = 0
        val enqueuedClauses = mutableListOf<Pair<String, String>>()
        val finishedStreams = mutableListOf<String>()

        override fun setPlaybackStartedListener(listener: ((String, String) -> Unit)?) {
            onStartedListener = listener
        }

        override fun setClausePlaybackListener(listener: ((String, String) -> Unit)?) {
            onClauseListener = listener
        }

        override fun setFailureListener(listener: ((String, String) -> Unit)?) {
            onFailureListener = listener
        }

        override fun speak(text: String, utteranceId: String): String {
            speakCount += 1
            return utteranceId
        }

        override fun beginSpeechStream(utteranceId: String): Boolean {
            speakCount += 1
            return true
        }

        override fun enqueueSpeechClause(utteranceId: String, clauseText: String) {
            enqueuedClauses += utteranceId to clauseText
        }

        override fun finishSpeechStream(utteranceId: String) {
            finishedStreams += utteranceId
        }

        override fun stop() {
            stopCount += 1
        }

        override fun destroy() {
            stop()
        }
    }

    private class FakeFocusController : AudioFocusController {
        var hasFocus = false
        var abandonCount = 0
        override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean {
            hasFocus = true
            return true
        }

        override fun abandonFocus() {
            hasFocus = false
            abandonCount += 1
        }
    }

    private class FakeRouteMonitor : AudioRouteMonitor {
        override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
        override fun stop() {}
    }

    private fun createCoordinator(
        clock: FakeClock = FakeClock(),
        scheduler: FakeScheduler = FakeScheduler(clock),
        wake: FakeWakeEngine = FakeWakeEngine(),
        speech: FakeSpeechEngine = FakeSpeechEngine(),
        tts: FakeTtsEngine = FakeTtsEngine(),
        focus: FakeFocusController = FakeFocusController(),
        approvalTimeoutMs: Long = 5_000L,
        speechTurnTimeoutMs: Long = 10_000L,
        ttsTurnTimeoutMs: Long = 15_000L
    ): AudioSessionCoordinator = AudioSessionCoordinator(
        wakeWordEngine = wake,
        speechEngine = speech,
        ttsEngine = tts,
        audioFocusController = focus,
        audioRouteMonitor = FakeRouteMonitor(),
        micPermissionChecker = { true },
        clockMs = { clock.nowMs },
        approvalTimeoutMs = approvalTimeoutMs,
        delayedTurnScheduler = scheduler.scheduler,
        speechTurnTimeoutMs = speechTurnTimeoutMs,
        ttsTurnTimeoutMs = ttsTurnTimeoutMs
    )

    // -------------------------------------------------------------------------
    // Invariant 1: Unique turnId and monotonic sessionEpoch per turn
    // -------------------------------------------------------------------------

    @Test
    fun `sequential speech and tts turns mint unique turnIds and strictly increasing sessionEpochs`() {
        val speech = FakeSpeechEngine()
        val coordinator = createCoordinator(speech = speech)

        coordinator.startDictation(onResult = {}, onError = {})
        val turn1Id = coordinator.snapshot.value.activeTurnId
        val epoch1 = coordinator.snapshot.value.sessionEpoch
        assertNotNull(turn1Id)
        assertTrue(epoch1 > 0L)

        speech.sessions.last().onResult("first")

        coordinator.startVoiceQuery(onResult = {}, onError = {})
        val turn2Id = coordinator.snapshot.value.activeTurnId
        val epoch2 = coordinator.snapshot.value.sessionEpoch
        assertNotNull(turn2Id)
        assertNotEquals(turn1Id, turn2Id)
        assertTrue("Expected epoch2 ($epoch2) > epoch1 ($epoch1)", epoch2 > epoch1)

        speech.sessions.last().onResult("second")

        coordinator.speakMessage(messageId = "m1", text = "reply one", utteranceId = "u1")
        val turn3Id = coordinator.snapshot.value.activeTurnId
        val epoch3 = coordinator.snapshot.value.sessionEpoch
        assertNotNull(turn3Id)
        assertNotEquals(turn2Id, turn3Id)
        assertTrue("Expected epoch3 ($epoch3) > epoch2 ($epoch2)", epoch3 > epoch2)
        assertEquals(turn3Id, coordinator.playbackStatus.value.turnId)
        assertEquals(epoch3, coordinator.playbackStatus.value.sessionEpoch)

        val historyEpochs = coordinator.transitionHistory.value.map { it.sessionEpoch }
        for (i in 1 until historyEpochs.size) {
            assertTrue(
                "Transition epochs must be non-decreasing: $historyEpochs",
                historyEpochs[i] >= historyEpochs[i - 1]
            )
        }
    }

    // -------------------------------------------------------------------------
    // Invariant 2: Centralized cancellation and deadlines
    // -------------------------------------------------------------------------

    @Test
    fun `hung speech turn expires at deadline, releases mic and focus, and rejects late result`() {
        val clock = FakeClock(1_000L)
        val scheduler = FakeScheduler(clock)
        val speech = FakeSpeechEngine()
        val focus = FakeFocusController()
        val coordinator = createCoordinator(
            clock = clock,
            scheduler = scheduler,
            speech = speech,
            focus = focus,
            speechTurnTimeoutMs = 4_000L
        )

        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()
        coordinator.startDictation(
            onResult = { results += it },
            onError = { errors += it }
        )
        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
        assertTrue(focus.hasFocus)

        // Not due yet: nothing fires.
        clock.advance(3_999L)
        scheduler.runDue()
        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
        assertTrue(errors.isEmpty())

        // Cross deadline: turn is cancelled cleanly.
        clock.advance(1L)
        scheduler.runDue()
        assertEquals(AudioSessionState.ERROR, coordinator.state.value)
        assertEquals(MicOwner.NONE, coordinator.snapshot.value.micOwner)
        assertFalse(focus.hasFocus)
        assertEquals(1, errors.size)
        assertTrue(errors.first().contains("timed out", ignoreCase = true))

        // Late callback from expired turn is rejected.
        speech.sessions.last().onResult("late transcript")
        assertTrue(results.isEmpty())
    }

    @Test
    fun `stale deadline from superseded turn does not cancel new turn`() {
        val clock = FakeClock(1_000L)
        val scheduler = FakeScheduler(clock)
        val speech = FakeSpeechEngine()
        val coordinator = createCoordinator(
            clock = clock,
            scheduler = scheduler,
            speech = speech,
            speechTurnTimeoutMs = 5_000L
        )

        val errors = mutableListOf<String>()
        coordinator.startDictation(onResult = {}, onError = { errors += it })
        // Start a second turn at t=2000 (superseding first turn whose deadline is t=6000).
        clock.advance(1_000L)
        coordinator.startDictation(onResult = {}, onError = { errors += it })
        val activeEpoch = coordinator.snapshot.value.sessionEpoch

        // Advance to t=6000 where only the OLD turn's deadline is due.
        clock.advance(4_000L)
        scheduler.runDue()

        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
        assertEquals(activeEpoch, coordinator.snapshot.value.sessionEpoch)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `hung approval listen expires at approvalDeadlineMs and rejects late utterance`() {
        val clock = FakeClock(5_000L)
        val scheduler = FakeScheduler(clock)
        val speech = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val coordinator = createCoordinator(
            clock = clock,
            scheduler = scheduler,
            speech = speech,
            tts = tts,
            approvalTimeoutMs = 3_000L
        )

        val approved = mutableListOf<String>()
        val errors = mutableListOf<String>()
        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, text -> approved += text },
            onApprovalError = { errors += it }
        )
        coordinator.setWakeWordEnabled(true)

        val plan = Plan(
            planId = "plan-1",
            goal = "Test Plan",
            estimatedDuration = "1m",
            estimatedSteps = 1,
            steps = emptyList(),
            status = PlanStatus.PROPOSED
        )
        coordinator.onAgentStateChanged(AgentState.PlanProposed(plan))
        val started = coordinator.startApprovalListen(
            planId = "plan-1",
            onApprovalUtterance = { _, text -> approved += text },
            onError = { errors += it }
        )
        assertTrue(started)

        // Advance past deadline without running scheduler first: late onResult must still reject!
        clock.advance(3_001L)
        speech.sessions.last().onResult("approve")
        assertTrue("Expired approval utterance must be rejected", approved.isEmpty())
        assertTrue(errors.any { it.contains("timed out", ignoreCase = true) })
    }

    @Test
    fun `hung tts playback expires at ttsTurnTimeoutMs and cleans up state`() {
        val clock = FakeClock(1_000L)
        val scheduler = FakeScheduler(clock)
        val tts = FakeTtsEngine()
        val focus = FakeFocusController()
        val coordinator = createCoordinator(
            clock = clock,
            scheduler = scheduler,
            tts = tts,
            focus = focus,
            ttsTurnTimeoutMs = 5_000L
        )

        coordinator.speakMessage(messageId = "m1", text = "hello", utteranceId = "u-hang")
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)

        clock.advance(5_000L)
        scheduler.runDue()

        assertEquals(VoicePlaybackStage.FAILED, coordinator.playbackStatus.value.stage)
        assertTrue(coordinator.playbackStatus.value.failureReason?.contains("timed out", ignoreCase = true) == true)
        assertNotEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        assertFalse(focus.hasFocus)
        assertTrue(tts.stopCount >= 1)
    }

    @Test
    fun `emergencyStop bumps epoch, clears active turn, and blocks stale callbacks`() {
        val speech = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val coordinator = createCoordinator(speech = speech, tts = tts)

        coordinator.speakMessage(messageId = "m1", text = "speaking", utteranceId = "u1")
        val epochBeforeStop = coordinator.snapshot.value.sessionEpoch

        coordinator.emergencyStop()

        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
        assertTrue(coordinator.snapshot.value.emergencyStopped)
        assertNull(coordinator.snapshot.value.activeTurnId)
        assertTrue(coordinator.snapshot.value.sessionEpoch > epochBeforeStop)

        // Late TTS callbacks for the stopped utterance must not mutate playback state.
        tts.onStartedListener?.invoke("u1", "Kokoro White")
        tts.onClauseListener?.invoke("u1", "stale clause")
        tts.onFailureListener?.invoke("u1", "stale failure")
        coordinator.onTtsPlaybackFinished("u1", resourcesReleased = true, expectedEpoch = epochBeforeStop)

        assertNotEquals(VoicePlaybackStage.SPEAKING, coordinator.playbackStatus.value.stage)
        assertNotEquals(VoicePlaybackStage.FAILED, coordinator.playbackStatus.value.stage)
        assertNull(coordinator.playbackStatus.value.activeClauseText)
    }

    // -------------------------------------------------------------------------
    // Invariant 3: Reject stale callbacks from superseded turns/epochs
    // -------------------------------------------------------------------------

    @Test
    fun `reusing same utteranceId rejects stale completion and callbacks from prior epoch`() {
        val tts = FakeTtsEngine()
        val coordinator = createCoordinator(tts = tts)

        coordinator.speakMessage(messageId = "m1", text = "first", utteranceId = "shared-id")
        val epoch1 = coordinator.snapshot.value.sessionEpoch

        coordinator.speakMessage(messageId = "m2", text = "second", utteranceId = "shared-id")
        val epoch2 = coordinator.snapshot.value.sessionEpoch
        assertTrue(epoch2 > epoch1)

        // Stale completion carrying epoch1 must NOT finish turn 2!
        coordinator.onTtsPlaybackFinished("shared-id", resourcesReleased = true, expectedEpoch = epoch1)
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        assertEquals("m2", coordinator.playbackStatus.value.activeMessageId)
        assertEquals(epoch2, coordinator.playbackStatus.value.sessionEpoch)

        // Stale release confirmation carrying epoch1 must NOT finish turn 2!
        coordinator.confirmTtsResourcesReleased("shared-id", expectedEpoch = epoch1)
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)

        // Matching completion finishes turn 2 cleanly.
        coordinator.onTtsPlaybackFinished("shared-id", resourcesReleased = true, expectedEpoch = epoch2)
        assertNotEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        assertEquals("m2", coordinator.playbackStatus.value.lastSpokenMessageId)
    }

    @Test
    fun `superseded speech session callbacks and duplicate onResult are rejected`() {
        val speech = FakeSpeechEngine()
        val coordinator = createCoordinator(speech = speech)

        val results1 = mutableListOf<String>()
        val errors1 = mutableListOf<String>()
        val results2 = mutableListOf<String>()

        coordinator.startDictation(
            onPartialResult = {},
            onResult = { results1 += it },
            onError = { errors1 += it }
        )
        val s1 = speech.sessions[0]

        coordinator.startDictation(
            onPartialResult = {},
            onResult = { results2 += it },
            onError = {}
        )
        val s2 = speech.sessions[1]

        // Stale session 1 callbacks must not touch state or invoke handlers.
        s1.onPartial("stale partial")
        s1.onEndOfSpeech()
        s1.onResult("stale final")
        s1.onError("stale error")

        assertEquals("", coordinator.snapshot.value.partialTranscript)
        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
        assertTrue(results1.isEmpty())
        assertTrue(errors1.isEmpty())

        // Valid result for session 2 fires once; duplicate is ignored.
        s2.onResult("fresh final")
        s2.onResult("duplicate final")
        assertEquals(listOf("fresh final"), results2)
    }

    @Test
    fun `stale wake callbacks after stop are rejected`() {
        val wake = FakeWakeEngine()
        val speech = FakeSpeechEngine()
        val coordinator = createCoordinator(wake = wake, speech = speech)

        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
        val staleWake = wake.allOnWake.first()
        val staleFail = wake.allOnFailure.first()

        coordinator.setWakeWordEnabled(false)
        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)

        staleWake()
        staleFail("late wake failure")

        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
        assertEquals(0, speech.startCount)
    }

    // -------------------------------------------------------------------------
    // Invariant 4: Reliable native cancellation and release in WhisperCppDecoder
    // -------------------------------------------------------------------------

    private class FakeWhisperNativeOps : WhisperNativeOps {
        override val isNativeLoaded: Boolean = true
        override val nativeLoadError: String? = null

        val nextHandle = AtomicLong(100L)
        val loadCount = AtomicInteger(0)
        val abortCount = AtomicInteger(0)
        val freeCount = AtomicInteger(0)
        val abortedFreedHandle = AtomicBoolean(false)
        val freedHandles = mutableSetOf<Long>()
        val doubleFreed = AtomicBoolean(false)

        var transcribeStarted: CountDownLatch? = null
        var releaseTranscribe: CountDownLatch? = null
        var transcribeResponse: String = "OK\u001Fen\u001F10\u001F5\u001FCPU\u001Fhello world"
        var transcribeException: Throwable? = null

        override fun loadModel(modelPath: String, useGpu: Boolean, flashAttn: Boolean): Long {
            loadCount.incrementAndGet()
            return nextHandle.getAndIncrement()
        }

        override fun transcribe(
            handle: Long,
            pcm16k: FloatArray,
            languageCode: String,
            initialPrompt: String?,
            numThreads: Int,
            singleSegment: Boolean
        ): String {
            transcribeStarted?.countDown()
            releaseTranscribe?.await(5, TimeUnit.SECONDS)
            transcribeException?.let { throw it }
            return transcribeResponse
        }

        override fun abort(handle: Long) {
            synchronized(freedHandles) {
                if (handle in freedHandles) {
                    abortedFreedHandle.set(true)
                }
            }
            abortCount.incrementAndGet()
        }

        override fun getBackendInfo(handle: Long): String = "CPU-TEST"

        override fun freeModel(handle: Long) {
            freeCount.incrementAndGet()
            synchronized(freedHandles) {
                if (!freedHandles.add(handle)) {
                    doubleFreed.set(true)
                }
            }
        }
    }

    private fun fakeModelManager(tmpDir: File): SpeechModelManager = object : SpeechModelManager(tmpDir) {
        override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
            SpeechModelAvailability.Installed(modelDir = tmpDir, totalBytes = 1024L)
    }

    @Test
    fun `whisper unload during in-flight decode aborts, defers free until exit, and drops stale OK`() {
        val tmpDir = Files.createTempDirectory("whisper-m1-test").toFile()
        val ops = FakeWhisperNativeOps().apply {
            transcribeStarted = CountDownLatch(1)
            releaseTranscribe = CountDownLatch(1)
            transcribeResponse = "OK\u001Fen\u001F10\u001F5\u001FCPU\u001Fstale ok text"
        }
        val decoder = WhisperCppDecoder(
            modelManager = fakeModelManager(tmpDir),
            idleUnloadMs = 0L,
            nativeOps = ops
        )
        assertTrue(decoder.ensureLoaded(SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5, "en").isSuccess)

        val executor = Executors.newSingleThreadExecutor()
        try {
            val decodeFuture = executor.submit<Result<SpeechTranscriptResult>> {
                decoder.decode(FloatArray(1600) { 0.1f }, "en")
            }
            assertTrue(ops.transcribeStarted!!.await(5, TimeUnit.SECONDS))

            // Unload while transcribe is blocked inside native code.
            decoder.unload()
            assertEquals("unload must abort active decode", 1, ops.abortCount.get())
            assertEquals("free must be deferred until transcribe exits", 0, ops.freeCount.get())
            assertFalse(decoder.isLoaded)

            // Let transcribe return "OK"; decoder must reject it as aborted and free handle exactly once.
            ops.releaseTranscribe!!.countDown()
            val decodeResult = decodeFuture.get(5, TimeUnit.SECONDS)
            assertTrue("Stale OK after unload must fail as aborted", decodeResult.isFailure)
            assertEquals("Handle must be freed exactly once", 1, ops.freeCount.get())
            assertFalse(ops.abortedFreedHandle.get())
            assertFalse(ops.doubleFreed.get())
        } finally {
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `whisper abortDecode during in-flight decode rejects stale OK result`() {
        val tmpDir = Files.createTempDirectory("whisper-m1-abort").toFile()
        val ops = FakeWhisperNativeOps().apply {
            transcribeStarted = CountDownLatch(1)
            releaseTranscribe = CountDownLatch(1)
            transcribeResponse = "OK\u001Fen\u001F10\u001F5\u001FCPU\u001Fshould be discarded"
        }
        val decoder = WhisperCppDecoder(
            modelManager = fakeModelManager(tmpDir),
            idleUnloadMs = 0L,
            nativeOps = ops
        )
        assertTrue(decoder.ensureLoaded(SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5, "en").isSuccess)

        val executor = Executors.newSingleThreadExecutor()
        try {
            val decodeFuture = executor.submit<Result<SpeechTranscriptResult>> {
                decoder.decode(FloatArray(1600) { 0.1f }, "en")
            }
            assertTrue(ops.transcribeStarted!!.await(5, TimeUnit.SECONDS))

            decoder.abortDecode()
            assertEquals(1, ops.abortCount.get())
            ops.releaseTranscribe!!.countDown()

            val result = decodeFuture.get(5, TimeUnit.SECONDS)
            assertTrue("Aborted decode must not return stale OK transcript", result.isFailure)

            decoder.unload()
            assertEquals(1, ops.freeCount.get())
            assertFalse(ops.abortedFreedHandle.get())
            assertFalse(ops.doubleFreed.get())
        } finally {
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `whisper exception inside nativeTranscribe still allows deferred unload to free exactly once`() {
        val tmpDir = Files.createTempDirectory("whisper-m1-ex").toFile()
        val ops = FakeWhisperNativeOps().apply {
            transcribeStarted = CountDownLatch(1)
            releaseTranscribe = CountDownLatch(1)
            transcribeException = IllegalStateException("native crash simulation")
        }
        val decoder = WhisperCppDecoder(
            modelManager = fakeModelManager(tmpDir),
            idleUnloadMs = 0L,
            nativeOps = ops
        )
        assertTrue(decoder.ensureLoaded(SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5, "en").isSuccess)

        val executor = Executors.newSingleThreadExecutor()
        try {
            val decodeFuture = executor.submit<Result<SpeechTranscriptResult>> {
                decoder.decode(FloatArray(1600) { 0.1f }, "en")
            }
            assertTrue(ops.transcribeStarted!!.await(5, TimeUnit.SECONDS))
            decoder.unload()
            assertEquals(0, ops.freeCount.get())

            ops.releaseTranscribe!!.countDown()
            val result = decodeFuture.get(5, TimeUnit.SECONDS)
            assertTrue(result.isFailure)
            assertEquals(1, ops.freeCount.get())
            assertFalse(ops.doubleFreed.get())

            // Decode after unload must fail closed without invoking native transcribe.
            val afterUnload = decoder.decode(FloatArray(1600), "en")
            assertTrue(afterUnload.isFailure)
        } finally {
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // Invariant 5: Correct playback completion and interruption
    // -------------------------------------------------------------------------

    @Test
    fun `wake standby stays suppressed until tts resources release is confirmed`() {
        val wake = FakeWakeEngine()
        val tts = FakeTtsEngine()
        val coordinator = createCoordinator(wake = wake, tts = tts)

        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)

        coordinator.speakMessage(messageId = "m1", text = "hello", utteranceId = "u1")
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        assertFalse(wake.active)

        coordinator.onTtsPlaybackFinished("u1", resourcesReleased = false)
        assertFalse("Wake must stay off until audio sink releases", wake.active)
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)

        coordinator.confirmTtsResourcesReleased("u1")
        assertTrue("Wake resumes after release confirmed", wake.active)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
        assertEquals("m1", coordinator.playbackStatus.value.lastSpokenMessageId)
    }

    @Test
    fun `stopSpeaking drops queued stream clauses and ignores late callbacks`() {
        val tts = FakeTtsEngine()
        val coordinator = createCoordinator(tts = tts)

        val streamId = coordinator.beginSpeechStream(utteranceId = "stream-1", messageId = "m1")
        assertEquals("stream-1", streamId)
        val streamEpoch = coordinator.snapshot.value.sessionEpoch

        coordinator.enqueueSpeechClause("stream-1", "first clause")
        assertEquals(1, tts.enqueuedClauses.size)

        coordinator.stopSpeaking()
        assertTrue(coordinator.snapshot.value.sessionEpoch > streamEpoch)
        assertNull(coordinator.snapshot.value.activeTurnId)
        assertNotEquals(AudioSessionState.SPEAKING, coordinator.state.value)

        // Subsequent stream operations and late callbacks must be ignored.
        coordinator.enqueueSpeechClause("stream-1", "late clause")
        coordinator.finishSpeechStream("stream-1")
        tts.onFailureListener?.invoke("stream-1", "late error")
        coordinator.onTtsPlaybackFinished("stream-1", resourcesReleased = true, expectedEpoch = streamEpoch)

        assertEquals(1, tts.enqueuedClauses.size)
        assertTrue(tts.finishedStreams.isEmpty())
        assertNotEquals(VoicePlaybackStage.FAILED, coordinator.playbackStatus.value.stage)
    }

    @Test
    fun `stopSpeaking while idle bumps epoch safely without leaving dangling state`() {
        val coordinator = createCoordinator()
        val before = coordinator.snapshot.value.sessionEpoch

        coordinator.stopSpeaking()

        assertTrue(coordinator.snapshot.value.sessionEpoch > before)
        assertNull(coordinator.snapshot.value.activeTurnId)
        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
    }
}
