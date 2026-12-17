package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Adaptive computational quality profile (Operation VELOCITY Section 11).
 * For Kokoro White, GPU OpenCL inference stays warm across all profiles; for diffusion
 * research models (OmniVoice), controls iterative step budget.
 */
enum class VelocityPerformanceProfile(
    val id: String,
    val label: String,
    val targetSteps: Int,
    val description: String
) {
    INSTANT("instant", "Instant", 4, "Fastest latency for brief everyday turns"),
    EVERYDAY("everyday", "Everyday", 8, "Balanced emotional clarity and responsiveness"),
    EXPRESSIVE("expressive", "Expressive", 16, "Richer prosodic detail for emotional moments"),
    ULTRA("ultra", "Ultra (Dev)", 32, "Maximum audition fidelity for comparison renders")
}

data class CadenceDirective(
    val targetVocalRate: Float,
    val prePauseMs: Int,
    val postPauseMs: Int,
    val shapedClauseText: String,
    val cadenceReason: String
)

/**
 * CADENCE Engine (Operation WHITE VI):
 * Modulates speaking pace, breath pauses, and transitional rhythm contextually without
 * altering neural GPU inference latency or falsely inflating RTF metrics.
 */
object CadencePacingEngine {

    private val DASH_PAUSE_REGEX = Regex("""\s*(?:—|--|\.\.\.)\s*""")
    private val COMFORT_SOFTEN_BANG = Regex("""!+""")
    private val EXCITED_MARKERS = Regex("""\b(?:yes+|yay+|amazing|awesome|finally|oh my|wait+|really)\b|[?!]{1,}$""", RegexOption.IGNORE_CASE)
    private val THOUGHTFUL_MARKERS = Regex("""^(?:hmm+|mm+|well+|actually|let me|wait)\b""", RegexOption.IGNORE_CASE)

    fun planClauseCadence(
        clauseText: String,
        emotion: TentativeEmotion,
        personalityMode: AmePersonalityMode,
        clauseIndex: Int,
        totalClauses: Int,
        profileConfig: PersonalityProfileConfig = PersonalityProfileConfig()
    ): CadenceDirective {
        if (!profileConfig.cadenceEnabled) {
            return CadenceDirective(
                targetVocalRate = 1.0f,
                prePauseMs = 0,
                postPauseMs = 0,
                shapedClauseText = clauseText,
                cadenceReason = "steady_disabled"
            )
        }

        val intensity = (profileConfig.expressionIntensity * profileConfig.vocalExpressiveness).coerceIn(0f, 1f)
        val isComfort = emotion == TentativeEmotion.SAD ||
            emotion == TentativeEmotion.WORRIED ||
            emotion == TentativeEmotion.CONCERN ||
            emotion == TentativeEmotion.DISAPPOINTED ||
            emotion == TentativeEmotion.TIRED ||
            personalityMode == AmePersonalityMode.CARING ||
            personalityMode == AmePersonalityMode.CALM
        val isExcited = emotion == TentativeEmotion.EXCITED ||
            emotion == TentativeEmotion.SURPRISE ||
            personalityMode == AmePersonalityMode.CELEBRATION
        val isPlayful = emotion == TentativeEmotion.PLAYFUL ||
            emotion == TentativeEmotion.AMUSEMENT ||
            personalityMode == AmePersonalityMode.PLAYFUL
        val isFocused = emotion == TentativeEmotion.FOCUSED || personalityMode == AmePersonalityMode.FOCUSED

        var rateDelta = when {
            isComfort -> -0.075f * (0.5f + 0.5f * intensity)
            personalityMode == AmePersonalityMode.THOUGHTFUL -> -0.050f * (0.5f + 0.5f * intensity)
            personalityMode == AmePersonalityMode.STORYTELLING -> -0.030f * intensity
            isExcited -> +0.065f * (0.5f + 0.5f * intensity)
            isPlayful -> +0.035f * (0.5f + 0.5f * intensity)
            isFocused -> +0.015f
            else -> 0.0f
        }

        if (clauseIndex > 0 && clauseIndex == totalClauses - 1 && !isExcited) {
            // Natural phrase-final relaxation at the end of multi-clause turns
            rateDelta -= 0.025f
        }
        if (EXCITED_MARKERS.containsMatchIn(clauseText) && !isComfort && !isFocused) {
            rateDelta += 0.020f
        }

        val baseBias = profileConfig.conversationalPacing.rateBias
        val vocalRate = (baseBias + rateDelta).coerceIn(0.89f, 1.09f)

        val prePauseMs = when {
            clauseIndex == 0 -> 0
            THOUGHTFUL_MARKERS.containsMatchIn(clauseText) -> 130
            isComfort -> 115
            else -> 0
        }

        val postPauseMs = if (!profileConfig.naturalPausesEnabled) {
            0
        } else {
            val basePost = when {
                isComfort -> 175
                personalityMode == AmePersonalityMode.THOUGHTFUL -> 165
                personalityMode == AmePersonalityMode.STORYTELLING -> 145
                isFocused -> 65
                isExcited -> 50
                isPlayful -> 60
                else -> 90
            }
            val punctuationBoost = when {
                clauseText.endsWith("...") -> 65
                clauseText.endsWith("?") -> 35
                else -> 0
            }
            (basePost + punctuationBoost).coerceIn(EmotionalAudioComposer.MIN_PAUSE_MS, EmotionalAudioComposer.MAX_PAUSE_MS)
        }

        var shaped = clauseText.replace(DASH_PAUSE_REGEX, ", ").trim()
        if (isComfort) {
            shaped = shaped.replace(COMFORT_SOFTEN_BANG, ".")
        }

        val reason = when {
            isComfort -> "comfort_soft_slow"
            isExcited -> "excited_brisk"
            isPlayful -> "playful_lively"
            personalityMode == AmePersonalityMode.THOUGHTFUL -> "reflective_measured"
            isFocused -> "focused_clean"
            else -> "everyday_warm"
        }

        return CadenceDirective(
            targetVocalRate = vocalRate,
            prePauseMs = prePauseMs,
            postPauseMs = postPauseMs,
            shapedClauseText = shaped.ifBlank { clauseText },
            cadenceReason = reason
        )
    }
}

