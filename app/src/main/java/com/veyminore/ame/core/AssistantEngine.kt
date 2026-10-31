package com.veyminore.ame.core

data class AssistantResponse(
    val text: String,
    val isLocalFallback: Boolean
)

/**
 * Small seam between the Android UI and the intelligence provider.
 * The ZETRO-backed implementation will replace the local alpha engine.
 */
interface AssistantEngine {
    fun respond(userText: String): AssistantResponse
}

class OfflineAssistantEngine : AssistantEngine {
    override fun respond(userText: String): AssistantResponse {
        require(userText.isNotBlank()) { "userText must not be blank" }

        return AssistantResponse(
            text = "I heard you. ZETRO is not connected yet, so intelligent responses are not available.",
            isLocalFallback = true
        )
    }
}
