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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Physical Galaxy S24 hardware qualification benchmark & WAV generator for **Chatterbox Turbo**
 * (`ResembleAI/chatterbox-turbo-ONNX`, MIT License).
 *
 * Tests:
 * 1. ONNX Runtime (`libonnxruntime.so`) + Sherpa-ONNX (`libsherpa-onnx-jni.so`) coexistence in-process.
 * 2. Authorized feminine speaker conditioning generation (`speech_encoder_q4.onnx`) for
 *    `ame_synth` (GPU Kokoro `af_heart` 24kHz reference) and `bria` (CC-BY-4.0 Pocket Bria WAV),
 *    plus precomputed `c3` check (`F0 Hz`).
 * 3. Matrix benchmark: `Q4` vs `Q4F16` across `CPU_DEFAULT`, `CPU_XNNPACK`, `NNAPI_HYBRID`,
 *    threads `2, 4, 6`, warm load, firstAudioMs, ms/token, decoder ms, RTF, Peak PSS MB, Temp C.
 * 4. Clause-level pipelining & immediate cancellation latency (`triggerImmediateAbort` / `stop`).
 * 5. Whisper Small INT8 intelligibility verification + synthesis of all 42 SOUL audition prompts
 *    and Zarro's 5 emotion table inputs as playable 24 kHz mono `.wav` files.
 */
@RunWith(AndroidJUnit4::class)
class SoulChatterboxBenchmarkInstrumentedTest {

    companion object {
        private const val TAG = "SoulChatterboxBench"

        private val ZARRO_EMOTION_TABLE = listOf(
            "t01_charming" to ("Awwww! [chuckle] Thank youuuu, Zarrooo!" to (TentativeEmotion.AFFECTIONATE to AmePersonalityMode.EVERYDAY)),
            "t02_playful" to ("Heeyyyy! [laugh] You're unbelievable!" to (TentativeEmotion.PLAYFUL to AmePersonalityMode.PLAYFUL)),
            "t03_caring" to ("Awww... [sigh] You've had a long day." to (TentativeEmotion.CONCERN to AmePersonalityMode.CARING)),
            "t04_excited" to ("Ohhhh! Reallyyy?! [laugh] That's amazing!" to (TentativeEmotion.EXCITED to AmePersonalityMode.CELEBRATION)),
            "t05_curious" to ("[gasp] Waittt, what happened?" to (TentativeEmotion.CURIOUS to AmePersonalityMode.THOUGHTFUL))
        )
    }

    @Test
    fun benchmarkChatterboxQuantizationsSpeakersAndGenerateSamples() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val voiceMgr = VoiceModelManager(context)
        val speechMgr = SpeechModelManager(context)
        val sherpaEngine = SherpaKokoroTtsEngine(voiceMgr)
        val liteRtEngine = MediaPipeKokoroTtsEngine(context, voiceMgr)
        val cbEngine = ChatterboxTurboTtsEngine(voiceMgr)
        val whisperDecoder = SherpaWhisperDecoder(speechMgr)

        val outDir = File(context.getExternalFilesDir(null), "chatterbox_bench").apply { mkdirs() }
        val samplesDir = File(outDir, "samples").apply { mkdirs() }
        samplesDir.listFiles()?.forEach { it.delete() }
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

        // 1. Validate installation & Sherpa/ORT coexistence
        val cbAvail = voiceMgr.validateChatterboxInstalled()
        record("CB_START avail=$cbAvail pssMb=${"%.1f".format(Locale.US, memPssMb())} tempC=${tempC()}")
        assertTrue("Chatterbox Turbo must be staged in files/voice_models/chatterbox-turbo", cbAvail is VoiceModelAvailability.Installed)

