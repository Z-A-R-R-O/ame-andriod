package com.veyminore.ame.core

import com.google.gson.JsonObject
import java.time.OffsetDateTime
import java.util.UUID

data class AmeEvent(
    val protocolVersion: String,
    val eventId: String,
    val sessionId: String,
    val turnId: String?,
    val sequence: Long,
    val timestamp: String,
    val type: String,
    val payload: JsonObject
)

data class AmeValidation(
    val valid: Boolean,
    val errors: List<String>
)

object AmeProtocol {
    const val VERSION = "0.1"

    private val eventTypes = setOf(
        "session.open",
        "session.accepted",
        "session.close",
        "transcript.partial",
        "user.turn",
        "assistant.delta",
        "assistant.complete",
        "capability.proposed",
        "approval.required",
        "approval.decided",
        "capability.execute",
        "capability.result",
        "session.error"
    )

    fun event(
        sessionId: String,
        sequence: Long,
        type: String,
        payload: JsonObject,
        turnId: String? = null
    ): AmeEvent = AmeEvent(
        protocolVersion = VERSION,
        eventId = UUID.randomUUID().toString(),
        sessionId = sessionId,
        turnId = turnId,
        sequence = sequence,
        timestamp = OffsetDateTime.now().toString(),
        type = type,
        payload = payload
    )

    fun validate(event: AmeEvent): AmeValidation {
        val errors = mutableListOf<String>()
        fun require(condition: Boolean, message: String) {
            if (!condition) errors += message
        }
        fun string(name: String, max: Int = 512): String? {
            val value = event.payload.get(name)
            if (value == null || value.isJsonNull || !value.isJsonPrimitive || !value.asJsonPrimitive.isString) {
                return null
            }
            return value.asString.takeIf { it.isNotBlank() && it.length <= max }
        }
        fun objectField(name: String): Boolean {
            val value = event.payload.get(name)
            return value != null && value.isJsonObject
        }
        fun bool(name: String): Boolean {
            val value = event.payload.get(name)
            return value != null && value.isJsonPrimitive && value.asJsonPrimitive.isBoolean
        }

        require(event.protocolVersion == VERSION, "Unsupported AME protocol version")
        require(event.eventId.isNotBlank() && event.eventId.length <= 160, "Invalid eventId")
        require(event.sessionId.isNotBlank() && event.sessionId.length <= 160, "Invalid sessionId")
        require(event.sequence >= 0, "Invalid sequence")
        require(event.type in eventTypes, "Unsupported event type")
        require(runCatching { OffsetDateTime.parse(event.timestamp) }.isSuccess, "Invalid timestamp")

        when (event.type) {
            "session.accepted" -> {
                require(string("conversationId", 160) != null, "Missing conversationId")
                require(string("serverTime", 80) != null, "Missing serverTime")
            }
            "assistant.delta" -> {
                val value = event.payload.get("text")
                require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString, "Invalid assistant delta text")
            }
            "assistant.complete" -> require(string("text", 32_000) != null, "Missing assistant response text")
            "session.error" -> {
                require(string("code", 100) != null, "Missing error code")
                require(string("message", 1_000) != null, "Missing error message")
                require(bool("retryable"), "Missing retryable flag")
            }
            "capability.execute" -> {
                require(string("executionId", 160) != null, "Missing executionId")
                require(string("capabilityId", 160)?.matches(Regex("[a-z][a-z0-9]*(\\.[a-z][a-z0-9_]*)+")) == true, "Invalid capabilityId")
                require(objectField("input"), "Missing capability input")
                require(string("grantId", 160) != null, "Missing grantId")
                require(string("expiresAt", 80) != null, "Missing grant expiry")
                require(bool("requiresApproval"), "Missing requiresApproval flag")
                val requiresApproval = event.payload.get("requiresApproval")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.asBoolean == true
                if (requiresApproval) {
                    require(string("approvalId", 160) != null, "Missing approvalId")
                    require(string("requestDigest", 256) != null, "Missing requestDigest")
                }
            }
        }

        return AmeValidation(errors.isEmpty(), errors)
    }
}
