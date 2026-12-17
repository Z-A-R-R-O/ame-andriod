package com.opendroid.ai.core.voice

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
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
 * Physical Galaxy S24 hardware qualification for Operation WHITE IV x BLOOM:
 * 1. Verifies Supertonic 3 INT8 SHA-256 integrity on-device and sweeps `sid = 0..9`
 *    for fundamental pitch (F0 Hz) to verify female vs male voice embedding indices.
 * 2. Benchmarks streaming `firstAudioMs` and offline RTF across:
 *    - GPU Kokoro-82M (`af_heart` Ame White + `af_bella`, `af_sarah`, `af_nicole`, `bf_emma`)
 *    - Supertonic 3 INT8 (`sid=0`, verified female SIDs, native `<laugh>`/`<sigh>`/`<breath>` tags)
 *    - KittenTTS Nano v0.8 (`expr-voice-4-f`)
 * 3. Runs Whisper Small INT8 round-trip ASR on synthesized WAV samples and writes playable WAVs
 *    plus full telemetry to `files/white4_audition/`.
 */
@RunWith(AndroidJUnit4::class)
class White4BenchmarkInstrumentedTest {

    companion object {
        private const val TAG = "White4Bench"
    }

    @Test
    fun benchmarkWhite4ExpressiveVoicesAndSavePlayableSamplesOnS24() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val voiceMgr = VoiceModelManager(context)
        val speechMgr = SpeechModelManager(context)
        val sherpaEngine = SherpaKokoroTtsEngine(voiceMgr)
        val liteRtEngine = MediaPipeKokoroTtsEngine(context, voiceMgr)
        val whisperDecoder = SherpaWhisperDecoder(speechMgr)

        val outDir = File(context.getExternalFilesDir(null), "white4_audition").apply { mkdirs() }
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

        fun batteryTempC(): Float {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            return tenths / 10.0f
        }

        record("WHITE4_START pssMb=${"%.1f".format(Locale.US, memPssMb())} tempC=${batteryTempC()}")

        // 0. Check installed neural models
        val supertonicAvail = voiceMgr.validateSupertonicInstalled()
        val liteRtAvail = voiceMgr.validateLiteRtGpuInstalled()
        val kittenAvail = voiceMgr.validateKittenInstalled()
        val whisperSmallAvail = speechMgr.validateInstalledModel(SpeechModelId.WHISPER_SMALL_INT8)
        record(
            "MODELS supertonic=$supertonicAvail liteRtGpu=$liteRtAvail " +
                "kitten=$kittenAvail whisperSmall=$whisperSmallAvail"
        )
        assertTrue("Supertonic 3 must be installed on S24", supertonicAvail is VoiceModelAvailability.Installed)
        assertTrue("LiteRT GPU Kokoro must be installed on S24", liteRtAvail is VoiceModelAvailability.Installed)

        val hasWhisperSmall = whisperSmallAvail is SpeechModelAvailability.Installed
        if (hasWhisperSmall) {
            assertTrue(whisperDecoder.ensureLoaded(SpeechModelId.WHISPER_SMALL_INT8, "en", 4).isSuccess)
        }

        // 1. Sweep Supertonic 3 speaker IDs 0..9 to verify F0 pitch and male/female assignment
        assertTrue(sherpaEngine.ensureLoaded(TtsModelArchitecture.SUPERTONIC_3).isSuccess)
        record("SUPERTONIC_LOAD ms=${sherpaEngine.lastLoadDurationMs} pssMb=${"%.1f".format(Locale.US, memPssMb())}")
        val probePhrase = "Hello Zarro, how are you feeling today?"
        for (sid in 0..9) {
            val res = sherpaEngine.synthesizePcm(
                text = SpokenTextPreparer.applyKokoroCustomPronunciations(probePhrase),
                speakerId = sid,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                architecture = TtsModelArchitecture.SUPERTONIC_3
            ).getOrThrow()
            val f0 = estimateMedianPitchHz(res.samples, res.sampleRateHz)
            val rms = computeRms(res.samples)
            val transcript = if (hasWhisperSmall) {
                val pcm16k = resampleLinear(res.samples, res.sampleRateHz, 16_000)
                whisperDecoder.decode(pcm16k, "en").getOrNull()?.text.orEmpty()
            } else ""
            if (sid < 6) {
                writeWav16Mono(File(samplesDir, "supertonic_sid$sid.wav"), res.samples, res.sampleRateHz)
            }
            record(
                "SUPERTONIC_SID_SWEEP sid=$sid sr=${res.sampleRateHz} synthMs=${res.synthesisMs} " +
                    "durMs=${res.audioDurationMs} rtf=${"%.3f".format(Locale.US, res.realTimeFactor)} " +
                    "f0Hz=${"%.1f".format(Locale.US, f0)} rms=${"%.4f".format(Locale.US, rms)} asr='$transcript'"
            )
        }

