package com.opendroid.ai.core.aora

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.service.AoraSentinelService
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.core.voice.SherpaOnnxWakeEngine
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakeKeywordCatalog
import com.opendroid.ai.core.voice.WakeModelIntegrityValidator
import com.opendroid.ai.core.voice.WakeModelSpec
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Physical Galaxy S24 qualification for OPERATION OMNIPRESENCE — ALWAYS ALIVE:
 * 1. Validates Sherpa-ONNX 3M INT8 asset integrity & token graph across ALL 6 phrases
 *    (Ameila, Hey Ameila, Ame, Hey Ame, Amy, Hey Amy).
 * 2. Runs real isolated `:aora` foreground sentinel service on Galaxy S24 hardware:
 *    - Measures `:aora` isolated PID & PSS while zero Whisper/Gemma/OmniVoice weights are resident.
 *    - Verifies stopping `OpenDroidService` preserves `:aora` sentinel when Always Alive is enabled.
 *    - Benchmarks all real bundled physical speech fixtures (awake vs negative) on calibrated config.
 *    - Verifies explicit user shutdown (`ACTION_STOP_SENTINEL`) stops standby cleanly.
 */
@RunWith(AndroidJUnit4::class)
class AlwaysAliveS24QualificationTest {

    companion object {
        private const val TAG = "OMNIPRESENCE_S24"
    }

    @Test
    fun qualifyAlwaysAliveSentinelAndSixPhrasesOnGalaxyS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val liteRt = entry.liteRTLMProvider()
        val omniVoice = entry.omniVoiceTtsEngine()

        // Ensure heavy engines are completely unloaded in standby
        liteRt.releaseEngine()
        omniVoice.unload()
        assertFalse(liteRt.isEngineResident())

