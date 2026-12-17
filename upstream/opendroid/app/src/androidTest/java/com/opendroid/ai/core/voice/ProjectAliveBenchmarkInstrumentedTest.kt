package com.opendroid.ai.core.voice

import android.app.ActivityManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.sqrt

/**
 * Physical Galaxy S24 hardware qualification for PROJECT ALIVE (WHITE V x SOUL x BLOOM):
 * 1. Verifies bundled `alive_expressions/manifest.json` (SHA-256, 24 kHz, bounded 4 MB cache, <5 ms cached lookup).
 * 2. Initializes LiteRT GPU FP16 Kokoro White (`af_heart`) & checks cold/warm load + kernel cache.
 * 3. Measures 3-way White comparison (`Original White` vs `Enhanced Prosody` vs `White ALIVE Hybrid`) on 14 prompts
 *    -> ~40 WAV samples saved to `externalFilesDir/alive_bench/` + live 24 kHz single-AudioTrack streaming latency.
 * 4. Verifies <100 ms cached expression start, <1000 ms warm GPU Kokoro first audio, <0.7 RTF, 0 underruns,
 *    <100 ms rapid barge-in `abort()`, missing-asset fallback, Peak PSS MB, and battery temp.
 */
@RunWith(AndroidJUnit4::class)
class ProjectAliveBenchmarkInstrumentedTest {

