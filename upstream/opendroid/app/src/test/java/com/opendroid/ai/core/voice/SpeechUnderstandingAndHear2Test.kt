package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SpeechUnderstandingAndHear2Test {

    private val engine = SpeechUnderstandingEngine()

    @Test
    fun contextualAmeAmyDisambiguation_50Scenarios() {
        data class Case(val raw: String, val expectNormalizedContains: String, val wake: Boolean = false)

        val cases = listOf(
            // 1-12: Assistant-addressed Amy -> Ame
            Case("Hey Amy, set a timer for 5 minutes", "Hey Ame, set a timer for 5 minutes"),
            Case("Hi Amy, what is my schedule today?", "Hi Ame, what is my schedule today?"),
            Case("Ok Amy open calendar", "Ok Ame open calendar"),
            Case("Good morning Amy", "Good morning Ame"),
            Case("Amy, can you check my Wi-Fi?", "Ame, can you check my Wi-Fi?"),
            Case("Thank you Amy!", "Thank you Ame!"),
            Case("Please tell me, Amy.", "Please tell me, Ame."),
            Case("Wait Amy I didn't finish", "Wait Ame I didn't finish"),
            Case("Amy help me debug this", "Ame help me debug this"),
            Case("Ah-meh turn on flashlight", "Ame turn on flashlight"),
            Case("Hey ah-may check battery", "Hey Ame check battery"),
            Case("Amy open settings", "Ame open settings", wake = true),

            // 13-22: Third-person human Amy -> MUST keep Amy untouched!
            Case("Call Amy at 5 pm", "Call Amy at 5 pm"),
            Case("Text Amy that I'm running late", "Text Amy that I'm running late"),
            Case("Message Amy on WhatsApp", "Message Amy on WhatsApp"),
            Case("Amy called me earlier", "Amy called me earlier"),
            Case("I met my friend Amy today", "I met my friend Amy today"),
            Case("Ask Amy if she is free", "Ask Amy if she is free"),
            Case("Send an email to Amy", "Send an email to Amy"),
            Case("Remember Amy's birthday is Friday", "Remember Amy's birthday is Friday"),
            Case("Remind Amy about the meeting", "Remind Amy about the meeting"),
            Case("Meet Amy at the library", "Meet Amy at the library"),

            // 23-32: Personal Dictionary names (Zarro / Zenro / numerical guard)
            Case("My name is Zara", "My name is Zarro"),
            Case("Remember Zaro prefers calm voice", "Remember Zarro prefers calm voice"),
            Case("Sarro is busy studying", "Zarro is busy studying"),
            Case("Open Zeno project notes", "Open Zenro project notes"),
            Case("Add task to Zenrow", "Add task to Zenro"),
            Case("Battery drained to zero percent", "Battery drained to zero percent"),
            Case("We have zero errors left", "We have zero errors left"),
            Case("Temperature dropped below zero", "Temperature dropped below zero"),
            Case("Ask open droid team later", "Ask OpenDroid team later"),
            Case("Tell Zarro everything is fine", "Tell Zarro everything is fine"),

            // 33-42: Multilingual & code-switching preservation
            Case("Vanakkam machan eppadi irukka?", "Vanakkam machan eppadi irukka?"),
            Case("Nandri da, coffee kudichacha?", "Nandri da, coffee kudichacha?"),
            Case("வணக்கம் அமே, எப்படி இருக்க?", "வணக்கம் அமே, எப்படி இருக்க?"),
            Case("Haan bhai kal subah exam hai", "Haan bhai kal subah exam hai"),
            Case("नमस्ते आमे, मेरी मदद करो", "नमस्ते आमे, मेरी मदद करो"),
            Case("Aaj kya plan hai yaar?", "Aaj kya plan hai yaar?"),
            Case("Kamusta po, paki set yung alarm", "Kamusta po, paki set yung alarm"),
            Case("Salamat naman kasi tinulungan mo ako", "Salamat naman kasi tinulungan mo ako"),
            Case("Hey Amy, kal subah 7 baje alarm set karo", "Hey Ame, kal subah 7 baje alarm set karo"),
            Case("Hey Amy, vanakkam!", "Hey Ame, vanakkam!"),
            Case("Hey Amit please tomorrow morning check calendar", "Hey Ame please tomorrow morning check calendar"),
            Case("Call Amit tomorrow morning", "Call Amit tomorrow morning"),

            // 43-50: Intent + Custom Dictionary + wake prefix trims
            Case("Open YouTube", "Open YouTube"),
            Case("Set an alarm for 6 am", "Set an alarm for 6 am"),
            Case("Turn on Bluetooth", "Turn on Bluetooth"),
            Case("Heyyy!", "Heyyy!"),
            Case("Why does Gradle take so long?", "Why does Gradle take so long?"),
            Case("I'm exhausted after studying all night", "I'm exhausted after studying all night"),
            Case("What time is it?", "What time is it?"),
            Case("No Ame, I said Zarro not Zara", "No Ame, I said Zarro not Zara")
        )

        assertEquals(52, cases.size)
        cases.forEachIndexed { idx, c ->
            val out = engine.understand(
                SpeechUnderstandingInput(
                    rawTranscript = c.raw,
                    isVoiceWakeTriggered = c.wake
                )
            )
            assertEquals("Original text must always be preserved (case $idx)", c.raw, out.originalTranscript)
            assertEquals("Unexpected normalization at case $idx", c.expectNormalizedContains, out.normalizedTranscript)
        }
    }

    @Test
    fun speechCorrectionLearner_recordsAndAppliesLearnedPairsWithoutAudio() {
        val c1 = SpeechCorrectionLearner.extractCorrection("No Ame, I said Zarro not Zara")
        assertNotNull(c1)
        assertEquals("Zara", c1?.misheardPhrase)
        assertEquals("Zarro", c1?.correctedTerm)

        val c2 = SpeechCorrectionLearner.extractCorrection("Change Zeno to Zenro")
        assertNotNull(c2)
        assertEquals("Zeno", c2?.misheardPhrase)
        assertEquals("Zenro", c2?.correctedTerm)

        val followUp = SpeechCorrectionLearner.extractCorrection(
            userUtterance = "I meant Zarro",
            previousUserTranscript = "Zaro"
        )
        assertNotNull(followUp)
        assertEquals("Zaro", followUp?.misheardPhrase)
        assertEquals("Zarro", followUp?.correctedTerm)

        // Ensure generic filler words are rejected.
        assertNull(SpeechCorrectionLearner.extractCorrection("No Ame, I said yes not no"))

        var list = emptyList<LearnedSpeechCorrection>()
        list = SpeechCorrectionLearner.recordCorrection(list, "Kaviya", "Kavya", nowMs = 100L)
        list = SpeechCorrectionLearner.recordCorrection(list, "kaviya", "Kavya", nowMs = 200L)
        assertEquals(1, list.size)
        assertEquals(2, list.first().usageCount)

        val understood = engine.understand(
            SpeechUnderstandingInput(
                rawTranscript = "Send schedule to Kaviya",
                learnedCorrections = list
            )
        )
        assertEquals("Send schedule to Kavya", understood.normalizedTranscript)
        assertTrue(understood.appliedTransformations.any { it.ruleSource == "learned_correction" })
    }

    @Test
    fun multilingualMixedScripts_classifiedAccurately() {
        val taMix = engine.understand(SpeechUnderstandingInput(rawTranscript = "Vanakkam machan check calendar"))
        assertEquals("ta-en", taMix.multilingualTag)

        val hiScriptMix = engine.understand(SpeechUnderstandingInput(rawTranscript = "आज का schedule क्या है?"))
        assertEquals("hi-en", hiScriptMix.multilingualTag)

        val tlMix = engine.understand(SpeechUnderstandingInput(rawTranscript = "Kamusta po open notes"))
        assertEquals("tl-en", tlMix.multilingualTag)
    }

    @Test
    fun adaptiveEndpointing_waitsPastMidSentencePauseAndTriggersSecondaryEscalationOnBlankPrimary() {
        val tempDir = Files.createTempDirectory("hear2_vad_test").toFile()
        val exec = Executors.newSingleThreadExecutor()
        try {
            val installedBaseDir = java.io.File(tempDir, SpeechModelId.WHISPER_BASE_INT8.id).apply { mkdirs() }
            val installedSmallDir = java.io.File(tempDir, SpeechModelId.WHISPER_SMALL_INT8.id).apply { mkdirs() }
            val stubManager = object : SpeechModelManager(tempDir) {
                override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability = when (modelId) {
                    SpeechModelId.WHISPER_BASE_INT8 -> SpeechModelAvailability.Installed(installedBaseDir, 100L)
                    SpeechModelId.WHISPER_SMALL_INT8 -> SpeechModelAvailability.Installed(installedSmallDir, 100L)
                    else -> SpeechModelAvailability.NotInstalled
                }
            }

            var chunkSink: ((FloatArray, Int) -> Unit)? = null
            val fakeAudioSource = object : WakeAudioCaptureSource {
                override fun start(
                    sampleRateHz: Int,
                    chunkSamples: Int,
                    onChunk: (samples: FloatArray, sampleCount: Int) -> Unit,
                    onError: (String) -> Unit
                ): Boolean {
                    chunkSink = onChunk
                    return true
                }
                override fun stop() {}
            }

            val fakeVad = FakeMultiPauseVad()
            val decodeOrder = mutableListOf<SpeechModelId>()
            var lastDecodedSize = 0
            val fakeDecoder = object : OfflineWhisperDecoderPort {
                override var loadedModelId: SpeechModelId? = null
                override var isLoaded: Boolean = false
                override val lastLoadDurationMs: Long = 10L
                override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> {
                    loadedModelId = modelId
                    isLoaded = true
                    return Result.success(Unit)
                }
                override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> {
                    val activeId = loadedModelId ?: SpeechModelId.WHISPER_BASE_INT8
                    decodeOrder += activeId
                    lastDecodedSize = pcm16k.size
                    val text = if (activeId == SpeechModelId.WHISPER_BASE_INT8) {
                        "" // Force secondary escalation check!
                    } else {
                        "Hey Amy, remind me to study at 8"
                    }
                    return Result.success(
                        SpeechTranscriptResult(
                            text = text,
                            detectedLanguage = "en",
                            backendUsed = ActiveSpeechBackend.LOCAL_WHISPER
                        )
                    )
                }
                override fun unload() { isLoaded = false }
            }

            val provider = LocalWhisperSpeechProvider(
                audioSource = fakeAudioSource,
                vadPort = fakeVad,
                whisperDecoder = fakeDecoder,
                modelManager = stubManager,
                hasMicPermission = { true },
                workerExecutor = exec
            )

            val latch = CountDownLatch(1)
            var result: SpeechTranscriptResult? = null
            var errorMsg: String? = null
            provider.startCapture(
                options = SpeechRecognitionOptions(
                    selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                    qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                    enableNeuralNoiseSuppression = false,
                    enableIntelligentSpeechRouting = true
                ),
                preBufferedPcm = null,
                onPartialResult = {},
                onEndOfSpeech = {},
                onResult = {
                    result = it
                    latch.countDown()
                },
                onError = {
                    errorMsg = it
                    latch.countDown()
                }
            )

            val sink = chunkSink
            assertNotNull(sink)
            val speechChunk = FloatArray(512) { 0.1f }
            val silentChunk = FloatArray(512) { 0.0f }

            // Lead silence (320 ms)
            repeat(10) { sink!!.invoke(silentChunk, 512) }
            // Clause 1: "Hey Ame," (~640 ms)
            fakeVad.active = true
            repeat(20) { sink!!.invoke(speechChunk, 512) }
            // Brief natural mid-sentence pause (576 ms) — previously this immediately aborted capture!
            fakeVad.active = false
            fakeVad.segments.addLast(FloatArray(512 * 20))
            repeat(18) { sink!!.invoke(silentChunk, 512) }
            assertEquals("Must NOT finalize prematurely during brief pause after short opening", 1L, latch.count)

            // Clause 2: "... remind me to study at 8" (~800 ms)
            fakeVad.active = true
            repeat(25) { sink!!.invoke(speechChunk, 512) }
            // End-of-utterance pause (> 950 ms M2 Balanced hangover)
            fakeVad.active = false
            fakeVad.segments.addLast(FloatArray(512 * 25))
            repeat(31) { sink!!.invoke(silentChunk, 512) }

            assertTrue("Expected capture to finalize cleanly", latch.await(3, TimeUnit.SECONDS))
            assertNull("Unexpected error: $errorMsg", errorMsg)
            assertNotNull(result)
            assertEquals("Hey Ame, remind me to study at 8", result?.text)
            assertTrue("Expected secondary offline escalation on blank primary", result?.usedSecondaryPass == true)
            assertEquals(listOf(SpeechModelId.WHISPER_BASE_INT8, SpeechModelId.WHISPER_SMALL_INT8), decodeOrder)
            // Must include both clauses + margins (well over Clause 1's 10240 samples!)
            assertTrue("Decoded audio must span both clauses ($lastDecodedSize samples)", lastDecodedSize > 30_000)
            assertEquals(AsrConfidenceLevel.MEDIUM, result?.confidenceSignal?.level)
            assertEquals("secondary_escalation", result?.confidenceSignal?.source)
        } finally {
            exec.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    private class FakeMultiPauseVad : VadPort {
        override val isInitialized: Boolean = true
        var active = false
        val segments = ArrayDeque<FloatArray>()
        override fun configure(minSilenceDurationSec: Float, speechThreshold: Float) {}
        override fun initialize(): Result<Unit> = Result.success(Unit)
        override fun acceptWaveform(samples: FloatArray) {}
        override fun isSpeechDetected(): Boolean = active
        override fun flush() {}
        override fun hasSegment(): Boolean = segments.isNotEmpty()
        override fun popSegmentSamples(): FloatArray? = segments.removeFirstOrNull()
        override fun reset() { segments.clear() }
        override fun release() {}
    }

    @Test
    fun legitimateZorroReferencesAreProtectedWhileSpeakerIdentityNormalizesSafely() {
        val protectedCases = listOf(
            "Watch Zorro tonight",
            "Mask of Zorro is on TV",
            "Call Zorro at 5 pm",
            "Tell Zorro about the meeting",
            "Zorro texted me earlier"
        )
        for (text in protectedCases) {
            val out = engine.understand(SpeechUnderstandingInput(rawTranscript = text))
            assertTrue("Expected 'Zorro' preserved in '$text', got '${out.normalizedTranscript}'", out.normalizedTranscript.contains("Zorro"))
        }

        val ownerCases = listOf(
            "My name is Zorro" to "My name is Zarro",
            "Hey Ameila, I'm Zorro" to "Hey Ameila, I'm Zarro",
            "Call me Zorro" to "Call me Zarro"
        )
        for ((raw, expected) in ownerCases) {
            val out = engine.understand(SpeechUnderstandingInput(rawTranscript = raw))
            assertEquals(expected, out.normalizedTranscript)
        }
    }
}
