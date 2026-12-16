package com.opendroid.ai.core.voice

import android.os.SystemClock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs

/**
 * Optional, explicitly authorized cloud Whisper transcription provider.
 * Uses volatile RAM PCM16 buffers (never writes audio to disk), aborts cleanly on cancel,
 * and never reads credentials unless consent + API key are verified.
 */
class CloudWhisperSpeechProvider(
    private val audioSource: WakeAudioCaptureSource,
    private val okHttpClient: OkHttpClient,
    private val hasMicPermission: () -> Boolean,
    private val clockNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AmeCloudAsrWorker").apply { isDaemon = true }
    }
) : SpeechRecognitionProvider {

    override val backend: ActiveSpeechBackend = ActiveSpeechBackend.CLOUD_WHISPER

    private val lock = ReentrantLock()
    private var activeSessionId = 0L
    private var isCapturing = false
    private var currentOptions = SpeechRecognitionOptions()
    private var pcmShorts = ShortArray(INITIAL_SHORT_CAPACITY)
    private var pcmCount = 0
    private var sawSpeech = false
    private var silentSamplesAfterSpeech = 0
    private var silentSamplesBeforeSpeech = 0

    @Volatile
    private var inFlightCall: Call? = null

    private var onPartialCb: ((String) -> Unit)? = null
    private var onEndOfSpeechCb: (() -> Unit)? = null
    private var onResultCb: ((SpeechTranscriptResult) -> Unit)? = null
    private var onErrorCb: ((String) -> Unit)? = null

    override fun isAvailable(options: SpeechRecognitionOptions): Boolean {
        val consented = options.mode == SpeechProviderMode.CLOUD || options.allowCloudFallback
        return consented && options.cloudApiKey.isNotBlank() && options.isNetworkConnected
    }

    override fun unavailableReason(options: SpeechRecognitionOptions): String = when {
        options.mode != SpeechProviderMode.CLOUD && !options.allowCloudFallback ->
            "Cloud transcription requires explicit owner consent"
        options.cloudApiKey.isBlank() ->
            "Cloud transcription API key is not configured"
        !options.isNetworkConnected ->
            "Network unavailable for cloud transcription"
        else -> ""
    }

    override fun startCapture(
        options: SpeechRecognitionOptions,
        preBufferedPcm: FloatArray?,
        onPartialResult: (String) -> Unit,
        onEndOfSpeech: () -> Unit,
        onResult: (SpeechTranscriptResult) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!hasMicPermission()) {
            onError("Insufficient permissions")
            return
        }
        if (!isAvailable(options)) {
            onError(unavailableReason(options))
            return
        }

        val sessionId: Long
        lock.lock()
        try {
            stopInternalLocked()
            activeSessionId += 1L
            sessionId = activeSessionId
            currentOptions = options
            isCapturing = true
            onPartialCb = onPartialResult
            onEndOfSpeechCb = onEndOfSpeech
            onResultCb = onResult
            onErrorCb = onError

            preBufferedPcm?.takeIf { it.isNotEmpty() }?.let { pre ->
                appendFloatAsPcm16Locked(pre, pre.size)
                sawSpeech = true
            }
        } finally {
            lock.unlock()
        }

        if (sawSpeech) {
            onPartialResult("Listening (Cloud)...")
        }

        val started = audioSource.start(
            sampleRateHz = BundledVadSpec.SAMPLE_RATE_HZ,
            chunkSamples = 1600,
            onChunk = { samples, sampleCount ->
                onAudioChunk(sessionId, samples, sampleCount)
            },
            onError = { err ->
                failSession(sessionId, err)
            }
        )
        if (!started) {
            failSession(sessionId, "Unable to open microphone for cloud transcription")
        }
    }

    internal fun onAudioChunk(sessionId: Long, samples: FloatArray, sampleCount: Int) {
        var shouldUpload = false
        var notifySpeech = false
        var timeout = false
        var permissionMissing = false

        lock.lock()
        try {
            if (!isCapturing || sessionId != activeSessionId) return
            if (!hasMicPermission()) {
                permissionMissing = true
            } else {
                appendFloatAsPcm16Locked(samples, sampleCount)
                val peak = maxAmplitude(samples, sampleCount)
                if (peak >= SPEECH_AMPLITUDE_THRESHOLD) {
                    if (!sawSpeech) {
                        sawSpeech = true
                        notifySpeech = true
                    }
                    silentSamplesAfterSpeech = 0
                    silentSamplesBeforeSpeech = 0
                } else if (sawSpeech) {
                    silentSamplesAfterSpeech += sampleCount
                } else {
                    silentSamplesBeforeSpeech += sampleCount
                }

                when {
                    !sawSpeech && silentSamplesBeforeSpeech >= MAX_INITIAL_SILENCE_SAMPLES -> timeout = true
                    sawSpeech && silentSamplesAfterSpeech >= END_SILENCE_SAMPLES -> shouldUpload = true
                    pcmCount >= MAX_UTTERANCE_SAMPLES -> shouldUpload = true
                }
            }
        } finally {
            lock.unlock()
        }

        if (permissionMissing) {
            failSession(sessionId, "Insufficient permissions")
            return
        }
        if (timeout) {
            failSession(sessionId, "Speech input timeout")
            return
        }
        if (notifySpeech) {
            onPartialCb?.invoke("Listening (Cloud)...")
        }
        if (shouldUpload) {
            triggerUpload(sessionId)
        }
    }

    override fun stopCapture() {
        var sid: Long? = null
        lock.lock()
        try {
            if (isCapturing) sid = activeSessionId
        } finally {
            lock.unlock()
        }
        sid?.let { triggerUpload(it) }
    }

    override fun cancel() {
        lock.lock()
        try {
            activeSessionId += 1L
            stopInternalLocked()
        } finally {
            lock.unlock()
        }
        inFlightCall?.cancel()
        inFlightCall = null
        audioSource.stop()
    }

    override fun releaseResources() {
        cancel()
    }

    private fun triggerUpload(sessionId: Long) {
        val endCb: (() -> Unit)?
        val resCb: ((SpeechTranscriptResult) -> Unit)?
        val errCb: ((String) -> Unit)?
        val options: SpeechRecognitionOptions
        val capturedShorts: ShortArray

        lock.lock()
        try {
            if (!isCapturing || sessionId != activeSessionId) return
            isCapturing = false
            endCb = onEndOfSpeechCb
            resCb = onResultCb
            errCb = onErrorCb
            options = currentOptions
            capturedShorts = if (sawSpeech && pcmCount > 0) pcmShorts.copyOf(pcmCount) else ShortArray(0)
            clearCallbacksLocked()
            clearPcmLocked()
        } finally {
            lock.unlock()
        }

        audioSource.stop()
        endCb?.invoke()

        if (capturedShorts.isEmpty()) {
            errCb?.invoke("No speech detected")
            return
        }

        workerExecutor.execute {
            val wavBytes = encodeWavInMemory(capturedShorts, BundledVadSpec.SAMPLE_RATE_HZ)
            capturedShorts.fill(0)
            val audioDurationMs = (capturedShorts.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ
            if (sessionId != activeSessionId) return@execute

            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    wavBytes.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", options.cloudModel)
                .addFormDataPart("response_format", "verbose_json")
            if (options.languageCode.isNotBlank()) {
                bodyBuilder.addFormDataPart("language", options.languageCode.trim())
            }

            val req = Request.Builder()
                .url(options.cloudEndpointUrl)
                .addHeader("Authorization", "Bearer ${options.cloudApiKey}")
                .post(bodyBuilder.build())
                .build()

            val t0 = clockNanos()
            val call = okHttpClient.newCall(req)
            inFlightCall = call
            try {
                call.execute().use { resp ->
                    if (sessionId != activeSessionId) return@execute
                    if (!resp.isSuccessful) {
                        errCb?.invoke("Cloud transcription failed (HTTP ${resp.code})")
                        return@execute
                    }
                    val obj = Json.parseToJsonElement(resp.body.string()).jsonObject
                    val rawText = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val detLang = obj["language"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val text = PersonalVocabularyPostProcessor.apply(
                        rawText,
                        options.customVocabulary
                    )
                    if (text.isBlank()) {
                        errCb?.invoke("No transcription results found")
                    } else {
                        val infMs = ((clockNanos() - t0) / 1_000_000L).coerceAtLeast(0L)
                        resCb?.invoke(
                            SpeechTranscriptResult(
                                text = text,
                                detectedLanguage = detLang.ifBlank { options.languageCode },
                                backendUsed = ActiveSpeechBackend.CLOUD_WHISPER,
                                inferenceMs = infMs,
                                audioDurationMs = audioDurationMs
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                if (sessionId == activeSessionId) {
                    errCb?.invoke("Cloud transcription network error")
                }
            } finally {
                if (inFlightCall === call) inFlightCall = null
            }
        }
    }

    private fun failSession(sessionId: Long, error: String) {
        var errCb: ((String) -> Unit)? = null
        lock.lock()
        try {
            if (sessionId != activeSessionId || !isCapturing) return
            errCb = onErrorCb
            activeSessionId += 1L
            stopInternalLocked()
        } finally {
            lock.unlock()
        }
        audioSource.stop()
        errCb?.invoke(error)
    }

    private fun appendFloatAsPcm16Locked(samples: FloatArray, sampleCount: Int) {
        val n = sampleCount.coerceIn(0, samples.size)
        val remaining = MAX_UTTERANCE_SAMPLES - pcmCount
        val toCopy = minOf(n, remaining)
        if (toCopy <= 0) return
        val needed = pcmCount + toCopy
        if (needed > pcmShorts.size) {
            val grown = minOf(MAX_UTTERANCE_SAMPLES, maxOf(pcmShorts.size * 2, needed))
            pcmShorts = pcmShorts.copyOf(grown)
        }
        for (i in 0 until toCopy) {
            val clamped = (samples[i] * 32767f).coerceIn(-32768f, 32767f)
            pcmShorts[pcmCount + i] = clamped.toInt().toShort()
        }
        pcmCount += toCopy
    }

    private fun maxAmplitude(samples: FloatArray, count: Int): Float {
        var m = 0f
        for (i in 0 until count.coerceAtMost(samples.size)) {
            val a = abs(samples[i])
            if (a > m) m = a
        }
        return m
    }

    private fun stopInternalLocked() {
        isCapturing = false
        sawSpeech = false
        silentSamplesAfterSpeech = 0
        silentSamplesBeforeSpeech = 0
        clearCallbacksLocked()
        clearPcmLocked()
    }

    private fun clearCallbacksLocked() {
        onPartialCb = null
        onEndOfSpeechCb = null
        onResultCb = null
        onErrorCb = null
    }

    private fun clearPcmLocked() {
        pcmShorts.fill(0)
        pcmCount = 0
    }

    companion object {
        private const val MAX_UTTERANCE_SAMPLES = 16000 * 25
        private const val INITIAL_SHORT_CAPACITY = 16000 * 4
        private const val MAX_INITIAL_SILENCE_SAMPLES = 16000 * 6
        private const val END_SILENCE_SAMPLES = 16000 + 8000 // 1.5s natural pause tolerance
        private const val SPEECH_AMPLITUDE_THRESHOLD = 0.025f

        fun encodeWavInMemory(pcm16: ShortArray, sampleRateHz: Int): ByteArray {
            val dataBytes = pcm16.size * 2
            val out = ByteArrayOutputStream(44 + dataBytes)
            fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
            fun writeIntLE(v: Int) {
                out.write(v and 0xff)
                out.write((v ushr 8) and 0xff)
                out.write((v ushr 16) and 0xff)
                out.write((v ushr 24) and 0xff)
            }
            fun writeShortLE(v: Int) {
                out.write(v and 0xff)
                out.write((v ushr 8) and 0xff)
            }
            writeAscii("RIFF")
            writeIntLE(36 + dataBytes)
            writeAscii("WAVE")
            writeAscii("fmt ")
            writeIntLE(16)
            writeShortLE(1)
            writeShortLE(1)
            writeIntLE(sampleRateHz)
            writeIntLE(sampleRateHz * 2)
            writeShortLE(2)
            writeShortLE(16)
            writeAscii("data")
            writeIntLE(dataBytes)
            for (sample in pcm16) {
                val s = sample.toInt()
                out.write(s and 0xff)
                out.write((s ushr 8) and 0xff)
            }
            return out.toByteArray()
        }
    }
}
