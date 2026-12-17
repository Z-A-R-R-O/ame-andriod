package com.opendroid.ai.core.voice

import android.content.Context
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectAliveQualificationTest {

    private fun buildWav16Mono(samples: FloatArray, sampleRateHz: Int = 24_000): ByteArray {
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRateHz)
            putInt(sampleRateHz * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
        val out = ByteArrayOutputStream(44 + dataBytes)
        out.write(header)
        val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            pcmBuf.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        out.write(pcmBuf.array())
        return out.toByteArray()
    }

    @Test
    fun legacyExperimentalVoiceProvidersAndProfileIdsMigrateSafelyToAmeWhite() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val legacyProviders = listOf("CHATTERBOX_TURBO", "POCKET_NEURAL", "SUPERTONIC_NEURAL", "KITTEN_FAST")
        for (legacy in legacyProviders) {
            val payload = """{"voiceOutputProvider":"$legacy","voiceProfileId":"chatterbox_ame_synth","ttsSpeechRate":0.96}"""
            val decoded = json.decodeFromString<LLMConfig>(payload)
            assertEquals("Obsolete provider $legacy must migrate cleanly to AUTO", VoiceOutputProvider.AUTO, decoded.voiceOutputProvider)
            assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.fromId(decoded.voiceProfileId))
            assertEquals("ame_white", KokoroVoiceProfile.fromId(decoded.voiceProfileId).id)
        }
        // Custom fields & settings survive migration without crashing
        val withUnknownField = """{"voiceOutputProvider":"KITTEN_FAST","removedExperimentalSlider":0.8,"ttsSpeechRate":1.05}"""
        val decoded2 = json.decodeFromString<LLMConfig>(withUnknownField)
        assertEquals(VoiceOutputProvider.AUTO, decoded2.voiceOutputProvider)
        assertEquals(1.05f, decoded2.ttsSpeechRate, 0.001f)
    }

    @Test
    fun cleanupObsoleteExperimentalModelsDeletesOnlyExperimentalDirsAndPreservesKokoroAndAsr() {
        val root = Files.createTempDirectory("alive-cleanup-test").toFile()
        try {
            val voiceRoot = File(root, "voice_models").apply { mkdirs() }
            val speechRoot = File(root, "speech_models").apply { mkdirs() }

            // Create fake experimental directories to clean
            val cbDir = File(voiceRoot, "chatterbox-turbo").apply { mkdirs() }
            File(cbDir, "weights.bin").writeBytes(ByteArray(4096))
            val pocketDir = File(voiceRoot, "pocket-tts-int8").apply { mkdirs() }
            File(pocketDir, "lm.onnx").writeBytes(ByteArray(2048))
            val superDir = File(voiceRoot, "supertonic-3-int8").apply { mkdirs() }
            File(superDir, "tts.onnx").writeBytes(ByteArray(1024))
            val kittenDir = File(voiceRoot, "kitten-nano-en-v0_8-int8").apply { mkdirs() }
            File(kittenDir, "model.int8.onnx").writeBytes(ByteArray(512))

            // Keep targets (Kokoro GPU, Kokoro CPU, Lexicon, Whisper/Zipformer ASR)
            val gpuKokoro = File(voiceRoot, "kokoro-litert-lm").apply { mkdirs() }
            File(gpuKokoro, LiteRtKokoroModelSpec.GPU_FILE_NAME).writeBytes(ByteArray(128))
            val cpuKokoro = File(voiceRoot, "kokoro-int8-multi-lang-v1_0").apply { mkdirs() }
            File(cpuKokoro, "model.int8.onnx").writeBytes(ByteArray(128))
            val asrWhisper = File(speechRoot, "whisper-small-int8").apply { mkdirs() }
            File(asrWhisper, "encoder.int8.onnx").writeBytes(ByteArray(256))

            val mgr = VoiceModelManager(modelsRootDir = voiceRoot)
            val reclaimed = mgr.cleanupObsoleteExperimentalModels()
            assertEquals(4096L + 2048L + 1024L + 512L, reclaimed)

            assertFalse(cbDir.exists())
            assertFalse(pocketDir.exists())
            assertFalse(superDir.exists())
            assertFalse(kittenDir.exists())

            assertTrue("Must preserve GPU Kokoro", File(gpuKokoro, LiteRtKokoroModelSpec.GPU_FILE_NAME).exists())
            assertTrue("Must preserve CPU Kokoro", File(cpuKokoro, "model.int8.onnx").exists())
            assertTrue("Must preserve ASR models", File(asrWhisper, "encoder.int8.onnx").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun bundledAliveExpressionAssetsLoadVerifyShaAndRespectSafetyAndCooldown() {
        val context: Context = RuntimeEnvironment.getApplication()
        val library = ExpressionAssetLibrary(context)

        // Lazy init: before first lookup, 0 bytes cached
        assertEquals(0, library.cachedMemoryBytes())

        val manifest = library.getManifest()
        assertTrue("Manifest should contain curated ALIVE expressions", manifest.assets.size >= 15)
        assertEquals(24_000, manifest.targetSampleRateHz)

        // Load all bundled clips and confirm valid 24 kHz PCM + SHA-256 verification + bounded 4 MB cache
        for (meta in manifest.assets) {
            val clip = library.loadClip(meta)
            assertNotNull("Bundled asset ${meta.assetId} failed load/SHA verification", clip)
            assertEquals(24_000, clip!!.sampleRateHz)
            assertTrue(clip.samples.size > 2000)
        }
        assertTrue(library.cachedMemoryBytes() > 0)
        assertTrue(library.cachedMemoryBytes() <= ExpressionAssetLibrary.MAX_CACHE_BYTES)

        // Safety gate: NEVER play laughter/giggle/chuckle in sad/worried/frustrated/focused contexts
        assertNull(library.selectAndLoadClip(ExpressionEventType.LAUGH, TentativeEmotion.SAD, AmePersonalityMode.CARING))
        assertNull(library.selectAndLoadClip(ExpressionEventType.GIGGLE, TentativeEmotion.WORRIED, AmePersonalityMode.CARING))
        assertNull(library.selectAndLoadClip(ExpressionEventType.CHUCKLE, TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED))

        // Playful/happy laugh & caring aww ARE permitted and rotate across variants (anti-repetition)
        val firstLaugh = library.selectAndLoadClip(ExpressionEventType.LAUGH, TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL, targetIntensity = 0.6f)
        val secondLaugh = library.selectAndLoadClip(ExpressionEventType.LAUGH, TentativeEmotion.EXCITED, AmePersonalityMode.PLAYFUL, targetIntensity = 0.6f)
        assertNotNull(firstLaugh)
        assertNotNull(secondLaugh)
        assertFalse("Cooldown should avoid repeating identical laugh back-to-back", firstLaugh!!.metadata.assetId == secondLaugh!!.metadata.assetId)
    }

    @Test
    fun corruptedMissingOrTraversalAssetsFailGracefullyWithoutThrowing() {
        val goodPcm = buildWav16Mono(FloatArray(4800) { 0.1f })
        val goodSha = MessageDigest.getInstance("SHA-256").digest(goodPcm).joinToString("") { "%02x".format(it) }
        val manifest = ExpressionAssetManifest(
            assets = listOf(
                ExpressionAssetMetadata("good_clip", "good_clip.wav", "laughter", "LAUGH", sha256 = goodSha),
                ExpressionAssetMetadata("bad_sha", "bad_sha.wav", "laughter", "LAUGH", sha256 = "0".repeat(64)),
                ExpressionAssetMetadata("missing_clip", "missing.wav", "warmth", "AWW", sha256 = ""),
                ExpressionAssetMetadata("traversal_clip", "../evil.wav", "warmth", "AWW", sha256 = "")
            )
        )
        val lib = ExpressionAssetLibrary.createForTesting(
            manifest = manifest,
            wavBytesByFileName = mapOf(
                "good_clip.wav" to goodPcm,
                "bad_sha.wav" to goodPcm
            )
        )
        assertNotNull(lib.loadClip(manifest.assets[0]))
        assertNull("SHA mismatch must fail safely to null", lib.loadClip(manifest.assets[1]))
        assertNull("Missing asset must fail safely to null", lib.loadClip(manifest.assets[2]))
        assertNull("Traversal path must fail safely to null", lib.loadClip(manifest.assets[3]))
    }

    @Test
    fun emotionalAudioComposerEnforcesBoundsAndFallsBackToKokoroOnAssetFailure() {
        val recordedClauses = mutableListOf<String>()
        val recordedPrecomputed = mutableListOf<Int>()
        val recordedPauses = mutableListOf<Int>()
        var finished = false
        val fakeSession = object : KokoroStreamSession {
            override fun enqueueClause(text: String) { recordedClauses += text }
            override fun enqueuePrecomputedPcm(samples: FloatArray, sampleRateHz: Int) { recordedPrecomputed += samples.size }
            override fun enqueueSilenceMs(durationMs: Int) { recordedPauses += durationMs }
            override fun finish() { finished = true }
            override fun abort() {}
            override fun awaitCompletion(timeoutMs: Long): Boolean = true
        }

        // Empty asset library -> fallback spoken text still plays via Kokoro without crashing!
        val emptyLib = ExpressionAssetLibrary.createForTesting(ExpressionAssetManifest())
        val plan = EmotionalAudioComposer.composePlan(
            rawResponseText = "Hahahaha! Thank youuuu, Zarrooo!",
            emotion = TentativeEmotion.EXCITED,
            personalityMode = AmePersonalityMode.CELEBRATION,
            profileConfig = PersonalityProfileConfig(hybridExpressionsEnabled = true),
            mode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
        )
        assertEquals("Hahahaha! Thank youuuu, Zarrooo!", plan.displayedText)
        assertTrue(plan.events.any { it is AudioComposerEvent.Expression })

        EmotionalAudioComposer.streamPlanIntoSession(plan, fakeSession, emptyLib)
        fakeSession.finish()
        assertTrue(finished)
        assertEquals("Fallback should enqueue live Kokoro when clip unavailable", 0, recordedPrecomputed.size)
        assertTrue("Fallback must still enqueue spoken clauses", recordedClauses.isNotEmpty())
        assertTrue(recordedClauses.any { it.contains("Zah-roh") })

        // Verify Original White mode emits zero Expression assets and respects laughterFrequency = 0
        val origPlan = EmotionalAudioComposer.composePlan(
            rawResponseText = "Hahahaha! Ready when you are, Zarro.",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            mode = WhiteExpressionMode.ORIGINAL_WHITE
        )
        assertFalse(origPlan.events.any { it is AudioComposerEvent.Expression })

        val zeroLaughPlan = EmotionalAudioComposer.composePlan(
            rawResponseText = "Hahahaha! That's sweet, Zarro.",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            profileConfig = PersonalityProfileConfig(laughterFrequency = 0f),
            mode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
        )
        assertFalse(zeroLaughPlan.events.any { it is AudioComposerEvent.Expression && it.eventType == ExpressionEventType.LAUGH })
    }

    @Test
    fun fiveTierVoiceCapabilityRegistryDeclaresHybridTruthHonestly() {
        val hybrid = VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID
        assertEquals(CapabilitySupport.NATIVELY_SUPPORTED, hybrid.supportFor(VoiceCapability.NATURAL_SPEECH))
        assertEquals(CapabilitySupport.NATIVELY_SUPPORTED, hybrid.supportFor(VoiceCapability.HARDWARE_ACCELERATION))
        assertEquals(CapabilitySupport.VERIFIED_EXTENSION, hybrid.supportFor(VoiceCapability.EMOTION_CONDITIONING))
        assertEquals(CapabilitySupport.ASSET_BASED, hybrid.supportFor(VoiceCapability.NATIVE_LAUGHTER))
        assertEquals(CapabilitySupport.ASSET_BASED, hybrid.supportFor(VoiceCapability.NATIVE_GIGGLES))
        assertEquals(CapabilitySupport.ASSET_BASED, hybrid.supportFor(VoiceCapability.NATIVE_SIGHING))
        assertEquals(CapabilitySupport.UNSUPPORTED, hybrid.supportFor(VoiceCapability.PITCH_CONTROL))
    }
}
