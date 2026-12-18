package com.opendroid.ai.core.voice

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.actions.InstalledAppResolver
import com.opendroid.ai.core.agent.ReflexFastActionRouter
import com.opendroid.ai.core.agent.ReflexRouteDecision
import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraEdgeOverlayService
import com.opendroid.ai.core.aora.EdgeActivityLighting
import com.opendroid.ai.core.aora.LumenDisplayCorners
import com.opendroid.ai.core.aora.LumenRenderer
import com.opendroid.ai.core.personality.EnglishOutputPolicy
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Physical Samsung Galaxy S24 benchmark & live qualification for PROJECT FLOW:
 * - Evaluates installed launcher apps via PackageManager (<queries>) including WhatsApp & Chrome.
 * - Verifies deterministic REFLEX routing ("Hey Ameila, open WhatsApp.", Tanglish, self-correction).
 * - Benchmarks installed offline ASR engines on real WAV fixtures on Exynos 2400.
 */
@RunWith(AndroidJUnit4::class)
class FlowAsrAndWhatsAppS24Test {

    companion object {
        private const val TAG = "FLOW_S24_QUAL"
    }

    @Test
    fun verifyWhatsAppResolutionAndBenchmarkInstalledAsrOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val modelManager = entry.speechModelManager()
        val pm = ctx.packageManager

        val installedApps = InstalledAppResolver.queryInstalledApps(ctx)
        assertTrue("Expected launcher apps visible on S24", installedApps.isNotEmpty())
        val whatsApp = installedApps.firstOrNull { it.packageName == "com.whatsapp" }
        val chrome = installedApps.firstOrNull { it.packageName == "com.android.chrome" }
        Log.i(TAG, "LAUNCHER_APPS=${installedApps.size} whatsapp=${whatsApp?.label} chrome=${chrome?.label}")

        // Verify continuous wake -> command resolution against real S24 installed packages
        val wakeCmdDecision = ReflexFastActionRouter.evaluate(
            rawQuery = "Hey Ameila, open WhatsApp.",
            installedApps = installedApps,
            wakeTriggered = true
        )
        if (whatsApp != null) {
            assertTrue("Expected LaunchApp for WhatsApp on S24", wakeCmdDecision is ReflexRouteDecision.LaunchApp)
            assertEquals("com.whatsapp", (wakeCmdDecision as ReflexRouteDecision.LaunchApp).candidate.packageName)
        }

        val tanglishDecision = ReflexFastActionRouter.evaluate(
            rawQuery = "Open Chrome... illa, WhatsApp open pannu",
            installedApps = installedApps,
            wakeTriggered = false
        )
        if (whatsApp != null) {
            assertTrue(tanglishDecision is ReflexRouteDecision.LaunchApp)
            assertEquals("com.whatsapp", (tanglishDecision as ReflexRouteDecision.LaunchApp).candidate.packageName)
        }

