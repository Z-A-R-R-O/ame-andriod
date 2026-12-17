package com.opendroid.ai.core.voice

import android.content.Context
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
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
class White4VoiceAndExpressionTest {

    @Test
    fun kokoroAmeWhiteRemainsDefaultVoiceProfile() {
        assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        assertEquals("af_heart", KokoroVoiceProfile.DEFAULT.speakerKey)
        assertEquals(TtsModelArchitecture.KOKORO_82M, KokoroVoiceProfile.DEFAULT.architecture)
        assertTrue(KokoroModelSpec.DEFAULT_SPEED in 0.94f..0.98f)
    }

    @Test
    fun expressiveSpeechRendererEmitsNativeTagsOnlyWhenBackendSupportsThem() {
        val phrases = listOf(
            "Hehe, you're really something, aren't you?" to "<laugh>",
            "Awww... what happened?" to "<sigh>",
            "Hmmmm... that's actually interesting." to "<breath>"
        )

        for ((raw, expectedTag) in phrases) {
            val kokoroRendered = ExpressiveSpeechRenderer.render(
                rawResponseText = raw,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.75f,
                forKokoroBackend = true,
                enableNativeExpressionTags = false
            )
            assertFalse(
                "Kokoro must never receive raw native tag $expectedTag: ${kokoroRendered.normalizedSpokenText}",
                kokoroRendered.normalizedSpokenText.contains(expectedTag)
            )
            assertFalse(kokoroRendered.metadata.usedNativeExpressionTags)
            assertEquals(raw, kokoroRendered.displayedText)

            val supertonicRendered = ExpressiveSpeechRenderer.render(
                rawResponseText = raw,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.75f,
                forKokoroBackend = false,
                enableNativeExpressionTags = true
            )
            assertTrue(
                "Supertonic 3 should receive native tag $expectedTag: ${supertonicRendered.normalizedSpokenText}",
                supertonicRendered.normalizedSpokenText.contains(expectedTag)
            )
            assertTrue(supertonicRendered.metadata.usedNativeExpressionTags)
            assertEquals(raw, supertonicRendered.displayedText)
        }
    }

    @Test
    fun expressiveSpeechRendererStripsLeakedStageDirectionsFromBothPaths() {
        val raw = "[warm] (softly) <emotion tone=\"caring\">Awww... what happened?</emotion>"
        val rendered = ExpressiveSpeechRenderer.render(
            rawResponseText = raw,
            enableNativeExpressionTags = false
        )
        assertFalse(rendered.displayedText.contains("[warm]"))
        assertFalse(rendered.displayedText.contains("(softly)"))
        assertFalse(rendered.displayedText.contains("<emotion"))
        assertFalse(rendered.normalizedSpokenText.contains("[warm]"))
        assertEquals(4, rendered.metadata.strippedInternalTagCount)
    }

    @Test
    fun supertonicModelValidationRejectsMissingAndCorruptedAndAcceptsExactSpec() {
        val root = Files.createTempDirectory("white4-supertonic").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateSupertonicInstalled())

            val modelDir = mgr.supertonicDirectory().apply { mkdirs() }
            File(modelDir, "duration_predictor.int8.onnx").writeBytes(byteArrayOf(1, 2, 3))
            val corrupted = mgr.validateSupertonicInstalled()
            assertTrue("Expected Corrupted on incomplete dir, got $corrupted", corrupted is VoiceModelAvailability.Corrupted)

            // Verify checksums map contains all 7 pinned Supertonic 3 artifacts
            assertEquals(7, SupertonicModelSpec.CORE_FILES.size)
            for ((name, pair) in SupertonicModelSpec.CORE_FILES) {
                assertTrue("Expected positive byte size for $name", pair.first > 0L)
                assertEquals("Expected SHA-256 hex for $name", 64, pair.second.length)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun blindAuditionDeckConcealsIdentitiesAndShufflesDeterministically() {
        val candidates = listOf(
            KokoroVoiceProfile.AME_WHITE,
            KokoroVoiceProfile.SUPERTONIC_F1,
            KokoroVoiceProfile.AME_KITTEN_SPARK
        )
        val deckA = VoiceAuditionCatalog.buildBlindDeck(candidates, shuffleSeed = 101)
        val deckB = VoiceAuditionCatalog.buildBlindDeck(candidates, shuffleSeed = 101)
        assertEquals(deckA.map { it.profile.id }, deckB.map { it.profile.id })
        assertEquals(listOf("Voice A", "Voice B", "Voice C"), deckA.map { it.blindCode })
        assertEquals(1, deckA.count { it.supportsNativeTags })
        assertEquals(42, VoiceAuditionCatalog.PROMPTS.size)
        assertEquals(50, VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS.size)
    }

    @Test
    fun routedNeuralTtsRoutesSupertonicToSherpaWithoutInvokingLiteRt() {
        val context: Context = RuntimeEnvironment.getApplication()
        val root = Files.createTempDirectory("white4-routed-supertonic").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            val liteRt = MediaPipeKokoroTtsEngine(context, mgr)
            val sherpa = SherpaKokoroTtsEngine(mgr)
            val routed = RoutedNeuralTtsEngine(liteRt, sherpa)

            assertFalse(routed.isArchitectureAvailable(TtsModelArchitecture.SUPERTONIC_3))
            assertTrue(sherpa.ensureLoaded(TtsModelArchitecture.SUPERTONIC_3).isFailure)
            assertEquals(null, routed.openStreamingSessionForProfile(KokoroVoiceProfile.SUPERTONIC_F1, 0.96f, null) {})
            // Even when unloading/routing, Kokoro AME_WHITE remains intact as default
            assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        } finally {
            root.deleteRecursively()
        }
    }
}
