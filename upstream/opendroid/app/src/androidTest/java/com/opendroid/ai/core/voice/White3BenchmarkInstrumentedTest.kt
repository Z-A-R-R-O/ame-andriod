package com.opendroid.ai.core.voice

import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.opendroid.ai.OpenDroidApp
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.selectedModelFor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * OPERATION WHITE III — Signature Voice Hardware Acceleration Benchmark on Samsung Galaxy S24
 * (SM-S921B, Exynos 2400, Xclipse 940 GPU).
 *
 * Benchmarks all 6 candidates using identical utterances, saves 24kHz/device WAV artifacts under
 * files/white3_bench/out/ for intelligibility/ASR verification, verifies genuine GPU execution
 * via kernel cache inspection + cold/warm delta + noise floor check, and measures RAM & thermal.
 */
@RunWith(AndroidJUnit4::class)
class White3BenchmarkInstrumentedTest {

    companion object {
        private const val TAG = "White3Bench"

        private val UTTERANCES = listOf(
            "u1_short" to "Hi Zarro, I'm Ame. Ready whenever you are.",
            "u2_names" to "Good evening Zarro. Zenro and I organized your schedule, and everything looks calm and clear for tomorrow morning.",
            "u3_stream" to "That makes total sense. Let me check your messages right away, then I will summarize anything urgent so you can relax."
        )
    }

    @Test
    fun benchmarkAllSixCandidatesOnGalaxyS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val extRoot = context.getExternalFilesDir(null)
            ?: error("External files dir unavailable")
        val benchDir = File(extRoot, "white3_bench")
        assertTrue("Expected staged white3_bench at ${benchDir.absolutePath}", benchDir.exists())
        val outDir = File(benchDir, "out").apply { mkdirs() }

        val sb = StringBuilder()
        fun record(line: String) {
            Log.i(TAG, line)
            sb.appendLine(line)
        }

        record("START device=${android.os.Build.MODEL} hardware=${android.os.Build.HARDWARE} sdk=${android.os.Build.VERSION.SDK_INT}")
        record("INITIAL ${telemetry(context)}")

        // 1. Existing Sherpa-ONNX Kokoro CPU (4 threads, cpu)
        runCatching {
            benchmarkSherpaKokoro(context, outDir, ::record)
        }.onFailure { record("CANDIDATE=sherpa_kokoro_cpu ERROR=${it.message}") }

        System.gc()
        Thread.sleep(500)

        // 2. LiteRT Kokoro CPU (kokoro_int8_fp16.litertlm, Delegate.CPU)
        runCatching {
            benchmarkLiteRtKokoro(
                label = "litert_kokoro_cpu",
                modelFile = File(benchDir, "kokoro_int8_fp16.litertlm"),
                delegate = Delegate.CPU,
                cacheDir = File(context.cacheDir, "white3_cache_cpu").apply {
                    deleteRecursively()
                    mkdirs()
                },
                outDir = outDir,
                record = ::record
            )
        }.onFailure { record("CANDIDATE=litert_kokoro_cpu ERROR=${it.stackTraceToString()}") }

        System.gc()
        Thread.sleep(500)

        // 3. LiteRT Kokoro GPU FP16 (kokoro_int8_gpu_fp16.litertlm, Delegate.GPU) — Cold + Warm
        runCatching {
            val gpuCache = File(context.cacheDir, "white3_cache_gpu").apply {
                deleteRecursively()
                mkdirs()
            }
            benchmarkLiteRtKokoro(
                label = "litert_kokoro_gpu_fp16",
                modelFile = File(benchDir, "kokoro_int8_gpu_fp16.litertlm"),
                delegate = Delegate.GPU,
                cacheDir = gpuCache,
                outDir = outDir,
                record = ::record
            )
            // Also test custom pronunciation candidates with LiteRT GPU FP16
            benchmarkCustomPronunciations(
                modelFile = File(benchDir, "kokoro_int8_gpu_fp16.litertlm"),
                cacheDir = gpuCache,
                outDir = outDir,
                record = ::record
            )
        }.onFailure { record("CANDIDATE=litert_kokoro_gpu_fp16 ERROR=${it.stackTraceToString()}") }

        System.gc()
        Thread.sleep(500)

        // 4. Supertonic 3 INT8 via Sherpa-ONNX
        runCatching {
            benchmarkSupertonic3(File(benchDir, "supertonic3"), outDir, context, ::record)
        }.onFailure { record("CANDIDATE=supertonic_3 ERROR=${it.stackTraceToString()}") }

        System.gc()
        Thread.sleep(500)

        // 5. KittenTTS Mini 0.8 via Sherpa-ONNX
        runCatching {
            benchmarkKittenMini(File(benchDir, "kitten_mini"), outDir, context, ::record)
        }.onFailure { record("CANDIDATE=kitten_mini ERROR=${it.stackTraceToString()}") }

        System.gc()
        Thread.sleep(500)

        // 6. Pocket TTS INT8 via Sherpa-ONNX
        runCatching {
            benchmarkPocketTts(File(benchDir, "pocket_tts"), outDir, context, ::record)
        }.onFailure { record("CANDIDATE=pocket_tts ERROR=${it.stackTraceToString()}") }

