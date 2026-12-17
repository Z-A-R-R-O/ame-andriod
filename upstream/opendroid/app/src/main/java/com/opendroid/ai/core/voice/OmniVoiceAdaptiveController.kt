package com.opendroid.ai.core.voice

/**
 * Per-turn adaptive inference configuration resolved by [OmniVoiceAdaptiveController].
 */
data class AdaptiveInferenceDecision(
    val effectiveMode: OmniVoiceGenerationMode,
    val steps: Int,
    val cfgScheduleMode: CfgScheduleMode,
    val guidanceScale: Float,
    val preferCompactAnchor: Boolean,
    val recommendFallbackToKokoro: Boolean,
    val fallbackReason: String?,
    val thermalZone: ThermalZone,
    val hasExpressiveCues: Boolean
)

/**
 * Selects per-utterance OmniVoice generation parameters (`INSTANT` / `NATURAL` / `EXPRESSIVE` /
 * `ULTRA` / `PROTECTION`), compact vs full `.rvq` speaker reference anchors, and response-boundary
 * fallback to LiteRT GPU Kokoro White when thermals or sustained RTF degrade.
 *
 * Strictly enforces response-boundary stability: [evaluateForTurn] is sampled once at response start
 * so Ame's voice never switches engines mid-sentence.
 */
class OmniVoiceAdaptiveController(
    private val thermalPolicy: VoiceThermalPolicy = VoiceThermalPolicy()
) {
    private val EXPRESSIVE_CUE_REGEX = Regex(
        """\[(laughter|sigh|confirmation-en|question-[a-z]+|surprise-[a-z]+|dissatisfaction-hnn)]"""
    )

    fun recordTurnMetrics(audioDurationMs: Long, totalSynthMs: Long) {
        if (audioDurationMs <= 100L || totalSynthMs <= 0L) return
        val rtf = totalSynthMs.toFloat() / audioDurationMs.toFloat()
        thermalPolicy.recordSynthesisTurn(rtf)
    }

    fun recentAverageRtf(): Float? = thermalPolicy.recentAverageRtf()

    fun currentThermalZone(): ThermalZone = thermalPolicy.currentThermalZone()

    fun isKokoroFallbackActive(): Boolean = thermalPolicy.isKokoroFallbackActive()

    fun resetThermalState() {
        thermalPolicy.resetTelemetry()
    }

    /**
     * Computes step count, CFG schedule, compact vs full anchor selection, and fallback recommendation
     * for one complete turn or audition sample.
     */
    fun evaluateForTurn(
        sampleText: String,
        requestedMode: OmniVoiceGenerationMode,
        telemetry: ThermalTelemetrySnapshot,
        autoAdaptEnabled: Boolean = true,
        explicitAudition: Boolean = false
    ): AdaptiveInferenceDecision {
        val zone = thermalPolicy.evaluate(telemetry, autoAdaptEnabled = autoAdaptEnabled && !explicitAudition)
        val fallbackActive = thermalPolicy.isKokoroFallbackActive()
        val hasExpressiveTags = EXPRESSIVE_CUE_REGEX.containsMatchIn(sampleText)
        val cleanWordCount = sampleText
            .replace(EXPRESSIVE_CUE_REGEX, " ")
            .trim()
            .split(Regex("""\s+"""))
            .count { it.isNotBlank() }

        if (fallbackActive && !explicitAudition) {
            val reason = when {
                telemetry.lowMemoryFlag || telemetry.availableRamMb < VoiceThermalPolicy.CRITICAL_MIN_FREE_RAM_MB ->
                    "Low available memory (${telemetry.availableRamMb} MB)"
                zone == ThermalZone.CRITICAL ->
                    "Device thermal protection active (${telemetry.batteryTempC ?: "OS"}°C)"
                else ->
                    "Sustained OmniVoice RTF drift recovered to Kokoro GPU"
            }
            return AdaptiveInferenceDecision(
                effectiveMode = OmniVoiceGenerationMode.PROTECTION,
                steps = 4,
                cfgScheduleMode = CfgScheduleMode.EVEN_ODD,
                guidanceScale = 2.0f,
                preferCompactAnchor = true,
                recommendFallbackToKokoro = true,
                fallbackReason = reason,
                thermalZone = zone,
                hasExpressiveCues = hasExpressiveTags
            )
        }

        val resolvedMode = when {
            explicitAudition && requestedMode != OmniVoiceGenerationMode.AUTO -> requestedMode
            autoAdaptEnabled && zone == ThermalZone.HOT && requestedMode !in setOf(
                OmniVoiceGenerationMode.INSTANT,
                OmniVoiceGenerationMode.ULTRA
            ) -> OmniVoiceGenerationMode.PROTECTION
            requestedMode != OmniVoiceGenerationMode.AUTO -> requestedMode
            // AUTO policy backed by physical S24 whisper/RTF measurements:
            // - Plain ultra-short commands -> 4 steps EVEN_ODD (~1.1s, RTF ~0.46)
            // - Expressive turns with nonverbal tags -> 8 steps EVEN_ODD for clean laughter/sigh delivery
            // - Everyday conversational turns -> 6 steps EVEN_ODD (~1.6s, RTF ~0.68)
            hasExpressiveTags -> OmniVoiceGenerationMode.NATURAL
            cleanWordCount <= 5 && zone == ThermalZone.HOT -> OmniVoiceGenerationMode.PROTECTION
            else -> OmniVoiceGenerationMode.NATURAL
        }

        val steps = when (resolvedMode) {
            OmniVoiceGenerationMode.INSTANT, OmniVoiceGenerationMode.PROTECTION -> 5
            OmniVoiceGenerationMode.NATURAL -> if (hasExpressiveTags && zone == ThermalZone.COOL) 8 else 6
            OmniVoiceGenerationMode.EXPRESSIVE -> if (zone == ThermalZone.WARM) 6 else 8
            OmniVoiceGenerationMode.ULTRA -> 16
            OmniVoiceGenerationMode.AUTO -> 6
        }

        val cfgMode = when (resolvedMode) {
            OmniVoiceGenerationMode.EXPRESSIVE,
            OmniVoiceGenerationMode.ULTRA -> CfgScheduleMode.FULL
            else -> CfgScheduleMode.EVEN_ODD
        }

        val compactAnchor = resolvedMode in setOf(
            OmniVoiceGenerationMode.INSTANT,
            OmniVoiceGenerationMode.NATURAL,
            OmniVoiceGenerationMode.PROTECTION
        )

        return AdaptiveInferenceDecision(
            effectiveMode = resolvedMode,
            steps = steps,
            cfgScheduleMode = cfgMode,
            guidanceScale = 2.0f,
            preferCompactAnchor = compactAnchor,
            recommendFallbackToKokoro = false,
            fallbackReason = null,
            thermalZone = zone,
            hasExpressiveCues = hasExpressiveTags
        )
    }
}