        // 2. Benchmark Supertonic 3 on all 8 audition prompts (PCM + live AudioTrack streaming firstAudioMs)
        var supertonicMaxPss = memPssMb()
        for (prompt in VoiceAuditionCatalog.PROMPTS) {
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = prompt.text,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.8f,
                forKokoroBackend = false,
                enableNativeExpressionTags = true
            )
            val pcmRes = sherpaEngine.synthesizePcm(
                text = rendered.normalizedSpokenText,
                speakerId = KokoroVoiceProfile.SUPERTONIC_F1.speakerId,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                architecture = TtsModelArchitecture.SUPERTONIC_3
            ).getOrThrow()
            writeWav16Mono(File(samplesDir, "supertonic_f1_${prompt.id}.wav"), pcmRes.samples, pcmRes.sampleRateHz)
            val asr = if (hasWhisperSmall) {
                val pcm16k = resampleLinear(pcmRes.samples, pcmRes.sampleRateHz, 16_000)
                whisperDecoder.decode(pcm16k, "en").getOrNull()?.text.orEmpty()
            } else ""

            var firstAudioMs = -1L
            val t0 = SystemClock.elapsedRealtime()
            var natural = false
            val streamSession = sherpaEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.SUPERTONIC_F1,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = { firstAudioMs = SystemClock.elapsedRealtime() - t0 },
                onCompleted = { nat -> natural = nat }
            )!!
            streamSession.enqueueClause(rendered.normalizedSpokenText)
            streamSession.finish()
            assertTrue("Supertonic stream finished", streamSession.awaitCompletion(45_000L))
            val streamTotalMs = SystemClock.elapsedRealtime() - t0
            supertonicMaxPss = max(supertonicMaxPss, memPssMb())
            record(
                "BENCH engine=supertonic3_f1 prompt=${prompt.id} nativeTags=${rendered.metadata.usedNativeExpressionTags} " +
                    "spoken='${rendered.normalizedSpokenText}' firstAudioMs=$firstAudioMs streamTotalMs=$streamTotalMs " +
                    "synthMs=${pcmRes.synthesisMs} durMs=${pcmRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, pcmRes.realTimeFactor)} " +
                    "natural=$natural asr='$asr'"
            )
            delay(60L)
        }
        sherpaEngine.unload()

        // 3. Benchmark KittenTTS Expressive Female on 4 key expressive prompts (if installed)
        if (kittenAvail is VoiceModelAvailability.Installed) {
            assertTrue(sherpaEngine.ensureLoaded(TtsModelArchitecture.KITTEN_V0_8).isSuccess)
            for (prompt in VoiceAuditionCatalog.PROMPTS.take(4)) {
                val rendered = ExpressiveSpeechRenderer.render(
                    rawResponseText = prompt.text,
                    emotion = TentativeEmotion.PLAYFUL,
                    personalityMode = AmePersonalityMode.PLAYFUL,
                    expressivenessIntensity = 0.8f,
                    forKokoroBackend = false,
                    enableNativeExpressionTags = false
                )
                val pcmRes = sherpaEngine.synthesizePcm(
                    text = rendered.normalizedSpokenText,
                    speakerId = KokoroVoiceProfile.AME_KITTEN_SPARK.speakerId,
                    speed = KokoroModelSpec.DEFAULT_SPEED,
                    architecture = TtsModelArchitecture.KITTEN_V0_8
                ).getOrThrow()
                writeWav16Mono(File(samplesDir, "kitten_spark_${prompt.id}.wav"), pcmRes.samples, pcmRes.sampleRateHz)
                val asr = if (hasWhisperSmall) {
                    whisperDecoder.decode(resampleLinear(pcmRes.samples, pcmRes.sampleRateHz, 16_000), "en").getOrNull()?.text.orEmpty()
                } else ""
                record(
                    "BENCH engine=kitten_spark prompt=${prompt.id} synthMs=${pcmRes.synthesisMs} " +
                        "durMs=${pcmRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, pcmRes.realTimeFactor)} asr='$asr'"
                )
            }
            sherpaEngine.unload()
        }

        // 4. Benchmark GPU Kokoro-82M (af_heart Ame White across all 8 prompts + af_bella, af_sarah, af_nicole, bf_emma)
        assertTrue(liteRtEngine.ensureLoaded(preferGpu = true, speakingRate = KokoroModelSpec.DEFAULT_SPEED).isSuccess)
        record("LITERT_GPU_LOAD ms=${liteRtEngine.lastLoadDurationMs} pssMb=${"%.1f".format(Locale.US, memPssMb())}")
        var kokoroMaxPss = memPssMb()

        for (prompt in VoiceAuditionCatalog.PROMPTS) {
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = prompt.text,
                emotion = TentativeEmotion.PLAYFUL,
                personalityMode = AmePersonalityMode.PLAYFUL,
                expressivenessIntensity = 0.7f,
                forKokoroBackend = false,
                enableNativeExpressionTags = false
            )
            val pcmRes = liteRtEngine.synthesizePcmForBenchmark(
                text = rendered.normalizedSpokenText,
                profile = KokoroVoiceProfile.AME_WHITE,
                speakingRate = KokoroModelSpec.DEFAULT_SPEED,
                preferGpu = true
            ).getOrThrow()
            writeWav16Mono(File(samplesDir, "kokoro_af_heart_${prompt.id}.wav"), pcmRes.samples, pcmRes.sampleRateHz)
            val asr = if (hasWhisperSmall) {
                whisperDecoder.decode(resampleLinear(pcmRes.samples, pcmRes.sampleRateHz, 16_000), "en").getOrNull()?.text.orEmpty()
            } else ""

            var firstAudioMs = -1L
            val t0 = SystemClock.elapsedRealtime()
            var natural = false
            val streamSession = liteRtEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = { firstAudioMs = SystemClock.elapsedRealtime() - t0 },
                onCompleted = { nat -> natural = nat }
            )!!
            streamSession.enqueueClause(rendered.normalizedSpokenText)
            streamSession.finish()
            assertTrue("Kokoro GPU stream finished", streamSession.awaitCompletion(45_000L))
            val streamTotalMs = SystemClock.elapsedRealtime() - t0
            kokoroMaxPss = max(kokoroMaxPss, memPssMb())
            record(
                "BENCH engine=kokoro_gpu_af_heart prompt=${prompt.id} spoken='${rendered.normalizedSpokenText}' " +
                    "firstAudioMs=$firstAudioMs streamTotalMs=$streamTotalMs synthMs=${pcmRes.synthesisMs} " +
                    "durMs=${pcmRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, pcmRes.realTimeFactor)} " +
                    "natural=$natural asr='$asr'"
            )
            delay(60L)
        }

        // Benchmark alternative GPU Kokoro feminine speakers across greeting & comfort
        val kokoroAlts = listOf(
            KokoroVoiceProfile.AF_BELLA,
            KokoroVoiceProfile.AF_SARAH,
            KokoroVoiceProfile.AF_NICOLE,
            KokoroVoiceProfile.BF_EMMA
        )
        for (alt in kokoroAlts) {
            val prompt = VoiceAuditionCatalog.PROMPTS.first()
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = prompt.text,
                forKokoroBackend = false,
                enableNativeExpressionTags = false
            )
            val pcmRes = liteRtEngine.synthesizePcmForBenchmark(
                text = rendered.normalizedSpokenText,
                profile = alt,
                speakingRate = KokoroModelSpec.DEFAULT_SPEED,
                preferGpu = true
            ).getOrThrow()
            writeWav16Mono(File(samplesDir, "kokoro_${alt.speakerKey}_greeting.wav"), pcmRes.samples, pcmRes.sampleRateHz)
            val f0 = estimateMedianPitchHz(pcmRes.samples, pcmRes.sampleRateHz)
            val asr = if (hasWhisperSmall) {
                whisperDecoder.decode(resampleLinear(pcmRes.samples, pcmRes.sampleRateHz, 16_000), "en").getOrNull()?.text.orEmpty()
            } else ""
            record(
                "KOKORO_SPEAKER id=${alt.speakerKey} f0Hz=${"%.1f".format(Locale.US, f0)} " +
                    "synthMs=${pcmRes.synthesisMs} durMs=${pcmRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, pcmRes.realTimeFactor)} asr='$asr'"
            )
        }

        liteRtEngine.unload()
        whisperDecoder.unload()

        record(
            "WHITE4_SUMMARY supertonicMaxPssMb=${"%.1f".format(Locale.US, supertonicMaxPss)} " +
                "kokoroMaxPssMb=${"%.1f".format(Locale.US, kokoroMaxPss)} endTempC=${batteryTempC()}"
        )
        File(outDir, "white4_metrics.txt").writeText(logSb.toString())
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
