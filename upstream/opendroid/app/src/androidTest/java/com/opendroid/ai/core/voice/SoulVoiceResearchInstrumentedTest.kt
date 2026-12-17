package com.opendroid.ai.core.voice

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Physical Galaxy S24 Stage-D hardware benchmark for Kyutai Pocket TTS 100M INT8
 * (`sherpa-onnx-pocket-tts-int8`) with zero-shot reference conditioning (`loona`, `bria`,
 * and synthetic GPU Kokoro `af_heart` Ame White reference audio).
 */
@RunWith(AndroidJUnit4::class)
class SoulVoiceResearchInstrumentedTest {

    companion object {
        private const val TAG = "SoulPocketBench"

        private val EXPRESSIVE_TEST_PHRASES = listOf(
            "s01_aww_thanks" to "Awwwwww! Haha... thank youuuu, Zarrooo!",
            "s02_cute" to "Hehehe... that's so cuteeee!",
            "s03_surprise" to "Ohhhhh! Reallyyyy?!",
            "s04_celebrate" to "Yessssss! We finally did it!",
            "s05_hmm" to "Hmmmmmm... waittt, let me think.",
            "s06_goodnight" to "Goodnighttt, Zarrooo. Sleep well, okay?",
            "s07_laugh" to "Hahahaha! Okay, that was actually funny.",
            "s08_tech" to "The local pipeline keeps your audio strictly in memory, so offline inference stays fast and private."
        )
    }

    @Test
    fun benchmarkPocketTtsAndSyntheticAmeConditioningOnGalaxyS24() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val voiceMgr = VoiceModelManager(context)
        val speechMgr = SpeechModelManager(context)
        val sherpaEngine = SherpaKokoroTtsEngine(voiceMgr)
        val liteRtEngine = MediaPipeKokoroTtsEngine(context, voiceMgr)
        val whisperDecoder = SherpaWhisperDecoder(speechMgr)

        val outDir = File(context.getExternalFilesDir(null), "soul_voice_bench").apply { mkdirs() }
        val samplesDir = File(outDir, "samples").apply { mkdirs() }
        val logSb = StringBuilder()
        fun record(line: String) {
            Log.i(TAG, line)
            logSb.appendLine(line)
        }

        fun memPssMb(): Double {
            val mi = Debug.MemoryInfo()
            Debug.getMemoryInfo(mi)
            return mi.totalPss / 1024.0
        }

        fun tempC(): Float {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            return (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0f
        }

        val pocketAvail = voiceMgr.validatePocketInstalled()
        record("POCKET_START avail=$pocketAvail pssMb=${"%.1f".format(Locale.US, memPssMb())} tempC=${tempC()}")
        assertTrue("Pocket TTS must be staged on S24", pocketAvail is VoiceModelAvailability.Installed)

        // Generate a warm synthetic Ame reference clip using GPU Kokoro af_heart so zero-shot cloning
        // preserves original synthetic identity rather than cloning a third-party human speaker.
        val ameRefFile = File(voiceMgr.pocketDirectory(), "ame_reference.wav")
        if (liteRtEngine.isModelAvailable()) {
            val refPrompt = "Hi Zarro, I'm Ame. Tell me how your day went, I'm right here listening and ready to help."
            val refPcm = liteRtEngine.synthesizePcmForBenchmark(
                text = SpokenTextPreparer.applyKokoroCustomPronunciations(refPrompt),
                profile = KokoroVoiceProfile.AME_WHITE,
                speakingRate = KokoroModelSpec.DEFAULT_SPEED,
                preferGpu = true
            ).getOrThrow()
            writeWav16Mono(ameRefFile, refPcm.samples, refPcm.sampleRateHz)
            record("SYNTH_AME_REF_CREATED durMs=${refPcm.audioDurationMs} sr=${refPcm.sampleRateHz} bytes=${ameRefFile.length()}")
            liteRtEngine.unload()
        }

        val whisperAvail = speechMgr.validateInstalledModel(SpeechModelId.WHISPER_SMALL_INT8)
        val hasWhisper = whisperAvail is SpeechModelAvailability.Installed
        if (hasWhisper) {
            assertTrue(whisperDecoder.ensureLoaded(SpeechModelId.WHISPER_SMALL_INT8, "en", 4).isSuccess)
        }

        assertTrue(sherpaEngine.ensureLoaded(TtsModelArchitecture.POCKET_TTS).isSuccess)
        record("POCKET_LOAD ms=${sherpaEngine.lastLoadDurationMs} pssMb=${"%.1f".format(Locale.US, memPssMb())}")

        val refProfiles = listOf(
            KokoroVoiceProfile.POCKET_LOONA,
            KokoroVoiceProfile.POCKET_BRIA,
            KokoroVoiceProfile.POCKET_AME_SYNTH
        )

        // Compare all 3 Pocket reference voices on expressive phrases + streaming latency on Loona & Bria & AmeSynth
        var peakPss = memPssMb()
        for (profile in refProfiles) {
            val subset = if (profile == KokoroVoiceProfile.POCKET_LOONA) {
                EXPRESSIVE_TEST_PHRASES
            } else {
                EXPRESSIVE_TEST_PHRASES.take(4)
            }
            for ((key, rawPhrase) in subset) {
                val rendered = ExpressiveSpeechRenderer.render(
                    rawResponseText = rawPhrase,
                    forKokoroBackend = false,
                    enableNativeExpressionTags = false
                )
                val spoken = rendered.normalizedSpokenText
                val pcmRes = sherpaEngine.synthesizePcm(
                    text = spoken,
                    speakerId = profile.speakerId,
                    speed = KokoroModelSpec.DEFAULT_SPEED,
                    architecture = TtsModelArchitecture.POCKET_TTS
                ).getOrThrow()
                val f0 = estimateMedianPitchHz(pcmRes.samples, pcmRes.sampleRateHz)
                val rms = computeRms(pcmRes.samples)
                writeWav16Mono(File(samplesDir, "${profile.id}_$key.wav"), pcmRes.samples, pcmRes.sampleRateHz)
                val asr = if (hasWhisper) {
                    whisperDecoder.decode(resampleLinear(pcmRes.samples, pcmRes.sampleRateHz, 16_000), "en").getOrNull()?.text.orEmpty()
                } else ""

                // Measure real streaming callback latency (firstAudioMs) on first 3 phrases of each profile
                var firstAudioMs = -1L
                var streamTotalMs = -1L
                if (key in listOf("s01_aww_thanks", "s04_celebrate", "s08_tech")) {
                    val t0 = SystemClock.elapsedRealtime()
                    val session = sherpaEngine.openStreamingSessionForProfile(
                        profile = profile,
                        speed = KokoroModelSpec.DEFAULT_SPEED,
                        onPlaybackStarted = { firstAudioMs = SystemClock.elapsedRealtime() - t0 },
                        onCompleted = { _ -> }
                    )!!
                    session.enqueueClause(spoken)
                    session.finish()
                    assertTrue("Pocket stream finished", session.awaitCompletion(45_000L))
                    streamTotalMs = SystemClock.elapsedRealtime() - t0
                }
                peakPss = max(peakPss, memPssMb())
                record(
                    "POCKET_BENCH ref=${profile.id} key=$key spoken='$spoken' " +
                        "firstAudioMs=$firstAudioMs streamTotalMs=$streamTotalMs synthMs=${pcmRes.synthesisMs} " +
                        "durMs=${pcmRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, pcmRes.realTimeFactor)} " +
                        "f0Hz=${"%.1f".format(Locale.US, f0)} rms=${"%.4f".format(Locale.US, rms)} asr='$asr'"
                )
                delay(50L)
            }
        }

        sherpaEngine.unload()
        whisperDecoder.unload()
        record("POCKET_SUMMARY peakPssMb=${"%.1f".format(Locale.US, peakPss)} endTempC=${tempC()}")
        File(outDir, "pocket_metrics.txt").writeText(logSb.toString())
    }

