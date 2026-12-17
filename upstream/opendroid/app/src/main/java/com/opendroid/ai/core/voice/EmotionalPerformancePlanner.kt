package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.EmotionalReactionPlan
import com.opendroid.ai.core.personality.EmotionalReactionSituation
import com.opendroid.ai.core.personality.TentativeEmotion

enum class NonverbalVocalCue(val label: String) {
    NONE("none"),
    LAUGH("laugh"),
    GIGGLE("giggle"),
    CHUCKLE("chuckle"),
    SIGH("sigh"),
    BREATH("breath"),
    GASP("gasp"),
    HUMMING("humming"),
    AFFECTIONATE_AWW("affectionate_aww")
}

enum class VocalEnergy(val label: String) {
    SOFT("soft"),
    CALM("calm"),
    WARM("warm"),
    LIVELY("lively"),
    ENERGETIC("energetic")
}

data class VoicePerformanceSegment(
    val clauseText: String,
    val emotion: TentativeEmotion,
    val vocalEnergy: VocalEnergy,
    val speakingRateMultiplier: Float,
    val pauseAfterMs: Int,
    val nonverbalCue: NonverbalVocalCue,
    val hasSustainedVowel: Boolean
)

data class VoicePerformancePlan(
    val displayedText: String,
    val spokenText: String,
    val capabilityProfile: VoiceBackendCapabilityProfile,
    val segments: List<VoicePerformanceSegment>,
    val overallEmotion: TentativeEmotion,
    val overallMode: AmePersonalityMode,
    val expressivenessIntensity: Float,
    val strippedInternalTagCount: Int,
    val usedNativeExpressionTags: Boolean,
    val hasSustainedElongations: Boolean,
    val transitionArcSummary: String
) {
    val recommendedClausePauseMs: Int
        get() = segments.firstOrNull()?.pauseAfterMs ?: 80

    val recommendedRateMultiplier: Float
        get() = segments.firstOrNull()?.speakingRateMultiplier ?: 1.0f
}

/**
 * Operation SOUL Emotional Performance Planner.
 *
 * Cleanly separates:
 * 1. Displayed conversation text (preserved for UI readability).
 * 2. Spoken linguistic content (phoneme-aware, stripped of hidden tags/markdown).
 * 3. Bounded, capability-verified [VoicePerformancePlan] (pacing, pause arcs, vocal cues).
 *
 * Compatible with streamed LLM clauses: callers can plan single clauses via [planClause]
 * without buffering an entire assistant turn.
 */
object EmotionalPerformancePlanner {

    private val LAUGH_DETECTOR = Regex("""\b(?:hahaha+|hehe+|ha\s+ha+|he\s+he+)\b""", RegexOption.IGNORE_CASE)
    private val GIGGLE_DETECTOR = Regex("""\b(?:hehe+|he\s+he+)\b""", RegexOption.IGNORE_CASE)
    private val AWW_DETECTOR = Regex("""\b(?:aww+|aaww+)\b""", RegexOption.IGNORE_CASE)
    private val HMM_DETECTOR = Regex("""\b(?:hmm+)\b""", RegexOption.IGNORE_CASE)
    private val GASP_DETECTOR = Regex("""\b(?:whaat+|whaa+t|oooh+|ohhh+)\b|[?!]{2}""", RegexOption.IGNORE_CASE)
    private val SUSTAINED_VOWEL_DETECTOR = Regex(
        """\b(?:a+w{3,}|h+m{3,}|y+e+s{3,}|no{3,}|o+h{3,}|oo+h+|he+y{3,}|hi{3,}|you{3,}|cute{3,}|zar+o{3,}|really{3,}|wait{3,}|night{3,}|whaa+t)\b""",
        RegexOption.IGNORE_CASE
    )

    fun plan(
        rawText: String,
        emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
        personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
        expressivenessIntensity: Float = 0.70f,
        capabilityProfile: VoiceBackendCapabilityProfile = VoiceCapabilityRegistry.LITERT_KOKORO_GPU,
        reactionPlan: EmotionalReactionPlan? = null
    ): VoicePerformancePlan {
        val clampedIntensity = expressivenessIntensity.coerceIn(0f, 1f)
        val isChatterbox = capabilityProfile.architecture == TtsModelArchitecture.CHATTERBOX_TURBO
        val enableSupertonicTags = capabilityProfile.architecture == TtsModelArchitecture.SUPERTONIC_3 &&
            (capabilityProfile.supportsNatively(VoiceCapability.NATIVE_LAUGHTER) ||
                capabilityProfile.supportsNatively(VoiceCapability.NATIVE_SIGHING))
        val forKokoro = capabilityProfile.architecture == TtsModelArchitecture.KOKORO_82M

        val rendered = ExpressiveSpeechRenderer.render(
            rawResponseText = rawText,
            emotion = emotion,
            personalityMode = personalityMode,
            expressivenessIntensity = clampedIntensity,
            forKokoroBackend = forKokoro,
            enableNativeExpressionTags = enableSupertonicTags,
            allowSustainedPhonemes = !isChatterbox,
            enableChatterboxTags = isChatterbox
        )

        val clauses = SherpaKokoroTtsEngine.splitIntoSpokenSentences(rendered.normalizedSpokenText)
            .ifEmpty { listOf(rendered.normalizedSpokenText).filter { it.isNotBlank() } }

        val segments = clauses.mapIndexed { idx, clause ->
            buildSegment(
                clauseText = clause,
                rawSourceText = rawText,
                clauseIndex = idx,
                totalClauses = clauses.size,
                emotion = emotion,
                mode = personalityMode,
                intensity = clampedIntensity,
                capabilityProfile = capabilityProfile
            )
        }

        val hasElong = SUSTAINED_VOWEL_DETECTOR.containsMatchIn(rawText)
        val arc = reactionPlan?.suggestedMoodArc ?: "${emotion.label} -> ${personalityMode.label.lowercase()}"

        return VoicePerformancePlan(
            displayedText = rendered.displayedText,
            spokenText = rendered.normalizedSpokenText,
            capabilityProfile = capabilityProfile,
            segments = segments,
            overallEmotion = emotion,
            overallMode = personalityMode,
            expressivenessIntensity = clampedIntensity,
            strippedInternalTagCount = rendered.metadata.strippedInternalTagCount,
            usedNativeExpressionTags = rendered.metadata.usedNativeExpressionTags,
            hasSustainedElongations = hasElong,
            transitionArcSummary = arc
        )
    }

