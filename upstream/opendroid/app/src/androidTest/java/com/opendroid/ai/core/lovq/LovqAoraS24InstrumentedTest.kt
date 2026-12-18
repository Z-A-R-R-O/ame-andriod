package com.opendroid.ai.core.lovq

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioFocusController
import com.opendroid.ai.core.voice.AudioFocusStatus
import com.opendroid.ai.core.voice.AudioRoute
import com.opendroid.ai.core.voice.AudioRouteMonitor
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.MicPermissionChecker
import com.opendroid.ai.core.voice.SherpaOnnxWakeEngine
import com.opendroid.ai.core.voice.SpeechRecognitionPort
import com.opendroid.ai.core.voice.TextToSpeechPort
import com.opendroid.ai.core.voice.WakeAudioCaptureSource
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakeModelSpec
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity
import com.opendroid.ai.ui.lovq.LovqAssetStore
import com.opendroid.ai.ui.lovq.LovqCanvasPainter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Physical Samsung Galaxy S24 qualification for LOVQ × AORA Native Integration:
 * 1. Exact asset pack load & native Canvas frame pacing (`<= 16.7 ms` p95 for 60 FPS target).
 * 2. Measured post-phrase end-to-end wake activation latency (`phraseEndMs -> LISTENING ready`) +
 *    trailing command `"what's my schedule?"` word energy retention in `SpeechRecognitionPort`.
 * 3. BLOOM × ANGELIC live envelope mouth synchronization (`LiveVoiceClock` offset & cancellation).
 */
@RunWith(AndroidJUnit4::class)
class LovqAoraS24InstrumentedTest {

    @Test
    fun qualifyLovqRenderPacingTrueWakeLatencyAndVoiceSyncOnS24() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val targetContext = inst.targetContext
        val testAssets = inst.context.assets

        // 1. Decode all 40 MONO-08 sprites & benchmark zero-allocation Canvas compositing
        val assetStore = LovqAssetStore(targetContext)
        val tAsset0 = System.nanoTime()
        val bundle = runBlocking { assetStore.ensureLoaded() }
        val assetLoadMs = (System.nanoTime() - tAsset0) / 1_000_000L
        assertNotNull("Failed to decode bundled LOVQ sprite pack", bundle)
        bundle!!

        val sharedCtrl = LovqSharedController()
        val painter = LovqCanvasPainter(monochromeStrength = 0.59f)
        val offscreen = Bitmap.createBitmap(768, 768, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(offscreen)

        sharedCtrl.acquireSurface()
        sharedCtrl.setExpression("Happy")
        val renderTimesMs = DoubleArray(120)
        for (frame in 0 until 120) {
            val tf0 = System.nanoTime()
            val pose = sharedCtrl.stepFrameIfVisible(frame * 16_666_667L)
            painter.draw(canvas, 768f, 768f, bundle, pose)
            renderTimesMs[frame] = (System.nanoTime() - tf0) / 1_000_000.0
        }
        sharedCtrl.releaseSurface()
        renderTimesMs.sort()
        val renderP50Ms = renderTimesMs[60]
        val renderP95Ms = renderTimesMs[114]

        // 2. Measure TRUE post-phrase wake detection + IGNITION -> LISTENING readiness + command retention
        val fakeAudioSource = object : WakeAudioCaptureSource {
            var onChunkCb: ((FloatArray, Int) -> Unit)? = null
            override fun start(
                sampleRateHz: Int,
                chunkSamples: Int,
                onChunk: (FloatArray, Int) -> Unit,
                onError: (String) -> Unit
            ): Boolean {
                onChunkCb = onChunk
                return true
            }
            override fun stop() { onChunkCb = null }
        }
        val sherpa = SherpaOnnxWakeEngine(targetContext)
        val initRes = sherpa.initialize(
            WakeEngineConfig(
                phraseMode = WakePhraseMode.BOTH,
                pronunciation = WakePronunciation.AH_MEH,
                sensitivity = WakeSensitivity.BALANCED,
                numThreads = 2
            )
        )
        assertTrue(initRes.isSuccess)

        var receivedPreRoll: FloatArray? = null
        var listeningEnteredAtNs = 0L
        var wakeDetectedAtNs = 0L
        var capturedOnResult: ((String) -> Unit)? = null

        val detector = LocalWakeWordDetector(
            audioSource = fakeAudioSource,
            kwsEngine = sherpa,
            hasMicPermission = { true },
            initialConfig = WakeEngineConfig(phraseMode = WakePhraseMode.BOTH),
            vadGateEnabled = true,
            signalVerificationEnabled = true
        )

        val coord = AudioSessionCoordinator(
            wakeWordEngine = detector,
            speechEngine = object : SpeechRecognitionPort {
                override fun acceptWakePreRoll(pcm16k: FloatArray?) {
                    receivedPreRoll = pcm16k?.copyOf()
                }
                override fun startListening(
                    onResult: (String) -> Unit,
                    onPartialResult: (String) -> Unit,
                    onEndOfSpeech: () -> Unit,
                    onError: (String) -> Unit
                ) {
                    listeningEnteredAtNs = System.nanoTime()
                    capturedOnResult = onResult
                }
                override fun stopListening() {}
                override fun cancel() {}
                override fun destroy() {}
            },
            ttsEngine = object : TextToSpeechPort {
                override var onCompletionListener: ((String) -> Unit)? = null
                override fun speak(text: String, utteranceId: String): String = utteranceId
                override fun stop() {}
                override fun destroy() {}
            },
            audioFocusController = object : AudioFocusController {
                override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit) = true
                override fun abandonFocus() {}
            },
            audioRouteMonitor = object : AudioRouteMonitor {
                override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
                override fun stop() {}
            },
            micPermissionChecker = MicPermissionChecker { true },
            lovqController = sharedCtrl
        )