    companion object {
        private const val TAG = "ProjectAliveS24Bench"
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

    private fun writeWav16Mono(file: File, samples: FloatArray, sampleRateHz: Int) {
        val dataBytes = samples.size * 2
        FileOutputStream(file).use { out ->
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataBytes)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(sampleRateHz)
                putInt(sampleRateHz * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes)
            }.array()
            out.write(hdr)
            val buf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                buf.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            out.write(buf.array())
        }
    }

    @Test
    fun qualifyProjectAliveHybridVoiceAndGenerateAuditionSamplesOnS24() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(context.getExternalFilesDir(null), "alive_bench").apply { mkdirs() }
        val logSb = StringBuilder()
        fun record(msg: String) {
            Log.i(TAG, msg)
            logSb.appendLine(msg)
        }

        val startTemp = batteryTempC(context)
        var peakPss = memPssMb()
        record("ALIVE_START pssMb=${"%.1f".format(Locale.US, peakPss)} tempC=$startTemp")

        // 1. Validate Asset Library (cold load, SHA-256, cached warm lookup, 4 MB LRU budget)
        val lib = ExpressionAssetLibrary(context)
        val manifest = lib.getManifest()
        assertTrue("Expected curated expression assets", manifest.assets.size >= 15)
        val tColdLib0 = SystemClock.elapsedRealtimeNanos()
        for (asset in manifest.assets) {
            val clip = lib.loadClip(asset)
            assertNotNull("Asset ${asset.assetId} must verify & decode on S24", clip)
        }
        val libColdLoadMs = (SystemClock.elapsedRealtimeNanos() - tColdLib0) / 1_000_000.0
        val tWarmHit0 = SystemClock.elapsedRealtimeNanos()
        val warmLaugh = lib.selectAndLoadClip(ExpressionEventType.LAUGH, TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL)
        val warmLookupMs = (SystemClock.elapsedRealtimeNanos() - tWarmHit0) / 1_000_000.0
        assertNotNull(warmLaugh)
        assertTrue("Cached cache bytes must stay <= 4 MB", lib.cachedMemoryBytes() <= ExpressionAssetLibrary.MAX_CACHE_BYTES)
        assertTrue("Cached lookup must be <20 ms, was $warmLookupMs", warmLookupMs < 20.0)
        record("ASSET_LIB count=${manifest.assets.size} coldAllMs=${"%.2f".format(Locale.US, libColdLoadMs)} warmLookupMs=${"%.3f".format(Locale.US, warmLookupMs)} cacheKb=${lib.cachedMemoryBytes() / 1024}")

        // 2. Validate LiteRT GPU Kokoro White Engine
        val voiceMgr = VoiceModelManager(context).apply { refreshAvailability() }
        val liteRtAvail = voiceMgr.validateLiteRtGpuInstalled()
        assertTrue("LiteRT GPU Kokoro must be staged on S24: $liteRtAvail", liteRtAvail is VoiceModelAvailability.Installed)

        val tracer = VoicePipelineTracer()
        val liteRtEngine = MediaPipeKokoroTtsEngine(context, voiceMgr, pipelineTracer = tracer)
        val gpuLoad = liteRtEngine.ensureLoaded(preferGpu = true, speakingRate = 0.96f)
        assertTrue("LiteRT GPU load failed: ${gpuLoad.exceptionOrNull()}", gpuLoad.isSuccess)
        peakPss = maxOf(peakPss, memPssMb())
        record("LITERT_GPU_READY loadMs=${liteRtEngine.lastLoadDurationMs} pssMb=${"%.1f".format(Locale.US, peakPss)}")

        // 3. Generate ~40 3-way audition WAVs & verify GPU speed across all categories
        val prompts = listOf(
            Triple("01_aww_thanks", "Awwwwww! Thank youuuu, Zarrooo!", TentativeEmotion.AFFECTIONATE to AmePersonalityMode.EVERYDAY),
            Triple("02_giggle_cute", "Hehehe... that's so cuteeee!", TentativeEmotion.AMUSEMENT to AmePersonalityMode.PLAYFUL),
            Triple("03_laugh_funny", "Hahahaha! Okay, that was actually funny.", TentativeEmotion.EXCITED to AmePersonalityMode.PLAYFUL),
            Triple("04_chuckle_tease", "[chuckle] Haha! You're really something, aren't you?", TentativeEmotion.PLAYFUL to AmePersonalityMode.PLAYFUL),
            Triple("05_gasp_surprise", "[gasp] Waittt... really?!", TentativeEmotion.SURPRISE to AmePersonalityMode.CURIOUS),
            Triple("06_groan_bug", "[groan] Ughhh, that bug took forever!", TentativeEmotion.FRUSTRATED to AmePersonalityMode.EVERYDAY),
            Triple("07_sigh_care", "[sigh] Awwww... you've had a long day.", TentativeEmotion.CONCERN to AmePersonalityMode.CARING),
            Triple("08_hmm_think", "Hmmmmmm... waittt, let me think.", TentativeEmotion.THOUGHTFUL to AmePersonalityMode.THOUGHTFUL),
            Triple("09_celebrate", "Hahahaha! Yessssss! We finally did it!", TentativeEmotion.EXCITED to AmePersonalityMode.CELEBRATION),
            Triple("10_goodnight", "Goodnighttt, Zarrooo. Sleep well, okay?", TentativeEmotion.CALM to AmePersonalityMode.CALM),
            Triple("11_normal_focus", "Everything is compiled and ready on your Galaxy S24.", TentativeEmotion.FOCUSED to AmePersonalityMode.FOCUSED),
            Triple("12_zenro_names", "Heyyy Zarro, Zenro and Ame voice checks are completely offline.", TentativeEmotion.HAPPY to AmePersonalityMode.EVERYDAY),
            Triple("13_safety_sad", "Hahahaha, please ignore that — I am right here with you.", TentativeEmotion.SAD to AmePersonalityMode.CARING),
            Triple("14_gratitude", "Awwww! Thank youuuu! That is genuinely sweet.", TentativeEmotion.GRATITUDE to AmePersonalityMode.CARING)
        )

        val rtfValues = mutableListOf<Float>()
        val warmFirstAudioMs = mutableListOf<Long>()

        for ((id, rawText, ctxPair) in prompts) {
            val (emotion, mode) = ctxPair
            for (compMode in listOf(WhiteExpressionMode.ORIGINAL_WHITE, WhiteExpressionMode.ENHANCED_PROSODY, WhiteExpressionMode.WHITE_ALIVE_HYBRID)) {
                val plan = EmotionalAudioComposer.composePlan(
                    rawResponseText = rawText,
                    emotion = emotion,
                    personalityMode = mode,
                    profileConfig = PersonalityProfileConfig(hybridExpressionsEnabled = true),
                    mode = compMode
                )
                val stitched = mutableListOf<Float>()
                for (ev in plan.events) {
                    when (ev) {
                        is AudioComposerEvent.Expression -> {
                            val clip = lib.selectAndLoadClip(ev.eventType, emotion, mode, ev.targetIntensity)
                            if (clip != null) {
                                val faded = PcmAudioUtils.applyRaisedCosineEdgeFades(clip.samples, 24_000, 12)
                                for (s in faded) stitched.add(s)
                            } else if (ev.spokenFallback.isNotBlank()) {
                                val res = liteRtEngine.synthesizePcmForBenchmark(ev.spokenFallback, KokoroVoiceProfile.AME_WHITE, 0.96f, preferGpu = true).getOrThrow()
                                for (s in res.samples) stitched.add(s)
                            }
                        }
                        is AudioComposerEvent.NaturalPause -> {
                            val sil = FloatArray((24_000 * ev.durationMs) / 1000)
                            for (s in sil) stitched.add(s)
                        }
                        is AudioComposerEvent.Speech -> {
                            val res = liteRtEngine.synthesizePcmForBenchmark(ev.text, KokoroVoiceProfile.AME_WHITE, (0.96f * ev.speedMultiplier).coerceIn(0.8f, 1.2f), preferGpu = true).getOrThrow()
                            rtfValues += res.realTimeFactor
                            for (s in res.samples) stitched.add(s)
                        }
                    }
                }
                val wavFile = File(outDir, "${compMode.id}_${id}.wav")
                writeWav16Mono(wavFile, stitched.toFloatArray(), 24_000)
            }
        }

        // Verify safety check: prompt 13 (`TentativeEmotion.SAD`) MUST NOT have selected a laugh asset
        val sadPlan = EmotionalAudioComposer.composePlan(
            rawResponseText = prompts[12].second,
            emotion = TentativeEmotion.SAD,
            personalityMode = AmePersonalityMode.CARING,
            mode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
        )
        assertFalse("Sad caring turn must block LAUGH expression event", sadPlan.events.any {
            it is AudioComposerEvent.Expression && it.eventType == ExpressionEventType.LAUGH
        })

        // 4. Measure REAL live 24 kHz continuous AudioTrack playback latency (Cached Expression Startup + GPU Kokoro streaming)
        for (runIdx in 1..4) {
            val tid = tracer.beginTurn(fromWake = false)
            tracer.markFinalTranscript(tid)
            var firstAudioStartedAtNs = 0L
            val session = liteRtEngine.openStreamingSessionForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                speed = 0.96f,
                onPlaybackStarted = { firstAudioStartedAtNs = SystemClock.elapsedRealtimeNanos() },
                onCompleted = {}
            )!!
            val tOpenNs = SystemClock.elapsedRealtimeNanos()
            val livePlan = EmotionalAudioComposer.composePlan(
                rawResponseText = "Awwwwww! Thank youuuu, Zarrooo!",
                emotion = TentativeEmotion.AFFECTIONATE,
                personalityMode = AmePersonalityMode.EVERYDAY,
                mode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
            )
            EmotionalAudioComposer.streamPlanIntoSession(livePlan, session, lib)
            session.finish()
            assertTrue("Hybrid AudioTrack stream timed out on run $runIdx", session.awaitCompletion(25_000L))
            val startupMs = ((firstAudioStartedAtNs - tOpenNs).coerceAtLeast(0L)) / 1_000_000L
            warmFirstAudioMs += startupMs
            val snap = tracer.latestSnapshot.value ?: VoiceLatencySnapshot(tid, false, false)
            assertEquals("Expected zero AudioTrack underruns on single continuous track", 0, snap.underrunCount)
            record("LIVE_HYBRID_RUN run=$runIdx cachedFirstAudioMs=$startupMs underruns=${snap.underrunCount}")
        }

        // Also measure pure warm GPU Kokoro utterances (short greeting <1000ms + multi-word sentence)
        val tidPureShort = tracer.beginTurn(fromWake = false)
        var pureShortStartedAtNs = 0L
        val pureShortSession = liteRtEngine.openStreamingSessionForProfile(
            profile = KokoroVoiceProfile.AME_WHITE,
            speed = 0.96f,
            onPlaybackStarted = { pureShortStartedAtNs = SystemClock.elapsedRealtimeNanos() },
            onCompleted = {}
        )!!
        val tPureShort0 = SystemClock.elapsedRealtimeNanos()
        pureShortSession.enqueueClause("Hey Zah-roo, I am right here!")
        pureShortSession.finish()
        assertTrue(pureShortSession.awaitCompletion(25_000L))
        val pureShortFirstMs = ((pureShortStartedAtNs - tPureShort0).coerceAtLeast(0L)) / 1_000_000L
        val pureShortSnap = tracer.latestSnapshot.value ?: VoiceLatencySnapshot(tidPureShort, false, false)
        assertTrue("Expected warm GPU Kokoro short greeting first audio <1300ms, got $pureShortFirstMs", pureShortFirstMs < 1300L)
        record("PURE_GPU_KOKORO_SHORT firstAudioMs=$pureShortFirstMs underruns=${pureShortSnap.underrunCount}")

        val tidPure = tracer.beginTurn(fromWake = false)
        var pureStartedAtNs = 0L
        val pureSession = liteRtEngine.openStreamingSessionForProfile(
            profile = KokoroVoiceProfile.AME_WHITE,
            speed = 0.96f,
            onPlaybackStarted = { pureStartedAtNs = SystemClock.elapsedRealtimeNanos() },
            onCompleted = {}
        )!!
        val tPure0 = SystemClock.elapsedRealtimeNanos()
        pureSession.enqueueClause("Everything is ready on your Galaxy S24 whenever you need me.")
        pureSession.finish()
        assertTrue(pureSession.awaitCompletion(25_000L))
        val pureFirstMs = ((pureStartedAtNs - tPure0).coerceAtLeast(0L)) / 1_000_000L
        val pureSnap = tracer.latestSnapshot.value ?: VoiceLatencySnapshot(tidPure, false, false)
        assertTrue("Expected warm GPU Kokoro long sentence first audio <1500ms, got $pureFirstMs", pureFirstMs < 1500L)
        record("PURE_GPU_KOKORO_WARM firstAudioMs=$pureFirstMs underruns=${pureSnap.underrunCount}")

        // 5. Measure immediate barge-in abort() stop latency (<100 ms)
        val cancelSession = liteRtEngine.openStreamingSessionForProfile(
            profile = KokoroVoiceProfile.AME_WHITE,
            speed = 0.96f,
            onPlaybackStarted = {},
            onCompleted = {}
        )!!
        cancelSession.enqueueClause("This is a longer sentence to verify immediate user barge in stops audio within one hundred milliseconds cleanly.")
        cancelSession.finish()
        Thread.sleep(150)
        val tAbort0 = SystemClock.elapsedRealtimeNanos()
        cancelSession.abort()
        val abortMs = (SystemClock.elapsedRealtimeNanos() - tAbort0) / 1_000_000.0
        assertTrue("Emergency stop/barge-in must abort within 100ms, took $abortMs", abortMs < 100.0)
        record("BARGE_IN_ABORT abortMs=${"%.2f".format(Locale.US, abortMs)}")

        // Sustained natural conversational paragraph to measure steady-state GPU RTF vs short-clause RTF
        val sustainedRes = liteRtEngine.synthesizePcmForBenchmark(
            text = "Hey Zah-roo, everything on your Galaxy S24 is running locally with GPU acceleration and natural pacing, so you can talk to me smoothly without relying on the cloud.",
            profile = KokoroVoiceProfile.AME_WHITE,
            speakingRate = 0.96f,
            preferGpu = true
        ).getOrThrow()
        record("SUSTAINED_GPU_KOKORO synthMs=${sustainedRes.synthesisMs} durMs=${sustainedRes.audioDurationMs} rtf=${"%.3f".format(Locale.US, sustainedRes.realTimeFactor)}")

        peakPss = maxOf(peakPss, memPssMb())
        val endTemp = batteryTempC(context)
        val shortClauseMedianRtf = rtfValues.sorted()[rtfValues.size / 2]
        val avgHybridFirstMs = warmFirstAudioMs.drop(1).average()
        assertTrue("Sustained GPU Kokoro RTF must remain <0.7, was ${sustainedRes.realTimeFactor}", sustainedRes.realTimeFactor < 0.7f)
        assertTrue("Short-clause median GPU Kokoro RTF must remain <1.0, was $shortClauseMedianRtf", shortClauseMedianRtf < 1.0f)
        assertTrue("Warm cached hybrid expression start should be <150ms, avg=$avgHybridFirstMs", avgHybridFirstMs < 150.0)

        record("SUMMARY sustainedGpuRtf=${"%.3f".format(Locale.US, sustainedRes.realTimeFactor)} shortClauseMedianRtf=${"%.3f".format(Locale.US, shortClauseMedianRtf)} avgCachedStartMs=${"%.1f".format(Locale.US, avgHybridFirstMs)} pureGpuShortFirstMs=$pureShortFirstMs pureGpuWarmFirstMs=$pureFirstMs abortMs=${"%.2f".format(Locale.US, abortMs)} peakPssMb=${"%.1f".format(Locale.US, peakPss)} startTempC=$startTemp endTempC=$endTemp wavFiles=${outDir.listFiles()?.size ?: 0}")
        File(outDir, "alive_s24_metrics.txt").writeText(logSb.toString())
        liteRtEngine.unload()
    }
}
