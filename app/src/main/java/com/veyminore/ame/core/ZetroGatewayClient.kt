package com.veyminore.ame.core

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class GatewayState {
    DISCONNECTED,
    CONNECTING,
    AWAITING_SESSION,
    CONNECTED,
    ERROR
}

/**
 * Authenticated outbound-only AME protocol client.
 *
 * The URL must use WSS. Credentials are held in memory and are never logged
 * or embedded in protocol event payloads.
 */
class ZetroGatewayClient(
    private val listener: Listener,
    private val appVersion: String,
    private val deviceId: String = UUID.randomUUID().toString(),
    private val gson: Gson = Gson(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
) {
    interface Listener {
        fun onStateChanged(state: GatewayState, detail: String? = null)
        fun onSessionAccepted(conversationId: String)
        fun onAssistantDelta(text: String)
        fun onAssistantComplete(text: String)
        fun onProtocolError(message: String)
    }

    private var socket: WebSocket? = null
    private var sessionId: String? = null
    private var conversationId: String? = null
    private var outboundSequence = 0L
    private var lastInboundSequence = -1L

    @Synchronized
    fun connect(endpoint: String, bearerToken: String) {
        if (!endpoint.startsWith("wss://", ignoreCase = true)) {
            listener.onStateChanged(GatewayState.ERROR, "A secure WSS endpoint is required")
            return
        }
        if (bearerToken.isBlank()) {
            listener.onStateChanged(GatewayState.ERROR, "A gateway token is required")
            return
        }
        if (socket != null) {
            listener.onStateChanged(GatewayState.ERROR, "A gateway session is already active")
            return
        }

        val nextSessionId = UUID.randomUUID().toString()
        sessionId = nextSessionId
        conversationId = null
        outboundSequence = 0L
        lastInboundSequence = -1L
        listener.onStateChanged(GatewayState.CONNECTING)

        val request = try {
            Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $bearerToken")
                .header("X-AME-Protocol-Version", AmeProtocol.VERSION)
                .build()
        } catch (_: IllegalArgumentException) {
            sessionId = null
            listener.onStateChanged(GatewayState.ERROR, "Invalid gateway URL")
            return
        }

        socket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(this@ZetroGatewayClient) {
                    if (sessionId != nextSessionId) {
                        webSocket.close(1000, "Stale session")
                        return
                    }
                    listener.onStateChanged(GatewayState.AWAITING_SESSION)
                    val payload = JsonObject().apply {
                        addProperty("deviceId", deviceId)
                        addProperty("appVersion", appVersion)
                        add("deviceCapabilities", JsonArray())
                    }
                    sendEventLocked(webSocket, "session.open", payload, null)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                receiveMessage(nextSessionId, text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(this@ZetroGatewayClient) {
                    if (sessionId != nextSessionId) return
                    socket = null
                    conversationId = null
                    sessionId = null
                    listener.onStateChanged(GatewayState.ERROR, "Gateway connection failed")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                synchronized(this@ZetroGatewayClient) {
                    if (sessionId != nextSessionId) return
                    socket = null
                    conversationId = null
                    sessionId = null
                    listener.onStateChanged(GatewayState.DISCONNECTED, reason.ifBlank { null })
                }
            }
        })
    }

    @Synchronized
    fun sendTurn(text: String, locale: String = "en-IN", source: String = "typed"): Boolean {
        val activeSocket = socket ?: return false
        if (conversationId == null || text.isBlank() || text.length > 8_000) return false
        if (source != "typed" && source != "transcribed") return false

        val payload = JsonObject().apply {
            addProperty("text", text)
            addProperty("source", source)
            addProperty("locale", locale)
        }
        val turnId = UUID.randomUUID().toString()
        return sendEventLocked(activeSocket, "user.turn", payload, turnId)
    }

    @Synchronized
    fun close() {
        val activeSocket = socket ?: return
        val payload = JsonObject().apply { addProperty("reason", "user_closed") }
        sendEventLocked(activeSocket, "session.close", payload, null)
        activeSocket.close(1000, "User closed AME session")
        socket = null
        conversationId = null
        sessionId = null
        listener.onStateChanged(GatewayState.DISCONNECTED)
    }

    private fun receiveMessage(expectedSessionId: String, raw: String) {
        synchronized(this) {
            if (sessionId != expectedSessionId) return
            if (raw.length > MAX_EVENT_CHARS) {
                listener.onProtocolError("Gateway event exceeds the 64 KB client limit")
                socket?.close(1009, "Event too large")
                return
            }
            val event = runCatching { gson.fromJson(raw, AmeEvent::class.java) }.getOrNull()
            if (event == null) {
                listener.onProtocolError("Gateway returned an unreadable event")
                return
            }
            val validation = AmeProtocol.validate(event)
            if (!validation.valid) {
                listener.onProtocolError(validation.errors.joinToString())
                return
            }
            if (event.sessionId != expectedSessionId) {
                listener.onProtocolError("Gateway event belongs to another session")
                return
            }
            if (event.sequence <= lastInboundSequence) {
                listener.onProtocolError("Duplicate or out-of-order gateway event")
                return
            }
            lastInboundSequence = event.sequence

            when (event.type) {
                "session.accepted" -> {
                    conversationId = event.payload.get("conversationId").asString
                    listener.onSessionAccepted(conversationId!!)
                    listener.onStateChanged(GatewayState.CONNECTED)
                }
                "assistant.delta" -> listener.onAssistantDelta(event.payload.get("text").asString)
                "assistant.complete" -> listener.onAssistantComplete(event.payload.get("text").asString)
                "session.error" -> {
                    val message = event.payload.get("message").asString
                    listener.onStateChanged(GatewayState.ERROR, message)
                }
                else -> Unit
            }
        }
    }

    private fun sendEventLocked(
        target: WebSocket,
        type: String,
        payload: JsonObject,
        turnId: String?
    ): Boolean {
        val activeSession = sessionId ?: return false
        val event = AmeProtocol.event(
            sessionId = activeSession,
            sequence = outboundSequence++,
            type = type,
            payload = payload,
            turnId = turnId
        )
        val validation = AmeProtocol.validate(event)
        if (!validation.valid) {
            listener.onProtocolError(validation.errors.joinToString())
            return false
        }
        return target.send(gson.toJson(event))
    }

    private companion object {
        const val MAX_EVENT_CHARS = 64 * 1024
    }
}
