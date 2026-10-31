package com.veyminore.ame.core

import com.google.gson.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmeProtocolTest {
    @Test
    fun acceptsValidSessionAcceptedEvent() {
        val payload = JsonObject().apply {
            addProperty("conversationId", "conversation-1")
            addProperty("serverTime", "2026-10-31T12:00:00Z")
        }
        val event = AmeProtocol.event("session-1", 0, "session.accepted", payload)

        assertTrue(AmeProtocol.validate(event).valid)
    }

    @Test
    fun rejectsCapabilityExecutionWithoutScopedGrant() {
        val payload = JsonObject().apply {
            addProperty("executionId", "execution-1")
            addProperty("capabilityId", "timer.create")
            add("input", JsonObject())
            addProperty("expiresAt", "2026-10-31T12:10:00Z")
            addProperty("requiresApproval", true)
            addProperty("approvalId", "approval-1")
            addProperty("requestDigest", "digest-1")
        }
        val event = AmeProtocol.event("session-1", 1, "capability.execute", payload)

        val result = AmeProtocol.validate(event)
        assertFalse(result.valid)
        assertTrue(result.errors.any { it.contains("grantId") })
    }

    @Test
    fun rejectsUnknownProtocolVersion() {
        val payload = JsonObject().apply {
            addProperty("text", "hello")
        }
        val valid = AmeProtocol.event("session-1", 0, "assistant.delta", payload)
        val altered = valid.copy(protocolVersion = "9.9")

        assertFalse(AmeProtocol.validate(altered).valid)
    }
}
