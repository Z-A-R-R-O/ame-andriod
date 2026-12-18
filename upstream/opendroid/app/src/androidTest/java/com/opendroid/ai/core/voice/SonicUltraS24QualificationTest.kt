package com.opendroid.ai.core.voice

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SonicUltraS24QualificationTest {

    companion object {
        private const val TAG = "SONIC_S24_BENCH"
    }

    @Test
    fun benchmarkWhisperTurboQ5VsExistingModelsOnS24() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val modelManager = entry.speechModelManager()
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pwr = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

        fun samplePssMb(): Double =
            (am.getProcessMemoryInfo(intArrayOf(Process.myPid()))?.firstOrNull()?.totalPss ?: 0) / 1024.0

        val enPcm = loadWav16kFloats(testCtx, "asr_eval/en_02.wav")
        val taPcm = loadWav16kFloats(testCtx, "asr_eval/ta_01.wav")
        val mixPcm = loadWav16kFloats(testCtx, "asr_eval/mix_en_hi.wav")
        val tlPcm = loadWav16kFloats(testCtx, "asr_eval/tl_01.wav")
        val enWakePcm = loadWav16kFloats(testCtx, "wake_eval/v1_pos_hey_ah_meh.wav")

        val report = StringBuilder()
        report.appendLine("SONIC_S24_ASR_BENCHMARK_START")
        val thermalBefore = pwr.currentThermalStatus
        val battBefore = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        report.appendLine("thermalBefore=$thermalBefore battPct=$battBefore pssBaseMb=${"%.2f".format(Locale.US, samplePssMb())}")
        assertTrue(
            "Device thermally constrained ($thermalBefore) or battery too low ($battBefore%) before benchmark",
            thermalBefore < PowerManager.THERMAL_STATUS_SEVERE && battBefore >= 10
        )
        report.appendLine("durationsMs en=${enPcm.size * 1000L / 16000L} ta=${taPcm.size * 1000L / 16000L} mix=${mixPcm.size * 1000L / 16000L} tl=${tlPcm.size * 1000L / 16000L} wake=${enWakePcm.size * 1000L / 16000L}")

        val installed = SpeechModelId.entries.filter {
            modelManager.validateInstalledModel(it) is SpeechModelAvailability.Installed
        }
        report.appendLine("installedModels=${installed.joinToString { it.id }}")

        // 1. Benchmark Whisper.cpp GGML models (CPU NEON vs Vulkan GPU if staged)
        for (ggmlId in listOf(SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5, SpeechModelId.WHISPER_SMALL_Q5_1)) {
            if (ggmlId !in installed) continue
            for (useGpu in listOf(false, true)) {
                val cpp = WhisperCppDecoder(modelManager, preferGpu = useGpu, flashAttn = true, idleUnloadMs = 0L)
                val loadRes = cpp.ensureLoaded(ggmlId, "", numThreads = 4)
                if (loadRes.isSuccess) {
                    val pssLoaded = samplePssMb()
                    // First pass captures cold decode + shader/graph warmup; second pass captures warm EN latency.
                    val rEnCold = cpp.decode(enPcm, "en").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=en_cold ms=${it.inferenceMs} backend='${cpp.activeBackendDetail}' text='${it.text}'")
                    }
                    val rEn = cpp.decode(enPcm, "en").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=en_warm ms=${it.inferenceMs} backend='${cpp.activeBackendDetail}' text='${it.text}'")
                    }
                    val rTa = cpp.decode(taPcm, "ta").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=ta ms=${it.inferenceMs} text='${it.text}'")
                    }
                    val rMix = cpp.decode(mixPcm, "").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=mix ms=${it.inferenceMs} text='${it.text}'")
                    }
                    val rTl = cpp.decode(tlPcm, "").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=tl ms=${it.inferenceMs} text='${it.text}'")
                    }
                    val rWake = cpp.decode(enWakePcm, "en", "Hey Ameila, open WhatsApp.").getOrNull()?.also {
                        Log.i(TAG, "GGML_CLIP id=${ggmlId.id} gpu=$useGpu clip=wake ms=${it.inferenceMs} text='${it.text}'")
                    }
                    val rtfEnCold = if (rEnCold != null && rEnCold.audioDurationMs > 0) rEnCold.inferenceMs.toDouble() / rEnCold.audioDurationMs else -1.0
                    val rtfEn = if (rEn != null && rEn.audioDurationMs > 0) rEn.inferenceMs.toDouble() / rEn.audioDurationMs else -1.0
                    val rtfTa = if (rTa != null && rTa.audioDurationMs > 0) rTa.inferenceMs.toDouble() / rTa.audioDurationMs else -1.0
                    val line = "MODEL=${ggmlId.id} reqGpu=$useGpu backend='${cpp.activeBackendDetail}' " +
                        "loadMs=${cpp.lastLoadDurationMs} pssMb=${"%.1f".format(Locale.US, pssLoaded)} thermal=${pwr.currentThermalStatus} " +
                        "enColdMs=${rEnCold?.inferenceMs}(rtf=${"%.2f".format(Locale.US, rtfEnCold)}) " +
                        "enWarmMs=${rEn?.inferenceMs}(rtf=${"%.2f".format(Locale.US, rtfEn)}) " +
                        "taMs=${rTa?.inferenceMs}(rtf=${"%.2f".format(Locale.US, rtfTa)}) " +
                        "mixMs=${rMix?.inferenceMs} tlMs=${rTl?.inferenceMs} wakeMs=${rWake?.inferenceMs} " +
                        "en='${rEn?.text}' ta='${rTa?.text}' mix='${rMix?.text}' tl='${rTl?.text}' wake='${rWake?.text}'"
                    report.appendLine(line)
                    Log.i(TAG, line)
                } else {
                    val line = "MODEL=${ggmlId.id} reqGpu=$useGpu LOAD_ERR=${loadRes.exceptionOrNull()?.message}"
                    report.appendLine(line)
                    Log.w(TAG, line)
                }
                cpp.unload()
                System.gc()
            }
        }

        // 2. Benchmark existing Sherpa-ONNX models
        val sherpa = SherpaWhisperDecoder(modelManager, idleUnloadMs = 0L)
        for (id in listOf(SpeechModelId.WHISPER_SMALL_INT8, SpeechModelId.WHISPER_BASE_INT8, SpeechModelId.OMNILINGUAL_300M_INT8)) {
            if (id !in installed) continue
            val loadRes = sherpa.ensureLoaded(id, "", numThreads = 4)
            if (loadRes.isSuccess) {
                val pssLoaded = samplePssMb()
                val enLang = if (id.architecture == SpeechModelArchitecture.OMNILINGUAL_CTC) "" else "en"
                val taLang = if (id.architecture == SpeechModelArchitecture.OMNILINGUAL_CTC) "" else "ta"
                val rEn = sherpa.decode(enPcm, enLang).getOrNull()
                val rTa = sherpa.decode(taPcm, taLang).getOrNull()
                val rMix = sherpa.decode(mixPcm, "").getOrNull()
                val rTl = sherpa.decode(tlPcm, "").getOrNull()
                val rtfEn = if (rEn != null && rEn.audioDurationMs > 0) rEn.inferenceMs.toDouble() / rEn.audioDurationMs else -1.0
                val rtfTa = if (rTa != null && rTa.audioDurationMs > 0) rTa.inferenceMs.toDouble() / rTa.audioDurationMs else -1.0
                val line = "MODEL=${id.id} backend='Sherpa-ONNX INT8' loadMs=${sherpa.lastLoadDurationMs} " +
                    "pssMb=${"%.1f".format(Locale.US, pssLoaded)} thermal=${pwr.currentThermalStatus} " +
                    "enMs=${rEn?.inferenceMs}(rtf=${"%.2f".format(Locale.US, rtfEn)}) " +
                    "taMs=${rTa?.inferenceMs}(rtf=${"%.2f".format(Locale.US, rtfTa)}) " +
                    "mixMs=${rMix?.inferenceMs} tlMs=${rTl?.inferenceMs} " +
                    "en='${rEn?.text}' ta='${rTa?.text}' mix='${rMix?.text}' tl='${rTl?.text}'"
                report.appendLine(line)
                Log.i(TAG, line)
            }
            sherpa.unload()
            System.gc()
        }

        // 3. Benchmark Zipformer Streaming EN
        if (SpeechModelId.ZIPFORMER_STREAMING_EN in installed) {
            val stream = SherpaStreamingZipformerEngine(modelManager, idleUnloadMs = 0L)
            val tLoad = SystemClock.elapsedRealtime()
            val loadRes = stream.ensureLoaded(numThreads = 4)
            val loadMs = SystemClock.elapsedRealtime() - tLoad
            if (loadRes.isSuccess && stream.startStream()) {
                val pssLoaded = samplePssMb()
                val tDec = SystemClock.elapsedRealtime()
                stream.acceptAudio(enPcm)
                val outEn = stream.finishStream()
                val decMs = SystemClock.elapsedRealtime() - tDec
                val durMs = enPcm.size * 1000L / 16000L
                val line = "MODEL=zipformer-en-streaming backend='Sherpa-ONNX Streaming' loadMs=$loadMs " +
                    "pssMb=${"%.1f".format(Locale.US, pssLoaded)} enMs=$decMs(rtf=${"%.2f".format(Locale.US, decMs.toDouble() / durMs)}) en='$outEn'"
                report.appendLine(line)
                Log.i(TAG, line)
            }
            stream.unload()
        }

        val outDir = ctx.getExternalFilesDir("sonic_eval") ?: ctx.filesDir
        outDir.mkdirs()
        File(outDir, "whisper_turbo_s24_bench.txt").writeText(report.toString())
        assertTrue("Expected benchmark output non-empty", report.isNotEmpty())
    }

    private fun loadWav16kFloats(context: Context, assetPath: String): FloatArray {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        var offset = 12
        var dataOffset = 44
        var dataSize = (bytes.size - 44).coerceAtLeast(0)
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                dataOffset = offset + 8
                dataSize = minOf(size, bytes.size - dataOffset).coerceAtLeast(0)
                break
            }
            offset += 8 + size + (size and 1)
        }
        val numSamples = dataSize / 2
        val floats = FloatArray(numSamples)
        val bb = ByteBuffer.wrap(bytes, dataOffset, numSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until numSamples) {
            floats[i] = bb.short / 32768.0f
        }
        return floats
    }
}
