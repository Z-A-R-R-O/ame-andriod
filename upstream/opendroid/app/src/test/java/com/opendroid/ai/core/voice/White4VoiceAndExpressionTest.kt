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
    fun expressiveSpeechRendererPreventsDistortedKokoroTokensAndStripsMarkup() {
        val phrases = listOf(
            "Hehe, you're really something, aren't you?",
            "Awwwwww... what happened?",
            "Hmmmmmm... that's actually interesting."
        )

        for (raw in phrases) {
            val kokoroRendered = ExpressiveSpeechRenderer.render(
                rawResponseText = raw,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.75f,
                forKokoroBackend = true,
                expressionMode = WhiteExpressionMode.ENHANCED_PROSODY
            )
            assertFalse("Kokoro must never receive <laugh>", kokoroRendered.normalizedSpokenText.contains("<laugh>"))
            assertFalse("Kokoro must never receive <sigh>", kokoroRendered.normalizedSpokenText.contains("<sigh>"))
            assertFalse("Must avoid eSpeak 'I owe' Aaww distortion", kokoroRendered.normalizedSpokenText.contains("Aaww"))
            assertFalse("Must avoid eSpeak 'Hello' Hmm-mm distortion", kokoroRendered.normalizedSpokenText.contains("Hmm-mm"))
            assertFalse(kokoroRendered.metadata.usedNativeExpressionTags)
            assertEquals(raw, kokoroRendered.displayedText)
        }
    }

    @Test
    fun expressiveSpeechRendererStripsLeakedStageDirectionsFromBothPaths() {
        val raw = "[warm] (softly) <emotion tone=\"caring\">Awww... what happened?</emotion>"
        val rendered = ExpressiveSpeechRenderer.render(rawResponseText = raw)
        assertFalse(rendered.displayedText.contains("[warm]"))
        assertFalse(rendered.displayedText.contains("(softly)"))
        assertFalse(rendered.displayedText.contains("<emotion"))
        assertFalse(rendered.normalizedSpokenText.contains("[warm]"))
        assertEquals(4, rendered.metadata.strippedInternalTagCount)
    }

    @Test
    fun whiteAndLiteRtModelValidationRejectsMissingAndCorruptedDirectories() {
        val root = Files.createTempDirectory("white4-kokoro").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateInstalled())
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateLiteRtGpuInstalled())

            val modelDir = mgr.modelDirectory().apply { mkdirs() }
            File(modelDir, "model.int8.onnx").writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(mgr.validateInstalled() is VoiceModelAvailability.Corrupted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun blindAuditionDeckComparesAllThreeWhiteModesDeterministically() {
        val deckA = VoiceAuditionCatalog.buildBlindDeck(listOf(KokoroVoiceProfile.AME_WHITE), shuffleSeed = 101)
        val deckB = VoiceAuditionCatalog.buildBlindDeck(listOf(KokoroVoiceProfile.AME_WHITE), shuffleSeed = 101)
        assertEquals(deckA.map { it.expressionMode }, deckB.map { it.expressionMode })
        assertEquals(listOf("Mix A", "Mix B", "Mix C"), deckA.map { it.blindCode })
        assertEquals(WhiteExpressionMode.entries.toSet(), deckA.map { it.expressionMode }.toSet())
        assertEquals(1, deckA.count { it.supportsNativeTags })
        assertEquals(12, VoiceAuditionCatalog.CATEGORY_PREVIEWS.size)
        assertEquals(42, VoiceAuditionCatalog.PROMPTS.size)
        assertEquals(50, VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS.size)
    }

    @Test
    fun routedNeuralTtsFallsBackCleanlyWhenNeitherLiteRtNorSherpaInstalled() {
        val context: Context = RuntimeEnvironment.getApplication()
        val root = Files.createTempDirectory("white4-routed-kokoro").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = root)
            val liteRt = MediaPipeKokoroTtsEngine(context, mgr)
            val sherpa = SherpaKokoroTtsEngine(mgr)
            val routed = RoutedNeuralTtsEngine(liteRt, sherpa)

            assertFalse(routed.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M))
            assertEquals(null, routed.openStreamingSessionForProfile(KokoroVoiceProfile.AME_WHITE, 0.96f, null) {})
            assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        } finally {
            root.deleteRecursively()
        }
    }
}