        val reportFile = File(benchDir, "white3_results.txt")
        reportFile.writeText(sb.toString())
        record("SAVED_REPORT=${reportFile.absolutePath}")
    }

    private fun benchmarkSherpaKokoro(
        context: android.content.Context,
        outDir: File,
        record: (String) -> Unit
    ) {
        val voiceMgr = VoiceModelManager(context)
        val avail = voiceMgr.validateInstalled() as? VoiceModelAvailability.Installed
            ?: error("Existing Sherpa Kokoro model missing")
        val dir = avail.modelDir
        val lex = voiceMgr.resolveLexiconPaths(dir)

        val t0 = SystemClock.elapsedRealtime()
        val tts = OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath,
                        voices = File(dir, "voices.bin").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = File(dir, "espeak-ng-data").absolutePath,
                        lexicon = lex,
                        lang = "en",
                        dictDir = "",
                        lengthScale = 1.0f
                    ),
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1
            )
        )
        val loadMs = SystemClock.elapsedRealtime() - t0
        try {
            val sr = tts.sampleRate()
            record("CANDIDATE=sherpa_kokoro_cpu loadMs=$loadMs sr=$sr ${telemetry(context)}")
            // Warm-up run
            tts.generate("Warm up.", 3, 0.96f)
            for ((uid, text) in UTTERANCES) {
                var firstChunkMs = -1L
                val u0 = SystemClock.elapsedRealtime()
                val audio = tts.generateWithCallback(text, 3, 0.96f) { samples ->
                    if (firstChunkMs < 0 && samples.isNotEmpty()) {
                        firstChunkMs = SystemClock.elapsedRealtime() - u0
                    }
                    1
                }
                val totalMs = SystemClock.elapsedRealtime() - u0
                if (firstChunkMs < 0) firstChunkMs = totalMs
                val durMs = (audio.samples.size * 1000L) / audio.sampleRate
                val rtf = totalMs.toFloat() / durMs.coerceAtLeast(1L)
                val rms = computeRms(audio.samples)
                writeWav(File(outDir, "sherpa_kokoro_cpu_$uid.wav"), audio.samples, audio.sampleRate)
                record("METRIC candidate=sherpa_kokoro_cpu run=warm utt=$uid firstMs=$firstChunkMs totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(rtf)} rms=${"%.4f".format(rms)} ${telemetry(context)}")
            }
        } finally {
            tts.release()
        }
    }

    private fun benchmarkLiteRtKokoro(
        label: String,
        modelFile: File,
        delegate: Delegate,
        cacheDir: File,
        outDir: File,
        record: (String) -> Unit
    ) {
        assertTrue("Model missing: ${modelFile.absolutePath}", modelFile.exists())
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        // Cold load (cache empty)
        val tLoadCold0 = SystemClock.elapsedRealtime()
        var tts = TextToSpeech.create(
            TextToSpeechOptions(
                baseOptions = BaseOptions.builder()
                    .setModelAssetPath(modelFile.absolutePath)
                    .setDelegate(delegate)
                    .build(),
                defaultVoiceId = "af_heart",
                defaultLocale = "en-US",
                speakingRate = 0.96f,
                cacheDir = cacheDir.absolutePath
            )
        )
        val coldLoadMs = SystemClock.elapsedRealtime() - tLoadCold0
        val voicesCount = tts.listVoices().size
        val cacheAfterInit = summarizeDir(cacheDir)
        record("CANDIDATE=$label phase=cold_init loadMs=$coldLoadMs voices=$voicesCount cacheFiles=$cacheAfterInit ${telemetry(context)}")

        // First synthesis (triggers lazy GPU/XNNPACK kernel compile if any)
        run {
            val (uid, text) = UTTERANCES.first()
            val t0 = SystemClock.elapsedRealtime()
            val chunks = runBlocking {
                tts.synthesizeStream(text, SynthesisOptions(voiceId = "af_heart")).toList()
            }
            val totalMs = SystemClock.elapsedRealtime() - t0
            val durMs = (chunks.sumOf { it.samples.size } * 1000L) / 24000L
            record("METRIC candidate=$label run=cold_first utt=$uid chunks=${chunks.size} totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(totalMs.toFloat() / durMs.coerceAtLeast(1L))} cacheAfterFirst=${summarizeDir(cacheDir)} ${telemetry(context)}")
        }
        tts.close()

        // Reload from populated kernel cache to measure real warm startup + kernel cache reuse!
        val tLoadWarm0 = SystemClock.elapsedRealtime()
        tts = TextToSpeech.create(
            TextToSpeechOptions(
                baseOptions = BaseOptions.builder()
                    .setModelAssetPath(modelFile.absolutePath)
                    .setDelegate(delegate)
                    .build(),
                defaultVoiceId = "af_heart",
                defaultLocale = "en-US",
                speakingRate = 0.96f,
                cacheDir = cacheDir.absolutePath
            )
        )
        val warmLoadMs = SystemClock.elapsedRealtime() - tLoadWarm0
        record("CANDIDATE=$label phase=warm_reload loadMs=$warmLoadMs cache=${summarizeDir(cacheDir)} ${telemetry(context)}")

        try {
            // Warm up once in-process
            tts.synthesize("Warm.", SynthesisOptions(voiceId = "af_heart"))

            for ((uid, text) in UTTERANCES) {
                val u0 = SystemClock.elapsedRealtime()
                var firstChunkMs = -1L
                val samplesList = ArrayList<FloatArray>()
                var sr = 24000
                runBlocking {
                    tts.synthesizeStream(text, SynthesisOptions(voiceId = "af_heart")).collect { chunk ->
                        if (firstChunkMs < 0 && chunk.samples.isNotEmpty()) {
                            firstChunkMs = SystemClock.elapsedRealtime() - u0
                        }
                        sr = chunk.sampleRateHz
                        samplesList.add(chunk.samples)
                    }
                }
                val totalMs = SystemClock.elapsedRealtime() - u0
                val merged = mergeFloatArrays(samplesList)
                if (firstChunkMs < 0) firstChunkMs = totalMs
                val durMs = (merged.size * 1000L) / sr
                val rtf = totalMs.toFloat() / durMs.coerceAtLeast(1L)
                val rms = computeRms(merged)
                val tailNoiseRms = computeTailRms(merged, sr / 10)
                writeWav(File(outDir, "${label}_$uid.wav"), merged, sr)
                record("METRIC candidate=$label run=warm utt=$uid chunks=${samplesList.size} firstMs=$firstChunkMs totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(rtf)} rms=${"%.4f".format(rms)} tailRms=${"%.5f".format(tailNoiseRms)} ${telemetry(context)}")
            }

            // Test real-time AudioTrack playback + openStream incremental pushText + underrun count
            val streamStartMs = SystemClock.elapsedRealtime()
            var streamFirstChunkMs = -1L
            var streamFirstAudioPlayMs = -1L
            val sr = 24000
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 4, sr * 4 / 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            var totalSamplesPlayed = 0
            try {
                tts.openStream(SynthesisOptions(voiceId = "af_heart")).use { stream ->
                    stream.pushText("Hi Zarro, ")
                    stream.pushText("I am Ame. ")
                    stream.pushText("Streaming audio starts right away without pauses.")
                    stream.finishInput()
                    while (true) {
                        val chunk = stream.readNext() ?: break
                        if (streamFirstChunkMs < 0 && chunk.samples.isNotEmpty()) {
                            streamFirstChunkMs = SystemClock.elapsedRealtime() - streamStartMs
                        }
                        if (chunk.samples.isNotEmpty()) {
                            track.write(chunk.samples, 0, chunk.samples.size, AudioTrack.WRITE_BLOCKING)
                            if (streamFirstAudioPlayMs < 0) {
                                streamFirstAudioPlayMs = SystemClock.elapsedRealtime() - streamStartMs
                            }
                            totalSamplesPlayed += chunk.samples.size
                        }
                    }
                }
            } finally {
                val underruns = track.underrunCount
                track.stop()
                track.release()
                val totalPlayMs = SystemClock.elapsedRealtime() - streamStartMs
                record("STREAM_TEST candidate=$label firstChunkMs=$streamFirstChunkMs firstWriteMs=$streamFirstAudioPlayMs totalMs=$totalPlayMs samples=$totalSamplesPlayed underruns=$underruns")
            }
        } finally {
            tts.close()
        }
    }

    private fun benchmarkCustomPronunciations(
        modelFile: File,
        cacheDir: File,
        outDir: File,
        record: (String) -> Unit
    ) {
        val tts = TextToSpeech.create(
            TextToSpeechOptions(
                baseOptions = BaseOptions.builder()
                    .setModelAssetPath(modelFile.absolutePath)
                    .setDelegate(Delegate.GPU)
                    .build(),
                defaultVoiceId = "af_heart",
                defaultLocale = "en-US",
                speakingRate = 0.96f,
                cacheDir = cacheDir.absolutePath
            )
        )
        try {
            val cases = listOf(
                "raw" to "Ame, Zarro, and Zenro are ready.",
                "ipa" to "[Ame](/ˈɑːmeɪ/), [Zarro](/ˈzɑːroʊ/), and [Zenro](/ˈzɛnroʊ/) are ready.",
                "respelled" to "Ah-meh, Zah-ro, and Zen-ro are ready."
            )
            for ((tag, text) in cases) {
                val res = tts.synthesize(text, SynthesisOptions(voiceId = "af_heart"))
                writeWav(File(outDir, "pron_$tag.wav"), res.samples, res.sampleRateHz)
                val ts = res.wordTimestamps.joinToString(",") { "${it.word}@${"%.2f".format(it.startSec)}" }
                record("PRONUNCIATION tag=$tag dur=${"%.2f".format(res.durationSeconds)}s rms=${"%.4f".format(computeRms(res.samples))} words=[$ts]")
            }
        } finally {
            tts.close()
        }
    }

    private fun benchmarkSupertonic3(
        dir: File,
        outDir: File,
        context: android.content.Context,
        record: (String) -> Unit
    ) {
        val t0 = SystemClock.elapsedRealtime()
        val tts = OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    supertonic = OfflineTtsSupertonicModelConfig(
                        durationPredictor = File(dir, "duration_predictor.int8.onnx").absolutePath,
                        textEncoder = File(dir, "text_encoder.int8.onnx").absolutePath,
                        vectorEstimator = File(dir, "vector_estimator.int8.onnx").absolutePath,
                        vocoder = File(dir, "vocoder.int8.onnx").absolutePath,
                        ttsJson = File(dir, "tts.json").absolutePath,
                        unicodeIndexer = File(dir, "unicode_indexer.bin").absolutePath,
                        voiceStyle = File(dir, "voice.bin").absolutePath
                    ),
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1
            )
        )
        val loadMs = SystemClock.elapsedRealtime() - t0
        try {
            record("CANDIDATE=supertonic_3 loadMs=$loadMs sr=${tts.sampleRate()} speakers=${tts.numSpeakers()} ${telemetry(context)}")
            val genCfg = GenerationConfig(
                silenceScale = 0.2f,
                speed = 1.0f,
                sid = 6,
                numSteps = 5,
                extra = mapOf("lang" to "en")
            )
            // Warm-up
            tts.generateWithConfig("Warm up.", genCfg)
            for ((uid, text) in UTTERANCES) {
                val u0 = SystemClock.elapsedRealtime()
                val audio = tts.generateWithConfig(text, genCfg)
                val totalMs = SystemClock.elapsedRealtime() - u0
                val durMs = (audio.samples.size * 1000L) / audio.sampleRate
                val rtf = totalMs.toFloat() / durMs.coerceAtLeast(1L)
                writeWav(File(outDir, "supertonic3_$uid.wav"), audio.samples, audio.sampleRate)
                record("METRIC candidate=supertonic_3 run=warm utt=$uid firstMs=$totalMs totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(rtf)} rms=${"%.4f".format(computeRms(audio.samples))} ${telemetry(context)}")
            }
        } finally {
            tts.release()
        }
    }

    private fun benchmarkKittenMini(
        dir: File,
        outDir: File,
        context: android.content.Context,
        record: (String) -> Unit
    ) {
        val voiceMgr = VoiceModelManager(context)
        val kokoroDir = (voiceMgr.validateInstalled() as? VoiceModelAvailability.Installed)?.modelDir
        val lex = kokoroDir?.let { voiceMgr.resolveLexiconPaths(it) }.orEmpty()
        val t0 = SystemClock.elapsedRealtime()
        val tts = OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kitten = OfflineTtsKittenModelConfig(
                        model = File(dir, "model.onnx").absolutePath,
                        voices = File(dir, "voices.bin").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = "",
                        lengthScale = 1.0f,
                        lexicon = lex
                    ),
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1
            )
        )
        val loadMs = SystemClock.elapsedRealtime() - t0
        try {
            record("CANDIDATE=kitten_mini loadMs=$loadMs sr=${tts.sampleRate()} speakers=${tts.numSpeakers()} ${telemetry(context)}")
            // sid=0 ('Bella') or female speaker in kitten-mini-0.8
            tts.generate("Warm up.", 0, 0.96f)
            for ((uid, text) in UTTERANCES) {
                var firstChunkMs = -1L
                val u0 = SystemClock.elapsedRealtime()
                val audio = tts.generateWithCallback(text, 0, 0.96f) { samples ->
                    if (firstChunkMs < 0 && samples.isNotEmpty()) {
                        firstChunkMs = SystemClock.elapsedRealtime() - u0
                    }
                    1
                }
                val totalMs = SystemClock.elapsedRealtime() - u0
                if (firstChunkMs < 0) firstChunkMs = totalMs
                val durMs = (audio.samples.size * 1000L) / audio.sampleRate
                val rtf = totalMs.toFloat() / durMs.coerceAtLeast(1L)
                writeWav(File(outDir, "kitten_mini_$uid.wav"), audio.samples, audio.sampleRate)
                record("METRIC candidate=kitten_mini run=warm utt=$uid firstMs=$firstChunkMs totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(rtf)} rms=${"%.4f".format(computeRms(audio.samples))} ${telemetry(context)}")
            }
        } finally {
            tts.release()
        }
    }

    private fun benchmarkPocketTts(
        dir: File,
        outDir: File,
        context: android.content.Context,
        record: (String) -> Unit
    ) {
        val refWav = File(dir, "test_wavs/bria.wav")
        val (refSamples, refRate) = readWavPcm16(refWav)
        val t0 = SystemClock.elapsedRealtime()
        val tts = OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    pocket = OfflineTtsPocketModelConfig(
                        lmFlow = File(dir, "lm_flow.int8.onnx").absolutePath,
                        lmMain = File(dir, "lm_main.int8.onnx").absolutePath,
                        encoder = File(dir, "encoder.onnx").absolutePath,
                        decoder = File(dir, "decoder.int8.onnx").absolutePath,
                        textConditioner = File(dir, "text_conditioner.onnx").absolutePath,
                        vocabJson = File(dir, "vocab.json").absolutePath,
                        tokenScoresJson = File(dir, "token_scores.json").absolutePath,
                        voiceEmbeddingCacheCapacity = 8
                    ),
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1
            )
        )
        val loadMs = SystemClock.elapsedRealtime() - t0
        try {
            record("CANDIDATE=pocket_tts loadMs=$loadMs sr=${tts.sampleRate()} refSr=$refRate ${telemetry(context)}")
            val cfg = GenerationConfig(
                silenceScale = 0.2f,
                speed = 1.0f,
                referenceAudio = refSamples,
                referenceSampleRate = refRate,
                extra = mapOf("max_reference_audio_len" to "10")
            )
            tts.generateWithConfig("Warm up.", cfg)
            for ((uid, text) in UTTERANCES) {
                var firstChunkMs = -1L
                val u0 = SystemClock.elapsedRealtime()
                val audio = tts.generateWithConfigAndCallback(text, cfg) { samples ->
                    if (firstChunkMs < 0 && samples.isNotEmpty()) {
                        firstChunkMs = SystemClock.elapsedRealtime() - u0
                    }
                    1
                }
                val totalMs = SystemClock.elapsedRealtime() - u0
                if (firstChunkMs < 0) firstChunkMs = totalMs
                val durMs = (audio.samples.size * 1000L) / audio.sampleRate
                val rtf = totalMs.toFloat() / durMs.coerceAtLeast(1L)
                writeWav(File(outDir, "pocket_tts_$uid.wav"), audio.samples, audio.sampleRate)
                record("METRIC candidate=pocket_tts run=warm utt=$uid firstMs=$firstChunkMs totalMs=$totalMs durMs=$durMs rtf=${"%.3f".format(rtf)} rms=${"%.4f".format(computeRms(audio.samples))} ${telemetry(context)}")
            }
        } finally {
            tts.release()
        }
    }

    private fun telemetry(context: android.content.Context): String {
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val totalPssMb = memInfo.totalPss / 1024f
        val nativeHeapMb = Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)
        val vmHwmKb = runCatching {
            File("/proc/self/status").readLines()
                .firstOrNull { it.startsWith("VmHWM:") }
                ?.substringAfter(':')?.trim()
        }.getOrNull() ?: "?"
        val bat = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempC = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10f
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        return "pssMb=${"%.1f".format(totalPssMb)} nativeMb=${"%.1f".format(nativeHeapMb)} vmHwm=[$vmHwmKb] tempC=${"%.1f".format(tempC)} bat=$level%"
    }

    private fun summarizeDir(dir: File): String {
        val files = dir.listFiles().orEmpty()
        if (files.isEmpty()) return "0(empty)"
        return "${files.size}(${files.joinToString(",") { "${it.name}:${it.length()}" }})"
    }

    private fun mergeFloatArrays(chunks: List<FloatArray>): FloatArray {
        val total = chunks.sumOf { it.size }
        val out = FloatArray(total)
        var pos = 0
        for (c in chunks) {
            System.arraycopy(c, 0, out, pos, c.size)
            pos += c.size
        }
        return out
    }

    private fun computeRms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += (s * s)
        return sqrt(sum / samples.size).toFloat()
    }

    private fun computeTailRms(samples: FloatArray, count: Int): Float {
        if (samples.isEmpty()) return 0f
        val start = (samples.size - count).coerceAtLeast(0)
        var sum = 0.0
        for (i in start until samples.size) sum += (samples[i] * samples[i])
        return sqrt(sum / (samples.size - start)).toFloat()
    }

    private fun writeWav(file: File, samples: FloatArray, sampleRate: Int) {
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()
        FileOutputStream(file).use { out ->
            out.write(header)
            val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val clamped = s.coerceIn(-1f, 1f)
                buf.putShort((clamped * 32767f).toInt().toShort())
            }
            out.write(buf.array())
        }
    }

    private fun readWavPcm16(file: File): Pair<FloatArray, Int> {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sr = buf.getInt(24)
        var pos = 12
        var dataOffset = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val len = buf.getInt(pos + 4)
            if (id == "data") {
                dataOffset = pos + 8
                dataSize = len
                break
            }
            pos += 8 + len
        }
        require(dataOffset >= 0) { "WAV missing data chunk: ${file.name}" }
        val count = minOf(dataSize, bytes.size - dataOffset) / 2
        val samples = FloatArray(count)
        for (i in 0 until count) {
            samples[i] = buf.getShort(dataOffset + i * 2) / 32768f
        }
        return samples to sr
    }

    @Test
    fun verifyShortClauseLatencyTrimmingAndAsrOnGalaxyS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val extRoot = context.getExternalFilesDir(null) ?: error("External files unavailable")
        val benchDir = File(extRoot, "white3_bench")
        val outDir = File(benchDir, "out")
        val gpuModel = File(benchDir, "kokoro_int8_gpu_fp16.litertlm")
        val gpuCache = File(context.cacheDir, "white3_cache_gpu").apply { mkdirs() }
        val sb = StringBuilder()
        fun rec(s: String) {
            Log.i(TAG, s)
            sb.appendLine(s)
        }

        // Part A: LiteRT GPU FP16 short-clause warm first-audio latency, trimming, and 0-underrun AudioTrack
        val tts = TextToSpeech.create(
            TextToSpeechOptions(
                baseOptions = BaseOptions.builder()
                    .setModelAssetPath(gpuModel.absolutePath)
                    .setDelegate(Delegate.GPU)
                    .build(),
                defaultVoiceId = "af_heart",
                defaultLocale = "en-US",
                speakingRate = 0.96f,
                cacheDir = gpuCache.absolutePath
            )
        )
        try {
            // Warm up once
            tts.synthesize("Warm.", SynthesisOptions(voiceId = "af_heart"))

            // Short conversational opening clauses (first-audio latency target < 800 ms)
            val shortClauses = listOf(
                "Got it.",
                "Sure, Zarro.",
                "Hi Zarro, I'm Ame.",
                "Checking that now for you."
            )
            for (clause in shortClauses) {
                val t0 = SystemClock.elapsedRealtime()
                val res = tts.synthesize(clause, SynthesisOptions(voiceId = "af_heart"))
                val synthMs = SystemClock.elapsedRealtime() - t0
                val trimmed = trimSilenceBounds(res.samples, res.sampleRateHz, leadKeepMs = 40, tailKeepMs = 60)
                val trimmedMs = (trimmed.size * 1000L) / res.sampleRateHz
                rec("SHORT_CLAUSE text=\"$clause\" synthMs=$synthMs rawDurMs=${(res.durationSeconds * 1000).toInt()} trimmedDurMs=$trimmedMs")
            }

            // Streaming openStream with trimmed chunks + AudioTrack started when chunk 1 arrives (target 0 underruns)
            val tStream = SystemClock.elapsedRealtime()
            var firstChunkMs = -1L
            var firstPlayStartMs = -1L
            val sr = 24000
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 4, sr * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            var started = false
            var totalSamples = 0
            try {
                tts.openStream(SynthesisOptions(voiceId = "af_heart")).use { stream ->
                    stream.pushText("Sure, ")
                    stream.pushText("Ah-meh is ready. ")
                    stream.pushText("Zah-ro and Zen-ro, let's get started right away.")
                    stream.finishInput()
                    while (true) {
                        val chunk = stream.readNext() ?: break
                        if (chunk.samples.isEmpty()) continue
                        val trimmed = trimSilenceBounds(chunk.samples, chunk.sampleRateHz, leadKeepMs = 30, tailKeepMs = 90)
                        if (trimmed.isEmpty()) continue
                        if (firstChunkMs < 0) {
                            firstChunkMs = SystemClock.elapsedRealtime() - tStream
                        }
                        if (!started) {
                            track.play()
                            started = true
                            firstPlayStartMs = SystemClock.elapsedRealtime() - tStream
                        }
                        track.write(trimmed, 0, trimmed.size, AudioTrack.WRITE_BLOCKING)
                        totalSamples += trimmed.size
                    }
                }
            } finally {
                val underruns = track.underrunCount
                track.stop()
                track.release()
                val totalStreamMs = SystemClock.elapsedRealtime() - tStream
                rec("TRIMMED_STREAM firstChunkMs=$firstChunkMs firstPlayStartMs=$firstPlayStartMs totalStreamMs=$totalStreamMs totalAudioMs=${totalSamples * 1000L / sr} underruns=$underruns")
            }

            // Pronunciation variants check
            val pronVariants = listOf(
                "var_ame_ahmeh" to "Hi Zarro, I'm Ah-meh.",
                "var_ame_ahmay" to "Hi Zarro, I'm Ah-may.",
                "var_zarro_zahro" to "Hi Zah-ro, I'm Ah-meh.",
                "var_zenro_zenro" to "Zen-ro and Zah-ro are online."
            )
            for ((tag, txt) in pronVariants) {
                val r = tts.synthesize(txt, SynthesisOptions(voiceId = "af_heart"))
                writeWav(File(outDir, "$tag.wav"), r.samples, r.sampleRateHz)
            }
        } finally {
            tts.close()
        }

        // Part B: Whisper Small INT8 round-trip transcription across all synthesized candidate WAVs
        val speechMgr = SpeechModelManager(context)
        val whisper = SherpaWhisperDecoder(speechMgr)
        val loadRes = whisper.ensureLoaded(SpeechModelId.WHISPER_SMALL_INT8, "")
        assertTrue("Whisper Small load failed: ${loadRes.exceptionOrNull()}", loadRes.isSuccess)
        try {
            val wavs = outDir.listFiles { f -> f.extension == "wav" }?.sortedBy { it.name }.orEmpty()
            for (wav in wavs) {
                val (samples, sr) = readWavPcm16(wav)
                val samples16k = resampleLinear(samples, sr, 16000)
                val res = whisper.decode(samples16k, "en")
                val text = res.getOrNull()?.text?.trim().orEmpty()
                rec("ASR_CHECK file=${wav.name} text=\"$text\"")
            }
        } finally {
            whisper.unload()
        }

        File(benchDir, "white3_asr_and_short.txt").writeText(sb.toString())
    }

    private fun trimSilenceBounds(
        samples: FloatArray,
        sampleRateHz: Int,
        leadKeepMs: Int,
        tailKeepMs: Int,
        threshold: Float = 0.008f
    ): FloatArray {
        if (samples.isEmpty()) return samples
        var first = 0
        while (first < samples.size && abs(samples[first]) < threshold) first++
        if (first >= samples.size) return FloatArray(0)
        var last = samples.size - 1
        while (last > first && abs(samples[last]) < threshold) last--
        val leadPad = (sampleRateHz * leadKeepMs) / 1000
        val tailPad = (sampleRateHz * tailKeepMs) / 1000
        val start = (first - leadPad).coerceAtLeast(0)
        val end = (last + tailPad + 1).coerceAtMost(samples.size)
        return samples.copyOfRange(start, end)
    }

    private fun resampleLinear(samples: FloatArray, fromSr: Int, toSr: Int): FloatArray {
        if (fromSr == toSr || samples.isEmpty()) return samples
        val outLen = ((samples.size.toLong() * toSr) / fromSr).toInt().coerceAtLeast(1)
        val ratio = fromSr.toDouble() / toSr.toDouble()
        return FloatArray(outLen) { i ->
            val srcPos = i * ratio
            val i0 = srcPos.toInt().coerceIn(0, samples.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(samples.lastIndex)
            val frac = (srcPos - i0).toFloat()
            samples[i0] + (samples[i1] - samples[i0]) * frac
        }
    }

    @Test
    fun verifyRoutedFlashFlowWithLiteRtGpuOnGalaxyS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val voiceMgr = VoiceModelManager(context)
        val installed = voiceMgr.validateLiteRtGpuInstalled()
        assertTrue(
            "Expected LiteRT GPU model staged in files/voice_models/kokoro-litert-lm, got $installed",
            installed is VoiceModelAvailability.Installed
        )

        val tracer = VoicePipelineTracer()
        val liteRt = MediaPipeKokoroTtsEngine(context, voiceMgr, tracer)
        val sherpa = SherpaKokoroTtsEngine(voiceMgr, pipelineTracer = tracer)
        val routed = RoutedNeuralTtsEngine(liteRt, sherpa)

        val sb = StringBuilder()
        fun rec(s: String) {
            Log.i(TAG, s)
            sb.appendLine(s)
        }

        try {
            // 1. Warm GPU load + verify persistent cache reuse & active backend
            val loadRes = liteRt.ensureLoaded(preferGpu = true, speakingRate = KokoroModelSpec.DEFAULT_SPEED)
            assertTrue("LiteRT GPU load failed: ${loadRes.exceptionOrNull()}", loadRes.isSuccess)
            org.junit.Assert.assertEquals(MediaPipeKokoroTtsEngine.ActiveBackend.GPU_FP16, loadRes.getOrThrow())
            rec("E2E_WARM_LOAD backend=${loadRes.getOrThrow()} loadMs=${liteRt.lastLoadDurationMs} ${telemetry(context)}")

            // 2. Live streaming conversational turn via RoutedNeuralTtsEngine -> AudioTrack (0 underruns expected)
            tracer.beginTurn(fromWake = false)
            tracer.markAiRequestSubmitted()
            tracer.markFirstAiToken()
            tracer.markFirstSpeakableClause()
            val streamLatch = java.util.concurrent.CountDownLatch(1)
            var streamCompleted = false
            var playbackStartMs = -1L
            val tStart = SystemClock.elapsedRealtime()

            val session = routed.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = { playbackStartMs = SystemClock.elapsedRealtime() - tStart },
                onCompleted = { natural ->
                    streamCompleted = natural
                    streamLatch.countDown()
                }
            ) ?: error("Failed to open RoutedNeuralTtsEngine streaming session")

            // Push natural incremental clauses preserving Ame/Zarro/Zenro pronunciations
            session.enqueueClause("Good evening Zarro.")
            session.enqueueClause("I am Ame, and Zenro helped organize everything calmly for tomorrow.")
            session.finish()

            assertTrue("Streaming playback timed out", streamLatch.await(30, java.util.concurrent.TimeUnit.SECONDS))
            val totalTurnMs = SystemClock.elapsedRealtime() - tStart
            assertTrue("Expected natural playback completion", streamCompleted)
            val snap = tracer.latestSnapshot.value!!
            rec("E2E_CONVERSATIONAL_TURN firstAudioMs=$playbackStartMs totalMs=$totalTurnMs underruns=${snap.underrunCount} clauseTo1stAudioMs=${snap.clauseToFirstAudioMs} clauseToPlayMs=${snap.clauseToPlaybackStartMs} playDurMs=${snap.playbackDurationMs} ${telemetry(context)}")
            org.junit.Assert.assertEquals("Expected zero AudioTrack underruns in continuous LiteRT GPU streaming", 0, snap.underrunCount)

            // 3. Immediate barge-in cancellation verification (< 300ms abort!)
            val cancelLatch = java.util.concurrent.CountDownLatch(1)
            var cancelNatural = true
            val cancelSession = routed.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onCompleted = { natural ->
                    cancelNatural = natural
                    cancelLatch.countDown()
                }
            ) ?: error("Failed to open cancel test session")
            cancelSession.enqueueClause("This long response should be interrupted cleanly before finishing the second clause.")
            cancelSession.enqueueClause("Second clause that should never be played after barge-in.")
            cancelSession.finish()
            Thread.sleep(150)
            val tAbort0 = SystemClock.elapsedRealtime()
            cancelSession.abort()
            val waited = cancelLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            val abortMs = SystemClock.elapsedRealtime() - tAbort0
            assertTrue("Cancel callback timed out", waited)
            org.junit.Assert.assertFalse("Expected natural=false after barge-in abort", cancelNatural)
            rec("E2E_BARGE_IN_ABORT abortMs=$abortMs completedNaturally=$cancelNatural")

            // 4. Rollback verification: switch KokoroBackendMode to SHERPA_CPU and ensure seamless fallback
            routed.setBackendModeForTesting(KokoroBackendMode.SHERPA_CPU)
            if (sherpa.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)) {
                val rbLatch = java.util.concurrent.CountDownLatch(1)
                var rbNatural = false
                val rbStart = SystemClock.elapsedRealtime()
                val rbSession = routed.openStreamingSessionForProfile(
                    profile = KokoroVoiceProfile.AME_WHITE,
                    speed = KokoroModelSpec.DEFAULT_SPEED,
                    onCompleted = { nat ->
                        rbNatural = nat
                        rbLatch.countDown()
                    }
                ) ?: error("Rollback Sherpa session returned null")
                org.junit.Assert.assertFalse("Expected LiteRT unloaded when switched to Sherpa rollback", liteRt.isLoaded)
                rbSession.enqueueClause("Rollback check complete.")
                rbSession.finish()
                assertTrue("Rollback playback timed out", rbLatch.await(20, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue("Expected natural completion on Sherpa rollback", rbNatural)
                rec("E2E_SHERPA_ROLLBACK ok=true elapsedMs=${SystemClock.elapsedRealtime() - rbStart}")
            }

            val extRoot = context.getExternalFilesDir(null)
            if (extRoot != null) {
                val outFile = File(extRoot, "white3_bench/white3_e2e.txt")
                outFile.parentFile?.mkdirs()
                outFile.writeText(sb.toString())
            }
        } finally {
            routed.unload()
        }
    }

    @Test
    fun benchmarkPolishMetricsOnGalaxyS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as OpenDroidApp
        val settingsRepo = app.settingsRepository.get()
        val llmFactory = app.llmProviderFactory.get()
        val voiceMgr = VoiceModelManager(context)
        val extRoot = context.getExternalFilesDir(null) ?: error("External files unavailable")
        val reportDir = File(extRoot, "white3_bench").apply { mkdirs() }

        val sb = StringBuilder()
        fun rec(s: String) {
            Log.i(TAG, s)
            sb.appendLine(s)
        }

        val config = runBlocking { settingsRepo.llmConfig.first() }
        rec(
            "CONFIG provider=${config.activeProvider} model=${config.selectedModelFor(config.activeProvider)} " +
                "profile=${config.aiResponseProfile} voiceProvider=${config.voiceOutputProvider} " +
                "kokoroBackend=${config.kokoroBackendMode} rate=${config.ttsSpeechRate}"
        )

        val tracer = VoicePipelineTracer()
        val liteRt = MediaPipeKokoroTtsEngine(context, voiceMgr, tracer)

        try {
            // 1. Prewarm overlap check (warmUp runs concurrently with simulated 900ms LLM generation)
            val prewarm0 = SystemClock.elapsedRealtime()
            liteRt.warmUp(TtsModelArchitecture.KOKORO_82M)
            Thread.sleep(900)
            val tOpen0 = SystemClock.elapsedRealtime()
            val warmRes = liteRt.ensureLoaded(preferGpu = true, speakingRate = config.ttsSpeechRate)
            assertTrue("LiteRT GPU load failed without libmediapipe_tasks_jni: ${warmRes.exceptionOrNull()}", warmRes.isSuccess)
            val waitAfterOverlapMs = SystemClock.elapsedRealtime() - tOpen0
            val totalWarmSinceTriggerMs = SystemClock.elapsedRealtime() - prewarm0
            rec("PREWARM_OVERLAP_900MS waitRemainingMs=$waitAfterOverlapMs totalSinceWarmMs=$totalWarmSinceTriggerMs engineLoadMs=${liteRt.lastLoadDurationMs}")

            // Warm up shader execution
            val warmupLatch = java.util.concurrent.CountDownLatch(1)
            val ws = liteRt.openSessionForBackend(KokoroVoiceProfile.AME_WHITE, config.ttsSpeechRate, preferGpu = true) { warmupLatch.countDown() }!!
            ws.enqueueClause("Warm.")
            ws.finish()
            warmupLatch.await(15, java.util.concurrent.TimeUnit.SECONDS)

            // 2. Jitter-Buffer Policy Sweep (0, 250, 500, 750, 950 ms) under staggered streaming clauses (450ms SSE gap)
            val jitterThresholds = listOf(0, 250, 500, 750, 950)
            val sweepScenarios = listOf(
                "short_lead" to listOf("Sure Zarro.", "Your afternoon schedule looks clear and calm for today."),
                "medium_lead" to listOf("Got it Zarro, let me check.", "Everything on your calendar is clear and ready for tomorrow.")
            )
            for ((scenario, clauses) in sweepScenarios) {
                for (jitterMs in jitterThresholds) {
                    liteRt.startJitterBufferMs = jitterMs
                    tracer.beginTurn(fromWake = false)
                    tracer.markAiRequestSubmitted()
                    tracer.markFirstAiToken()
                    tracer.markFirstSpeakableClause()
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var firstPlayMs = -1L
                    var completed = false
                    val t0 = SystemClock.elapsedRealtime()
                    val session = liteRt.openSessionForBackend(
                        profile = KokoroVoiceProfile.AME_WHITE,
                        speed = config.ttsSpeechRate,
                        preferGpu = true,
                        onPlaybackStarted = { firstPlayMs = SystemClock.elapsedRealtime() - t0 },
                        onCompleted = { nat ->
                            completed = nat
                            latch.countDown()
                        }
                    )!!
                    session.enqueueClause(clauses[0])
                    Thread.sleep(450) // realistic streaming clause arrival gap
                    session.enqueueClause(clauses[1])
                    session.finish()
                    assertTrue("Sweep timed out for $scenario/$jitterMs", latch.await(30, java.util.concurrent.TimeUnit.SECONDS))
                    assertTrue("Sweep did not complete naturally for $scenario/$jitterMs", completed)
                    val totalMs = SystemClock.elapsedRealtime() - t0
                    val snap = tracer.latestSnapshot.value!!
                    rec("JITTER_SWEEP scenario=$scenario thresholdMs=$jitterMs firstPlayMs=$firstPlayMs totalMs=$totalMs playDurMs=${snap.playbackDurationMs} underruns=${snap.underrunCount}")
                }
            }

            // Set recommended balanced threshold for live cloud + sustained test
            liteRt.startJitterBufferMs = 650

            // 3. Configured Cloud AI Provider Streaming Latency (privacy-preserving harmless greeting)
            runBlocking {
                val activeProvider = llmFactory.getActiveProvider()
                val available = runCatching { activeProvider.isAvailable() }.getOrDefault(false)
                if (!available) {
                    rec("CLOUD_AI provider=${config.activeProvider} available=false status=NOT_CONFIGURED_OR_OFFLINE")
                } else {
                    val sys = AmeIdentityCore.buildIdentityHeader(activeProvider = config.activeProvider, compact = true)
                    val req = LLMRequest(
                        systemPrompt = sys,
                        messages = listOf(
                            ChatMessage(
                                id = "white3-cloud-probe",
                                text = "Say hello warmly to Zarro as Ame in one sentence under 16 words.",
                                sender = ChatMessage.Sender.USER
                            )
                        ),
                        model = config.selectedModelFor(config.activeProvider),
                        responseFormat = ResponseFormat.TEXT,
                        thinkingBudget = config.aiResponseProfile.thinkingBudget,
                        maxTokens = config.aiResponseProfile.maxOutputTokens
                    )
                    for (turn in 1..3) {
                        val segmenter = SpokenClauseSegmenter()
                        var firstTokMs = -1L
                        var firstClauseMs = -1L
                        var firstAudioPlayMs = -1L
                        val tReq = SystemClock.elapsedRealtime()
                        tracer.beginTurn(fromWake = false)
                        tracer.markAiRequestSubmitted()
                        val ttsLatch = java.util.concurrent.CountDownLatch(1)
                        var completed = false
                        val session = liteRt.openSessionForBackend(
                            profile = KokoroVoiceProfile.AME_WHITE,
                            speed = config.ttsSpeechRate,
                            preferGpu = true,
                            onPlaybackStarted = { firstAudioPlayMs = SystemClock.elapsedRealtime() - tReq },
                            onCompleted = { nat ->
                                completed = nat
                                ttsLatch.countDown()
                            }
                        )!!
                        val acc = StringBuilder()
                        val aiRes = runCatching {
                            activeProvider.streamComplete(req).collect { delta ->
                                if (firstTokMs < 0 && delta.isNotBlank()) {
                                    firstTokMs = SystemClock.elapsedRealtime() - tReq
                                    tracer.markFirstAiToken()
                                }
                                acc.append(delta)
                                val clauses = segmenter.appendDelta(delta)
                                for (c in clauses) {
                                    if (firstClauseMs < 0) {
                                        firstClauseMs = SystemClock.elapsedRealtime() - tReq
                                        tracer.markFirstSpeakableClause()
                                    }
                                    session.enqueueClause(c)
                                }
                            }
                            for (c in segmenter.flush()) {
                                if (firstClauseMs < 0) {
                                    firstClauseMs = SystemClock.elapsedRealtime() - tReq
                                    tracer.markFirstSpeakableClause()
                                }
                                session.enqueueClause(c)
                            }
                        }
                        val totalAiMs = SystemClock.elapsedRealtime() - tReq
                        session.finish()
                        ttsLatch.await(30, java.util.concurrent.TimeUnit.SECONDS)
                        val totalE2eMs = SystemClock.elapsedRealtime() - tReq
                        val snap = tracer.latestSnapshot.value
                        if (aiRes.isSuccess) {
                            rec("CLOUD_AI turn=$turn provider=${config.activeProvider} model=${req.model} profile=${config.aiResponseProfile} ttftMs=$firstTokMs firstClauseMs=$firstClauseMs totalAiMs=$totalAiMs firstAudioPlayMs=$firstAudioPlayMs totalE2eMs=$totalE2eMs underruns=${snap?.underrunCount} chars=${acc.length} ok=$completed")
                        } else {
                            rec("CLOUD_AI turn=$turn provider=${config.activeProvider} ERROR=${aiRes.exceptionOrNull()?.message}")
                        }
                    }
                }
            }

            // 4. Sustained GPU Thermal, Memory, and Battery Endurance (12 consecutive multi-clause turns)
            val sustainedTexts = listOf(
                "Good morning Zarro. Your morning brief is calm, clear, and ready.",
                "I checked your reminders and noticed only two quick tasks before lunch.",
                "Everything sounds balanced today. Would you like me to read the highlights first?",
                "Sure thing Zarro. I will keep updates brief and smooth while you work.",
                "Zenro is standing by on the network whenever you want to review code.",
                "Battery and thermal headroom look steady right now on your Galaxy S24."
            )
            rec("SUSTAINED_START ${telemetry(context)}")
            for (i in 1..12) {
                val txt = sustainedTexts[(i - 1) % sustainedTexts.size]
                val latch = java.util.concurrent.CountDownLatch(1)
                var playStartMs = -1L
                val t0 = SystemClock.elapsedRealtime()
                val s = liteRt.openSessionForBackend(
                    profile = KokoroVoiceProfile.AME_WHITE,
                    speed = config.ttsSpeechRate,
                    preferGpu = true,
                    onPlaybackStarted = { playStartMs = SystemClock.elapsedRealtime() - t0 },
                    onCompleted = { latch.countDown() }
                )!!
                SherpaKokoroTtsEngine.splitIntoSpokenSentences(txt).forEach(s::enqueueClause)
                s.finish()
                assertTrue("Sustained turn $i timed out", latch.await(25, java.util.concurrent.TimeUnit.SECONDS))
                val totalMs = SystemClock.elapsedRealtime() - t0
                val snap = tracer.latestSnapshot.value
                rec("SUSTAINED turn=$i firstPlayMs=$playStartMs totalMs=$totalMs underruns=${snap?.underrunCount} ${telemetry(context)}")
            }
            rec("SUSTAINED_END ${telemetry(context)}")

            File(reportDir, "white3_polish_bench.txt").writeText(sb.toString())
        } finally {
            liteRt.unload()
        }
    }
}