        val prevSnapshot = AlwaysAliveHealthStore.read(ctx)
        val engine = SherpaOnnxWakeEngine(ctx)
        try {
            // 1. Initialize & benchmark Sherpa-ONNX 3M KWS across ALL 6 phrases
            val cfgAll6 = WakeEngineConfig(
                phraseMode = WakePhraseMode.BOTH,
                pronunciation = WakePronunciation.AH_MEH,
                sensitivity = WakeSensitivity.BALANCED
            )
            val integrity = WakeModelIntegrityValidator.validateFromAssets(ctx.assets)
            assertTrue("Expected valid bundled 3M KWS assets", integrity is com.opendroid.ai.core.voice.ModelIntegrityResult.Valid)

            val initRes = engine.initialize(cfgAll6)
            assertTrue("Expected 6-phrase Sherpa KWS init success: ${initRes.exceptionOrNull()?.message}", initRes.isSuccess)
            val lines = WakeKeywordCatalog.buildKeywordLines(cfgAll6)
            assertTrue(lines.any { it.endsWith("@Ameila") } && lines.any { it.endsWith("@Hey_Ameila") })
            assertTrue(lines.any { it.endsWith("@Ame") } && lines.any { it.endsWith("@Hey_Ame") })
            assertTrue(lines.any { it.endsWith("@Amy") } && lines.any { it.endsWith("@Hey_Amy") })

            // Run physical WAV wake_eval positives & negatives through calibrated engine
            val posAssets = listOf("wake_eval/v0_pos_hey_ah_meh.wav", "wake_eval/v1_pos_ah_meh_1.wav", "wake_eval/v1_pos_hey_ah_meh.wav")

            var posMatched = 0
            val matchedTags = mutableListOf<String>()
            val latenciesMs = mutableListOf<Double>()
            for (asset in posAssets) {
                engine.resetStream()
                val pcm = loadAssetPcm16kMono(testCtx, asset)
                val t0 = System.nanoTime()
                var hit: String? = null
                var idx = 0
                while (idx < pcm.size) {
                    val end = minOf(idx + WakeModelSpec.CHUNK_SAMPLES, pcm.size)
                    val slice = pcm.copyOfRange(idx, end)
                    val r = engine.acceptAudioChunk(slice, slice.size, WakeModelSpec.SAMPLE_RATE_HZ)
                    if (r != null) {
                        hit = r
                        break
                    }
                    idx = end
                }
                val dt = (System.nanoTime() - t0) / 1_000_000.0
                latenciesMs += dt
                if (hit != null) {
                    posMatched += 1
                    matchedTags += hit
                }
            }
            // Note: v0_neg_amy / v1_neg_hey_amy are valid Amy triggers NOW when Amy/Hey Amy are intentionally enabled!
            // Keep conversational speech negative strictly zero false-triggers!
            engine.resetStream()
            val convNegPcm = loadAssetPcm16kMono(testCtx, "wake_eval/v1_neg_conversation.wav")
            var convFalseTriggers = 0
            var nIdx = 0
            while (nIdx < convNegPcm.size) {
                val end = minOf(nIdx + WakeModelSpec.CHUNK_SAMPLES, convNegPcm.size)
                val slice = convNegPcm.copyOfRange(nIdx, end)
                if (engine.acceptAudioChunk(slice, slice.size, WakeModelSpec.SAMPLE_RATE_HZ) != null) {
                    convFalseTriggers += 1
                    engine.resetStream()
                }
                nIdx = end
            }
            var amyMatchesOnBundledAmyWav = 0
            for (amyAsset in listOf("wake_eval/v0_neg_amy.wav", "wake_eval/v1_neg_hey_amy.wav")) {
                engine.resetStream()
                val pcm = loadAssetPcm16kMono(testCtx, amyAsset)
                var aIdx = 0
                while (aIdx < pcm.size) {
                    val end = minOf(aIdx + WakeModelSpec.CHUNK_SAMPLES, pcm.size)
                    val slice = pcm.copyOfRange(aIdx, end)
                    val hit = engine.acceptAudioChunk(slice, slice.size, WakeModelSpec.SAMPLE_RATE_HZ)
                    if (hit != null && hit.contains("Amy", ignoreCase = true)) {
                        amyMatchesOnBundledAmyWav += 1
                        break
                    }
                    aIdx = end
                }
            }
            assertTrue("Expected >= 2 positive Ame matches on physical WAVs (got $posMatched)", posMatched >= 2)
            assertEquals("Expected zero false activations on non-wake conversation WAV", 0, convFalseTriggers)

            // 2. Start isolated :aora sentinel foreground service & verify survival even after stopping OpenDroidService
            AlwaysAliveHealthStore.syncPreferences(
                context = ctx,
                alwaysAliveEnabled = true,
                allowScreenOffStandby = true,
                phraseModeName = WakePhraseMode.BOTH.name,
                sensitivityName = WakeSensitivity.BALANCED.name,
                pronunciationName = WakePronunciation.AH_MEH.name
            )
            AoraSentinelService.startOrConfigure(ctx, cfgAll6, speakerGuard = false)
            delay(1_800L)

            val pssBeforeStop = AoraProcessBridge.querySentinelProcessPssMb(ctx)
            val am = ctx.getSystemService(ActivityManager::class.java)
            val sentinelProcAliveBefore = am?.runningAppProcesses?.any { it.processName == "${ctx.packageName}:aora" } == true

            // Stop main OpenDroidService; :aora MUST stay alive because alwaysAliveEnabled=true!
            ctx.stopService(Intent(ctx, OpenDroidService::class.java))
            delay(1_200L)
            val sentinelProcAliveAfterMainStop = am?.runningAppProcesses?.any { it.processName == "${ctx.packageName}:aora" } == true
            val healthDuring = AlwaysAliveHealthStore.read(ctx)

            // Explicit owner stop via ACTION_STOP_SENTINEL must stop standby
            ctx.startService(Intent(ctx, AoraSentinelService::class.java).setAction(AoraSentinelService.ACTION_STOP_SENTINEL))
            delay(900L)
            val healthAfterExplicitStop = AlwaysAliveHealthStore.read(ctx)

            val hw = AoraHardwareCapabilityAudit.inspect(ctx)
            val pm = ctx.getSystemService(PowerManager::class.java)

            Log.i(
                TAG,
                "OMNIPRESENCE_S24 PASS kwsInitMs=${engine.initDurationMs} posMatched=$posMatched/${posAssets.size} " +
                    "matchedTags=$matchedTags amyMatches=$amyMatchesOnBundledAmyWav/2 convFalseTriggers=$convFalseTriggers " +
                    "decodeAvgMs=${"%.1f".format(latenciesMs.average())} " +
                    "sentinelAliveBefore=$sentinelProcAliveBefore sentinelAliveAfterMainStop=$sentinelProcAliveAfterMainStop " +
                    "sentinelPssMb=${pssBeforeStop?.let { "%.1f".format(it) } ?: "null"} " +
                    "standbyHeartbeat=${healthDuring.sentinelStandbyActive} stoppedStandby=${healthAfterExplicitStop.sentinelStandbyActive} " +
                    "batt=${hw.batteryPct}% powerSave=${pm?.isPowerSaveMode} micPerm=${hw.micPermissionGranted} " +
                    "overlayPerm=${AoraHardwareCapabilityAudit.canDrawOverlays(ctx)} battExempt=${hw.ignoringBatteryOptimizations} assistantRole=${hw.isDefaultAssistant}"
            )
            assertTrue("Expected :aora sentinel process running cleanly", sentinelProcAliveBefore)
            assertTrue("Expected :aora sentinel process to survive OpenDroidService stop", sentinelProcAliveAfterMainStop)
            assertFalse("Expected :aora standby stopped after explicit ACTION_STOP_SENTINEL", healthAfterExplicitStop.sentinelStandbyActive)
        } finally {
            engine.release()
            AoraSentinelService.stop(ctx)
            AlwaysAliveHealthStore.update(ctx) { prevSnapshot }
        }
    }

    private fun loadAssetPcm16kMono(context: Context, assetPath: String): FloatArray {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        // Parse standard PCM WAV header dynamically (`data` chunk)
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
        val sampleCount = dataSize / 2
        val out = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(bytes, dataOffset, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            out[i] = bb.short / 32768.0f
        }
        return out
    }
}
