package com.opendroid.ai.core.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.util.Locale

class WakeWordDetector(private val context: Context) : WakeWordEnginePort {

    private var speechRecognizer: SpeechRecognizer? = null
    private var intent: Intent? = null
    private var onWakeWordDetectedCallback: (() -> Unit)? = null
    private var onFailureCallback: ((String) -> Unit)? = null
    private var isListening = false
    private var activeSessionId = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val restartRunnable = Runnable {
        startSpeechListening(activeSessionId)
    }

    init {
        initializeRecognizer()
    }

    private fun initializeRecognizer() {
        intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
    }

    fun startListening(onWakeWordDetected: () -> Unit) {
        startListening(onWakeWordDetected, {})
    }

    override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
        runOnMain {
            if (!hasMicPermission()) {
                stopListeningInternal()
                onFailure("Microphone permission required")
                return@runOnMain
            }
            activeSessionId += 1L
            val sessionId = activeSessionId
            onWakeWordDetectedCallback = onWakeDetected
            onFailureCallback = onFailure
            isListening = true
            startSpeechListening(sessionId)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun startSpeechListening(sessionId: Long) {
        if (!isListening || sessionId != activeSessionId) return
        if (!hasMicPermission()) {
            val failure = onFailureCallback
            stopListeningInternal()
            failure?.invoke("Microphone permission revoked")
            return
        }

        // Clean up previous instance before creating a new one
        cleanupRecognizer()

        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            try {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            } catch (e: Exception) {
                scheduleRestart(sessionId)
                return
            }
        } else {
            scheduleRestart(sessionId)
            return
        }

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                if (sessionId != activeSessionId || !isListening) return
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || !hasMicPermission()) {
                    val failure = onFailureCallback
                    stopListeningInternal()
                    failure?.invoke("Insufficient microphone permissions")
                    return
                }
                scheduleRestart(sessionId)
            }

            override fun onResults(results: Bundle?) {
                if (sessionId != activeSessionId || !isListening) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (matches != null) {
                    for (match in matches) {
                        if (matchesAmeWakePhrase(match)) {
                            triggerWakeWord(sessionId)
                            return
                        }
                    }
                }
                scheduleRestart(sessionId)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionId != activeSessionId || !isListening) return
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (matches != null) {
                    for (match in matches) {
                        if (matchesAmeWakePhrase(match)) {
                            triggerWakeWord(sessionId)
                            return
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            scheduleRestart(sessionId)
        }
    }

    private fun matchesAmeWakePhrase(match: String): Boolean =
        match.contains("hey ameila", ignoreCase = true) ||
            match.contains("ameila", ignoreCase = true) ||
            match.contains("uh-may-la", ignoreCase = true) ||
            match.contains("hey ame", ignoreCase = true) ||
            match.contains("ah-meh", ignoreCase = true) ||
            match.contains("ah meh", ignoreCase = true) ||
            match.equals("ame", ignoreCase = true)

    private fun triggerWakeWord(sessionId: Long) {
        if (sessionId != activeSessionId || !isListening) return
        val callback = onWakeWordDetectedCallback
        // Release wake capture immediately once triggered; coordinator decides when standby resumes.
        stopListeningInternal()
        callback?.invoke()
    }

    private fun scheduleRestart(sessionId: Long) {
        handler.removeCallbacks(restartRunnable)
        if (isListening && sessionId == activeSessionId && hasMicPermission()) {
            // Post restart with 1000ms delay to let the audio system settle and prevent rapid flickering/beeping
            handler.postDelayed(restartRunnable, 1000)
        }
    }

    private fun cleanupRecognizer() {
        try {
            speechRecognizer?.stopListening()
        } catch (e: Exception) {}
        try {
            speechRecognizer?.destroy()
        } catch (e: Exception) {}
        speechRecognizer = null
    }

    private fun stopListeningInternal() {
        isListening = false
        activeSessionId += 1L
        handler.removeCallbacks(restartRunnable)
        cleanupRecognizer()
        onWakeWordDetectedCallback = null
        onFailureCallback = null
    }

    override fun stopListening() {
        runOnMain {
            stopListeningInternal()
        }
    }

    override fun destroy() {
        stopListening()
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            handler.post(action)
        }
    }
}