        // Verify physical Galaxy S24 rounded-corner geometry + LumenRenderer offscreen bitmap pass
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val density = ctx.resources.displayMetrics.density
        val bounds = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && wm != null) {
            wm.currentWindowMetrics.bounds
        } else {
            android.graphics.Rect(0, 0, ctx.resources.displayMetrics.widthPixels, ctx.resources.displayMetrics.heightPixels)
        }
        val corners = LumenDisplayCorners.resolveFromWindow(
            context = ctx,
            windowInsets = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) wm?.currentWindowMetrics?.windowInsets else null,
            widthPx = bounds.width().toFloat(),
            heightPx = bounds.height().toFloat(),
            density = density
        )
        Log.i(
            TAG,
            "LUMEN_S24_GEOMETRY w=${bounds.width()} h=${bounds.height()} corners=[${corners.topLeftPx},${corners.topRightPx},${corners.bottomRightPx},${corners.bottomLeftPx}]"
        )
        assertTrue(corners.topLeftPx > 0f && corners.bottomRightPx > 0f)
        val drawer = LumenRenderer.CanvasDrawer()
        val cfg = AoraEdgeConfig()
        val bmp = Bitmap.createBitmap(240, 520, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        for (st in listOf(
            EdgeActivityLighting.WAKE_VERIFIED,
            EdgeActivityLighting.LISTENING,
            EdgeActivityLighting.THINKING,
            EdgeActivityLighting.SPEAKING,
            EdgeActivityLighting.LEARNING,
            EdgeActivityLighting.APPROVAL_REQUIRED,
            EdgeActivityLighting.COMPLETE,
            EdgeActivityLighting.ERROR,
            EdgeActivityLighting.INTERRUPTED
        )) {
            val frame = LumenRenderer.computeFrame(st, 120L, 0.7f, st == EdgeActivityLighting.LISTENING, cfg, false)
            drawer.draw(canvas, 240f, 520f, LumenDisplayCorners(28f, 28f, 28f, 28f), density, cfg, frame)
        }
        bmp.recycle()

        // Collect thermal + battery + memory baseline before ASR sweeps
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pwr = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val thermal = runCatching { pwr?.currentThermalStatus ?: -1 }.getOrDefault(-1)
        val battPct = runCatching { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1 }.getOrDefault(-1)
        Log.i(TAG, "DEVICE_ENV thermal=$thermal battPct=$battPct availRamMb=${memInfo.availMem / (1024 * 1024)}")

        // Benchmark offline ASR models installed on this Galaxy S24
        val installedModels = SpeechModelId.entries.filter {
            modelManager.validateInstalledModel(it) is SpeechModelAvailability.Installed
        }
        Log.i(TAG, "INSTALLED_ASR_MODELS=${installedModels.joinToString { it.id }}")
        assertTrue("Expected at least one installed offline ASR model on S24", installedModels.isNotEmpty())

        val decoder = SherpaWhisperDecoder(modelManager)
        val streamAsr = SherpaStreamingZipformerEngine(modelManager)
        val enPcm = loadWav16kFloats(testCtx, "asr_eval/en_02.wav")
        val taPcm = loadWav16kFloats(testCtx, "asr_eval/ta_01.wav")
        val hiMixPcm = loadWav16kFloats(testCtx, "asr_eval/mix_en_hi.wav")

        if (SpeechModelId.ZIPFORMER_STREAMING_EN in installedModels) {
            val tLoad0 = SystemClock.elapsedRealtime()
            val load = streamAsr.ensureLoaded(numThreads = 4)
            val loadMs = SystemClock.elapsedRealtime() - tLoad0
            if (load.isSuccess && streamAsr.startStream()) {
                val tDec0 = SystemClock.elapsedRealtime()
                streamAsr.acceptAudio(enPcm)
                val outEn = streamAsr.finishStream()
                val decMs = SystemClock.elapsedRealtime() - tDec0
                Log.i(TAG, "BENCH model=zipformer-en-streaming loadMs=$loadMs enDecMs=$decMs text='$outEn'")
            }
            streamAsr.unload()
        }

        for (modelId in listOf(SpeechModelId.WHISPER_BASE_INT8, SpeechModelId.WHISPER_SMALL_INT8, SpeechModelId.OMNILINGUAL_300M_INT8)) {
            if (modelId !in installedModels) continue
            val tLoad0 = SystemClock.elapsedRealtime()
            val loadRes = decoder.ensureLoaded(modelId, languageCode = "", numThreads = 4)
            val loadMs = SystemClock.elapsedRealtime() - tLoad0
            if (loadRes.isSuccess) {
                val enRes = decoder.decode(enPcm, languageCode = "en").getOrNull()
                val taRes = decoder.decode(taPcm, languageCode = "").getOrNull()
                val mixRes = decoder.decode(hiMixPcm, languageCode = "").getOrNull()
                Log.i(
                    TAG,
                    "BENCH model=${modelId.id} loadMs=$loadMs enMs=${enRes?.inferenceMs} taMs=${taRes?.inferenceMs} mixMs=${mixRes?.inferenceMs} enText='${enRes?.text}' taText='${taRes?.text}'"
                )
                assertNotNull(enRes)
                // Enforce English Output Lock on assistant message formatting even after Tamil input
                val lockedReply = EnglishOutputPolicy.enforceAssistantText("Understood your Tamil request, Zarro.")
                assertTrue(EnglishOutputPolicy.isCompliantEnglishResponse(lockedReply))
            }
            decoder.unload()
        }
        assertNotNull(pm)

        // Verify live AoraEdgeOverlayService WindowManager attachment + standby invisibility on S24
        val expCtrl = entry.aoraExperienceController()
        expCtrl.refreshOverlayPermission()
        val expState = expCtrl.experience.value
        if (expState.overlayPermitted && expState.edgeConfig.enabled) {
            ctx.startService(Intent(ctx, AoraEdgeOverlayService::class.java))
            delay(400L)
            val initialAct = expCtrl.experience.value.activity
            Log.i(TAG, "LUMEN_S24_OVERLAY_ARMED overlayPerm=${expState.overlayPermitted} standbyActivity=$initialAct")
            assertTrue(
                "At rest without active session, activity must never be stuck animating ($initialAct)",
                !initialAct.animatesPerimeter
            )
            // Drive real runtime controller -> live S24 WindowManager overlay across WORKING -> COMPLETE -> STANDBY
            expCtrl.upsertTask("lumen_s24_probe", "Qualifying LUMEN")
            delay(250L)
            val workingAct = expCtrl.experience.value.activity
            expCtrl.completeTask("lumen_s24_probe", succeeded = true)
            delay(150L)
            val completeAct = expCtrl.experience.value.activity
            delay(LumenRenderer.COMPLETE_FLASH_DURATION_MS + 250L)
            val settledAct = expCtrl.experience.value.activity
            Log.i(TAG, "LUMEN_S24_SEQUENCE working=$workingAct complete=$completeAct settled=$settledAct")
            assertEquals(EdgeActivityLighting.WORKING, workingAct)
            assertEquals(EdgeActivityLighting.COMPLETE, completeAct)
            assertTrue("Expected perimeter invisible after completion settle ($settledAct)", !settledAct.animatesPerimeter)
        }
    }

    private fun loadWav16kFloats(context: Context, assetPath: String): FloatArray {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                val dataStart = offset + 8
                val sampleCount = minOf(chunkSize, bytes.size - dataStart) / 2
                val out = FloatArray(sampleCount)
                val bb = ByteBuffer.wrap(bytes, dataStart, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    out[i] = bb.short / 32768.0f
                }
                return out
            }
            offset += 8 + chunkSize + (chunkSize and 1)
        }
        return FloatArray(0)
    }
}
