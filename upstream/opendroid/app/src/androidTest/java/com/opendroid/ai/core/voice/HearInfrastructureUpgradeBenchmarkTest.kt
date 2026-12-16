package com.opendroid.ai.core.voice

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs

/**
 * Hardware benchmark suite for Operation WHITE II x HEAR infrastructure upgrades on Galaxy S24:
 * measures GTCRN neural denoiser, TEN VAD, Kroko streaming Zipformer, Whisper Small INT8,
 * Meta Omnilingual 300M CTC INT8, Kokoro-en-v0_19, KittenTTS v0.8 INT8, and VITS Piper Kristin INT8.
 */
@RunWith(AndroidJUnit4::class)
class HearInfrastructureUpgradeBenchmarkTest {

    @Test
    fun benchmarkSpeechEnhancementAndTenVadOnS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val benchRoot = File(context.getExternalFilesDir(null), "hear_bench/se")
        val gtcrnFile = File(benchRoot, "gtcrn_simple.onnx")
        val tenVadFile = File(benchRoot, "ten-vad.int8.onnx")
        val noisyWavFile = File(benchRoot, "speech_with_noise.wav")
        assertTrue("Expected staged gtcrn_simple.onnx at ${gtcrnFile.absolutePath}", gtcrnFile.exists())
        assertTrue("Expected staged ten-vad.int8.onnx", tenVadFile.exists())

        val noisyPcm = readWav16k(noisyWavFile.readBytes())
        val durMs = (noisyPcm.size * 1000L) / 16000L

        // 1. OnlineSpeechDenoiser (GTCRN) frame-by-frame latency benchmark
        val tInit0 = SystemClock.elapsedRealtimeNanos()
        val denoiser = OnlineSpeechDenoiser(
            assetManager = null,
            config = OnlineSpeechDenoiserConfig(
                model = OfflineSpeechDenoiserModelConfig(
                    gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model = gtcrnFile.absolutePath),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
            )
        )
        val initMs = (SystemClock.elapsedRealtimeNanos() - tInit0) / 1_000_000L
        val shift = denoiser.frameShiftInSamples.coerceAtLeast(256)
        val denoisedParts = mutableListOf<FloatArray>()
        var offset = 0
        val tRun0 = SystemClock.elapsedRealtimeNanos()
        while (offset < noisyPcm.size) {
            val end = minOf(offset + shift, noisyPcm.size)
            val chunk = noisyPcm.copyOfRange(offset, end)
            val out = denoiser.run(chunk, denoiser.sampleRate)
            if (out.samples.isNotEmpty()) denoisedParts += out.samples
            offset = end
        }
        val flushed = denoiser.flush()
        if (flushed.samples.isNotEmpty()) denoisedParts += flushed.samples
        val denoiseMs = (SystemClock.elapsedRealtimeNanos() - tRun0) / 1_000_000L
        val denoiseRtf = denoiseMs.toFloat() / durMs.coerceAtLeast(1L).toFloat()
        denoiser.release()

        // 2. Compare Whisper Base INT8 transcript on raw noisy audio vs GTCRN denoised audio
        val totalClean = denoisedParts.sumOf { it.size }
        val cleanPcm = FloatArray(totalClean)
        var pos = 0
        for (p in denoisedParts) {
            System.arraycopy(p, 0, cleanPcm, pos, p.size)
            pos += p.size
        }
        val speechMgr = SpeechModelManager(context)
        val decoder = SherpaWhisperDecoder(speechMgr)
        assertTrue(decoder.ensureLoaded(SpeechModelId.WHISPER_BASE_INT8, "en", 4).isSuccess)
        val rawRes = decoder.decode(noisyPcm, "en").getOrThrow()
        val cleanRes = decoder.decode(cleanPcm, "en").getOrThrow()
        decoder.unload()

