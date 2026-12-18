package com.opendroid.ai.core.personality

import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.voice.ExpressiveSpeechRenderer
import com.opendroid.ai.core.voice.SpokenTextPreparer

/**
 * Unified, validated output envelope shared across cognitive engines (NEXUS, PRISM ULTRA, ORIGIN)
 * before display persistence and RESONANCE audio dispatch.
 *
 * Separates expressive visual display text (e.g., "Heeyyy Zarrooo!") from clean phonetic-safe
 * spoken text while stripping un-speakable JSON, tool payloads, or raw stack-trace artifacts.
 */
data class ValidatedResponseEnvelope(
    val displayText: String,
    val spokenText: String,
    val tentativeEmotion: TentativeEmotion,
    val personalityMode: AmePersonalityMode,
    val providerName: String,
    val modelId: String,
    val latencyMs: Long = 0L,
    val tokensUsed: Int = 0,
    val usedFallback: Boolean = false,
    val executedToolSummary: String? = null,
    val policyChecksPassed: Boolean = true
) {
    companion object {
        fun buildFrom(
            rawText: String,
            providerName: String,
            modelId: String,
            emotionalContext: EmotionalContextEstimate? = null,
            personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
            latencyMs: Long = 0L,
            tokensUsed: Int = 0,
            usedFallback: Boolean = false,
            executedToolSummary: String? = null,
            responseFormat: ResponseFormat = ResponseFormat.TEXT,
            userAskedHeritage: Boolean = false
        ): ValidatedResponseEnvelope {
            val rawSanitizedDisplay = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(
                rawText = rawText,
                responseFormat = responseFormat,
                userAskedHeritage = userAskedHeritage
            )
            val sanitizedDisplay = if (responseFormat == ResponseFormat.JSON || rawSanitizedDisplay.startsWith("{")) {
                rawSanitizedDisplay
            } else {
                EnglishOutputPolicy.enforceAssistantText(rawSanitizedDisplay)
            }
            val emotion = emotionalContext?.tentativeEmotion ?: TentativeEmotion.NEUTRAL
            val mode = when {
                personalityConfig.professionalMode -> AmePersonalityMode.FOCUSED
                emotionalContext != null -> emotionalContext.recommendedMode
                else -> personalityConfig.preferredDefaultMode
            }
            val safeSpeakable = if (responseFormat == ResponseFormat.JSON || sanitizedDisplay.startsWith("{")) {
                "Here is the structured update on screen, Zarro."
            } else {
                val preCleaned = SpokenTextPreparer.prepareForSpeech(sanitizedDisplay)
                if (preCleaned.isBlank()) {
                    ""
                } else {
                    ExpressiveSpeechRenderer.render(
                        rawResponseText = preCleaned,
                        emotion = emotion,
                        personalityMode = mode,
                        expressivenessIntensity = personalityConfig.vocalExpressiveness,
                        forKokoroBackend = false
                    ).normalizedSpokenText
                }
            }

            return ValidatedResponseEnvelope(
                displayText = sanitizedDisplay,
                spokenText = safeSpeakable,
                tentativeEmotion = emotion,
                personalityMode = mode,
                providerName = providerName,
                modelId = modelId,
                latencyMs = latencyMs,
                tokensUsed = tokensUsed,
                usedFallback = usedFallback,
                executedToolSummary = executedToolSummary,
                policyChecksPassed = sanitizedDisplay.isNotBlank()
            )
        }
    }
}
