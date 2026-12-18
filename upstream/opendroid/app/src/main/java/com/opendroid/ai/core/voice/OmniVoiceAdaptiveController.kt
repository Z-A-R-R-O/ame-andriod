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
    val hasExpressiveCues: Boolean,
    val hardThermalSafetyBlocked: Boolean = false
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
    private val EMOTION_IMPORTANT_REGEX = Regex(
        """\b(?:a+w+|thank\s+you+|hmm+|really|miss\s+you|proud\s+of|sorry|care|goodnight|love)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isHardThermalBlocked(telemetry: ThermalTelemetrySnapshot): Boolean =
        thermalPolicy.isHardThermalOrMemoryEmergency(telemetry)

    fun isGpuThermalEmergency(telemetry: ThermalTelemetrySnapshot): Boolean =
        thermalPolicy.isGpuThermalEmergency(telemetry)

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
        explicitAudition: Boolean = false,
        preferLowLatency: Boolean = false
    ): AdaptiveInferenceDecision {
        // Hard thermal/RAM safety is NEVER bypassed by explicitAudition, explicitMode, or disabled autoAdapt.
        val hardSafety = thermalPolicy.isHardThermalOrMemoryEmergency(telemetry)
        val zone = thermalPolicy.evaluate(telemetry, autoAdaptEnabled = autoAdaptEnabled || hardSafety)
        val fallbackActive = hardSafety || thermalPolicy.isKokoroFallbackActive()
        val hasExpressiveTags = EXPRESSIVE_CUE_REGEX.containsMatchIn(sampleText)
        val hasRichEmotion = hasExpressiveTags || EMOTION_IMPORTANT_REGEX.containsMatchIn(sampleText)
        val cleanWordCount = sampleText
            .replace(EXPRESSIVE_CUE_REGEX, " ")
            .trim()
            .split(Regex("""\s+"""))
            .count { it.isNotBlank() }

        if (hardSafety || (fallbackActive && !explicitAudition)) {
            val reason = when {
                telemetry.lowMemoryFlag || telemetry.availableRamMb < VoiceThermalPolicy.CRITICAL_MIN_FREE_RAM_MB ->
                    "Low available memory (${telemetry.availableRamMb} MB)"
                zone == ThermalZone.CRITICAL || hardSafety ->
                    "Hard thermal protection active (osThermal=${telemetry.osThermalStatus}, bat=${telemetry.batteryTempC ?: "NA"}°C)"
                else ->
                    "Sustained OmniVoice RTF drift recovered to Kokoro CPU/GPU"
            }
            return AdaptiveInferenceDecision(
                effectiveMode = OmniVoiceGenerationMode.PROTECTION,
                steps = 4,
                cfgScheduleMode = CfgScheduleMode.EVEN_ODD,
                guidanceScale = 2.0f,
                preferCompactAnchor = true,
                recommendFallbackToKokoro = true,
                fallbackReason = reason,
                thermalZone = ThermalZone.CRITICAL,
                hasExpressiveCues = hasExpressiveTags,
                hardThermalSafetyBlocked = hardSafety
            )
        }

        val resolvedMode = when {
            explicitAudition && requestedMode != OmniVoiceGenerationMode.AUTO -> requestedMode
            autoAdaptEnabled && zone == ThermalZone.HOT && requestedMode !in setOf(
                OmniVoiceGenerationMode.INSTANT,
                OmniVoiceGenerationMode.ULTRA
            ) -> OmniVoiceGenerationMode.PROTECTION
            requestedMode != OmniVoiceGenerationMode.AUTO -> requestedMode
            hasExpressiveTags -> OmniVoiceGenerationMode.NATURAL
            cleanWordCount <= 5 && zone == ThermalZone.HOT -> OmniVoiceGenerationMode.PROTECTION
            else -> OmniVoiceGenerationMode.NATURAL
        }

        // ANGELIC II + HEARTBEAT ULTRA:
        // - Emotionally important NATURAL speech when COOL (non-INSTANT or deep emotional/audition) ->
        //   Full RVQ + FULL CFG (6 steps, D_FULL_FULL_6, or 8 steps with explicit cues, G_FULL_FULL_8).
        //   Never pair Full RVQ + EVEN_ODD 6 steps (verified collapse on S24 ablation).
        // - Interactive INSTANT live conversation (`preferLowLatency = true`, non-audition) or WARM/casual ->
        //   Compact RVQ + EVEN_ODD (5-6 steps) so first meaningful speech onset stays ~1-2s while keeping
        //   verified soft-angelic identity consistency.
        val useEmotionalFullProfile = !preferLowLatency &&
            zone == ThermalZone.COOL &&
            resolvedMode == OmniVoiceGenerationMode.NATURAL &&
            hasRichEmotion

        val steps = when (resolvedMode) {
            OmniVoiceGenerationMode.INSTANT, OmniVoiceGenerationMode.PROTECTION -> 5
            OmniVoiceGenerationMode.NATURAL -> when {
                preferLowLatency && (zone != ThermalZone.COOL || !hasExpressiveTags) -> 5
                preferLowLatency -> 6
                hasExpressiveTags && zone == ThermalZone.COOL -> 8
                else -> 6
            }
            OmniVoiceGenerationMode.EXPRESSIVE -> if (zone == ThermalZone.WARM) 6 else 8
            OmniVoiceGenerationMode.ULTRA -> 16
            OmniVoiceGenerationMode.AUTO -> 6
        }

        val cfgMode = when {
            resolvedMode == OmniVoiceGenerationMode.EXPRESSIVE ||
                resolvedMode == OmniVoiceGenerationMode.ULTRA ||
                useEmotionalFullProfile -> CfgScheduleMode.FULL
            else -> CfgScheduleMode.EVEN_ODD
        }

        val compactAnchor = !(resolvedMode == OmniVoiceGenerationMode.EXPRESSIVE ||
            resolvedMode == OmniVoiceGenerationMode.ULTRA ||
            useEmotionalFullProfile)

        return AdaptiveInferenceDecision(
            effectiveMode = resolvedMode,
            steps = steps,
            cfgScheduleMode = cfgMode,
            guidanceScale = 2.0f,
            preferCompactAnchor = compactAnchor,
            recommendFallbackToKokoro = false,
            fallbackReason = null,
            thermalZone = zone,
            hasExpressiveCues = hasExpressiveTags,
            hardThermalSafetyBlocked = false
        )
    }
}