        // 3. TenVad benchmark on S24
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val enPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes()) + FloatArray((16000 * 0.65f).toInt())
        val tTen0 = SystemClock.elapsedRealtimeNanos()
        val tenVad = Vad(
            assetManager = null,
            config = VadModelConfig(
                tenVadModelConfig = TenVadModelConfig(
                    model = tenVadFile.absolutePath,
                    threshold = 0.45f,
                    minSilenceDuration = 0.50f,
                    minSpeechDuration = 0.16f,
                    windowSize = 256,
                    maxSpeechDuration = 25.0f
                ),
                sampleRate = 16000,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
        )
        val tenInitMs = (SystemClock.elapsedRealtimeNanos() - tTen0) / 1_000_000L
        var offTen = 0
        val tTenProc0 = SystemClock.elapsedRealtimeNanos()
        while (offTen + 256 <= enPcm.size) {
            tenVad.acceptWaveform(enPcm.copyOfRange(offTen, offTen + 256))
            offTen += 256
        }
        val tenEmittedBeforeFlush = tenVad.empty().not()
        val tenProcMs = (SystemClock.elapsedRealtimeNanos() - tTenProc0) / 1_000_000L
        tenVad.release()

        Log.i(
            TAG,
            String.format(
                Locale.US,
                "SE_TENVAD_S24 gtcrnInitMs=%d gtcrnRunMs=%d audioDurMs=%d gtcrnRtf=%.4f shift=%d " +
                    "rawAsr=[%s] cleanAsr=[%s] tenVadInitMs=%d tenVadProcMs=%d tenEmitted=%b",
                initMs, denoiseMs, durMs, denoiseRtf, shift,
                rawRes.text, cleanRes.text, tenInitMs, tenProcMs, tenEmittedBeforeFlush
            )
        )
    }

    @Test
    fun benchmarkFasterNeuralTtsContendersOnS24() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ttsRoot = File(context.getExternalFilesDir(null), "hear_bench/tts")
        val usLexicon = File(VoiceModelManager(context).modelDirectory(), "lexicon-us-en.txt")
        val gbLexicon = File(VoiceModelManager(context).modelDirectory(), "lexicon-gb-en.txt")
        val kokoroLexicon = listOf(usLexicon, gbLexicon).filter { it.exists() }.joinToString(",") { it.absolutePath }
        val medPrompt = "Hi Zarro, I'm Ame. My voice runs softly and calmly right here on your phone."
        val shortPrompt = "Got it, Zarro. I am ready whenever you are."

        // 1. KittenTTS Nano v0.8 INT8 (~29.8 MB, Apache-2.0) with Kokoro US/GB lexicon
        val kittenDir = File(ttsRoot, "kitten-nano-en-v0_8-int8")
        if (kittenDir.exists() && usLexicon.exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val kitten = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kitten = OfflineTtsKittenModelConfig(
                            model = File(kittenDir, "model.int8.onnx").absolutePath,
                            voices = File(kittenDir, "voices.bin").absolutePath,
                            tokens = File(kittenDir, "tokens.txt").absolutePath,
                            dataDir = "",
                            lengthScale = 1.0f,
                            lexicon = kokoroLexicon
                        ),
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    ),
                    maxNumSentences = 1,
                    silenceScale = 0.08f
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val sr = kitten.sampleRate()
            // Test expr-voice-2-f (sid=1) and expr-voice-4-f (sid=5)
            for (sid in listOf(1, 3, 5, 7)) {
                val rShort = measureTts(kitten, shortPrompt, sid, 0.96f, sr)
                val rMed = measureTts(kitten, medPrompt, sid, 0.96f, sr)
                Log.i(
                    TAG,
                    String.format(
                        Locale.US,
                        "TTS_BENCH model=kitten-v0_8-int8 sid=%d loadMs=%d sr=%d " +
                            "short[tot=%dms,dur=%dms,rtf=%.3f,peak=%.3f] " +
                            "med[1st=%dms,tot=%dms,dur=%dms,rtf=%.3f,peak=%.3f] pssKb=%d",
                        sid, loadMs, sr, rShort.totalMs, rShort.audioMs, rShort.rtf, rShort.peak,
                        rMed.firstMs, rMed.totalMs, rMed.audioMs, rMed.rtf, rMed.peak, Debug.getPss()
                    )
                )
            }
            kitten.release()
        }

        // 2. Kokoro EN v0.19 INT8 (af_heart = sid 0 in v0.19!) with US/GB lexicon
        val kokoroEnDir = File(ttsRoot, "kokoro-int8-en-v0_19")
        if (kokoroEnDir.exists() && usLexicon.exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val kEn = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = File(kokoroEnDir, "model.int8.onnx").absolutePath,
                            voices = File(kokoroEnDir, "voices.bin").absolutePath,
                            tokens = File(kokoroEnDir, "tokens.txt").absolutePath,
                            dataDir = "",
                            lexicon = kokoroLexicon,
                            lang = "en"
                        ),
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    ),
                    maxNumSentences = 1,
                    silenceScale = 0.08f
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val sr = kEn.sampleRate()
            val rShort = measureTts(kEn, shortPrompt, 3, 0.96f, sr)
            val rMed = measureTts(kEn, medPrompt, 3, 0.96f, sr)
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "TTS_BENCH model=kokoro-en-v0_19 loadMs=%d sr=%d numSpk=%d " +
                        "short[tot=%dms,dur=%dms,rtf=%.3f,peak=%.3f] med[1st=%dms,tot=%dms,dur=%dms,rtf=%.3f,peak=%.3f] pssKb=%d",
                    loadMs, sr, kEn.numSpeakers(), rShort.totalMs, rShort.audioMs, rShort.rtf, rShort.peak,
                    rMed.firstMs, rMed.totalMs, rMed.audioMs, rMed.rtf, rMed.peak, Debug.getPss()
                )
            )
            kEn.release()
        }
    }

    @Test
    fun benchmarkAsrContendersStreamingSmallAndOmnilingualOnS24() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val asrRoot = File(context.getExternalFilesDir(null), "hear_bench/asr")

        val cases = listOf(
            "asr_eval/en_02.wav" to "en",
            "asr_eval/ta_01.wav" to "ta",
            "asr_eval/hi_01.wav" to "hi",
            "asr_eval/tl_01.wav" to "tl",
            "asr_eval/mix_en_hi.wav" to ""
        )
        val pcms = cases.associate { (path, _) -> path to readWav16k(testAssets.open(path).readBytes()) }

        // 1. Real-time streaming Zipformer (Kroko) on English
        val krokoDir = File(asrRoot, "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06")
        if (krokoDir.exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val onlineRec = OnlineRecognizer(
                assetManager = null,
                config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0.0f),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = File(krokoDir, "encoder.onnx").absolutePath,
                            decoder = File(krokoDir, "decoder.onnx").absolutePath,
                            joiner = File(krokoDir, "joiner.onnx").absolutePath
                        ),
                        tokens = File(krokoDir, "tokens.txt").absolutePath,
                        numThreads = 4,
                        debug = false,
                        provider = "cpu",
                        modelType = "zipformer2"
                    ),
                    enableEndpoint = true,
                    decodingMethod = "greedy_search"
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val enPcm = pcms.getValue("asr_eval/en_02.wav") + FloatArray(8000)
            val stream = onlineRec.createStream()
            val chunkSize = 1600 // 100 ms chunks
            var firstWordMs = -1L
            val tRun0 = SystemClock.elapsedRealtimeNanos()
            var offset = 0
            while (offset < enPcm.size) {
                val end = minOf(offset + chunkSize, enPcm.size)
                stream.acceptWaveform(enPcm.copyOfRange(offset, end), 16000)
                while (onlineRec.isReady(stream)) onlineRec.decode(stream)
                if (firstWordMs < 0L && onlineRec.getResult(stream).text.isNotBlank()) {
                    firstWordMs = (SystemClock.elapsedRealtimeNanos() - tRun0) / 1_000_000L
                }
                offset = end
            }
            stream.inputFinished()
            while (onlineRec.isReady(stream)) onlineRec.decode(stream)
            val finalText = onlineRec.getResult(stream).text.trim()
            val totMs = (SystemClock.elapsedRealtimeNanos() - tRun0) / 1_000_000L
            stream.release()
            onlineRec.release()
            Log.i(TAG, "STREAM_ASR_S24 model=kroko-zipformer loadMs=$loadMs firstTokMs=$firstWordMs totMs=$totMs pssKb=${Debug.getPss()} text=[$finalText]")
        }

        // 2. Whisper Small INT8 (~358 MB, MIT) AUTO + Explicit pins
        val smallDir = File(asrRoot, "whisper-small-int8")
        if (File(smallDir, "small-encoder.int8.onnx").exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val recAuto = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0.0f),
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = File(smallDir, "small-encoder.int8.onnx").absolutePath,
                            decoder = File(smallDir, "small-decoder.int8.onnx").absolutePath,
                            language = "",
                            task = "transcribe",
                            tailPaddings = 1200
                        ),
                        tokens = File(smallDir, "small-tokens.txt").absolutePath,
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    ),
                    decodingMethod = "greedy_search"
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val autoResults = cases.joinToString(" | ") { (path, _) ->
                val pcm = pad160Ms(pcms.getValue(path))
                val t0 = SystemClock.elapsedRealtimeNanos()
                val s = recAuto.createStream()
                s.setOption("max_tokens_per_second", "32")
                s.setOption("max_context_tokens", "256")
                s.acceptWaveform(pcm, 16000)
                recAuto.decode(s)
                val res = recAuto.getResult(s)
                s.release()
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                "$path[auto,det=${res.lang},infMs=$ms]=${res.text.trim()}"
            }
            Log.i(TAG, "ASR_UPGRADE model=whisper-small-int8 mode=AUTO loadMs=$loadMs pssKb=${Debug.getPss()} :: $autoResults")
            recAuto.release()

            val pinnedOut = mutableListOf<String>()
            for ((path, hint) in cases) {
                if (hint.isEmpty()) continue
                val recPin = OfflineRecognizer(
                    assetManager = null,
                    config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0.0f),
                        modelConfig = OfflineModelConfig(
                            whisper = OfflineWhisperModelConfig(
                                encoder = File(smallDir, "small-encoder.int8.onnx").absolutePath,
                                decoder = File(smallDir, "small-decoder.int8.onnx").absolutePath,
                                language = hint,
                                task = "transcribe",
                                tailPaddings = 1200
                            ),
                            tokens = File(smallDir, "small-tokens.txt").absolutePath,
                            numThreads = 4,
                            debug = false,
                            provider = "cpu"
                        ),
                        decodingMethod = "greedy_search"
                    )
                )
                val pcm = pad160Ms(pcms.getValue(path))
                val t0 = SystemClock.elapsedRealtimeNanos()
                val s = recPin.createStream()
                s.setOption("max_tokens_per_second", "32")
                s.setOption("max_context_tokens", "256")
                s.acceptWaveform(pcm, 16000)
                recPin.decode(s)
                val res = recPin.getResult(s)
                s.release()
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                pinnedOut += "$path[pin=$hint,infMs=$ms]=${res.text.trim()}"
                recPin.release()
            }
            Log.i(TAG, "ASR_UPGRADE model=whisper-small-int8 mode=PINNED :: ${pinnedOut.joinToString(" | ")}")
        }

        // 3. Meta Omnilingual ASR 300M CTC INT8 (~348 MB, Apache-2.0)
        val omniDir = File(asrRoot, "omnilingual-300m-int8")
        if (File(omniDir, "model.int8.onnx").exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val omniRec = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0.0f),
                    modelConfig = OfflineModelConfig(
                        omnilingual = OfflineOmnilingualAsrCtcModelConfig(
                            model = File(omniDir, "model.int8.onnx").absolutePath
                        ),
                        tokens = File(omniDir, "tokens.txt").absolutePath,
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    )
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val omniOut = cases.joinToString(" | ") { (path, _) ->
                val pcm = pad160Ms(pcms.getValue(path))
                val t0 = SystemClock.elapsedRealtimeNanos()
                val s = omniRec.createStream()
                s.acceptWaveform(pcm, 16000)
                omniRec.decode(s)
                val res = omniRec.getResult(s)
                s.release()
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                "$path[infMs=$ms]=${res.text.trim()}"
            }
            Log.i(TAG, "ASR_UPGRADE model=omnilingual-300m-ctc-int8 loadMs=$loadMs pssKb=${Debug.getPss()} :: $omniOut")
            omniRec.release()
        }
    }

    @Test
    fun benchmarkApacheZipformerAndCustomLexiconOnS24() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val asrRoot = File(context.getExternalFilesDir(null), "hear_bench/asr")

        // 1. Apache-2.0 Streaming Zipformer (csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26)
        val zipDir = File(asrRoot, "zipformer-en-streaming")
        if (zipDir.exists()) {
            val tLoad = SystemClock.elapsedRealtimeNanos()
            val rec = OnlineRecognizer(
                assetManager = null,
                config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0.0f),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = File(zipDir, "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx").absolutePath,
                            decoder = File(zipDir, "decoder-epoch-99-avg-1-chunk-16-left-128.onnx").absolutePath,
                            joiner = File(zipDir, "joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx").absolutePath
                        ),
                        tokens = File(zipDir, "tokens.txt").absolutePath,
                        numThreads = 4,
                        debug = false,
                        provider = "cpu",
                        modelType = "zipformer2"
                    ),
                    enableEndpoint = true,
                    decodingMethod = "greedy_search"
                )
            )
            val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad) / 1_000_000L
            val enPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes()) + FloatArray(8000)
            val stream = rec.createStream()
            val chunkSize = 1600 // 100 ms chunks
            var firstWordMs = -1L
            val tRun0 = SystemClock.elapsedRealtimeNanos()
            var offset = 0
            while (offset < enPcm.size) {
                val end = minOf(offset + chunkSize, enPcm.size)
                stream.acceptWaveform(enPcm.copyOfRange(offset, end), 16000)
                while (rec.isReady(stream)) rec.decode(stream)
                if (firstWordMs < 0L && rec.getResult(stream).text.isNotBlank()) {
                    firstWordMs = (SystemClock.elapsedRealtimeNanos() - tRun0) / 1_000_000L
                }
                offset = end
            }
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            val finalText = stream.let { rec.getResult(it).text.trim() }
            val totMs = (SystemClock.elapsedRealtimeNanos() - tRun0) / 1_000_000L
            stream.release()
            rec.release()
            assertTrue("Zipformer text should be non-empty", finalText.isNotBlank())
            Log.i(TAG, "STREAM_ASR_S24 model=zipformer-en-2023-06-26-int8 loadMs=$loadMs firstTokMs=$firstWordMs totMs=$totMs pssKb=${Debug.getPss()} text=[$finalText]")
        }

        // 2. Verify custom lexicon (Ame, Zarro, Zenro) with KittenTTS v0.8 INT8 & Kokoro
        val customLexFile = File(context.cacheDir, "lexicon-ame-custom.txt")
        context.assets.open("tts/lexicon-ame-custom.txt").use { input ->
            customLexFile.outputStream().use { output -> input.copyTo(output) }
        }
        val kokoroDir = VoiceModelManager(context).modelDirectory()
        val usLex = File(kokoroDir, "lexicon-us-en.txt")
        val gbLex = File(kokoroDir, "lexicon-gb-en.txt")
        val combinedLex = listOf(customLexFile, usLex, gbLex).filter { it.exists() }.joinToString(",") { it.absolutePath }
        val customPrompt = "Hi Zarro, I am Ame. Zenro asked if OpenDroid and Sherpa are ready."

        val kittenDir = File(context.getExternalFilesDir(null), "hear_bench/tts/kitten-nano-en-v0_8-int8")
        if (kittenDir.exists() && usLex.exists()) {
            val kitten = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kitten = OfflineTtsKittenModelConfig(
                            model = File(kittenDir, "model.int8.onnx").absolutePath,
                            voices = File(kittenDir, "voices.bin").absolutePath,
                            tokens = File(kittenDir, "tokens.txt").absolutePath,
                            dataDir = "",
                            lengthScale = 1.0f,
                            lexicon = combinedLex
                        ),
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    ),
                    maxNumSentences = 1,
                    silenceScale = 0.08f
                )
            )
            val sr = kitten.sampleRate()
            val r5 = measureTts(kitten, customPrompt, 5, 0.96f, sr)
            val r7 = measureTts(kitten, customPrompt, 7, 0.96f, sr)
            kitten.release()
            assertTrue(r5.audioMs > 1000L && r7.audioMs > 1000L)
            Log.i(TAG, String.format(Locale.US, "CUSTOM_LEX_KITTEN sid=5[tot=%dms,dur=%dms,rtf=%.3f] sid=7[tot=%dms,dur=%dms,rtf=%.3f]", r5.totalMs, r5.audioMs, r5.rtf, r7.totalMs, r7.audioMs, r7.rtf))
        }

        if (kokoroDir.exists() && usLex.exists()) {
            val kokoro = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = File(kokoroDir, "model.int8.onnx").absolutePath,
                            voices = File(kokoroDir, "voices.bin").absolutePath,
                            tokens = File(kokoroDir, "tokens.txt").absolutePath,
                            dataDir = "",
                            lexicon = combinedLex,
                            lang = "en"
                        ),
                        numThreads = 4,
                        debug = false,
                        provider = "cpu"
                    ),
                    maxNumSentences = 1,
                    silenceScale = 0.08f
                )
            )
            val sr = kokoro.sampleRate()
            val rk = measureTts(kokoro, customPrompt, 3, 0.96f, sr)
            kokoro.release()
            assertTrue(rk.audioMs > 1000L)
            Log.i(TAG, String.format(Locale.US, "CUSTOM_LEX_KOKORO sid=3[tot=%dms,dur=%dms,rtf=%.3f]", rk.totalMs, rk.audioMs, rk.rtf))
        }
    }

    @Test
    fun verifyProductionUpgradedOfflineVoiceStackOnS24() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testAssets = instrumentation.context.assets

        // 1. Validate bundled GTCRN asset SHA-256 and process noisy audio via production SherpaOnlineSpeechDenoiser
        assertTrue(SpeechModelManager.validateBundledDenoiserAsset(context.assets) == VadIntegrityResult.Valid)
        val denoiser = SherpaOnlineSpeechDenoiser(context)
        assertTrue("GTCRN prepare failed", denoiser.prepare().isSuccess)
        val enPcm = readWav16k(testAssets.open("asr_eval/en_02.wav").readBytes())
        val denoisedEn = denoiser.processFrame(enPcm) + denoiser.flush()
        denoiser.release()
        assertTrue("Expected non-empty denoised PCM", denoisedEn.size >= enPcm.size / 2)

        // 2. Validate production SherpaStreamingZipformerEngine via SpeechModelManager
        val speechMgr = SpeechModelManager(context)
        speechMgr.refreshAvailability()
        if (speechMgr.validateInstalledModel(SpeechModelId.ZIPFORMER_STREAMING_EN) is SpeechModelAvailability.Installed) {
            val zipEngine = SherpaStreamingZipformerEngine(speechMgr)
            assertTrue("Zipformer ensureLoaded failed", zipEngine.ensureLoaded(2).isSuccess)
            assertTrue(zipEngine.startStream())
            var off = 0
            var sawPartial = false
            while (off < enPcm.size) {
                val end = minOf(off + 1600, enPcm.size)
                val p = zipEngine.acceptAudio(enPcm.copyOfRange(off, end))
                if (!p.isNullOrBlank()) sawPartial = true
                off = end
            }
            val zipFinal = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                zipEngine.finishStream(), listOf("Ame", "Zarro")
            )
            zipEngine.unload()
            assertTrue("Expected live Zipformer partial transcript", sawPartial)
            assertTrue("Expected Zipformer final transcript to include calendar", zipFinal.contains("calendar", ignoreCase = true))
            Log.i(TAG, "PROD_ZIPFORMER_S24 text=[$zipFinal]")
        }

        // 3. Validate production SherpaWhisperDecoder with Omnilingual 300M CTC (if staged in files/speech_models/)
        if (speechMgr.validateInstalledModel(SpeechModelId.OMNILINGUAL_300M_INT8) is SpeechModelAvailability.Installed) {
            val decoder = SherpaWhisperDecoder(speechMgr)
            assertTrue(decoder.ensureLoaded(SpeechModelId.OMNILINGUAL_300M_INT8, "", 4).isSuccess)
            val hiPcm = readWav16k(testAssets.open("asr_eval/hi_01.wav").readBytes())
            val hiRes = decoder.decode(hiPcm, "hi").getOrThrow()
            decoder.unload()
            assertTrue("Expected Devanagari Hindi script in Omnilingual result: ${hiRes.text}", hiRes.text.any { it in '\u0900'..'\u097F' })
            Log.i(TAG, "PROD_OMNI_HI_S24 infMs=${hiRes.inferenceMs} text=[${hiRes.text}]")
        }

        // 4. Validate production SherpaKokoroTtsEngine with BOTH Kokoro Ame White AND KittenTTS v0.8 Spark
        val voiceMgr = VoiceModelManager(context)
        voiceMgr.refreshAvailability()
        val ttsEngine = SherpaKokoroTtsEngine(voiceMgr)
        if (ttsEngine.isArchitectureAvailable(TtsModelArchitecture.KITTEN_V0_8)) {
            val kRes = ttsEngine.synthesizePcm(
                text = "Hi Zarro, I am Ame. Fast neural synthesis is active.",
                speakerId = KokoroVoiceProfile.AME_KITTEN_SPARK.speakerId,
                speed = 0.96f,
                architecture = TtsModelArchitecture.KITTEN_V0_8
            ).getOrThrow()
            assertTrue("Kitten audio should exceed 1s", kRes.audioDurationMs > 1000L)
            assertTrue("Kitten RTF should be faster than real-time", kRes.realTimeFactor < 1.0f)
            Log.i(TAG, String.format(Locale.US, "PROD_KITTEN_S24 loadMs=%d synthMs=%d durMs=%d rtf=%.3f", kRes.loadMs, kRes.synthesisMs, kRes.audioDurationMs, kRes.realTimeFactor))
        }
        if (ttsEngine.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)) {
            val kwRes = ttsEngine.synthesizePcm(
                text = "Hi Zarro, I am Ame.",
                speakerId = KokoroVoiceProfile.AME_WHITE.speakerId,
                speed = 0.96f,
                architecture = TtsModelArchitecture.KOKORO_82M
            ).getOrThrow()
            assertTrue("Kokoro audio should exceed 1s", kwRes.audioDurationMs > 1000L)
            Log.i(TAG, String.format(Locale.US, "PROD_KOKORO_S24 loadMs=%d synthMs=%d durMs=%d rtf=%.3f", kwRes.loadMs, kwRes.synthesisMs, kwRes.audioDurationMs, kwRes.realTimeFactor))
        }
        ttsEngine.unload()
    }

    private data class TtsStat(val firstMs: Long, val totalMs: Long, val audioMs: Long, val rtf: Float, val peak: Float)

    private fun measureTts(tts: OfflineTts, text: String, sid: Int, speed: Float, sr: Int): TtsStat {
        val t0 = SystemClock.elapsedRealtimeNanos()
        var firstNs = -1L
        var peak = 0f
        val gen = tts.generateWithConfigAndCallback(text, GenerationConfig(silenceScale = 0.08f, speed = speed, sid = sid)) { chunk ->
            if (firstNs < 0L) firstNs = SystemClock.elapsedRealtimeNanos()
            for (v in chunk) {
                val a = abs(v)
                if (a > peak) peak = a
            }
            1
        }
        val tEnd = SystemClock.elapsedRealtimeNanos()
        val totalMs = ((tEnd - t0) / 1_000_000L).coerceAtLeast(1L)
        val firstMs = if (firstNs > 0L) (firstNs - t0) / 1_000_000L else totalMs
        val audioMs = (gen.samples.size * 1000L / sr.coerceAtLeast(1)).coerceAtLeast(1L)
        return TtsStat(firstMs, totalMs, audioMs, totalMs.toFloat() / audioMs.toFloat(), peak)
    }

    private fun pad160Ms(raw: FloatArray): FloatArray {
        val margin = 2560
        val out = FloatArray(raw.size + margin * 2)
        System.arraycopy(raw, 0, out, margin, raw.size)
        return out
    }

    private fun readWav16k(bytes: ByteArray): FloatArray {
        val headerSize = 44
        if (bytes.size <= headerSize) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize).order(ByteOrder.LITTLE_ENDIAN)
        val count = (bytes.size - headerSize) / 2
        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = bb.short / 32768.0f
        }
        return out
    }

    private companion object {
        const val TAG = "HEAR_UPGRADE_BENCH"
    }
}