/**
 * Pitch-preserving Hann-windowed WSOLA time-scale processor on 24 kHz mono PCM.
 * Modulates speaking duration cleanly within [0.88x..1.12x] without pitch shifting
 * (zero chipmunk/deep distortion) and without reloading OpenCL GPU Kokoro sessions.
 *
 * Raw neural synthesis duration is ALWAYS measured before invoking this scaler.
 */
object CadenceAudioTimeScaler {

    private const val WIN_MS = 28
    private const val SEARCH_MS = 6

    fun applyPitchPreservingRate(
        samples: FloatArray,
        sampleRateHz: Int,
        targetRate: Float
    ): FloatArray {
        val clampedRate = targetRate.coerceIn(0.86f, 1.15f)
        if (samples.size < (sampleRateHz / 4) || kotlin.math.abs(clampedRate - 1.0f) < 0.025f) {
            return samples
        }

        val winSize = ((sampleRateHz * WIN_MS) / 1000).let { if (it % 2 == 0) it else it + 1 }.coerceAtLeast(128)
        val hopOut = winSize / 2
        val hopInFloat = hopOut * clampedRate
        val searchRadius = ((sampleRateHz * SEARCH_MS) / 1000).coerceAtLeast(16)

        val estOutLen = (samples.size / clampedRate).roundToInt() + winSize
        val out = FloatArray(estOutLen)
        val norm = FloatArray(estOutLen)
        val window = FloatArray(winSize) { i ->
            (0.5f * (1f - cos((2.0 * PI * i) / (winSize - 1)))).toFloat()
        }

        var inPos = 0.0
        var outPos = 0
        val maxInStart = samples.size - winSize

        while (inPos.roundToInt() <= maxInStart && outPos + winSize <= estOutLen) {
            val nominal = inPos.roundToInt()
            val bestOffset = if (outPos == 0) {
                nominal
            } else {
                findBestCorrelationOffset(
                    src = samples,
                    nominalStart = nominal,
                    maxStart = maxInStart,
                    radius = searchRadius,
                    ref = out,
                    refStart = outPos,
                    overlapLen = hopOut
                )
            }

            for (i in 0 until winSize) {
                val w = window[i]
                out[outPos + i] += samples[bestOffset + i] * w
                norm[outPos + i] += w
            }
            inPos += hopInFloat
            outPos += hopOut
        }

        val finalLen = (outPos + hopOut).coerceAtMost(estOutLen)
        val result = FloatArray(finalLen)
        for (i in 0 until finalLen) {
            val d = norm[i]
            result[i] = if (d > 1e-4f) (out[i] / d).coerceIn(-1f, 1f) else 0f
        }
        return result
    }

    private fun findBestCorrelationOffset(
        src: FloatArray,
        nominalStart: Int,
        maxStart: Int,
        radius: Int,
        ref: FloatArray,
        refStart: Int,
        overlapLen: Int
    ): Int {
        val lo = (nominalStart - radius).coerceAtLeast(0)
        val hi = (nominalStart + radius).coerceAtMost(maxStart)
        var bestIdx = nominalStart.coerceIn(0, maxStart)
        var bestScore = Float.NEGATIVE_INFINITY
        // Coarse step=2 search for fast mobile execution (~<1.5ms per clause)
        for (cand in lo..hi step 2) {
            var dot = 0f
            var idx = 0
            while (idx < overlapLen) {
                dot += src[cand + idx] * ref[refStart + idx]
                idx += 2
            }
            if (dot > bestScore) {
                bestScore = dot
                bestIdx = cand
            }
        }
        return bestIdx
    }
}
