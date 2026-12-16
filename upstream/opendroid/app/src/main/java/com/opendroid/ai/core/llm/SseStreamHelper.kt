package com.opendroid.ai.core.llm

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import com.opendroid.ai.core.llm.error.toSafeProviderException
import com.opendroid.ai.core.llm.providers.ProviderResponseParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException

/**
 * Shared HTTP streaming (SSE / NDJSON) helper for [LLMProvider] implementations.
 *
 * Emits incremental tokens directly off OkHttp [BufferedSource] without artificial delays,
 * while transparently falling back to single-shot JSON parsing when a server or test fixture
 * returns `application/json` instead of `text/event-stream`.
 */
object SseStreamHelper {

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun streamOpenAiChat(
        client: OkHttpClient,
        endpointUrl: String,
        request: LLMRequest,
        selectedModel: String,
        providerName: String,
        apiKey: String?,
        errorProvider: ProviderErrorDetail.Provider,
        extraHeaders: Map<String, String> = emptyMap(),
        emptyErrorMessage: String = "Empty streaming response body from $providerName"
    ): Flow<String> {
        val bodyMap = mutableMapOf<String, Any>(
            "model" to selectedModel,
            "messages" to request.messages.toOpenAIMessages(request.systemPrompt),
            "temperature" to request.temperature,
            "max_tokens" to request.maxTokens,
            "stream" to true
        )
        if (request.responseFormat == ResponseFormat.JSON) {
            bodyMap["response_format"] = mapOf("type" to "json_object")
        }
        val reqBuilder = Request.Builder()
            .url(endpointUrl)
            .header("Accept", "text/event-stream")
            .post(gson.toJson(bodyMap).toRequestBody(jsonMediaType))
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        val knownSecrets = listOfNotNull(apiKey?.takeIf { it.isNotBlank() })
        return streamSseOrJsonFallback(
            client = client,
            httpRequest = reqBuilder.build(),
            onHttpError = { response ->
                response.toSafeProviderException(
                    provider = errorProvider,
                    request = request,
                    knownSecrets = knownSecrets
                )
            },
            extractSseDelta = ::extractOpenAiDelta,
            extractFallbackJson = { body ->
                ProviderResponseParser.openAiChatCompletion(body, providerName, selectedModel).content
            },
            emptyErrorMessage = emptyErrorMessage
        )
    }

