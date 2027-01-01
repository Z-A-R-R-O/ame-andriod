package com.opendroid.ai.core.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Active single-owner lease token for microphone hardware capture.
 */
data class MicLease(
    val ownerId: String,
    val ownerTag: String,
    val token: Long,
    val acquiredAtMs: Long
)

/**
 * Single-owner microphone capture guard preventing wake standby and turn capture (or concurrent
 * callers) from double-opening [AudioRecord] within a process.
 *
 * Lease releases and transfers require matching monotonic tokens so stale owners can never
 * release or steal an active owner's capture handle.
 */
class MicCaptureLeaseManager(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val nextToken = AtomicLong(1L)
    private var activeLease: MicLease? = null

    fun acquire(ownerTag: String, ownerId: String = UUID.randomUUID().toString()): MicLease? {
        synchronized(lock) {
            if (activeLease != null) {
                return null
            }
            val lease = MicLease(
                ownerId = ownerId,
                ownerTag = ownerTag,
                token = nextToken.getAndIncrement(),
                acquiredAtMs = clockMs()
            )
            activeLease = lease
            return lease
        }
    }

    fun transfer(
        from: MicLease?,
        toOwnerTag: String,
        toOwnerId: String = UUID.randomUUID().toString()
    ): MicLease? {
        if (from == null) return null
        synchronized(lock) {
            val current = activeLease ?: return null
            if (current.token != from.token) {
                return null
            }
            val transferred = MicLease(
                ownerId = toOwnerId,
                ownerTag = toOwnerTag,
                token = nextToken.getAndIncrement(),
                acquiredAtMs = clockMs()
            )
            activeLease = transferred
            return transferred
        }
    }

    fun release(lease: MicLease?): Boolean {
        if (lease == null) return false
        synchronized(lock) {
            val current = activeLease ?: return false
            if (current.token != lease.token) {
                return false
            }
            activeLease = null
            return true
        }
    }

    fun isHeld(): Boolean = synchronized(lock) { activeLease != null }

    fun currentOwnerTag(): String? = synchronized(lock) { activeLease?.ownerTag }

    fun currentToken(): Long? = synchronized(lock) { activeLease?.token }
}

/**
 * Process-wide singleton guard ensuring at most one live [AudioRecord] handle exists per process.
 */
object ProcessMicOwnershipGuard {
    val manager = MicCaptureLeaseManager()
}

/**
 * Lightweight capture quality & hardware-effect telemetry without storing audio data.
 */
data class AudioCaptureStats(
    val audioSourceLabel: String = "VOICE_RECOGNITION",
    val noiseSuppressorAttached: Boolean = false,
    val echoCancelerAttached: Boolean = false,
    val clippedFrames: Long = 0L,
    val seamlessWakeHandoffUsed: Boolean = false,
    val peakAmplitude: Float = 0f,
    val rmsDb: Float = Float.NEGATIVE_INFINITY,
    val noiseFloorDb: Float = Float.NEGATIVE_INFINITY,
    val estimatedSnrDb: Float = 0f
)

/**
 * Coordinates a 0 ms wake-to-query hardware [AudioRecord] transfer between wake standby
 * and foreground command capture so continuous phrases ("Hey Ame, remind me...") never
 * drop syllables across stop/reopen boundaries. Automatically expires after 180 ms if unclaimed.
 */
