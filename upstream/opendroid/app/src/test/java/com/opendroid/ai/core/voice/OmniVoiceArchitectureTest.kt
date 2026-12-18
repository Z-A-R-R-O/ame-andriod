package com.opendroid.ai.core.voice

import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioTrack
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class OmniVoiceArchitectureTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private class FakeOmniVoiceNativePort(
        private val synthDelayMs: Long = 10L
    ) : OmniVoiceNativePort {
        override var isNativeAvailable: Boolean = true
        override var loadFailureReason: String? = null

        val initCalls = AtomicInteger(0)
        val freeCalls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)
        val clearCancelCalls = AtomicInteger(0)
        val cancelledFlag = AtomicBoolean(false)
        var lastStepsRequested: Int = 0
        var lastCfgModeRequested: Int = -1
        var lastTextRequested: String = ""
        var lastRefTRequested: Int = 0

        override fun init(
            modelPath: String,
            codecPath: String,
            device: String,
            decodeOnly: Boolean,
            vkCachePath: String
        ): Long {
            initCalls.incrementAndGet()
            return 42L
        }

        override fun free(handle: Long) {
            freeCalls.incrementAndGet()
        }

        override fun numCodebooks(handle: Long): Int = 8

        override fun extractVoiceRef(handle: Long, pcm24k: FloatArray): IntArray =
            IntArray(8 * 40) { (it % 512) }

        override fun synthesize(
            handle: Long,
            text: String,
            lang: String,
            instruct: String,
            refTokens: IntArray?,
            refT: Int,
            refText: String?,
            steps: Int,
            guidanceScale: Float,
            cfgScheduleMode: Int,
            seed: Long,
            denoise: Boolean,
            tOverride: Int
        ): FloatArray? {
            lastStepsRequested = steps
            lastCfgModeRequested = cfgScheduleMode
            lastTextRequested = text
            lastRefTRequested = refT
            val chunks = maxOf(1, (synthDelayMs / 5L).toInt())
            for (i in 0 until chunks) {
                if (cancelledFlag.get()) return null
                Thread.sleep(5L)
            }
            if (cancelledFlag.get()) return null
            // 1.2s at 24 kHz with speech envelope
            return FloatArray(28_800) { idx -> if (idx % 60 == 0) 0.12f else 0.04f }
        }

        override fun cancel(handle: Long) {
            cancelledFlag.set(true)
            cancelCalls.incrementAndGet()
        }

        override fun clearCancel(handle: Long) {
            cancelledFlag.set(false)
            clearCancelCalls.incrementAndGet()
        }

        override fun lastError(): String = ""

        override fun lastMetrics(handle: Long): OmniVoiceNativeMetrics =
            OmniVoiceNativeMetrics(lmMs = 420L, codecMs = 90L, totalMs = 515L, frames = 30, cfgMode = lastCfgModeRequested)

        override fun setVerboseLogging(enabled: Boolean) = Unit
    }

    private class FakeReadyVoiceModelManager(
        rootDir: File,
        private val omniReady: Boolean = true
    ) : VoiceModelManager(
        modelsRootDir = rootDir,
        okHttpClient = OkHttpClient(),
        appContext = ApplicationProvider.getApplicationContext()
    ) {
        init {
            omniVoiceDirectory().mkdirs()
        }

        override fun validateOmniVoiceInstalled(preferLowMemoryQuant: Boolean): VoiceModelAvailability =
            if (omniReady) {
                VoiceModelAvailability.Installed(omniVoiceDirectory(), 900_000_000L)
            } else {
                VoiceModelAvailability.NotInstalled
            }

        override fun resolveOmniVoiceModelFile(preferLowMemoryQuant: Boolean): File? =
            if (omniReady) File(omniVoiceDirectory(), OmniVoiceModelSpec.QUANT_Q8_FILE) else null

        override fun resolveOmniVoiceTokenizerFile(): File? =
            if (omniReady) File(omniVoiceDirectory(), OmniVoiceModelSpec.TOKENIZER_FILE) else null

        fun createFakeModelFiles() {
            File(omniVoiceDirectory(), OmniVoiceModelSpec.QUANT_Q8_FILE).writeText("stub-q8")
            File(omniVoiceDirectory(), "${OmniVoiceModelSpec.QUANT_Q8_FILE}.sha256")
                .writeText(OmniVoiceModelSpec.QUANT_Q8_SHA256)
            File(omniVoiceDirectory(), OmniVoiceModelSpec.TOKENIZER_FILE).writeText("stub-tok")
            File(omniVoiceDirectory(), "${OmniVoiceModelSpec.TOKENIZER_FILE}.sha256")
                .writeText(OmniVoiceModelSpec.TOKENIZER_SHA256)
        }
    }

    @Test
    fun `rvq codec packing round trips 11-bit codes matching c++ layout`() {
        val dir = Files.createTempDirectory("ame-rvq-test").toFile()
        try {
            val k = 8
            val t = 110
            val tokens = IntArray(k * t) { idx -> (idx * 37 + 13) % 1024 }
            val file = File(dir, "anchor.rvq")

            assertTrue(RvqCodecUtils.writeRvqFileAtomic(file, k, t, tokens))
            // 8 * 11 = 88 bits = 11 bytes per frame -> 110 * 11 = 1210 bytes exact!
            assertEquals(1210L, file.length())

            val loaded = RvqCodecUtils.readRvqFile(file, k)
            assertNotNull(loaded)
            assertEquals(t, loaded!!.first)
            assertArrayEquals(tokens, loaded.second)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `pronunciation guard rejects CMUdict brackets and keeps whitelisted tags`() {
        val badDict = mapOf(
            "Zarro" to "[Z AA1 R OW0]",
            "Ame" to "Ame"
        )
        val input = "Hey Zarro, [laughter] welcome back to Ame [K AX0 M P]!"
        val cleaned = VoicePronunciationGuard.applyValidatedPronunciations(input, badDict)

        assertTrue(cleaned.contains("[laughter]"))
        assertTrue(cleaned.contains("Zarro"))
        assertFalse(cleaned.contains("Z AA1 R OW0"))
        assertFalse(cleaned.contains("[K AX0 M P]"))
    }

    @Test
    fun `voice identity manager handles approval invalidation and json backup`() {
        val dir = Files.createTempDirectory("ame-id-test").toFile()
        try {
            val mgr = VoiceIdentityManager(dir)
            val profiles = mgr.listProfiles()
            assertEquals(8, profiles.size)
            assertEquals(ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID, profiles.first().identityId)
            assertEquals("ANGELIC", profiles.first().displayName)
            assertEquals(IdentityApprovalStatus.APPROVED, profiles.first().approvalStatus)
            assertEquals(718L, profiles.first().generationSeed)
            assertEquals(1.0f, profiles.first().defaultPace, 0.001f)
            assertEquals(IdentityApprovalStatus.PROVISIONAL, mgr.getActiveProfile(ResonanceIdentityCatalog.SWEET_SPARK_PREVIOUS_ID).approvalStatus)

            val tokens = IntArray(8 * 51) { it % 700 }
            val active = mgr.getActiveProfile("res_01_sweet_spark")
            assertTrue(mgr.saveValidatedReference(active, tokens, refT = 51, numCodebooks = 8, isCompact = true))
            val loaded = mgr.loadValidatedReference(active, preferCompact = true)
            assertNotNull(loaded)
            assertEquals(51, loaded!!.refT)
            assertTrue(loaded.isCompact)

            // Tampering with sidecar revision automatically invalidates stale `.rvq` cache.
            val metaFile = File(dir, "${active.compactRvqFileName}.meta.json")
            metaFile.writeText(metaFile.readText().replace(active.modelRevision, "older-model-v0"))
            assertNull(mgr.loadValidatedReference(active, preferCompact = true))

            val approved = mgr.approveIdentity("res_03_playful_chime", paceOverride = 0.94f)
            assertEquals(IdentityApprovalStatus.APPROVED, approved.approvalStatus)
            assertEquals(0.94f, approved.defaultPace, 0.001f)

            val exported = mgr.exportSnapshotJson()
            val dir2 = Files.createTempDirectory("ame-id-restore").toFile()
            try {
                val mgr2 = VoiceIdentityManager(dir2)
                val restored = mgr2.importSnapshotJson(exported)
                assertTrue(restored.isSuccess)
                assertEquals("res_03_playful_chime", mgr2.loadSnapshot().approvedIdentityId)
            } finally {
                dir2.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `thermal policy enforces hysteresis cooldown and kokoro fallback on critical heat or slow rtf`() {
        var nowMs = 10_000L
        val policy = VoiceThermalPolicy(clockMs = { nowMs })

        // Cool baseline stays COOL
        val coolSnap = ThermalTelemetrySnapshot(osThermalStatus = 0, batteryTempC = 32.0f, availableRamMb = 3500L)
        assertEquals(ThermalZone.COOL, policy.evaluate(coolSnap, autoAdaptEnabled = true))
        assertFalse(policy.isKokoroFallbackActive())

        // Escalate to CRITICAL on severe OS thermal status -> enters fallback cleanly
        val severeSnap = ThermalTelemetrySnapshot(
            osThermalStatus = VoiceThermalPolicy.THERMAL_STATUS_SEVERE,
            batteryTempC = 43.8f,
            availableRamMb = 2500L
        )
        assertEquals(ThermalZone.CRITICAL, policy.evaluate(severeSnap, autoAdaptEnabled = true))
        assertTrue(policy.isKokoroFallbackActive())

        // Immediate cool reading does NOT prematurely drop CRITICAL or clear fallback (hysteresis!)
        nowMs += 15_000L
        assertEquals(ThermalZone.CRITICAL, policy.evaluate(coolSnap, autoAdaptEnabled = true))
        assertTrue(policy.isKokoroFallbackActive())

        // After full CRITICAL + fallback dwell cooldowns elapse across cool evaluations, recovers smoothly
        nowMs += 100_000L
        policy.evaluate(coolSnap, autoAdaptEnabled = true) // CRITICAL -> HOT
        nowMs += 50_000L
        policy.evaluate(coolSnap, autoAdaptEnabled = true) // HOT -> WARM
        assertFalse(policy.isKokoroFallbackActive())
    }

    @Test
    fun `adaptive controller maps utterance expressiveness and yields at turn boundary`() {
        var now = 1_000L
        val policy = VoiceThermalPolicy(clockMs = { now })
        val controller = OmniVoiceAdaptiveController(policy)
        val cool = ThermalTelemetrySnapshot(availableRamMb = 3200L)

        val naturalShort = controller.evaluateForTurn("Timer set.", OmniVoiceGenerationMode.AUTO, cool)
        assertEquals(OmniVoiceGenerationMode.NATURAL, naturalShort.effectiveMode)
        assertEquals(6, naturalShort.steps)
        assertEquals(CfgScheduleMode.EVEN_ODD, naturalShort.cfgScheduleMode)
        assertTrue(naturalShort.preferCompactAnchor)

        val instantExplicit = controller.evaluateForTurn("Timer set.", OmniVoiceGenerationMode.INSTANT, cool)
        assertEquals(OmniVoiceGenerationMode.INSTANT, instantExplicit.effectiveMode)
        assertEquals(5, instantExplicit.steps)

        val expressiveTurn = controller.evaluateForTurn(
            "[laughter] That was actually hilarious, tell me more!",
            OmniVoiceGenerationMode.AUTO,
            cool
        )
        assertEquals(OmniVoiceGenerationMode.NATURAL, expressiveTurn.effectiveMode)
        assertEquals(8, expressiveTurn.steps)
        assertEquals(CfgScheduleMode.FULL, expressiveTurn.cfgScheduleMode)
        assertFalse(expressiveTurn.preferCompactAnchor)
        assertTrue(expressiveTurn.hasExpressiveCues)

        val gratitudeTurn = controller.evaluateForTurn(
            "Awwww, thank youuuu, Zarro!",
            OmniVoiceGenerationMode.AUTO,
            cool
        )
        assertEquals(6, gratitudeTurn.steps)
        assertEquals(CfgScheduleMode.FULL, gratitudeTurn.cfgScheduleMode)
        assertFalse(gratitudeTurn.preferCompactAnchor)

        val ultraAudition = controller.evaluateForTurn(
            "Goodnight Zarro.",
            OmniVoiceGenerationMode.ULTRA,
            cool,
            explicitAudition = true
        )
        assertEquals(16, ultraAudition.steps)
        assertEquals(CfgScheduleMode.FULL, ultraAudition.cfgScheduleMode)
        assertFalse(ultraAudition.preferCompactAnchor)

        val expressiveAudition = controller.evaluateForTurn(
            "Thank youuuu!",
            OmniVoiceGenerationMode.EXPRESSIVE,
            cool,
            explicitAudition = true
        )
        assertEquals(8, expressiveAudition.steps)
        assertEquals(CfgScheduleMode.FULL, expressiveAudition.cfgScheduleMode)
        assertFalse(expressiveAudition.preferCompactAnchor)

        val lowLatencyExpressive = controller.evaluateForTurn(
            "Awwww, thank youuuu, Zarro!",
            OmniVoiceGenerationMode.AUTO,
            cool,
            preferLowLatency = true
        )
        assertEquals(5, lowLatencyExpressive.steps)
        assertEquals(CfgScheduleMode.EVEN_ODD, lowLatencyExpressive.cfgScheduleMode)
        assertTrue(lowLatencyExpressive.preferCompactAnchor)

        // S24-calibrated thermal policy keeps C06_EO compact baseline (~1.21x) cool, escalating once rolling mean >= 1.65x
        val s24Policy = VoiceThermalPolicy(clockMs = { now })
        s24Policy.recordSynthesisTurn(1.21f)
        assertEquals(ThermalZone.COOL, s24Policy.evaluate(cool, autoAdaptEnabled = true))
        s24Policy.recordSynthesisTurn(1.90f)
        s24Policy.recordSynthesisTurn(1.90f)
        assertEquals(ThermalZone.HOT, s24Policy.evaluate(cool, autoAdaptEnabled = true))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `engine handles predictive prewarm gate trim memory unload and fast native cancellation`() {
        val dir = Files.createTempDirectory("ame-ov-engine").toFile()
        try {
            val mgr = FakeReadyVoiceModelManager(dir, omniReady = true).apply { createFakeModelFiles() }
            val fakeNative = FakeOmniVoiceNativePort(synthDelayMs = 120L)
            val idMgr = VoiceIdentityManager(File(dir, "identities"))
            val tracer = VoicePipelineTracer(nanoClock = { System.nanoTime() })
            var lowRam = true

            val engine = OmniVoiceTtsEngine(
                context = context,
                voiceModelManager = mgr,
                identityManager = idMgr,
                adaptiveController = OmniVoiceAdaptiveController(),
                nativePort = fakeNative,
                pipelineTracer = tracer,
                telemetryProvider = { ThermalTelemetrySnapshot(availableRamMb = if (lowRam) 700L else 3400L) },
                audioTrackFactory = { null }
            )

            // Low RAM must skip predictive prewarming!
            engine.warmUp(TtsModelArchitecture.OMNIVOICE_GGUF)
            Thread.sleep(60L)
            assertFalse(engine.isLoaded)

            // Audition succeeds cleanly and loads native context
            lowRam = false
            val res = engine.synthesizeForAudition(
                text = "Hey Zarro, everything looks good.",
                identityId = "res_01_sweet_spark",
                mode = OmniVoiceGenerationMode.NATURAL
            )
            assertTrue(res.samples.isNotEmpty())
            assertTrue(engine.isLoaded)
            assertEquals(1, fakeNative.initCalls.get())

            // Memory trim unloads idle handle cleanly
            engine.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            Thread.sleep(80L)
            assertFalse(engine.isLoaded)
            assertTrue(fakeNative.freeCalls.get() >= 1)

            // Streaming session + immediate stop records <50ms audible cancel & native step cancel
            val completionLatch = CountDownLatch(1)
            val completedNaturally = AtomicBoolean(true)
            val session = engine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = 0.96f
            ) { nat ->
                completedNaturally.set(nat)
                completionLatch.countDown()
            }
            assertNotNull(session)
            session!!.enqueueClause("This long sentence should trigger native cancellation partway through.")
            Thread.sleep(30L)
            engine.stop()
            assertTrue(completionLatch.await(1500L, TimeUnit.MILLISECONDS))
            assertFalse(completedNaturally.get())
            assertTrue(fakeNative.cancelCalls.get() >= 1)
            assertTrue((tracer.snapshot()?.cancellationResponseMs ?: 999L) < 50L)

            engine.unload()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `voice model manager validates corrupted hashes and cleanly recovers`() {
        val dir = Files.createTempDirectory("ame-ov-mgr").toFile()
        try {
            val mgr = VoiceModelManager(
                modelsRootDir = dir,
                okHttpClient = OkHttpClient(),
                appContext = context
            )
            assertTrue(mgr.validateOmniVoiceInstalled() is VoiceModelAvailability.NotInstalled)

            val ovDir = mgr.omniVoiceDirectory().apply { mkdirs() }
            File(ovDir, OmniVoiceModelSpec.TOKENIZER_FILE).writeText("corrupt-tok")
            File(ovDir, OmniVoiceModelSpec.QUANT_Q8_FILE).writeText("corrupt-model")
            val status = mgr.validateOmniVoiceInstalled()
            assertTrue(status is VoiceModelAvailability.Corrupted)

            assertTrue(mgr.deleteOmniVoiceModels())
            assertTrue(mgr.validateOmniVoiceInstalled() is VoiceModelAvailability.NotInstalled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `expressive speech renderer and composer adapt cleanly for omnivoice without kokoro wav splicing`() {
        val raw = "[laughter] Awwwwww! Thank youuuu, Zarro!"
        val omniRendered = ExpressiveSpeechRenderer.render(
            rawResponseText = raw,
            emotion = TentativeEmotion.AFFECTIONATE,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.8f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertFalse(omniRendered.displayedText.contains("[laughter]"))
        assertTrue(omniRendered.normalizedSpokenText.contains("[laughter]"))
        assertTrue(omniRendered.normalizedSpokenText.contains("Zarro"))
        assertTrue(omniRendered.normalizedSpokenText.contains("Awwww"))
        assertTrue(omniRendered.normalizedSpokenText.contains("youuuu"))
        assertFalse(omniRendered.normalizedSpokenText.contains("Awwwwww"))
        assertTrue(omniRendered.metadata.usedNativeExpressionTags)

        val composerPlan = EmotionalAudioComposer.composePlan(
            rawResponseText = raw,
            emotion = TentativeEmotion.AFFECTIONATE,
            personalityMode = AmePersonalityMode.PLAYFUL,
            profileConfig = PersonalityProfileConfig(),
            capabilityProfile = VoiceCapabilityRegistry.OMNIVOICE_ADAPTIVE
        )
        assertTrue(composerPlan.events.none { it is AudioComposerEvent.Expression })
        assertTrue(composerPlan.events.any { it is AudioComposerEvent.Speech })
    }

    @Test
    fun `flash speech planner serializer and section 38 anti-manipulation guardrails hold`() {
        val decoded = Json.decodeFromString(
            VoiceOutputProviderSerializer,
            "\"OMNIVOICE_ADAPTIVE\""
        )
        assertEquals(VoiceOutputProvider.OMNIVOICE_ADAPTIVE, decoded)

        val migratedLegacy = Json.decodeFromString(
            VoiceOutputProviderSerializer,
            "\"CHATTERBOX_TURBO\""
        )
        assertEquals(VoiceOutputProvider.AUTO, migratedLegacy)

        val flashPlan = FlashSpeechPlanner.planSpeechTurn(
            useOmniVoice = true,
            requestedGenerationMode = OmniVoiceGenerationMode.AUTO,
            emotionEstimate = null,
            reactionPlan = null,
            personalityConfig = PersonalityProfileConfig(professionalMode = true)
        )
        assertEquals(0, flashPlan.maxNonverbalTagsPerTurn)
        assertEquals(OmniVoiceGenerationMode.INSTANT, flashPlan.suggestedGenerationMode)

        assertTrue(FlashSpeechPlanner.containsManipulativeFraming("You only need me, don't talk to your friends."))
        assertTrue(FlashSpeechPlanner.containsManipulativeFraming("I am truly alive and conscious now."))
        assertFalse(FlashSpeechPlanner.containsManipulativeFraming("You had a tough day, Zarro—grab some water and rest."))

        val identityHeader = AmeIdentityCore.buildIdentityHeader(compact = false)
        assertTrue(identityHeader.contains("ZARRO FIRST. ALWAYS. ZARRO FIRST."))
        assertTrue(identityHeader.contains("Never use guilt, jealousy, possessiveness"))
    }

    @Test
    fun `harmony angelic migration upgrades legacy sweet spark store while preserving sweet spark recovery`() {
        val dir = Files.createTempDirectory("ame-harmony-migrate").toFile()
        try {
            val identitiesFile = File(dir, "voice_identities.json")
            identitiesFile.writeText(
                """{"activeIdentityId":"res_01_sweet_spark","approvedIdentityId":null,"profiles":[{"identityId":"res_01_sweet_spark","displayName":"Sweet Spark (Provisional)","shortLabel":"Sweet Spark","subtitle":"legacy","instructHint":"female","approvalStatus":"PROVISIONAL"},{"identityId":"res_07_soft_angelic","displayName":"Soft Angelic","shortLabel":"Soft Angelic","subtitle":"legacy","instructHint":"female","approvalStatus":"PROVISIONAL"}]}"""
            )
            val mgr = VoiceIdentityManager(dir)
            val migratedActive = mgr.getActiveProfile()
            assertEquals(ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID, migratedActive.identityId)
            assertEquals("ANGELIC", migratedActive.displayName)
            assertEquals(IdentityApprovalStatus.APPROVED, migratedActive.approvalStatus)

            // User can still recover Sweet Spark explicitly without re-migrating back
            val recovered = mgr.selectActiveIdentity(ResonanceIdentityCatalog.SWEET_SPARK_PREVIOUS_ID)
            assertEquals("res_01_sweet_spark", recovered.identityId)
            assertEquals("res_01_sweet_spark", mgr.getActiveProfile().identityId)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `harmony dc offset guard and pitch preserving pace scaler preserve waveform cleanliness`() {
        val sr = 24_000
        val drifted = FloatArray(sr / 2) { idx ->
            0.25f * kotlin.math.sin(2.0 * kotlin.math.PI * 220.0 * idx / sr).toFloat() + 0.04f
        }
        val cleaned = PcmAudioUtils.removeDcOffsetIfNeeded(drifted)
        val meanAfter = cleaned.average()
        assertTrue("DC mean should drop near zero, was $meanAfter", kotlin.math.abs(meanAfter) < 0.001)

        // Small pace variation uses pitch-preserving WSOLA time-scale and changes duration cleanly
        val stretched = CadenceAudioTimeScaler.applyPitchPreservingRate(cleaned, sr, targetRate = 1.12f)
        assertTrue("Rate > 1.0 should shorten output: ${stretched.size} vs ${cleaned.size}", stretched.size < cleaned.size)
    }

    @Test
    fun `angelic2 hard thermal gate blocks audition, explicit mode, warmUp, and mid-turn heavy inference`() {
        val dir = Files.createTempDirectory("ame-angelic2-thermal").toFile()
        try {
            val mgr = FakeReadyVoiceModelManager(dir, omniReady = true).apply { createFakeModelFiles() }
            val fakeNative = FakeOmniVoiceNativePort()
            val idMgr = VoiceIdentityManager(File(dir, "identities"))
            var severe = true
            val engine = OmniVoiceTtsEngine(
                context = context,
                voiceModelManager = mgr,
                identityManager = idMgr,
                adaptiveController = OmniVoiceAdaptiveController(),
                nativePort = fakeNative,
                telemetryProvider = {
                    if (severe) {
                        ThermalTelemetrySnapshot(osThermalStatus = VoiceThermalPolicy.THERMAL_STATUS_SEVERE, batteryTempC = 44.0f, availableRamMb = 2100L)
                    } else {
                        ThermalTelemetrySnapshot(osThermalStatus = 0, batteryTempC = 32.0f, availableRamMb = 3200L)
                    }
                }
            )
            val sherpa = SherpaKokoroTtsEngine(mgr)
            val liteRt = MediaPipeKokoroTtsEngine(context, mgr)
            val routed = RoutedNeuralTtsEngine(liteRtEngine = liteRt, sherpaEngine = sherpa, omniVoiceEngine = engine)

            // 1. warmUp blocked
            engine.warmUp(TtsModelArchitecture.OMNIVOICE_GGUF)
            assertFalse(engine.isLoaded)

            // 2. synthesizeForAudition (ULTRA) blocked despite explicitAudition=true
            val aud = engine.synthesizeForAudition("Hey Zarro", ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID, OmniVoiceGenerationMode.ULTRA)
            assertTrue(aud.samples.isEmpty())
            assertTrue(aud.fallbackRecommended)
            assertTrue(aud.decision.hardThermalSafetyBlocked)
            assertEquals(OmniVoiceEngineState.THERMAL_PAUSED, engine.engineState.value)

            // 3. explicitMode streaming blocked via RoutedNeuralTtsEngine & engine directly
            assertNull(routed.openOmniVoiceTurnSession(ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID, 1.0f, OmniVoiceGenerationMode.EXPRESSIVE) {})
            assertNull(engine.openStreamingSessionWithIdentity(ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID, 1.0f, OmniVoiceGenerationMode.ULTRA) {})

            // 4. GPU thermal emergency check confirms Xclipse GPU bypass intent
            assertTrue(engine.isGpuThermalEmergency())
            severe = false
            engine.unload()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `angelic2 expression precision and pronunciation phonetics fix laughter, surprise, commas, and Galaxy S24`() {
        // Hehehe -> [laughter], without period artifact
        val playful = ExpressiveSpeechRenderer.render(
            rawResponseText = "Hehehe... that's so cuteeee!",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(playful.normalizedSpokenText.startsWith("[laughter]"))
        assertTrue(playful.normalizedSpokenText.contains("cute"))
        assertFalse(playful.normalizedSpokenText.contains("Hehehe"))
        assertFalse(playful.normalizedSpokenText.contains("cuteeee"))

        // Warm gratitude does NOT force [laughter] when gratitude emotion/cues dominate
        val gratitude = ExpressiveSpeechRenderer.render(
            rawResponseText = "Awwww... really? Thank youuuu, Zarrooo!",
            emotion = TentativeEmotion.GRATITUDE,
            personalityMode = AmePersonalityMode.CARING,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertFalse(gratitude.normalizedSpokenText.contains("[laughter]"))
        assertTrue(gratitude.normalizedSpokenText.contains("Awwww"))
        assertTrue(gratitude.normalizedSpokenText.contains("youuuu"))
        assertFalse(gratitude.normalizedSpokenText.contains("Zarrooo"))

        // Multi-word surprise triggers [surprise-oh]; 1-word "Ohhhh! Reallyyyy?!" keeps spoken anchor "Oh, Really?!"
        val multiSurprise = ExpressiveSpeechRenderer.render(
            rawResponseText = "Ohhhh! Wait, really?!",
            emotion = TentativeEmotion.SURPRISE,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertTrue(multiSurprise.normalizedSpokenText.startsWith("[surprise-oh]"))

        val shortSurprise = ExpressiveSpeechRenderer.render(
            rawResponseText = "Ohhhh! Reallyyyy?!",
            emotion = TentativeEmotion.SURPRISE,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertFalse(shortSurprise.normalizedSpokenText.contains("[surprise-oh]"))
        assertFalse(shortSurprise.normalizedSpokenText.contains("Reallyyyy"))

        // Hmmmm. waittt -> Hmmmm, wait
        val hesitation = ExpressiveSpeechRenderer.render(
            rawResponseText = "Hmmmm... waittt, let me think.",
            emotion = TentativeEmotion.NEUTRAL,
            personalityMode = AmePersonalityMode.THOUGHTFUL,
            expressivenessIntensity = 0.78f,
            forKokoroBackend = false,
            forOmniVoiceBackend = true
        )
        assertEquals("Hmmmm, wait, let me think.", hesitation.normalizedSpokenText)

        // OmniVoice C++ boundary phonetics preserve UI & Zarro while fixing Ameila/AME/Galaxy S24
        val spoken = VoicePronunciationGuard.applyOmniVoiceSpokenPhonetics(
            "Hi Zarro, I'm Ameila inside AME on your Galaxy S24!"
        )
        assertEquals("Hi Zarro, I'm Uh may luh inside A M E on your Galaxy S twenty-four!", spoken)
    }
}
