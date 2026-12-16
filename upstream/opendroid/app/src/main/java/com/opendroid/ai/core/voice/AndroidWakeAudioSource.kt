package com.opendroid.ai.core.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-allocation Android [AudioRecord] capture loop reading 16 kHz mono PCM16 into reusable
 * volatile buffers. Never persists microphone audio to disk and fails closed without permission.
 */
class AndroidWakeAudioSource(
    private val context: Context,
    private val amplitudeMonitor: AudioAmplitudeMonitor? = null
) : WakeAudioCaptureSource {

    private val running = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @SuppressLint("MissingPermission")
    override fun start(
        sampleRateHz: Int,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, sampleCount: Int) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            onError("Microphone permission required")
            return false
        }

        stop()

        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            onError("Unsupported audio capture format ($sampleRateHz Hz mono PCM16)")
            return false
        }
        val chunkBytes = chunkSamples * 2
        val bufferBytes = maxOf(minBufBytes, chunkBytes * 4)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (e: Exception) {
            onError("AudioRecord initialization failed: ${e.message}")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            onError("AudioRecord failed to reach initialized state")
            return false
        }

        return try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.release() }
                onError("AudioRecord failed to enter recording state")
                return false
            }
            audioRecord = record
            running.set(true)

            val pcmShort = ShortArray(chunkSamples)
            val normalizedFloat = FloatArray(chunkSamples)

            val worker = Thread({
                try {
                    while (running.get()) {
                        val read = record.read(pcmShort, 0, chunkSamples, AudioRecord.READ_BLOCKING)
                        if (!running.get()) break
                        if (read > 0) {
                            for (i in 0 until read) {
                                normalizedFloat[i] = pcmShort[i] / PCM16_SCALE
                            }
                            amplitudeMonitor?.updateFromNormalizedPcm(normalizedFloat, read)
                            onChunk(normalizedFloat, read)
                        } else if (read < 0) {
                            onError("AudioRecord read error ($read)")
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
            runCatching { record.release() }
            onError("Microphone permission denied")
            false
        } catch (e: Exception) {
            running.set(false)
            runCatching { record.release() }
            onError("Audio capture failure: ${e.message}")
            false
        }
    }

    override fun stop() {
        running.set(false)
        val record = audioRecord
        audioRecord = null
        if (record != null) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
        val thread = captureThread
        captureThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
        }
    }

    private companion object {
        const val PCM16_SCALE = 32768.0f
        const val STOP_JOIN_TIMEOUT_MS = 300L
    }
}