    fun planClause(
        rawClauseText: String,
        emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
        personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
        expressivenessIntensity: Float = 0.70f,
        capabilityProfile: VoiceBackendCapabilityProfile = VoiceCapabilityRegistry.LITERT_KOKORO_GPU
    ): VoicePerformancePlan = plan(
        rawText = rawClauseText,
        emotion = emotion,
        personalityMode = personalityMode,
        expressivenessIntensity = expressivenessIntensity,
        capabilityProfile = capabilityProfile
    )

    private fun buildSegment(
        clauseText: String,
        rawSourceText: String,
        clauseIndex: Int,
        totalClauses: Int,
        emotion: TentativeEmotion,
        mode: AmePersonalityMode,
        intensity: Float,
        capabilityProfile: VoiceBackendCapabilityProfile
    ): VoicePerformanceSegment {
        val cue = when {
            clauseText.contains("<laugh>") -> NonverbalVocalCue.LAUGH
            clauseText.contains("<sigh>") -> NonverbalVocalCue.SIGH
            clauseText.contains("<breath>") -> NonverbalVocalCue.BREATH
            GIGGLE_DETECTOR.containsMatchIn(clauseText) -> NonverbalVocalCue.GIGGLE
            LAUGH_DETECTOR.containsMatchIn(clauseText) -> NonverbalVocalCue.LAUGH
            AWW_DETECTOR.containsMatchIn(clauseText) -> NonverbalVocalCue.AFFECTIONATE_AWW
            HMM_DETECTOR.containsMatchIn(clauseText) -> NonverbalVocalCue.HUMMING
            GASP_DETECTOR.containsMatchIn(clauseText) -> NonverbalVocalCue.GASP
            else -> NonverbalVocalCue.NONE
        }

        val energy = when {
            mode == AmePersonalityMode.CELEBRATION || emotion == TentativeEmotion.EXCITED -> VocalEnergy.ENERGETIC
            mode == AmePersonalityMode.PLAYFUL || emotion == TentativeEmotion.PLAYFUL || emotion == TentativeEmotion.SURPRISE -> VocalEnergy.LIVELY
            mode == AmePersonalityMode.CARING || emotion == TentativeEmotion.SAD || emotion == TentativeEmotion.WORRIED -> VocalEnergy.SOFT
            mode == AmePersonalityMode.CALM || emotion == TentativeEmotion.TIRED || emotion == TentativeEmotion.CALM -> VocalEnergy.CALM
            else -> VocalEnergy.WARM
        }

        val supportsRate = capabilityProfile.supportsAtLeastApproximated(VoiceCapability.SPEAKING_RATE_CONTROL)
        val rawRateMultiplier = if (!supportsRate) {
            1.0f
        } else {
            val delta = when (energy) {
                VocalEnergy.ENERGETIC -> +0.06f * intensity
                VocalEnergy.LIVELY -> +0.03f * intensity
                VocalEnergy.WARM -> 0.0f
                VocalEnergy.CALM -> -0.05f * intensity
                VocalEnergy.SOFT -> -0.04f * intensity
            }
            val finalTailRelax = if (clauseIndex == totalClauses - 1 && totalClauses > 1 && energy != VocalEnergy.ENERGETIC) -0.02f else 0f
            (1.0f + delta + finalTailRelax).coerceIn(0.88f, 1.12f)
        }

        val basePause = when (mode) {
            AmePersonalityMode.CALM, AmePersonalityMode.CARING -> 140
            AmePersonalityMode.STORYTELLING -> 150
            AmePersonalityMode.THOUGHTFUL -> 160
            AmePersonalityMode.CELEBRATION, AmePersonalityMode.PLAYFUL -> 45
            else -> 80
        }
        val cueExtra = when (cue) {
            NonverbalVocalCue.HUMMING, NonverbalVocalCue.SIGH -> 60
            NonverbalVocalCue.BREATH -> 45
            else -> 0
        }
        val boundedPause = (basePause + cueExtra).coerceIn(0, 300)

        return VoicePerformanceSegment(
            clauseText = clauseText,
            emotion = emotion,
            vocalEnergy = energy,
            speakingRateMultiplier = rawRateMultiplier,
            pauseAfterMs = boundedPause,
            nonverbalCue = cue,
            hasSustainedVowel = SUSTAINED_VOWEL_DETECTOR.containsMatchIn(rawSourceText)
        )
    }
}
