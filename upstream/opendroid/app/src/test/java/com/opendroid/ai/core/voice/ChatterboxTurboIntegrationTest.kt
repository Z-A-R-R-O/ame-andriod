package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChatterboxTurboIntegrationTest {

    @Test
    fun `gpt2 tokenizer preserves all 19 chatterbox paralinguistic tags and byte bpe`() {
        val sampleJson = """
            {
              "added_tokens": [
                {"id": 50256, "content": "<|endoftext|>", "special": true},
                {"id": 50257, "content": "[clear_throat]", "special": false},
                {"id": 50258, "content": "[sigh]", "special": false},
                {"id": 50259, "content": "[shush]", "special": false},
                {"id": 50260, "content": "[cough]", "special": false},
                {"id": 50261, "content": "[groan]", "special": false},
                {"id": 50262, "content": "[sniff]", "special": false},
                {"id": 50263, "content": "[gasp]", "special": false},
                {"id": 50264, "content": "[chuckle]", "special": false},
                {"id": 50265, "content": "[laugh]", "special": false},
                {"id": 50266, "content": "[yawn]", "special": false},
                {"id": 50267, "content": "[happy]", "special": false},
                {"id": 50268, "content": "[angry]", "special": false},
                {"id": 50269, "content": "[sad]", "special": false},
                {"id": 50270, "content": "[surprised]", "special": false},
                {"id": 50271, "content": "[whispering]", "special": false},
                {"id": 50272, "content": "[fear]", "special": false},
                {"id": 50273, "content": "[disgust]", "special": false},
                {"id": 50274, "content": "[crying]", "special": false},
                {"id": 50275, "content": "[sarcastic]", "special": false}
              ],
              "model": {
                "vocab": {
                  "A": 32,
                  "w": 86,
                  "!": 0,
                  "Ġ": 220,
                  "h": 71,
                  "i": 72,
                  "Aw": 500,
                  "Ġhi": 501
                },
                "merges": [
                  "A w",
                  "Ġ h",
                  "Ġh i"
                ]
              }
            }
        """.trimIndent()

        val tokenizer = Gpt2BpeTokenizer.fromJsonString(sampleJson)
        val ids = tokenizer.encode("Aw! [chuckle] hi")
        // Verify atomic tag token 50264 is never split into '[', 'chuckle', ']'
        assertTrue(ids.contains(50264L))
        assertEquals(500L, ids.first())

        val paddedPrompt = ChatterboxTurboTtsEngine.prepareTextTokensWithEot(tokenizer, "Aw! [chuckle] hi")
        assertEquals(ids.size + 2, paddedPrompt.size)
        assertEquals(50256L, paddedPrompt[paddedPrompt.size - 2])
        assertEquals(50256L, paddedPrompt[paddedPrompt.size - 1])
    }

    @Test
    fun `gpt2 tokenizer matches official 16 tokenizer_expected cases when staged locally`() {
        val tokFile = File("C:/Ame/pulse-evidence/chatterbox-turbo/c3-q4/chatterbox-turbo-c3-android-v1/tokenizer.json")
        val expFile = File("C:/Ame/pulse-evidence/chatterbox-turbo/c3-q4/chatterbox-turbo-c3-android-v1/tokenizer_expected.json")
        if (!tokFile.exists() || !expFile.exists()) return

        val tokenizer = Gpt2BpeTokenizer.fromFile(tokFile)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(expFile.readText())
        val obj = root as kotlinx.serialization.json.JsonObject
        val lines = obj["lines"] as kotlinx.serialization.json.JsonArray
        val idsMatrix = obj["ids"] as kotlinx.serialization.json.JsonArray
        assertTrue("Expected >= 16 verification cases", lines.size >= 16)
        assertEquals(lines.size, idsMatrix.size)
        for (i in lines.indices) {
            val text = (lines[i] as kotlinx.serialization.json.JsonPrimitive).content
            val expectedArr = idsMatrix[i] as kotlinx.serialization.json.JsonArray
            val expected = LongArray(expectedArr.size) { idx ->
                (expectedArr[idx] as kotlinx.serialization.json.JsonPrimitive).content.toLong()
            }
            val actual = tokenizer.encode(text)
            assertArrayEquals("Mismatch on case[$i]: $text", expected, actual)
        }
    }

    @Test
    fun `expressive renderer preserves chatterbox tags only for chatterbox and strips for kokoro`() {
        val input = "Awwww! [chuckle] Thank youuuu, Zarrooo! [warm]"
        val forChatterbox = ExpressiveSpeechRenderer.render(
            rawResponseText = input,
            emotion = TentativeEmotion.AFFECTIONATE,
            personalityMode = AmePersonalityMode.EVERYDAY,
            expressivenessIntensity = 0.85f,
            forKokoroBackend = false,
            enableNativeExpressionTags = false,
            allowSustainedPhonemes = false,
            enableChatterboxTags = true
        )
        assertTrue(forChatterbox.normalizedSpokenText.contains("[chuckle]"))
        assertFalse(forChatterbox.normalizedSpokenText.contains("[warm]"))
        assertFalse(forChatterbox.displayedText.contains("[chuckle]"))
        assertFalse(forChatterbox.displayedText.contains("[warm]"))
        assertTrue(forChatterbox.metadata.usedNativeExpressionTags)

        val forKokoro = ExpressiveSpeechRenderer.render(
            rawResponseText = input,
            emotion = TentativeEmotion.AFFECTIONATE,
            personalityMode = AmePersonalityMode.EVERYDAY,
            expressivenessIntensity = 0.85f,
            forKokoroBackend = true,
            enableNativeExpressionTags = false,
            allowSustainedPhonemes = true,
            enableChatterboxTags = false
        )
        assertFalse(forKokoro.normalizedSpokenText.contains("[chuckle]"))
        assertFalse(forKokoro.normalizedSpokenText.contains("[warm]"))
        assertTrue(forKokoro.normalizedSpokenText.contains("Zah-roo"))
    }

    @Test
    fun `performance planner enables chatterbox tags for chatterbox profile without breaking default white`() {
        val planCb = EmotionalPerformancePlanner.plan(
            rawText = "Hehe, you're really something!",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.8f,
            capabilityProfile = VoiceCapabilityRegistry.CHATTERBOX_TURBO_CPU
        )
        assertTrue(planCb.spokenText.contains("[chuckle]") || planCb.spokenText.contains("[laugh]"))
        assertTrue(planCb.usedNativeExpressionTags)

        val planWhite = EmotionalPerformancePlanner.plan(
            rawText = "Hehe, you're really something!",
            emotion = TentativeEmotion.PLAYFUL,
            personalityMode = AmePersonalityMode.PLAYFUL,
            expressivenessIntensity = 0.8f,
            capabilityProfile = VoiceCapabilityRegistry.LITERT_KOKORO_GPU
        )
        assertFalse(planWhite.spokenText.contains("[chuckle]"))
        assertFalse(planWhite.spokenText.contains("[laugh]"))
        assertFalse(planWhite.usedNativeExpressionTags)
    }

    @Test
    fun `default voice remains Ame White until Chatterbox passes qualification`() {
        assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        assertEquals(VoiceOutputProvider.AUTO, LLMConfig().voiceOutputProvider)
        assertEquals(KokoroVoiceProfile.AME_WHITE.id, LLMConfig().voiceProfileId)
        assertEquals(TtsModelArchitecture.CHATTERBOX_TURBO, KokoroVoiceProfile.CHATTERBOX_AME_SYNTH.architecture)
        assertTrue(VoiceAuditionCatalog.AUDITION_CANDIDATES.contains(KokoroVoiceProfile.CHATTERBOX_AME_SYNTH))
        assertEquals("MIT License", ChatterboxModelSpec.LICENSE)
    }
}
