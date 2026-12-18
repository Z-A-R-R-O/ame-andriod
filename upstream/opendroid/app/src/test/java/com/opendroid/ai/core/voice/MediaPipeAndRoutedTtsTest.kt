package com.opendroid.ai.core.voice

import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaPipeAndRoutedTtsTest {

    @Test
    fun customPronunciationsPreserveNonNameWordsAndNormalizeTargets() {
        val input = "Hi Zarro, I'm Ame. Zenro and Ame's game in America works well for Zarro's plan."
        val prepared = SpokenTextPreparer.applyKokoroCustomPronunciations(input)
        assertEquals(
            "Hi Zah-roh, I'm Ah-meh. Zen-roh and Ah-meh's game in America works well for Zah-roh's plan.",
            prepared
        )

        val ameilaPrepared = SpokenTextPreparer.applyKokoroCustomPronunciations("Hi Zarro, I'm Ameila, your companion inside AME.")
        assertEquals(
            "Hi Zah-roh, I'm uh-may-la, your companion inside Ah-meh.",
            ameilaPrepared
        )
    }

    @Test
    fun liteRtModelValidationRejectsMissingAndCorruptedFiles() {
        val root = Files.createTempDirectory("white3-model-mgr").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateLiteRtGpuInstalled())
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateLiteRtCpuInstalled())

            val gpuDir = mgr.liteRtDirectory().apply { mkdirs() }
            val gpuFile = File(gpuDir, LiteRtKokoroModelSpec.GPU_FILE_NAME)
            gpuFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            val corrupted = mgr.validateLiteRtGpuInstalled()
            assertTrue("Expected Corrupted on truncated file, got $corrupted", corrupted is VoiceModelAvailability.Corrupted)

            val noConsent = runBlocking { mgr.downloadLiteRtGpuModel(consentConfirmed = false) }
            assertTrue(noConsent.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun chunkEdgeTrimmingStripsLongZeroPaddingWithoutDroppingSpeech() {
        val context = RuntimeEnvironment.getApplication()
        val mgr = VoiceModelManager(modelsRootDir = Files.createTempDirectory("white3-trim").toFile())
        val engine = MediaPipeKokoroTtsEngine(context, mgr)
        val sr = 24_000
        // 400ms leading silence + 300ms tone + 500ms trailing silence = 1200ms = 28800 samples
        val leadSilence = FloatArray((sr * 0.40f).toInt())
        val tone = FloatArray((sr * 0.30f).toInt()) { idx ->
            kotlin.math.sin(2.0 * Math.PI * 440.0 * idx / sr).toFloat() * 0.35f
        }
        val tailSilence = FloatArray((sr * 0.50f).toInt())
        val combined = leadSilence + tone + tailSilence

        val trimmed = engine.trimChunkEdges(combined, sr)
        // Expected: ~25ms lead + 300ms speech + ~70ms tail = ~395ms (< 460ms vs 1200ms)
        val trimmedMs = (trimmed.size * 1000.0) / sr
        assertTrue("Expected < 460ms after trimming dead silence, got ${trimmedMs}ms", trimmedMs < 460.0)
        assertTrue("Expected > 280ms so speech is intact, got ${trimmedMs}ms", trimmedMs > 280.0)

        val allSilent = engine.trimChunkEdges(FloatArray(2400), sr)
        assertEquals(0, allSilent.size)
    }

    @Test
    @Config(sdk = [26])
    fun mediaPipeReportsUnavailableOnApi26AndRoutedEngineRespectsRollbackFallback() {
        val context = RuntimeEnvironment.getApplication()
        val root = Files.createTempDirectory("white3-routed-api26").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            val liteRt = MediaPipeKokoroTtsEngine(context, mgr)
            val sherpa = SherpaKokoroTtsEngine(mgr)
            val routed = RoutedNeuralTtsEngine(liteRt, sherpa)

            assertFalse(liteRt.isModelAvailable())
            assertFalse(liteRt.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M))
            assertFalse(routed.isModelAvailable())
            assertTrue(liteRt.ensureLoaded(preferGpu = true).isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun adaptiveJitterDefaultAndTrimMemorySafeWhenIdle() {
        val context = RuntimeEnvironment.getApplication()
        val mgr = VoiceModelManager(modelsRootDir = Files.createTempDirectory("white3-trim-mem").toFile())
        val engine = MediaPipeKokoroTtsEngine(context, mgr)
        assertEquals(250, engine.startJitterBufferMs)
        engine.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        engine.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun llmConfigPreservesBackwardCompatibilityAndDefaultsToAutoKokoroBackend() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<LLMConfig>("{}")
        assertEquals(KokoroBackendMode.AUTO, decoded.kokoroBackendMode)
        assertEquals(KokoroVoiceProfile.AME_WHITE.id, decoded.voiceProfileId)
        assertEquals(0.96f, decoded.ttsSpeechRate, 0.001f)
    }

    @Test
    fun warmUpSmartFallsThroughWithoutCrashAndPlannerUsesFastClauseZeroThresholds() {
        val context = RuntimeEnvironment.getApplication()
        val root = Files.createTempDirectory("flash5-routed-smart").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            val liteRt = MediaPipeKokoroTtsEngine(context, mgr)
            val sherpa = SherpaKokoroTtsEngine(mgr)
            val routed = RoutedNeuralTtsEngine(liteRt, sherpa)

            routed.warmUpSmart(VoiceOutputProvider.AUTO)
            routed.warmUpSmart(VoiceOutputProvider.KOKORO_NEURAL)
            assertFalse(routed.isLoaded)

            val fastSegmenter = SpokenClauseSegmenter(
                firstClauseMinChars = 11,
                followUpClauseMinChars = 56
            )
            val clauses = fastSegmenter.appendDelta("Heyy Zarro! How is your morning going?")
            assertEquals(listOf("Heyy Zarro!"), clauses)
        } finally {
            root.deleteRecursively()
        }
    }
}
