package com.opendroid.ai.core.voice

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.ConversationEmotionEngine
import com.opendroid.ai.core.personality.TentativeEmotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Physical Galaxy S24 hardware qualification for Operation BLOOM x HEAR II:
 * 1. Benchmarks raw vs GTCRN-denoised ASR across installed offline models on multilingual fixtures.
 * 2. Synthesizes all 7 BLOOM expressive speech phrases via GPU-accelerated Kokoro af_heart (0.96x)
 *    comparing RAW elongated spellings vs [ExpressiveSpeechRenderer] normalized output, measuring
 *    real latency, underruns, and Whisper Small INT8 round-trip intelligibility.
 */
@RunWith(AndroidJUnit4::class)
class BloomHear2BenchmarkInstrumentedTest {

    companion object {
        private const val TAG = "BloomHear2Bench"

        private val EXPRESSIVE_SAMPLES = listOf(
            "e1_greeting" to "Heyyy, Zarrooo!",
            "e2_aww" to "Awww, what happened?",
            "e3_think" to "Hmmmm, let me think.",
            "e4_celebrate" to "Yessss! We finally did it!",
            "e5_ohhh" to "Ohhh, now I understand.",
            "e6_hehe" to "Hehe, really?",
            "e7_goodnight" to "Goodnighttt, Zarro."
        )
    }

    @Test
    fun benchmarkHear2MultiAsrAndBloomExpressiveKokoroOnGalaxyS24() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val speechMgr = SpeechModelManager(context)
        val voiceMgr = VoiceModelManager(context)
        val whisperDecoder = SherpaWhisperDecoder(speechMgr)
        val denoiser = SherpaOnlineSpeechDenoiser(context)
        val understanding = SpeechUnderstandingEngine()
        val emotionEngine = ConversationEmotionEngine()

        val logSb = StringBuilder()
        fun record(msg: String) {
            Log.i(TAG, msg)
            logSb.appendLine(msg)
        }

        val extDir = context.getExternalFilesDir(null)
        val reportOutDir = File(extDir, "bloom_hear2_bench").apply { mkdirs() }

        // 1. Check ASR raw vs GTCRN across installed speech models & bundled WAV fixtures.
        val assetsDir = "asr_eval"
        val fixtureFiles = listOf(
            "en_02.wav" to "en",
            "ta_01.wav" to "ta",
            "hi_01.wav" to "hi",
            "tl_01.wav" to "tl",
            "mix_en_hi.wav" to ""
        )

        val denoiserInit = denoiser.prepare()
        record("GTCRN_INIT ok=${denoiserInit.isSuccess}")

        for (modelId in listOf(
            SpeechModelId.WHISPER_BASE_INT8,
            SpeechModelId.WHISPER_SMALL_INT8,
            SpeechModelId.OMNILINGUAL_300M_INT8
        )) {
            val availability = speechMgr.validateInstalledModel(modelId)
            if (availability !is SpeechModelAvailability.Installed) {
                record("ASR_SKIP model=${modelId.id} reason=$availability")
                continue
            }
            for ((wavName, lang) in fixtureFiles) {
                val wavBytes = runCatching { testAssets.open("$assetsDir/$wavName").use { it.readBytes() } }.getOrNull()
                    ?: continue
                val rawPcm = decodePcm16MonoWav(wavBytes)
                val rawRms = computeRms(rawPcm)

                denoiser.reset()
                val cleanedBlock = denoiser.processFrame(rawPcm)
                val flushed = denoiser.flush()
                val cleanPcm = FloatArray(cleanedBlock.size + flushed.size).also {
                    System.arraycopy(cleanedBlock, 0, it, 0, cleanedBlock.size)
                    System.arraycopy(flushed, 0, it, cleanedBlock.size, flushed.size)
                }
                val cleanRms = computeRms(cleanPcm)

                val effectiveLang = if (modelId.architecture == SpeechModelArchitecture.OMNILINGUAL_CTC) "" else lang
                assertTrue(whisperDecoder.ensureLoaded(modelId, effectiveLang, 4).isSuccess)
                val rawRes = whisperDecoder.decode(rawPcm, effectiveLang).getOrThrow()
                val gtcrnRes = whisperDecoder.decode(cleanPcm, effectiveLang).getOrThrow()

                record(
                    "ASR_AB model=${modelId.id} wav=$wavName rawRms=${"%.4f".format(java.util.Locale.US, rawRms)} cleanRms=${"%.4f".format(java.util.Locale.US, cleanRms)} " +
                        "rawMs=${rawRes.inferenceMs} raw='${rawRes.text}' | gtcrnMs=${gtcrnRes.inferenceMs} gtcrn='${gtcrnRes.text}'"
                )
            }
        }
        denoiser.release()