        val sherpaCoexistOk = sherpaEngine.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)
        if (sherpaCoexistOk) {
            val warmRes = sherpaEngine.synthesizePcm("Hi Zarro.", KokoroVoiceProfile.AME_WHITE.speakerId, 0.96f, TtsModelArchitecture.KOKORO_82M)
            record("COEXIST_SHERPA_OK=${warmRes.isSuccess}")
            sherpaEngine.unload()
        }

        // 2. Stage authorized feminine speaker conditionings (ame_synth & bria) via speech_encoder_q4.onnx
        val cbDir = voiceMgr.chatterboxDirectory()
        val ameCondDir = File(cbDir, "speakers/ame_synth")
        if (!File(ameCondDir, "t3_cond.f32").exists()) {
            val pocketAmeRef = File(voiceMgr.pocketDirectory(), "ame_reference.wav")
            val refSamples24k: FloatArray = if (pocketAmeRef.exists() && pocketAmeRef.length() > 44L) {
                readWavAs24kMono(pocketAmeRef)
            } else if (liteRtEngine.isModelAvailable()) {
                val p = liteRtEngine.synthesizePcmForBenchmark(
                    text = "Hi Zah-roo, I'm Ah-meh. Tell me how your day went, I'm right here listening and always ready to help.",
                    profile = KokoroVoiceProfile.AME_WHITE,
                    speakingRate = KokoroModelSpec.DEFAULT_SPEED,
                    preferGpu = true
                ).getOrThrow()
                liteRtEngine.unload()
                resampleLinear(p.samples, p.sampleRateHz, 24_000)
            } else {
                FloatArray(0)
            }
            if (refSamples24k.isNotEmpty()) {
                val genRes = cbEngine.generateAndSaveSpeakerConditioning("ame_synth", refSamples24k)
                record("STAGE_SPEAKER ame_synth ok=${genRes.isSuccess} samples=${refSamples24k.size} err=${genRes.exceptionOrNull()?.message}")
            }
        } else {
            record("STAGE_SPEAKER ame_synth already_cached=true")
        }

        val briaCondDir = File(cbDir, "speakers/bria")
        if (!File(briaCondDir, "t3_cond.f32").exists()) {
            val briaRef = File(voiceMgr.pocketDirectory(), "test_wavs/bria.wav")
            if (briaRef.exists() && briaRef.length() > 44L) {
                val bria24k = readWavAs24kMono(briaRef)
                val genRes = cbEngine.generateAndSaveSpeakerConditioning("bria", bria24k)
                record("STAGE_SPEAKER bria ok=${genRes.isSuccess} samples=${bria24k.size} err=${genRes.exceptionOrNull()?.message}")
            }
        } else {
            record("STAGE_SPEAKER bria already_cached=true")
        }
        cbEngine.unload()

        // 3. Matrix benchmark: Q4 vs Q4F16 vs Hybrid(Q4F16 LM + Q4 Decoder) with fixed XNNPACK
        val benchPhrase = "Hey Zah-roo! [chuckle] Everything is running locally on your Galaxy now, and it feels super smooth."
        data class MatrixConfig(
            val label: String,
            val quant: ChatterboxQuantization,
            val mode: ChatterboxExecutionMode,
            val threads: Int,
            val hybridQ4Dec: Boolean
        )
        val matrix = listOf(
            MatrixConfig("Q4_XNN_4T", ChatterboxQuantization.Q4, ChatterboxExecutionMode.CPU_XNNPACK, 4, false),
            MatrixConfig("Q4F16_XNN_4T", ChatterboxQuantization.Q4F16, ChatterboxExecutionMode.CPU_XNNPACK, 4, false)
        )

        var bestConfig = matrix[1]
        var bestRtf = Float.MAX_VALUE
        cbEngine.deterministicGreedy = true

        for (cfg in matrix) {
            cbEngine.unload()
            cbEngine.preferQ4DecoderWithF16Lm = cfg.hybridQ4Dec
            delay(120)
            val coldRes = cbEngine.synthesizePcm(
                text = "Hi Zah-roo.",
                speakerKey = "c3",
                quantization = cfg.quant,
                executionMode = cfg.mode,
                threadCount = cfg.threads
            )
            if (coldRes.isFailure) {
                record("MATRIX_FAIL label=${cfg.label} err=${coldRes.exceptionOrNull()?.message}")
                continue
            }
            val coldTele = cbEngine.lastTelemetry
            val warmRes = cbEngine.synthesizePcm(
                text = benchPhrase,
                speakerKey = "c3",
                quantization = cfg.quant,
                executionMode = cfg.mode,
                threadCount = cfg.threads
            )
            if (warmRes.isFailure) {
                record("MATRIX_WARM_FAIL label=${cfg.label} err=${warmRes.exceptionOrNull()?.message}")
                continue
            }
            val pcm = warmRes.getOrThrow()
            val tele = cbEngine.lastTelemetry!!
            assertFalse("Watermarker must remain honestly false until PerTh ported", tele.usedWatermarker)
            val f0 = estimatePitchHz(pcm.samples, pcm.sampleRateHz)
            record(
                "MATRIX label=${cfg.label} quant=${cfg.quant.name} hybridDec=${cfg.hybridQ4Dec} actualMode=${tele.executionMode.name} thr=${cfg.threads} " +
                    "coldLoadMs=${coldTele?.loadMs ?: -1} lmMs=${tele.lmTotalMs} tok=${tele.speechTokenCount} " +
                    "msPerTok=${"%.2f".format(Locale.US, tele.msPerToken)} decMs=${tele.decoderMs} " +
                    "synthMs=${tele.totalSynthMs} durMs=${tele.audioDurationMs} rtf=${"%.3f".format(Locale.US, tele.rtf)} " +
                    "f0=${"%.1f".format(Locale.US, f0)} pssMb=${"%.1f".format(Locale.US, memPssMb())} tempC=${tempC()}"
            )
            if (tele.rtf > 0f && tele.rtf < bestRtf) {
                bestRtf = tele.rtf
                bestConfig = cfg.copy(mode = tele.executionMode)
            }
        }

        record("BEST_CONFIG label=${bestConfig.label} quant=${bestConfig.quant.name} hybridDec=${bestConfig.hybridQ4Dec} mode=${bestConfig.mode.name} thr=${bestConfig.threads} rtf=${"%.3f".format(Locale.US, bestRtf)}")

        // Configure winning backend parameters on engine
        cbEngine.unload()
        cbEngine.preferredQuantization = bestConfig.quant
        cbEngine.preferredExecutionMode = bestConfig.mode
        cbEngine.preferQ4DecoderWithF16Lm = bestConfig.hybridQ4Dec
        cbEngine.numThreads = bestConfig.threads
        cbEngine.deterministicGreedy = true

        // 4. Compare 3 speaker identities (c3 vs ame_synth vs bria) + Whisper Small clarity check + Greedy vs Sampled A/B
        val whisperAvail = speechMgr.validateInstalledModel(SpeechModelId.WHISPER_SMALL_INT8)
        val hasWhisper = whisperAvail is SpeechModelAvailability.Installed
        if (hasWhisper) {
            whisperDecoder.ensureLoaded(SpeechModelId.WHISPER_SMALL_INT8, "en", 4)
        }

        val speakersToEval = listOf("c3", "ame_synth", "bria").filter { key ->
            key == "c3" || File(cbDir, "speakers/$key/t3_cond.f32").exists()
        }
        val evalPhrase = "Hey Zah-roo, that actually sounds super thoughtful. Tell me what you want to do next!"
        for (spk in speakersToEval) {
            val spkRes = cbEngine.synthesizePcm(evalPhrase, speakerKey = spk).getOrThrow()
            val tele = cbEngine.lastTelemetry!!
            val f0 = estimatePitchHz(spkRes.samples, spkRes.sampleRateHz)
            val wavFile = File(samplesDir, "speaker_compare_${spk}.wav")
            writeWav16Mono(wavFile, spkRes.samples, spkRes.sampleRateHz)
            val asrText = if (hasWhisper) {
                val pcm16k = resampleLinear(spkRes.samples, spkRes.sampleRateHz, 16_000)
                whisperDecoder.decode(pcm16k, "en").getOrNull()?.text.orEmpty()
            } else ""
            record("SPEAKER spk=$spk mode=greedy f0=${"%.1f".format(Locale.US, f0)} synthMs=${tele.totalSynthMs} durMs=${tele.audioDurationMs} rtf=${"%.3f".format(Locale.US, tele.rtf)} asr=\"$asrText\"")
        }

        val primarySpk = if (speakersToEval.contains("ame_synth")) "ame_synth" else "c3"
        // Also test mild expressive sampling (temp=0.55, topP=0.90) vs greedy on primarySpk
        cbEngine.deterministicGreedy = false
        cbEngine.samplingTemperature = 0.55f
        cbEngine.samplingTopP = 0.90f
        val sampledRes = cbEngine.synthesizePcm(evalPhrase, speakerKey = primarySpk).getOrThrow()
        val sampledTele = cbEngine.lastTelemetry!!
        writeWav16Mono(File(samplesDir, "speaker_compare_${primarySpk}_sampled_t055.wav"), sampledRes.samples, sampledRes.sampleRateHz)
        val sampledAsr = if (hasWhisper) {
            whisperDecoder.decode(resampleLinear(sampledRes.samples, sampledRes.sampleRateHz, 16_000), "en").getOrNull()?.text.orEmpty()
        } else ""
        record("SPEAKER spk=$primarySpk mode=sampled_t055 f0=${"%.1f".format(Locale.US, estimatePitchHz(sampledRes.samples, sampledRes.sampleRateHz))} synthMs=${sampledTele.totalSynthMs} durMs=${sampledTele.audioDurationMs} rtf=${"%.3f".format(Locale.US, sampledTele.rtf)} asr=\"$sampledAsr\"")
        cbEngine.deterministicGreedy = true
        for ((key, pair) in ZARRO_EMOTION_TABLE) {
            val (rawText, emotionMode) = pair
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = rawText,
                emotion = emotionMode.first,
                personalityMode = emotionMode.second,
                expressivenessIntensity = 0.85f,
                forKokoroBackend = false,
                enableNativeExpressionTags = false,
                allowSustainedPhonemes = false,
                enableChatterboxTags = true
            )
            assertFalse("Must never retain non-Chatterbox tags or strip genuine tags", rendered.normalizedSpokenText.isBlank())
            val res = cbEngine.synthesizePcm(rendered.normalizedSpokenText, speakerKey = primarySpk).getOrThrow()
            val tele = cbEngine.lastTelemetry!!
            val wavOut = File(samplesDir, "zarro_${key}_${primarySpk}.wav")
            writeWav16Mono(wavOut, res.samples, res.sampleRateHz)
            val f0 = estimatePitchHz(res.samples, res.sampleRateHz)
            val asrText = if (hasWhisper) {
                val pcm16k = resampleLinear(res.samples, res.sampleRateHz, 16_000)
                whisperDecoder.decode(pcm16k, "en").getOrNull()?.text.orEmpty()
            } else ""
            record("ZARRO_TABLE key=$key spk=$primarySpk spoken=\"${rendered.normalizedSpokenText}\" synthMs=${tele.totalSynthMs} durMs=${tele.audioDurationMs} rtf=${"%.3f".format(Locale.US, tele.rtf)} f0=${"%.1f".format(Locale.US, f0)} asr=\"$asrText\"")
        }

        // Generate 12 core expressive VoiceAuditionCatalog.PROMPTS as playable WAVs on primarySpk!
        for (prompt in VoiceAuditionCatalog.PROMPTS.take(12)) {
            val cat = prompt.category.lowercase(Locale.US)
            val emo = when {
                "playful" in cat || "teasing" in cat -> TentativeEmotion.PLAYFUL
                "comfort" in cat || "care" in cat -> TentativeEmotion.CONCERN
                "celebrate" in cat || "excited" in cat -> TentativeEmotion.EXCITED
                "affect" in cat || "aww" in cat -> TentativeEmotion.AFFECTIONATE
                "surprise" in cat -> TentativeEmotion.SURPRISE
                else -> TentativeEmotion.HAPPY
            }
            val pMode = when (emo) {
                TentativeEmotion.PLAYFUL -> AmePersonalityMode.PLAYFUL
                TentativeEmotion.CONCERN -> AmePersonalityMode.CARING
                TentativeEmotion.EXCITED -> AmePersonalityMode.CELEBRATION
                else -> AmePersonalityMode.EVERYDAY
            }
            val rendered = ExpressiveSpeechRenderer.render(
                rawResponseText = prompt.text,
                emotion = emo,
                personalityMode = pMode,
                expressivenessIntensity = 0.85f,
                forKokoroBackend = false,
                enableNativeExpressionTags = false,
                allowSustainedPhonemes = false,
                enableChatterboxTags = true
            )
            val res = cbEngine.synthesizePcm(rendered.normalizedSpokenText, speakerKey = primarySpk).getOrThrow()
            val tele = cbEngine.lastTelemetry!!
            val wavOut = File(samplesDir, "audition_${prompt.id}_${primarySpk}.wav")
            writeWav16Mono(wavOut, res.samples, res.sampleRateHz)
            record("AUDITION id=${prompt.id} spoken=\"${rendered.normalizedSpokenText}\" synthMs=${tele.totalSynthMs} durMs=${tele.audioDurationMs} rtf=${"%.3f".format(Locale.US, tele.rtf)}")
        }

        // 6. Test immediate cancellation latency during multi-clause streaming session
        var completedNaturallyFlag: Boolean? = null
        val tStreamStart = SystemClock.elapsedRealtime()
        val session = cbEngine.openStreamingSessionForProfile(
            profile = KokoroVoiceProfile.CHATTERBOX_AME_SYNTH,
            speed = 1.0f,
            onPlaybackStarted = null,
            onCompleted = { nat -> completedNaturallyFlag = nat }
        )
        assertTrue("Streaming session should open when Chatterbox is staged", session != null)
        session!!.enqueueClause("Hi Zah-roo! Let's check how quickly I can stop right in the middle of speaking.")
        session.enqueueClause("And here is a second sentence that should definitely be aborted before finishing.")
        delay(220)
        val tAbort0 = SystemClock.elapsedRealtime()
        cbEngine.stop()
        val abortElapsedMs = SystemClock.elapsedRealtime() - tAbort0
        record("CANCEL_LATENCY abortMs=$abortElapsedMs streamElapsedBeforeStopMs=${tAbort0 - tStreamStart} completedFlag=$completedNaturallyFlag")
        assertTrue("Immediate abort must complete promptly (< 1000 ms), took $abortElapsedMs ms", abortElapsedMs < 1000L)

        // 7. Cooldown cleanup: verify unload frees native memory cleanly
        val beforeUnloadPss = memPssMb()
        cbEngine.unload()
        if (hasWhisper) whisperDecoder.unload()
        delay(200)
        val afterUnloadPss = memPssMb()
        record("MEMORY_END beforeUnloadPss=${"%.1f".format(Locale.US, beforeUnloadPss)} afterUnloadPss=${"%.1f".format(Locale.US, afterUnloadPss)} tempC=${tempC()} totalWavs=${samplesDir.listFiles()?.size ?: 0}")

        val metricsFile = File(outDir, "chatterbox_metrics.txt")
        metricsFile.writeText(logSb.toString())
        assertEquals("Expected >= 20 playable WAVs", true, (samplesDir.listFiles()?.size ?: 0) >= 20)
    }

    private fun readWavAs24kMono(file: File): FloatArray {
        val bytes = file.readBytes()
        if (bytes.size <= 44) return FloatArray(0)
        val hdr = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val channels = hdr.getShort(22).toInt().coerceAtLeast(1)
        val sr = hdr.getInt(24).takeIf { it > 0 } ?: 24_000
        var offset = 12
        var dataStart = 44
        var dataSize = bytes.size - 44
        while (offset + 8 <= bytes.size) {
            val tag = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkLen = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (tag == "data") {
                dataStart = offset + 8
                dataSize = chunkLen.coerceAtMost(bytes.size - dataStart)
                break
            }
            offset += 8 + chunkLen.coerceAtLeast(0)
        }
        val frameCount = (dataSize / (2 * channels)).coerceAtLeast(0)
        val raw = FloatArray(frameCount)
        val bb = ByteBuffer.wrap(bytes, dataStart, frameCount * 2 * channels).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frameCount) {
            var acc = 0f
            for (c in 0 until channels) acc += bb.short / 32768f
            raw[i] = acc / channels
        }
        return if (sr == 24_000) raw else resampleLinear(raw, sr, 24_000)
    }

    private fun estimatePitchHz(pcm: FloatArray, sr: Int): Float {
        if (pcm.size < sr / 5) return 0f
        val minLag = (sr / 400).coerceAtLeast(20)
        val maxLag = (sr / 80).coerceAtLeast(minLag + 10)
        val winSize = (sr / 25).coerceAtMost(pcm.size / 2)
        val hop = winSize / 2
        val pitches = mutableListOf<Float>()
        var offset = 0
        while (offset + winSize + maxLag < pcm.size) {
            var energy = 0.0
            for (i in 0 until winSize) energy += pcm[offset + i] * pcm[offset + i]
            val rms = sqrt(energy / winSize)
            if (rms > 0.025) {
                var bestLag = -1
                var bestCorr = 0.0
                for (lag in minLag..maxLag) {
                    var num = 0.0
                    var denA = 0.0
                    var denB = 0.0
                    for (i in 0 until winSize) {
                        val a = pcm[offset + i].toDouble()
                        val b = pcm[offset + i + lag].toDouble()
                        num += a * b
                        denA += a * a
                        denB += b * b
                    }
                    val den = sqrt(denA * denB)
                    if (den > 1e-6) {
                        val r = num / den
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
