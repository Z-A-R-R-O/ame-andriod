package com.veyminore.ame

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.veyminore.ame.core.GatewayState
import com.veyminore.ame.core.OfflineAssistantEngine
import com.veyminore.ame.core.ZetroGatewayClient

private data class ChatMessage(
    val id: Long,
    val text: String,
    val fromUser: Boolean
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AmeTheme {
                AmeScreen()
            }
        }
    }
}

@Composable
private fun AmeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Color(0xFF23483F),
            onPrimary = Color.White,
            background = Color(0xFFF7F8F6),
            surface = Color.White,
            onSurface = Color(0xFF1D2522)
        ),
        content = content
    )
}

@Composable
private fun AmeScreen() {
    val context = LocalContext.current
    val engine = remember { OfflineAssistantEngine() }
    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                id = 1L,
                text = "I'm AME. Push-to-talk and text are ready. Connect ZETRO to enable intelligent responses.",
                fromUser = false
            )
        )
    }

    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Ready") }
    var isListening by remember { mutableStateOf(false) }
    var ttsReady by remember { mutableStateOf(false) }
    var gatewayState by remember { mutableStateOf(GatewayState.DISCONNECTED) }
    var gatewayDetail by remember { mutableStateOf<String?>(null) }
    var gatewayEndpoint by remember { mutableStateOf("wss://") }
    var gatewayToken by remember { mutableStateOf("") }
    var showConnectionSettings by remember { mutableStateOf(false) }
    var pendingSource by remember { mutableStateOf("typed") }
    var streamingMessageId by remember { mutableStateOf<Long?>(null) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else {
            null
        }
    }

    val textToSpeech = remember {
        TextToSpeech(context) { result ->
            ttsReady = result == TextToSpeech.SUCCESS
        }
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val gatewayClient = remember {
        ZetroGatewayClient(
            appVersion = BuildConfig.VERSION_NAME,
            listener = object : ZetroGatewayClient.Listener {
                override fun onStateChanged(state: GatewayState, detail: String?) {
                    mainHandler.post {
                        gatewayState = state
                        gatewayDetail = detail
                        status = detail ?: when (state) {
                            GatewayState.DISCONNECTED -> "ZETRO disconnected"
                            GatewayState.CONNECTING -> "Connecting to ZETRO…"
                            GatewayState.AWAITING_SESSION -> "Waiting for ZETRO session…"
                            GatewayState.CONNECTED -> "ZETRO connected"
                            GatewayState.ERROR -> "ZETRO connection error"
                        }
                    }
                }

                override fun onSessionAccepted(conversationId: String) {
                    mainHandler.post {
                        gatewayState = GatewayState.CONNECTED
                        status = "ZETRO connected"
                    }
                }

                override fun onAssistantDelta(text: String) {
                    mainHandler.post {
                        val id = streamingMessageId ?: System.currentTimeMillis().also {
                            streamingMessageId = it
                            messages.add(ChatMessage(it, "", false))
                        }
                        val index = messages.indexOfFirst { it.id == id }
                        if (index >= 0) {
                            messages[index] = messages[index].copy(
                                text = messages[index].text + text
                            )
                        }
                        status = "ZETRO is responding…"
                    }
                }

                override fun onAssistantComplete(text: String) {
                    mainHandler.post {
                        val id = streamingMessageId
                        val index = if (id == null) -1 else messages.indexOfFirst { it.id == id }
                        if (index >= 0) {
                            messages[index] = messages[index].copy(text = text)
                        } else {
                            messages.add(ChatMessage(System.currentTimeMillis(), text, false))
                        }
                        streamingMessageId = null
                        status = "Ready"
                        if (ttsReady) {
                            textToSpeech.speak(
                                text,
                                TextToSpeech.QUEUE_FLUSH,
                                null,
                                "ame-zetro-response"
                            )
                        }
                    }
                }

                override fun onProtocolError(message: String) {
                    mainHandler.post {
                        status = "Gateway protocol error: $message"
                    }
                }
            }
        )
    }

    DisposableEffect(gatewayClient) {
        onDispose { gatewayClient.close() }
    }

    fun startRecognition() {
        val speechRecognizer = recognizer
        if (speechRecognizer == null) {
            status = "Speech recognition is unavailable on this device"
            return
        }

        val permissionGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!permissionGranted) {
            status = "Microphone permission is required"
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to AME")
        }

        try {
            status = "Listening…"
            isListening = true
            speechRecognizer.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            status = "Could not start speech recognition"
        }
    }

    val microphonePermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startRecognition()
        } else {
            status = "Microphone permission denied. Text input still works."
        }
    }

    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                status = "Listening…"
            }

            override fun onBeginningOfSpeech() {
                status = "Listening…"
            }

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                isListening = false
                status = "Processing speech…"
            }

            override fun onError(error: Int) {
                isListening = false
                status = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected. Try again."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out. Try again."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                    else -> "Speech recognition stopped. You can retry or type."
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val spokenText = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()

                if (spokenText.isNotBlank()) {
                    draft = spokenText
                    pendingSource = "transcribed"
                    status = "Transcript ready"
                } else {
                    status = "No speech detected. Try again."
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partialText = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partialText.isNotBlank()) {
                    draft = partialText
                    pendingSource = "transcribed"
                    status = "Listening…"
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        onDispose {
            recognizer?.cancel()
            recognizer?.destroy()
        }
    }

    DisposableEffect(textToSpeech) {
        onDispose {
            textToSpeech.stop()
            textToSpeech.shutdown()
        }
    }

    fun sendMessage() {
        val outgoing = draft.trim()
        if (outgoing.isEmpty()) return

        if (gatewayState == GatewayState.CONNECTING ||
            gatewayState == GatewayState.AWAITING_SESSION
        ) {
            status = "Wait for the ZETRO session to become ready"
            return
        }

        val source = pendingSource
        if (gatewayState == GatewayState.CONNECTED) {
            if (!gatewayClient.sendTurn(outgoing, source = source)) {
                status = "Could not send this turn. Your draft is still here."
                return
            }

            messages.add(ChatMessage(System.currentTimeMillis(), outgoing, true))
            draft = ""
            pendingSource = "typed"
            status = "Sent to ZETRO"
            return
        }

        messages.add(ChatMessage(System.currentTimeMillis(), outgoing, true))
        draft = ""
        pendingSource = "typed"

        val response = engine.respond(outgoing)
        messages.add(
            ChatMessage(
                id = System.currentTimeMillis() + 1,
                text = response.text,
                fromUser = false
            )
        )
        status = "ZETRO disconnected"

        if (ttsReady) {
            textToSpeech.speak(
                response.text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "ame-local-response"
            )
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFFF7F8F6)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "AME",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF17221E)
                    )
                    Text(
                        text = "Your voice assistant",
                        fontSize = 13.sp,
                        color = Color(0xFF68736D)
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xFFE8EDE9)
                ) {
                    Text(
                        text = when (gatewayState) {
                            GatewayState.CONNECTED -> "ZETRO connected"
                            GatewayState.CONNECTING, GatewayState.AWAITING_SESSION -> "Connecting…"
                            GatewayState.ERROR -> "Connection error"
                            GatewayState.DISCONNECTED -> "ZETRO offline"
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        color = Color(0xFF52645B),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = status,
                color = if (isListening || gatewayState == GatewayState.CONNECTED) Color(0xFF23483F) else Color(0xFF78817B),
                fontSize = 13.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(onClick = { showConnectionSettings = !showConnectionSettings }) {
                Text(if (showConnectionSettings) "Hide connection" else "Connect ZETRO")
            }

            if (showConnectionSettings) {
                OutlinedTextField(
                    value = gatewayEndpoint,
                    onValueChange = { gatewayEndpoint = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Secure gateway URL (wss://)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = gatewayToken,
                    onValueChange = { gatewayToken = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Gateway token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (gatewayState == GatewayState.CONNECTED ||
                                gatewayState == GatewayState.CONNECTING ||
                                gatewayState == GatewayState.AWAITING_SESSION
                            ) {
                                gatewayClient.close()
                            } else {
                                gatewayClient.connect(gatewayEndpoint.trim(), gatewayToken)
                                gatewayToken = ""
                            }
                        },
                        enabled = gatewayState != GatewayState.CONNECTING &&
                            gatewayState != GatewayState.AWAITING_SESSION
                    ) {
                        Text(
                            if (gatewayState == GatewayState.CONNECTED) "Disconnect"
                            else "Connect"
                        )
                    }
                    if (gatewayDetail != null) {
                        Text(gatewayDetail!!, fontSize = 11.sp, color = Color(0xFF78817B))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (message.fromUser) {
                            Arrangement.End
                        } else {
                            Arrangement.Start
                        }
                    ) {
                        Surface(
                            color = if (message.fromUser) Color(0xFFE5EEE8) else Color.White,
                            shape = RoundedCornerShape(18.dp),
                            shadowElevation = 1.dp
                        ) {
                            Text(
                                text = message.text,
                                modifier = Modifier
                                    .fillMaxWidth(0.88f)
                                    .padding(14.dp),
                                color = Color(0xFF202923),
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    pendingSource = "typed"
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Message AME…") },
                shape = RoundedCornerShape(18.dp),
                maxLines = 4
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        if (isListening) {
                            recognizer?.stopListening()
                            isListening = false
                            status = "Listening stopped"
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED

                            if (granted) {
                                startRecognition()
                            } else {
                                microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isListening) "Stop listening" else "Talk")
                }

                Button(
                    onClick = ::sendMessage,
                    enabled = draft.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Send")
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Microphone starts only when you tap Talk.",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                color = Color(0xFF8A938D),
                fontSize = 11.sp
            )
        }
    }
}