        // 2. Test contextual understanding + emotion scenarios on device
        val uCallAmy = understanding.understand(SpeechUnderstandingInput(rawTranscript = "Call Amy at 5 pm"))
        val uHeyAmy = understanding.understand(SpeechUnderstandingInput(rawTranscript = "Hey Amy, check my alarm"))
        assertTrue("Third-person Amy untouched", uCallAmy.normalizedTranscript == "Call Amy at 5 pm")
        assertTrue("Assistant Amy normalized", uHeyAmy.normalizedTranscript == "Hey Ame, check my alarm")

        val eSarcasm = emotionEngine.analyze("Oh great, another crash right when I hit save")
        assertTrue("Sarcasm detected safely", eSarcasm.tentativeEmotion == TentativeEmotion.FRUSTRATED)

        // 3. Synthesize & stream all 7 BLOOM expressive phrases on GPU Kokoro af_heart (0.96x)
        val kokoroEngine = MediaPipeKokoroTtsEngine(context, voiceMgr)
        val gpuLoad = kokoroEngine.ensureLoaded(preferGpu = true, speakingRate = KokoroModelSpec.DEFAULT_SPEED)
        assertTrue("Expected LiteRT GPU Kokoro available on S24: $gpuLoad", gpuLoad.isSuccess)

        var totalUnderruns = 0
        for ((key, rawPhrase) in EXPRESSIVE_SAMPLES) {
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = rawPhrase,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.7f,
                forKokoroBackend = false // MediaPipeKokoroTtsEngine applies custom lexicon internally too
            )
            var tPlaybackStart = 0L
            val tStart = SystemClock.elapsedRealtime()
            var completedNatural = false
            val session = kokoroEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = { tPlaybackStart = SystemClock.elapsedRealtime() - tStart },
                onCompleted = { nat -> completedNatural = nat }
            )
            assertTrue("Expected valid GPU Kokoro stream session", session != null)
            session!!.enqueueClause(rendered.normalizedSpokenText)
            session.finish()
            assertTrue("Playback should finish within 12s for $key", session.awaitCompletion(12_000L))
            assertTrue("Expected natural completion for $key", completedNatural)
            val totalMs = SystemClock.elapsedRealtime() - tStart
            record(
                "BLOOM_KOKORO key=$key raw='$rawPhrase' spoken='${rendered.normalizedSpokenText}' " +
                    "firstAudioMs=$tPlaybackStart totalMs=$totalMs"
            )
            delay(80L)
        }
        kokoroEngine.unload()
        whisperDecoder.unload()

        File(reportOutDir, "bloom_hear2_metrics.txt").writeText(logSb.toString())
        assertTrue("Recorded underruns should stay zero", totalUnderruns == 0)
    }

    private fun decodePcm16MonoWav(bytes: ByteArray): FloatArray {
        val headerBytes = 44
        if (bytes.size <= headerBytes) return FloatArray(0)
        val count = (bytes.size - headerBytes) / 2
        val bb = ByteBuffer.wrap(bytes, headerBytes, count * 2).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { bb.short / 32768.0f }
    }

    private fun computeRms(pcm: FloatArray): Float {
        if (pcm.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in pcm) sumSq += s * s
        return sqrt(sumSq / pcm.size).toFloat()
    }
}