    fun streamSseOrJsonFallback(
        client: OkHttpClient,
        httpRequest: Request,
        onHttpError: (Response) -> Throwable,
        extractSseDelta: (dataLine: String) -> String?,
        extractFallbackJson: (body: String) -> String,
        emptyErrorMessage: String
    ): Flow<String> = flow {
        val call = client.newCall(httpRequest)
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw onHttpError(response)
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val source: BufferedSource = response.body.source()
                if (contentType.contains("text/event-stream")) {
                    var emittedAny = false
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val trimmed = line.trimStart()
                        if (!trimmed.startsWith("data:")) continue
                        val payload = trimmed.removePrefix("data:").trim()
                        if (payload == "[DONE]" || payload.isEmpty()) continue
                        val delta = extractSseDelta(payload)
                        if (!delta.isNullOrEmpty()) {
                            emittedAny = true
                            emit(delta)
                        }
                    }
                    if (!emittedAny) {
                        throw IOException(emptyErrorMessage)
                    }
                } else {
                    val body = source.readUtf8()
                    val trimmedStart = body.trimStart()
                    if (trimmedStart.startsWith("data:")) {
                        var emittedAny = false
                        for (line in body.lineSequence()) {
                            val t = line.trimStart()
                            if (!t.startsWith("data:")) continue
                            val payload = t.removePrefix("data:").trim()
                            if (payload == "[DONE]" || payload.isEmpty()) continue
                            val delta = extractSseDelta(payload)
                            if (!delta.isNullOrEmpty()) {
                                emittedAny = true
                                emit(delta)
                            }
                        }
                        if (!emittedAny) {
                            throw IOException(emptyErrorMessage)
                        }
                    } else {
                        val text = extractFallbackJson(body)
                        if (text.isNotEmpty()) {
                            emit(text)
                        } else {
                            throw IOException(emptyErrorMessage)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } finally {
            cancelHook?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    fun streamNdjsonOrJsonFallback(
        client: OkHttpClient,
        httpRequest: Request,
        onHttpError: (Response) -> Throwable,
        extractNdjsonDelta: (jsonLine: String) -> String?,
        extractFallbackJson: (body: String) -> String,
        emptyErrorMessage: String
    ): Flow<String> = flow {
        val call = client.newCall(httpRequest)
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw onHttpError(response)
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val source: BufferedSource = response.body.source()
                if (contentType.contains("x-ndjson") || contentType.contains("jsonl")) {
                    var emittedAny = false
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val delta = extractNdjsonDelta(line)
                        if (!delta.isNullOrEmpty()) {
                            emittedAny = true
                            emit(delta)
                        }
                    }
                    if (!emittedAny) throw IOException(emptyErrorMessage)
                } else {
                    val body = source.readUtf8()
                    if (body.isBlank()) throw IOException(emptyErrorMessage)
                    val lines = body.lineSequence().filter { it.isNotBlank() }.toList()
                    if (lines.size > 1) {
                        var emittedAny = false
                        for (line in lines) {
                            val delta = extractNdjsonDelta(line)
                            if (!delta.isNullOrEmpty()) {
                                emittedAny = true
                                emit(delta)
                            }
                        }
                        if (!emittedAny) throw IOException(emptyErrorMessage)
                    } else {
                        val text = extractFallbackJson(body)
                        if (text.isNotEmpty()) emit(text) else throw IOException(emptyErrorMessage)
                    }
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }.flowOn(Dispatchers.IO)

    fun extractOpenAiDelta(payloadJson: String): String? = runCatching {
        val obj = gson.fromJson(payloadJson, JsonObject::class.java) ?: return@runCatching null
        val choices = obj.getAsJsonArray("choices") ?: return@runCatching null
        if (choices.size() == 0) return@runCatching null
        val first = choices[0].asJsonObject
        val delta = first.getAsJsonObject("delta")
        delta?.get("content")?.takeIf { !it.isJsonNull }?.asString
            ?: first.getAsJsonObject("message")?.get("content")?.takeIf { !it.isJsonNull }?.asString
    }.getOrNull()

    fun extractGeminiSseDelta(payloadJson: String): String? = runCatching {
        val obj = gson.fromJson(payloadJson, JsonObject::class.java) ?: return@runCatching null
        val candidates = obj.getAsJsonArray("candidates") ?: return@runCatching null
        if (candidates.size() == 0) return@runCatching null
        val contentObj = candidates[0].asJsonObject.getAsJsonObject("content") ?: return@runCatching null
        val parts = contentObj.getAsJsonArray("parts") ?: return@runCatching null
        val sb = StringBuilder()
        for (part in parts) {
            val partObj = part.asJsonObject
            if (partObj.get("thought")?.asBoolean == true) continue
            val t = partObj.get("text")?.takeIf { !it.isJsonNull }?.asString
            if (!t.isNullOrEmpty()) sb.append(t)
        }
        sb.toString().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun extractClaudeSseDelta(payloadJson: String): String? = runCatching {
        val obj = gson.fromJson(payloadJson, JsonObject::class.java) ?: return@runCatching null
        val type = obj.get("type")?.asString.orEmpty()
        if (type == "content_block_delta") {
            val delta = obj.getAsJsonObject("delta")
            if (delta?.get("type")?.asString == "text_delta") {
                return@runCatching delta.get("text")?.takeIf { !it.isJsonNull }?.asString
            }
        }
        null
    }.getOrNull()

    fun extractOllamaNdjsonDelta(lineJson: String): String? = runCatching {
        val obj = gson.fromJson(lineJson, JsonObject::class.java) ?: return@runCatching null
        obj.getAsJsonObject("message")?.get("content")?.takeIf { !it.isJsonNull }?.asString
    }.getOrNull()

    fun extractCohereSseDelta(payloadJson: String): String? = runCatching {
        val obj = gson.fromJson(payloadJson, JsonObject::class.java) ?: return@runCatching null
        val type = obj.get("type")?.asString.orEmpty()
        if (type == "content-delta") {
            return@runCatching obj.getAsJsonObject("delta")
                ?.getAsJsonObject("message")
                ?.getAsJsonObject("content")
                ?.get("text")
                ?.takeIf { !it.isJsonNull }
                ?.asString
        }
        null
    }.getOrNull()
}