class WakeAudioHandoffBridge {
    internal class ParkedCapture(
        val sampleRateHz: Int,
        val audioRecord: AudioRecord,
        val noiseSuppressor: NoiseSuppressor?,
        val echoCanceler: AcousticEchoCanceler? = null,
        val running: AtomicBoolean,
        val threadRef: Thread,
        val chunkSink: AtomicReference<(FloatArray, Int) -> Unit>,
        val errorSink: AtomicReference<(String) -> Unit>,
        val activeFrames: AtomicInteger,
        val lease: MicLease? = null,
        val cleanupCallback: () -> Unit
    ) {
        private val lock = Any()
        private val bridgeQueue = ArrayDeque<FloatArray>(MAX_BRIDGE_CHUNKS)
        private var claimed = false
        private var aborted = false

        fun enqueueBridgeChunk(samples: FloatArray, count: Int) {
            synchronized(lock) {
                if (aborted) return
                if (claimed) {
                    chunkSink.get().invoke(samples, count)
                    return
                }
                while (bridgeQueue.size >= MAX_BRIDGE_CHUNKS) {
                    val dropped = bridgeQueue.removeFirst()
                    dropped.fill(0f)
                }
                bridgeQueue.addLast(samples.copyOf(count))
                activeFrames.incrementAndGet()
            }
        }

        fun claimInto(
            expectedSampleRateHz: Int,
            newChunkCb: (FloatArray, Int) -> Unit,
            newErrorCb: (String) -> Unit
        ): List<FloatArray>? {
            synchronized(lock) {
                if (aborted || claimed || !running.get() || sampleRateHz != expectedSampleRateHz) {
                    return null
                }
                claimed = true
                val drained = bridgeQueue.toList()
                bridgeQueue.clear()
                errorSink.set(newErrorCb)
                chunkSink.set(newChunkCb)
                return drained
            }
        }

        fun abortIfUnclaimed(): Boolean {
            val shouldStop = synchronized(lock) {
                if (claimed || aborted) return false
                aborted = true
                for (arr in bridgeQueue) arr.fill(0f)
                bridgeQueue.clear()
                true
            }
            if (shouldStop) {
                cleanupCallback()
            }
            return shouldStop
        }

        companion object {
            private const val MAX_BRIDGE_CHUNKS = 12
        }
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AmeWakeHandoffWatchdog").apply { isDaemon = true }
    }
    private val slotLock = Any()
    private var parked: ParkedCapture? = null
    private var timeoutTask: ScheduledFuture<*>? = null

    internal fun park(capture: ParkedCapture, timeoutMs: Long = HANDOFF_TIMEOUT_MS) {
        var staleToRelease: ParkedCapture? = null
        synchronized(slotLock) {
            timeoutTask?.cancel(false)
            staleToRelease = parked
            parked = capture
            timeoutTask = scheduler.schedule({
                abortUnclaimed()
            }, timeoutMs, TimeUnit.MILLISECONDS)
        }
        staleToRelease?.abortIfUnclaimed()
    }

    internal fun claim(
        sampleRateHz: Int,
        onChunk: (FloatArray, Int) -> Unit,
        onError: (String) -> Unit
    ): Pair<ParkedCapture, List<FloatArray>>? {
        val candidate: ParkedCapture
        synchronized(slotLock) {
            candidate = parked ?: return null
            parked = null
            timeoutTask?.cancel(false)
            timeoutTask = null
        }
        val drained = candidate.claimInto(sampleRateHz, onChunk, onError)
        if (drained == null) {
            candidate.abortIfUnclaimed()
            return null
        }
        return candidate to drained
    }

    fun abortUnclaimed() {
        val stale: ParkedCapture?
        synchronized(slotLock) {
            stale = parked
            parked = null
            timeoutTask?.cancel(false)
            timeoutTask = null
        }
        stale?.abortIfUnclaimed()
    }

    private companion object {
        const val HANDOFF_TIMEOUT_MS = 180L
    }
}

/**
 * Low-allocation Android [AudioRecord] capture loop reading 16 kHz mono PCM16 into reusable
 * volatile buffers. Attaches hardware [NoiseSuppressor] when available, tracks clipping stats,
 * supports seamless wake-to-query handoff via [WakeAudioHandoffBridge], and never writes audio to disk.
 */
