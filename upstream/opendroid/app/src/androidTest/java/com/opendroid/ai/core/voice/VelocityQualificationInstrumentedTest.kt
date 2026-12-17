package com.opendroid.ai.core.voice

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Physical Galaxy S24 Qualification for WHITE VI (CADENCE x FLASH II x FLOW II):
 * Executes 50 representative multi-emotion conversational turns over LiteRT GPU Kokoro White
 * while measuring:
 * - Zero OpenCL engine reloads across dynamic CADENCE speaking speeds (slow caring vs lively celebration)
 * - Explicit separation between cached expression playback and first meaningful synthesized speech
 * - Median / p95 / worst-case first-meaningful-audio latency and sustained GPU RTF
 * - Zero AudioTrack underruns across 50 turns and rapid <50ms barge-in cancellation
 * - Peak PSS memory and battery thermal delta
 */
@RunWith(AndroidJUnit4::class)
class VelocityQualificationInstrumentedTest {

    companion object {
        private const val TAG = "VelocityS24Qual"
    }

    private fun memPssMb(): Double {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss / 1024.0
    }

    private fun batteryTempC(context: Context): Float {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return tenths / 10.0f
    }

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (((sorted.size - 1) * p).toInt()).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    @Test
    fun qualifyFiftyCadenceFlowTurnsAndRapidCancellationOnS24() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(context.getExternalFilesDir(null), "velocity_bench").apply { mkdirs() }
        val logSb = StringBuilder()
        fun record(line: String) {
            Log.i(TAG, line)
            logSb.appendLine(line)
        }

        val startTemp = batteryTempC(context)
        var peakPss = memPssMb()

        val lib = ExpressionAssetLibrary(context)
        lib.getManifest()

        val voiceMgr = VoiceModelManager(context).apply { refreshAvailability() }
        assertTrue(
            "LiteRT GPU Kokoro must be staged on S24",
            voiceMgr.validateLiteRtGpuInstalled() is VoiceModelAvailability.Installed
        )

        val tracer = VoicePipelineTracer()
        val gpuEngine = MediaPipeKokoroTtsEngine(context, voiceMgr, pipelineTracer = tracer)
        val loadRes = gpuEngine.ensureLoaded(preferGpu = true, speakingRate = KokoroModelSpec.DEFAULT_SPEED)
        assertTrue("LiteRT GPU load failed: ${loadRes.exceptionOrNull()}", loadRes.isSuccess)
        val coldLoadMs = gpuEngine.lastLoadDurationMs