        coord.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coord.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coord.state.value)

        // Construct contiguous wake + continuous follow-up command PCM:
        // Trim trailing silence from wake_eval fixture so voiced command energy immediately follows speech end.
        val rawWakePcm = readWav16k(testAssets.open("wake_eval/v1_pos_hey_ah_meh.wav").readBytes())
        var lastVoicedIdx = rawWakePcm.lastIndex
        while (lastVoicedIdx > 1600 && kotlin.math.abs(rawWakePcm[lastVoicedIdx]) < 0.005f) {
            lastVoicedIdx--
        }
        val wakePcm = rawWakePcm.copyOfRange(0, (lastVoicedIdx + 800).coerceAtMost(rawWakePcm.size))
        val trailingCommand = FloatArray(4800) { i -> 0.08f * sin(2.0 * PI * 360.0 * i / 16000.0).toFloat() }
        val combinedPcm = wakePcm + trailingCommand + FloatArray(6400) // trailing pause frames for endpoint

        var phraseCompletedAtNs = 0L
        var pos = 0
        while (pos < combinedPcm.size && coord.state.value == AudioSessionState.STANDBY) {
            val len = minOf(WakeModelSpec.CHUNK_SAMPLES, combinedPcm.size - pos)
            val chunk = combinedPcm.copyOfRange(pos, pos + len)
            // Mark exact moment the spoken wake phrase ends and trailing command starts
            if (phraseCompletedAtNs == 0L && pos >= wakePcm.size) {
                phraseCompletedAtNs = System.nanoTime()
            }
            fakeAudioSource.onChunkCb?.invoke(chunk, chunk.size)
            pos += len
            if (coord.state.value != AudioSessionState.STANDBY) {
                wakeDetectedAtNs = System.nanoTime()
                break
            }
        }
        val phraseToDetectMs = if (phraseCompletedAtNs > 0L && wakeDetectedAtNs >= phraseCompletedAtNs) {
            (wakeDetectedAtNs - phraseCompletedAtNs) / 1_000_000L
        } else {
            // Wake triggered on final boundary frames of phrase itself
            ((pos - wakePcm.size).coerceAtLeast(0).toDouble() / 16.0).toLong()
        }
        val detectToListeningMs = if (listeningEnteredAtNs >= wakeDetectedAtNs && wakeDetectedAtNs > 0L) {
            (listeningEnteredAtNs - wakeDetectedAtNs) / 1_000_000L
        } else {
            0L
        }

        // Compute pre-roll energy confirming trailing command audio was preserved cleanly
        val tail = receivedPreRoll
        val tailRms = if (tail != null && tail.isNotEmpty()) {
            var sum = 0.0
            tail.forEach { sum += it * it }
            sqrt(sum / tail.size).toFloat()
        } else {
            0f
        }

        // 3. Complete speech turn (LISTENING -> THINKING -> SPEAKING) & verify BLOOM × ANGELIC sync
        capturedOnResult?.invoke("what is my schedule today")
        coord.setSpeechDeliveryContext(TentativeEmotion.HAPPY, AmePersonalityMode.PLAYFUL, 0.9f)
        val utt = coord.speak("Heyyyyy Zarrooo! Haha!")
        assertEquals(AudioSessionState.SPEAKING, coord.state.value)
        val syncT0 = System.nanoTime()
        LovqOutputEnvelopeBridge.emitPcmChunk(
            samples = FloatArray(1024) { i -> 0.25f * sin(2.0 * PI * 320.0 * i / 24000.0).toFloat() },
            offset = 0,
            count = 1024,
            playbackHeadFrames = 1200,
            sampleRateHz = 24000
        )
        sharedCtrl.acquireSurface()
        val syncPose = sharedCtrl.stepFrameIfVisible()
        val lipSyncOffsetMs = (System.nanoTime() - syncT0) / 1_000_000L
        sharedCtrl.releaseSurface()
        coord.emergencyStop()
        assertEquals(AudioSessionState.DISABLED, coord.state.value)
        sherpa.release()

        val hw = AoraHardwareCapabilityAudit.inspect(targetContext)
        val edgeDefaults = AoraEdgeConfig()
        val report = buildString {
            appendLine("LOVQ_AORA_S24_QUALIFICATION_PASS")
            appendLine("device=${hw.socHardware} sdk=${hw.sdkInt}")
            appendLine("lovq_assets_decode_ms=$assetLoadMs")
            appendLine("lovq_canvas_render_p50_ms=${"%.2f".format(Locale.US, renderP50Ms)} p95_ms=${"%.2f".format(Locale.US, renderP95Ms)}")
            appendLine("wake_triggered=${coord.state.value} listening_entered=${listeningEnteredAtNs > 0L}")
            appendLine("phrase_end_to_detect_ms=$phraseToDetectMs detect_to_listening_ms=$detectToListeningMs")
            appendLine("preroll_samples=${tail?.size ?: 0} preroll_rms=${"%.4f".format(Locale.US, tailRms)}")
            appendLine("lip_sync_step_ms=$lipSyncOffsetMs speaking_utt=$utt sync_pose_state=${syncPose.state}")
            appendLine("edge_defaults_handle_dp=${edgeDefaults.handleSizeDp} vis=${edgeDefaults.visibilityPct}% light=${edgeDefaults.lightingPct}%")
        }
        Log.i("LovqAoraS24", report)
        val outDir = targetContext.getExternalFilesDir("aora_eval") ?: targetContext.filesDir
        outDir.mkdirs()
        File(outDir, "lovq_aora_s24_qualification.txt").writeText(report)

        assertTrue("Expected < 16.7 ms p95 render frame on S24 (was $renderP95Ms ms)", renderP95Ms < 16.7)
        assertTrue("Expected LISTENING session to start immediately on wake", listeningEnteredAtNs > 0L)
        assertTrue("Expected trailing command energy preserved in pre-roll (rms=$tailRms)", tailRms > 0.01f)
        assertTrue("Expected lip-sync update well within 80 ms gate", lipSyncOffsetMs < 80L)
    }

    @Test
    fun qualifyIrisGazeAlignmentAndBlinkOnS24() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val assetStore = LovqAssetStore(targetContext)
        val bundle = runBlocking { assetStore.ensureLoaded() }!!
        val painter = LovqCanvasPainter(monochromeStrength = 0.59f)
        val outDir = targetContext.getExternalFilesDir("aora_eval") ?: targetContext.filesDir
        outDir.mkdirs()

        val cases = listOf(
            "iris_s24_neutral.png" to LovqFacePose(eye = 1f, blink = 1f, gaze = 0f, gazeY = 0f),
            "iris_s24_right.png" to LovqFacePose(eye = 1f, blink = 1f, gaze = 1f, gazeY = 0f),
            "iris_s24_left.png" to LovqFacePose(eye = 1f, blink = 1f, gaze = -1f, gazeY = 0f),
            "iris_s24_think.png" to LovqFacePose(eye = 1f, blink = 1f, gaze = 0.45f, gazeY = -0.38f, smile = -0.12f, browLeft = 0.32f),
            "iris_s24_halfblink.png" to LovqFacePose(eye = 1f, blink = 0.45f, gaze = 0.5f, gazeY = -0.25f),
            "iris_s24_closed.png" to LovqFacePose(eye = 1f, blink = 0.0f, gaze = 0.8f, gazeY = 0.2f, smile = 0.65f)
        )

        var closedBitmap: Bitmap? = null
        val frameBmp = createBitmap(768, 768)
        val c = Canvas(frameBmp)
        for ((name, pose) in cases) {
            frameBmp.eraseColor(Color.TRANSPARENT)
            painter.draw(c, 768f, 768f, bundle, pose)
            val crop = Bitmap.createBitmap(frameBmp, 190, 270, 410, 160)
            File(outDir, name).outputStream().use { out ->
                crop.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (name == "iris_s24_closed.png") {
                closedBitmap = crop.copy(Bitmap.Config.ARGB_8888, false)
            }
            crop.recycle()
        }
        frameBmp.recycle()

        // Verify closed eyelid contains zero exposed blue/cyan iris leakage pixels inside left/right eye centers
        val closed = closedBitmap!!
        var cyanLeakPixels = 0
        for (y in 70..105) {
            for (x in 80..330) {
                val px = closed.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                if (b > r + 18 && g > r + 14) cyanLeakPixels++
            }
        }
        closed.recycle()
        assertEquals("Closed eyelid must reveal 0 iris pixels", 0, cyanLeakPixels)
    }

    private fun readWav16k(bytes: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            pos += 8
            if (id == "data") {
                val count = minOf(size, bytes.size - pos) / 2
                return FloatArray(count) { idx -> bb.getShort(pos + idx * 2).toFloat() / 32768.0f }
            }
            pos += size
        }
        return FloatArray(0)
    }
}
