package com.veyminore.ame.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ZetroGatewayClientTest {
    private class RecordingListener : ZetroGatewayClient.Listener {
        var state: GatewayState = GatewayState.DISCONNECTED
        var detail: String? = null

        override fun onStateChanged(state: GatewayState, detail: String?) {
            this.state = state
            this.detail = detail
        }

        override fun onSessionAccepted(conversationId: String) = Unit
        override fun onAssistantDelta(text: String) = Unit
        override fun onAssistantComplete(text: String) = Unit
        override fun onProtocolError(message: String) = Unit
    }

    @Test
    fun rejectsUnencryptedWebSocketEndpoint() {
        val listener = RecordingListener()
        val client = ZetroGatewayClient(listener, appVersion = "0.1.0")

        client.connect("ws://example.test/ame", "test-token")

        assertEquals(GatewayState.ERROR, listener.state)
        assertEquals("A secure WSS endpoint is required", listener.detail)
        assertFalse(client.sendTurn("hello"))
    }

    @Test
    fun rejectsEmptyBearerToken() {
        val listener = RecordingListener()
        val client = ZetroGatewayClient(listener, appVersion = "0.1.0")

        client.connect("wss://example.test/ame", " ")

        assertEquals(GatewayState.ERROR, listener.state)
        assertEquals("A gateway token is required", listener.detail)
    }
}
