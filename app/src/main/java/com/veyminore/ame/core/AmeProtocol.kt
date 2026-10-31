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

        val payload = event.payload
        if (payload == null) {
            return AmeValidation(false, listOf("Event payload must be an object"))
        }

        fun value(name: String) = payload.get(name)

        fun string(name: String, max: Int = 512): String? {
            val item = value(name)
            if (item == null || item.isJsonNull || !item.isJsonPrimitive || !item.asJsonPrimitive.isString) {
                return null
            }
            return item.asString.takeIf { it.isNotBlank() && it.length <= max }
        }

        fun text(name: String, max: Int): Boolean {
            val item = value(name)
            return item != null && item.isJsonPrimitive &&
                item.asJsonPrimitive.isString && item.asString.length <= max
        }

        fun objectField(name: String): Boolean {
            val item = value(name)
            return item != null && item.isJsonObject
        }

        fun bool(name: String): Boolean {
            val item = value(name)
            return item != null && item.isJsonPrimitive && item.asJsonPrimitive.isBoolean
        }

        fun oneOf(name: String, allowed: Set<String>): Boolean =
            string(name, 40)?.let { it in allowed } == true

        fun stringArray(name: String): Boolean {
            val item = value(name)
            if (item == null || !item.isJsonArray || item.asJsonArray.size() > 64) return false
            return item.asJsonArray.all {
                it.isJsonPrimitive && it.asJsonPrimitive.isString &&
                    it.asString.isNotBlank() && it.asString.length <= 128
            }
        }

        fun isoDate(name: String): Boolean {
            val date = string(name, 80) ?: return false
            return runCatching { OffsetDateTime.parse(date) }.isSuccess
        }

        fun capabilityId(): Boolean =
            string("capabilityId", 160)
                ?.matches(Regex("[a-z][a-z0-9]*(\\.[a-z][a-z0-9_]*)+")) == true

        require(event.protocolVersion == VERSION, "Unsupported AME protocol version")
        require(event.eventId.isNotBlank() && event.eventId.length <= 160, "Invalid eventId")
        require(event.sessionId.isNotBlank() && event.sessionId.length <= 160, "Invalid sessionId")
        require(event.sequence >= 0, "Invalid sequence")
        require(event.type in eventTypes, "Unsupported event type")
        require(runCatching { OffsetDateTime.parse(event.timestamp) }.isSuccess, "Invalid timestamp")

        when (event.type) {
            "session.open" -> {
                require(string("deviceId", 160) != null, "Missing deviceId")
                require(string("appVersion", 80) != null, "Missing appVersion")
                require(stringArray("deviceCapabilities"), "Invalid deviceCapabilities")
            }
            "session.accepted" -> {
                require(string("conversationId", 160) != null, "Missing conversationId")
                require(isoDate("serverTime"), "Invalid serverTime")
                require(value("capabilities") == null || stringArray("capabilities"), "Invalid capabilities")
            }
            "session.close" -> require(string("reason", 160) != null, "Missing close reason")
            "transcript.partial" -> {
                require(text("text", 8_000), "Invalid transcript text")
                require(string("locale", 40) != null, "Missing transcript locale")
            }
            "user.turn" -> {
                require(string("text", 8_000) != null, "Missing user turn text")
                require(oneOf("source", setOf("typed", "transcribed")), "Invalid user turn source")
                require(string("locale", 40) != null, "Missing user turn locale")
            }
            "assistant.delta" -> require(text("text", 8_000), "Invalid assistant delta text")
            "assistant.complete" -> require(string("text", 32_000) != null, "Missing assistant response text")
            "capability.proposed" -> {
                require(string("executionId", 160) != null, "Missing executionId")
                require(capabilityId(), "Invalid capabilityId")
                require(string("summary", 1_000) != null, "Missing capability summary")
                require(oneOf("risk", setOf("low", "medium", "high")), "Invalid capability risk")
            }
            "approval.required" -> {
                require(string("approvalId", 160) != null, "Missing approvalId")
                require(string("executionId", 160) != null, "Missing executionId")
                require(capabilityId(), "Invalid capabilityId")
                require(string("summary", 1_000) != null, "Missing approval summary")
                require(isoDate("expiresAt"), "Invalid approval expiry")
                require(string("requestDigest", 256) != null, "Missing requestDigest")
            }
            "approval.decided" -> {
                require(string("approvalId", 160) != null, "Missing approvalId")
                require(string("executionId", 160) != null, "Missing executionId")
                require(oneOf("decision", setOf("approved", "denied")), "Invalid approval decision")
                require(string("requestDigest", 256) != null, "Missing requestDigest")
            }
            "capability.execute" -> {
                require(string("executionId", 160) != null, "Missing executionId")
                require(capabilityId(), "Invalid capabilityId")
                require(objectField("input"), "Missing capability input")
                require(string("grantId", 160) != null, "Missing grantId")
                require(isoDate("expiresAt"), "Invalid grant expiry")
                require(bool("requiresApproval"), "Missing requiresApproval flag")
                val requiresApproval = value("requiresApproval")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.asBoolean == true
                if (requiresApproval) {
                    require(string("approvalId", 160) != null, "Missing approvalId")
                    require(string("requestDigest", 256) != null, "Missing requestDigest")
                }
            }
            "capability.result" -> {
                require(string("executionId", 160) != null, "Missing executionId")
                require(oneOf("state", setOf("completed", "failed", "cancelled", "unknown")), "Invalid action state")
                require(oneOf("effect", setOf("not_attempted", "executed", "failed", "unknown")), "Invalid effect state")
                require(oneOf("verification", setOf("not_requested", "verified", "unverified", "unknown")), "Invalid verification state")
                require(value("output") == null || objectField("output"), "Invalid result output")
                if (value("error") != null) {
                    require(objectField("error"), "Invalid result error")
                    val error = value("error")
                    if (error != null && error.isJsonObject) {
                        val code = error.asJsonObject.get("code")
                        val message = error.asJsonObject.get("message")
                        require(code != null && code.isJsonPrimitive && code.asJsonPrimitive.isString && code.asString.isNotBlank() && code.asString.length <= 100, "Invalid result error code")
                        require(message != null && message.isJsonPrimitive && message.asJsonPrimitive.isString && message.asString.isNotBlank() && message.asString.length <= 1_000, "Invalid result error message")
                    }
                }
            }
            "session.error" -> {
                require(string("code", 100) != null, "Missing error code")
                require(string("message", 1_000) != null, "Missing error message")
                require(bool("retryable"), "Missing retryable flag")
            }
        }

        return AmeValidation(errors.isEmpty(), errors)
    }
}
