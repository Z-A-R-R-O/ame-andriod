package com.opendroid.ai.core.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class CapturingProviderForIdentityTest(override val name: String) : LLMProvider {
    override val availableModels: List<String> = emptyList()
    var lastCapturedRequest: LLMRequest? = null

    override suspend fun complete(request: LLMRequest): LLMResponse {
        lastCapturedRequest = request
        return LLMResponse(content = "ok", tokensUsed = 1, model = request.model ?: "default", provider = name, latencyMs = 1L)
    }

    override fun streamComplete(request: LLMRequest): Flow<String> {
        lastCapturedRequest = request
        return flowOf("ok")
    }

    override suspend fun isAvailable(): Boolean = true
}