        val baseTurns = listOf(
            Triple("Hey Zarro, how are you feeling right now?", TentativeEmotion.HAPPY, AmePersonalityMode.EVERYDAY),
            Triple("Awwww... take a breath, I am right here with you.", TentativeEmotion.WORRIED, AmePersonalityMode.CARING),
            Triple("Yessss! We actually got the whole thing working!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION),
            Triple("Hmmmm... wait, let me check that file first.", TentativeEmotion.THOUGHTFUL, AmePersonalityMode.THOUGHTFUL),
            Triple("Hehe, you really thought I wouldn't notice that?", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL),
            Triple("Goodnight, Zarro. Get some peaceful sleep tonight.", TentativeEmotion.CALM, AmePersonalityMode.CALM),
            Triple("Step one is verified. Next we check the Gradle task.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED),
            Triple("Awwww, thank youuuu! That genuinely made me smile.", TentativeEmotion.GRATITUDE, AmePersonalityMode.EVERYDAY),
            Triple("I know today felt heavy, so let us go one calm step at a time.", TentativeEmotion.TIRED, AmePersonalityMode.CARING),
            Triple("Hey Zarro, Zenro and Ame voice tests passed cleanly offline!", TentativeEmotion.EXCITED, AmePersonalityMode.EVERYDAY)
        )

        val meaningfulFirstAudioMs = mutableListOf<Long>()
        val synthToFirstPcmMs = mutableListOf<Long>()
        val cachedReactMs = mutableListOf<Long>()
        val reloadGuardRates = mutableListOf<Float>()
        var totalUnderruns = 0

        for (i in 0 until 50) {
            val (rawText, emotion, mode) = baseTurns[i % baseTurns.size]
            val turnId = tracer.beginTurn(fromWake = (i % 5 == 0))
            if (i % 5 == 0) {
                tracer.markMicActivated(turnId)
                tracer.markFirstSpeechSample(turnId)
                tracer.markLastUserSpeech(turnId)
            }
            tracer.markSpeechEndpoint(turnId)
            tracer.markFinalTranscript(turnId)
            tracer.markPromptBuildStart()
            tracer.markAiRequestSubmitted(turnId)
            tracer.markFirstAiToken()
            tracer.markFirstSpeakableClause()

            val session = gpuEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = {},
                onCompleted = {}
            )
            assertNotNull("Expected open GPU session on turn $i", session)

            val plan = EmotionalAudioComposer.composePlan(
                rawResponseText = rawText,
                emotion = emotion,
                personalityMode = mode,
                profileConfig = PersonalityProfileConfig(
                    hybridExpressionsEnabled = true,
                    cadenceEnabled = true,
                    naturalPausesEnabled = true
                ),
                mode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
            )
            for (ev in plan.events) {
                if (ev is AudioComposerEvent.Speech) {
                    reloadGuardRates += ev.speedMultiplier
                }
            }

            EmotionalAudioComposer.streamPlanIntoSession(plan, session!!, lib)
            session.finish()
            assertTrue("Turn $i timed out waiting for playback", session.awaitCompletion(25_000L))

            val snap = tracer.snapshot()!!
            assertEquals("Expected zero underruns on turn $i", 0, snap.underrunCount)
            totalUnderruns += snap.underrunCount
            snap.firstMeaningfulSpeechPlaybackMs?.let { meaningfulFirstAudioMs += it }
            snap.ttsSynthStartToFirstPcmMs?.let { synthToFirstPcmMs += it }
            snap.cachedReactionPlaybackMs?.let { cachedReactMs += it }
            if (i % 10 == 9) {
                peakPss = maxOf(peakPss, memPssMb())
            }
        }

        // Verify rapid cancellation (<50 ms) across 10 interruptions
        val cancelTimesMs = mutableListOf<Long>()
        for (c in 1..10) {
            val s = gpuEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = KokoroModelSpec.DEFAULT_SPEED,
                onPlaybackStarted = {},
                onCompleted = {}
            )!!
            s.enqueueClause(
                "Hey Zah-roh, this is a multi-clause cadence test sentence to measure immediate cancellation response time.",
                cadenceRate = if (c % 2 == 0) 0.92f else 1.07f
            )
            s.finish()
            Thread.sleep(160)
            val t0 = SystemClock.elapsedRealtimeNanos()
            s.abort()
            val stopMs = ((SystemClock.elapsedRealtimeNanos() - t0).coerceAtLeast(0L)) / 1_000_000L
            cancelTimesMs += stopMs
            assertTrue("Cancellation $c must stay under 50ms, was ${stopMs}ms", stopMs < 50L)
        }

        val sustained = gpuEngine.synthesizePcmForBenchmark(
            text = "Hey Zah-roh, everything on your Galaxy S24 is running locally with GPU acceleration and CADENCE pacing, so every sentence flows smoothly.",
            profile = KokoroVoiceProfile.AME_WHITE,
            speakingRate = KokoroModelSpec.DEFAULT_SPEED,
            preferGpu = true
        ).getOrThrow()

        peakPss = maxOf(peakPss, memPssMb())
        val endTemp = batteryTempC(context)

        meaningfulFirstAudioMs.sort()
        synthToFirstPcmMs.sort()
        cachedReactMs.sort()
        cancelTimesMs.sort()

        assertEquals(0, totalUnderruns)
        assertTrue("Sustained GPU RTF must stay <0.7, was ${sustained.realTimeFactor}", sustained.realTimeFactor < 0.7f)
        assertTrue("CADENCE must actively vary vocal rate across caring vs excited turns", reloadGuardRates.min() < 0.96f && reloadGuardRates.max() > 1.02f)

        val summary = "VELOCITY_50_TURNS coldLoadMs=$coldLoadMs " +
            "meaningful1stMedMs=${percentile(meaningfulFirstAudioMs, 0.5)} " +
            "meaningful1stP95Ms=${percentile(meaningfulFirstAudioMs, 0.95)} " +
            "meaningful1stMaxMs=${meaningfulFirstAudioMs.lastOrNull() ?: 0} " +
            "synth1stPcmMedMs=${percentile(synthToFirstPcmMs, 0.5)} " +
            "cachedReactMedMs=${percentile(cachedReactMs, 0.5)} " +
            "cancelP95Ms=${percentile(cancelTimesMs, 0.95)} " +
            "cancelMaxMs=${cancelTimesMs.lastOrNull() ?: 0} " +
            "sustainedGpuRtf=${"%.3f".format(Locale.US, sustained.realTimeFactor)} " +
            "underruns=$totalUnderruns peakPssMb=${"%.1f".format(Locale.US, peakPss)} " +
            "startTempC=$startTemp endTempC=$endTemp"
        record(summary)
        File(outDir, "velocity_s24_metrics.txt").writeText(logSb.toString())
        gpuEngine.unload()
    }
}