class AndroidWakeAudioSource(
    private val context: Context,
    private val amplitudeMonitor: AudioAmplitudeMonitor? = null,
    private val handoffBridge: WakeAudioHandoffBridge? = null,
    private val enableNoiseSuppressor: Boolean = true,
    private val leaseManager: MicCaptureLeaseManager = ProcessMicOwnershipGuard.manager,
    private val ownerTag: String = "audio_capture",
    private val isMicOff: () -> Boolean = { AlwaysAliveHealthStore.isMicOff(context) },
    private val hasMicPermission: () -> Boolean = {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
) : WakeAudioCaptureSource {

    private val running = AtomicBoolean(false)
    private var workerRunningFlag: AtomicBoolean? = null
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null
    private var activeSampleRateHz = 16000
    private var activeChunkSink: AtomicReference<(FloatArray, Int) -> Unit>? = null
    private var activeErrorSink: AtomicReference<(String) -> Unit>? = null
    private var activeParkedCapture: WakeAudioHandoffBridge.ParkedCapture? = null
    private var activeLease: MicLease? = null
    @Volatile
    private var preferredSourceMode: VoiceInputSourceMode = VoiceInputSourceMode.AUTO
    @Volatile
    private var sessionEnableNoiseSuppressor: Boolean = enableNoiseSuppressor

    @Volatile
    var captureStats: AudioCaptureStats = AudioCaptureStats()
        private set

    private fun isMicOffFailClosed(): Boolean =
        runCatching { isMicOff() }.getOrDefault(true)

    private fun hasMicPermissionFailClosed(): Boolean =
        runCatching { hasMicPermission() }.getOrDefault(false)

    fun configureCaptureOptions(
        sourceMode: VoiceInputSourceMode,
        attachPlatformNoiseSuppressor: Boolean
    ) {
        preferredSourceMode = sourceMode
        sessionEnableNoiseSuppressor = attachPlatformNoiseSuppressor
    }

    @SuppressLint("MissingPermission")
    override fun start(
        sampleRateHz: Int,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, sampleCount: Int) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (!VoiceSubsystemPolicy.VOICE_ENABLED) {
            onError(VoiceSubsystemPolicy.DISABLED_REASON)
            return false
        }
        // Fail-closed gate: verify durable cross-process mic-off state BEFORE AudioRecord acquisition.
        if (isMicOffFailClosed()) {
            stop()
            onError("Microphone is turned off")
            return false
        }
        if (!hasMicPermissionFailClosed()) {
            stop()
            onError("Microphone permission required")
            return false
        }

        // Fast path: claim already-running AudioRecord from wake handoff with 0 ms gap.
        val reclaimed = handoffBridge?.claim(sampleRateHz, onChunk, onError)
        if (reclaimed != null) {
            val (parked, bridgedChunks) = reclaimed
            val transferredLease = if (parked.lease != null) {
                leaseManager.transfer(parked.lease, toOwnerTag = ownerTag)
            } else {
                leaseManager.acquire(ownerTag)
            }
            if (transferredLease == null) {
                parked.cleanupCallback()
                onError("Microphone already owned by another active capture")
                return false
            }
            stopOwnStateWithoutReleasingReclaimed()
            activeLease = transferredLease
            activeSampleRateHz = sampleRateHz
            audioRecord = parked.audioRecord
            noiseSuppressor = parked.noiseSuppressor
            echoCanceler = parked.echoCanceler
            workerRunningFlag = parked.running
            running.set(true)
            captureThread = parked.threadRef
            activeChunkSink = parked.chunkSink
            activeErrorSink = parked.errorSink
            captureStats = captureStats.copy(
                noiseSuppressorAttached = parked.noiseSuppressor != null,
                echoCancelerAttached = parked.echoCanceler != null,
                seamlessWakeHandoffUsed = true
            )
            // Deliver the few milliseconds buffered while coordinator transitioned to LISTENING.
            for (chunk in bridgedChunks) {
                if (!running.get()) break
                if (isMicOffFailClosed()) {
                    stop()
                    onError("Microphone is turned off")
                    return false
                }
                if (!hasMicPermissionFailClosed()) {
                    stop()
                    onError("Microphone permission revoked")
                    return false
                }
                amplitudeMonitor?.updateFromNormalizedPcm(chunk, chunk.size)
                onChunk(chunk, chunk.size)
                chunk.fill(0f)
            }
            return true
        }

        stop()

        val acquiredLease = leaseManager.acquire(ownerTag)
        if (acquiredLease == null) {
            val currentOwner = leaseManager.currentOwnerTag() ?: "unknown"
            onError("Microphone already in use ($currentOwner)")
            return false
        }
        activeLease = acquiredLease

        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            releaseActiveLease()
            onError("Unsupported audio capture format ($sampleRateHz Hz mono PCM16)")
            return false
        }
        val chunkBytes = chunkSamples * 2
        val bufferBytes = maxOf(minBufBytes, chunkBytes * 4)

        val selectedAudioSource = when (preferredSourceMode) {
            VoiceInputSourceMode.MIC_UNPROCESSED -> MediaRecorder.AudioSource.MIC
            VoiceInputSourceMode.AUTO,
            VoiceInputSourceMode.VOICE_RECOGNITION_RAW -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val selectedSourceLabel = when (selectedAudioSource) {
            MediaRecorder.AudioSource.MIC -> "MIC"
            else -> "VOICE_RECOGNITION"
        }

        val record = try {
            AudioRecord(
                selectedAudioSource,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (e: Exception) {
            releaseActiveLease()
            onError("AudioRecord initialization failed: ${e.message}")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            releaseActiveLease()
            onError("AudioRecord failed to reach initialized state")
            return false
        }

        // Avoid triple-stacking client NoiseSuppressor/AEC on top of hardware VOICE_RECOGNITION DSP
        // (Samsung HAL already attaches hardware NS/AEC on source 6). Only attach client effects when
        // using unprocessed MIC source mode.
        val useClientEffects = preferredSourceMode == VoiceInputSourceMode.MIC_UNPROCESSED
        val ns = if (useClientEffects &&
            sessionEnableNoiseSuppressor &&
            runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        ) {
            runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }.getOrNull()
        } else {
            null
        }

        val aec = if (useClientEffects &&
            runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        ) {
            runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }.getOrNull()
        } else {
            null
        }

        return try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.release() }
                releaseActiveLease()
                onError("AudioRecord failed to enter recording state")
                return false
            }
            activeSampleRateHz = sampleRateHz
            audioRecord = record
            noiseSuppressor = ns
            echoCanceler = aec
            val localRunning = AtomicBoolean(true)
            workerRunningFlag = localRunning
            running.set(true)
            val sinkRef = AtomicReference(onChunk)
            val errRef = AtomicReference(onError)
            activeChunkSink = sinkRef
            activeErrorSink = errRef
            captureStats = AudioCaptureStats(
                audioSourceLabel = selectedSourceLabel,
                noiseSuppressorAttached = ns != null,
                echoCancelerAttached = aec != null,
                clippedFrames = 0L,
                seamlessWakeHandoffUsed = false
            )

            val pcmShort = ShortArray(chunkSamples)
            val normalizedFloat = FloatArray(chunkSamples)
            var peakOverall = 0f
            var noiseFloorRms = 0.0012f
            var maxSpeechRms = 0f
            var agcGain = 1.0f
            var agcInitialized = false
            var totalSamplesTimestamp = 0L
            var micSafetyCheckCounter = 0

            val worker = Thread({
                try {
                    while (localRunning.get()) {
                        micSafetyCheckCounter += 1
                        if (micSafetyCheckCounter >= 5) {
                            micSafetyCheckCounter = 0
                            if (isMicOffFailClosed()) {
                                localRunning.set(false)
                                running.set(false)
                                runCatching { aec?.release() }
                                runCatching { ns?.release() }
                                runCatching { record.stop() }
                                runCatching { record.release() }
                                releaseActiveLease()
                                errRef.get().invoke("Microphone is turned off")
                                break
                            }
                            if (!hasMicPermissionFailClosed()) {
                                localRunning.set(false)
                                running.set(false)
                                runCatching { aec?.release() }
                                runCatching { ns?.release() }
                                runCatching { record.stop() }
                                runCatching { record.release() }
                                releaseActiveLease()
                                errRef.get().invoke("Microphone permission revoked")
                                break
                            }
                        }
                        val read = try {
                            record.read(pcmShort, 0, chunkSamples, AudioRecord.READ_BLOCKING)
                        } catch (_: SecurityException) {
                            localRunning.set(false)
                            running.set(false)
                            runCatching { aec?.release() }
                            runCatching { ns?.release() }
                            runCatching { record.stop() }
                            runCatching { record.release() }
                            releaseActiveLease()
                            errRef.get().invoke("Microphone permission revoked")
                            break
                        }
                        if (!localRunning.get()) break
                        if (read > 0) {
                            totalSamplesTimestamp += read.toLong()
                            var rawSumSq = 0.0
                            var rawMaxAbs = 0f
                            for (i in 0 until read) {
                                val sampleF = pcmShort[i] / PCM16_SCALE
                                normalizedFloat[i] = sampleF
                                rawSumSq += sampleF * sampleF
                                val a = abs(sampleF)
                                if (a > rawMaxAbs) rawMaxAbs = a
                            }
                            val rawChunkRms = sqrt((rawSumSq / read).coerceAtLeast(1e-12)).toFloat()
                            if (!agcInitialized) {
                                noiseFloorRms = rawChunkRms.coerceIn(0.0004f, 0.008f)
                                agcInitialized = true
                            } else if (rawChunkRms < noiseFloorRms * 1.4f) {
                                noiseFloorRms = (noiseFloorRms * 0.78f + rawChunkRms * 0.22f).coerceIn(0.0004f, 0.008f)
                            }

                            // Speech-safe Automatic Gain Control (AGC): boost quiet low-volume speech cleanly
                            // into Sherpa-ONNX / Silero VAD / Whisper dynamic range without amplifying trailing pause hum.
                            val speechMargin = maxOf(0.0015f, noiseFloorRms * 1.55f)
                            val desiredGain = if (rawChunkRms >= speechMargin) {
                                val targetGain = (AGC_TARGET_RMS / rawChunkRms.coerceAtLeast(0.002f)).coerceIn(1.0f, AGC_MAX_GAIN)
                                val ceilingGain = if (rawMaxAbs > 0.01f) (AGC_PEAK_CEILING / rawMaxAbs) else AGC_MAX_GAIN
                                minOf(targetGain, ceilingGain).coerceAtLeast(1.0f)
                            } else {
                                1.0f
                            }
                            agcGain = if (desiredGain < agcGain) {
                                agcGain * 0.28f + desiredGain * 0.72f // fast release so quiet pauses never hold elevated noise gain
                            } else {
                                agcGain * 0.80f + desiredGain * 0.20f // smooth upward boost
                            }

                            var clipped = false
                            var sumSq = 0.0
                            for (i in 0 until read) {
                                val scaled = (normalizedFloat[i] * agcGain).coerceIn(-0.98f, 0.98f)
                                normalizedFloat[i] = scaled
                                if (abs(scaled) >= 0.97f) clipped = true
                                sumSq += scaled * scaled
                                val a = abs(scaled)
                                if (a > peakOverall) peakOverall = a
                            }
                            val chunkRms = sqrt((sumSq / read).coerceAtLeast(1e-12)).toFloat()
                            if (chunkRms > maxSpeechRms) {
                                maxSpeechRms = chunkRms
                            }
                            val rmsDb = (20f * log10(chunkRms.coerceAtLeast(1e-6f)))
                            val floorDb = (20f * log10((noiseFloorRms * agcGain).coerceAtLeast(1e-6f)))
                            val peakSpeechDb = (20f * log10(maxSpeechRms.coerceAtLeast(1e-6f)))
                            val snrDb = (peakSpeechDb - floorDb).coerceAtLeast(0f)
                            captureStats = captureStats.copy(
                                clippedFrames = if (clipped) captureStats.clippedFrames + 1L else captureStats.clippedFrames,
                                peakAmplitude = peakOverall,
                                rmsDb = rmsDb,
                                noiseFloorDb = floorDb,
                                estimatedSnrDb = snrDb
                            )
                            amplitudeMonitor?.updateFromNormalizedPcm(normalizedFloat, read)
                            sinkRef.get().invoke(normalizedFloat, read)
                        } else if (read < 0) {
                            localRunning.set(false)
                            running.set(false)
                            runCatching { aec?.release() }
                            runCatching { ns?.release() }
                            runCatching { record.stop() }
                            runCatching { record.release() }
                            releaseActiveLease()
                            errRef.get().invoke("AudioRecord read error ($read)")
                            break
                        }
                    }
                } finally {
                    pcmShort.fill(0)
                    normalizedFloat.fill(0f)
                    amplitudeMonitor?.reset()
                }
            }, "AmeWakeAudioCapture")
            captureThread = worker
            worker.start()
            true
        } catch (e: SecurityException) {
            running.set(false)
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { record.release() }
            releaseActiveLease()
            onError("Microphone permission denied")
            false
        } catch (e: Exception) {
            running.set(false)
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { record.release() }
            releaseActiveLease()
            onError("Audio capture failure: ${e.message}")
            false
        }
    }

    override fun parkForImmediateHandoff() {
        val bridge = handoffBridge
        val record = audioRecord
        val sinkRef = activeChunkSink
        val errRef = activeErrorSink
        val thread = captureThread
        val sharedRun = workerRunningFlag
        if (isMicOffFailClosed() ||
            !hasMicPermissionFailClosed() ||
            bridge == null || record == null || sinkRef == null || errRef == null || thread == null || sharedRun == null || !sharedRun.get()
        ) {
            stop()
            return
        }
        val ns = noiseSuppressor
        val aec = echoCanceler
        val parkedLease = activeLease?.let { leaseManager.transfer(it, toOwnerTag = "wake_handoff_parked") }
        val parked = WakeAudioHandoffBridge.ParkedCapture(
            sampleRateHz = activeSampleRateHz,
            audioRecord = record,
            noiseSuppressor = ns,
            echoCanceler = aec,
            running = sharedRun,
            threadRef = thread,
            chunkSink = sinkRef,
            errorSink = errRef,
            activeFrames = AtomicInteger(0),
            lease = parkedLease,
            cleanupCallback = {
                sharedRun.set(false)
                running.set(false)
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.stop() }
                runCatching { record.release() }
                leaseManager.release(parkedLease)
                if (thread !== Thread.currentThread()) {
                    runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
                }
            }
        )
        // Detach this instance's references so WakeWordDetector cannot stop the transferred AudioRecord,
        // while keeping bridge watchdog ownership to force-close within 180 ms if unclaimed.
        audioRecord = null
        noiseSuppressor = null
        echoCanceler = null
        captureThread = null
        workerRunningFlag = null
        activeChunkSink = null
        activeErrorSink = null
        activeLease = null
        activeParkedCapture = parked
        sinkRef.set { samples, count -> parked.enqueueBridgeChunk(samples, count) }
        bridge.park(parked)
    }

    override fun abortParkedHandoff() {
        activeParkedCapture?.abortIfUnclaimed()
        activeParkedCapture = null
        handoffBridge?.abortUnclaimed()
    }

    override fun stop() {
        activeParkedCapture?.abortIfUnclaimed()
        activeParkedCapture = null
        workerRunningFlag?.set(false)
        workerRunningFlag = null
        running.set(false)
        val aec = echoCanceler
        echoCanceler = null
        if (aec != null) {
            runCatching { aec.release() }
        }
        val ns = noiseSuppressor
        noiseSuppressor = null
        if (ns != null) {
            runCatching { ns.release() }
        }
        val record = audioRecord
        audioRecord = null
        if (record != null) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
        val thread = captureThread
        captureThread = null
        activeChunkSink = null
        activeErrorSink = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
        }
        releaseActiveLease()
    }

    private fun releaseActiveLease() {
        val lease = activeLease
        activeLease = null
        leaseManager.release(lease)
    }

    private fun stopOwnStateWithoutReleasingReclaimed() {
        val oldRecord = audioRecord
        if (oldRecord != null) {
            workerRunningFlag?.set(false)
            workerRunningFlag = null
            running.set(false)
            runCatching { echoCanceler?.release() }
            runCatching { noiseSuppressor?.release() }
            runCatching { oldRecord.stop() }
            runCatching { oldRecord.release() }
            val oldThread = captureThread
            if (oldThread != null && oldThread !== Thread.currentThread()) {
                runCatching { oldThread.join(STOP_JOIN_TIMEOUT_MS) }
            }
        }
        echoCanceler = null
        noiseSuppressor = null
        audioRecord = null
        captureThread = null
        workerRunningFlag = null
        releaseActiveLease()
    }

    private companion object {
        const val PCM16_SCALE = 32768.0f
        const val STOP_JOIN_TIMEOUT_MS = 300L
        const val AGC_TARGET_RMS = 0.065f
        const val AGC_MAX_GAIN = 8.0f
        const val AGC_PEAK_CEILING = 0.85f
    }
}