    private fun computeRms(pcm: FloatArray): Float {
        if (pcm.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in pcm) sumSq += s * s
        return sqrt(sumSq / pcm.size).toFloat()
    }

    private fun estimateMedianPitchHz(pcm: FloatArray, sr: Int): Float {
        if (pcm.size < sr / 4 || sr <= 0) return 0f
        val frameSize = min(pcm.size, (sr * 0.04f).toInt())
        val hop = (sr * 0.02f).toInt().coerceAtLeast(1)
        val minLag = (sr / 360f).toInt().coerceAtLeast(2)
        val maxLag = (sr / 75f).toInt().coerceAtMost(frameSize - 2)
        val pitches = ArrayList<Float>()
        var offset = 0
        while (offset + frameSize <= pcm.size) {
            var energy = 0.0
            for (i in 0 until frameSize) {
                val x = pcm[offset + i]
                energy += x * x
            }
            if (energy / frameSize > 0.0005) {
                var bestLag = -1
                var bestCorr = 0.0
                for (lag in minLag..maxLag) {
                    var num = 0.0
                    var denA = 0.0
                    var denB = 0.0
                    for (i in 0 until (frameSize - lag)) {
                        val a = pcm[offset + i].toDouble()
                        val b = pcm[offset + i + lag].toDouble()
                        num += a * b
                        denA += a * a
                        denB += b * b
                    }
                    val norm = sqrt(denA * denB)
                    if (norm > 1e-6) {
                        val r = num / norm
                        if (r > bestCorr) {
                            bestCorr = r
                            bestLag = lag
                        }
                    }
                }
                if (bestLag > 0 && bestCorr > 0.55) {
                    pitches.add(sr.toFloat() / bestLag.toFloat())
                }
            }
            offset += hop
        }
        if (pitches.isEmpty()) return 0f
        pitches.sort()
        return pitches[pitches.size / 2]
    }

    private fun resampleLinear(input: FloatArray, srcSr: Int, dstSr: Int): FloatArray {
        if (input.isEmpty() || srcSr <= 0 || srcSr == dstSr) return input
        val outLen = ((input.size.toDouble() * dstSr.toDouble()) / srcSr.toDouble()).roundToInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = srcSr.toDouble() / dstSr.toDouble()
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, input.size - 1)
            val next = (idx + 1).coerceIn(0, input.size - 1)
            val frac = (pos - idx).toFloat()
            out[i] = input[idx] * (1f - frac) + input[next] * frac
        }
        return out
    }

    private fun writeWav16Mono(file: File, pcm: FloatArray, sampleRateHz: Int) {
        val dataBytes = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(1.toShort())
            putInt(sampleRateHz)
            putInt(sampleRateHz * 2)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()
        val dataBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) {
            val clamped = max(-1f, min(1f, s))
            dataBuf.putShort((clamped * 32767f).roundToInt().toShort())
        }
        FileOutputStream(file).use { fos ->
            fos.write(header)
            fos.write(dataBuf.array())
        }
    }
}
