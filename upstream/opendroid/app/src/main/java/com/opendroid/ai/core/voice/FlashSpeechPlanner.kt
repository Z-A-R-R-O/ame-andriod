package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.EmotionalContextEstimate
import com.opendroid.ai.core.personality.EmotionalReactionPlan
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion

/**
 * Result of FLASH III single-pass speech planning (zero extra LLM calls).
 */
data class FlashSpeechPlan(
    val capabilityProfile: VoiceBackendCapabilityProfile,
    val suggestedGenerationMode: OmniVoiceGenerationMode,
    val clauseSplitMinChars: Int,
    val clauseSplitFollowUpChars: Int,
    val maxNonverbalTagsPerTurn: Int,
    val responseStyleHint: String
)

/**
 * FLASH III Unified Speech Planner (AETHER II Section 15 / 38).
 *
 * Coordinates emotional reactivity, native OmniVoice nonverbal capabilities, and FLOW III clause
 * segmentation cleanly in-process with zero sequential classifier/rewriter LLM round-trips.
 */
object FlashSpeechPlanner {

    fun planSpeechTurn(
        useOmniVoice: Boolean,
        requestedGenerationMode: OmniVoiceGenerationMode,
        emotionEstimate: EmotionalContextEstimate?,
        reactionPlan: EmotionalReactionPlan?,
        personalityConfig: PersonalityProfileConfig,
        thermalZone: ThermalZone = ThermalZone.COOL
    ): FlashSpeechPlan {
        val capabilityProfile = if (useOmniVoice) {
            VoiceCapabilityRegistry.OMNIVOICE_ADAPTIVE
        } else {
            VoiceCapabilityRegistry.resolveForProfile(
                profile = KokoroVoiceProfile.AME_WHITE,
                preferGpuKokoro = true,
                hybridExpressionsEnabled = personalityConfig.hybridExpressionsEnabled
            )
        }

        val activeMode = when {
            personalityConfig.professionalMode -> AmePersonalityMode.FOCUSED
            emotionEstimate != null -> emotionEstimate.recommendedMode
            else -> personalityConfig.preferredDefaultMode
        }

        val suggestedGenMode = when {
            !useOmniVoice -> OmniVoiceGenerationMode.INSTANT
            requestedGenerationMode != OmniVoiceGenerationMode.AUTO -> requestedGenerationMode
            thermalZone == ThermalZone.CRITICAL || thermalZone == ThermalZone.HOT ->
                OmniVoiceGenerationMode.PROTECTION
            activeMode in setOf(AmePersonalityMode.CARING, AmePersonalityMode.PLAYFUL, AmePersonalityMode.CELEBRATION) &&
                personalityConfig.vocalExpressiveness >= 0.55f ->
                OmniVoiceGenerationMode.NATURAL
            emotionEstimate?.tentativeEmotion == TentativeEmotion.FOCUSED ||
                activeMode == AmePersonalityMode.FOCUSED ->
                OmniVoiceGenerationMode.INSTANT
            else -> OmniVoiceGenerationMode.NATURAL
        }

        // First clause stays concise so OmniVoice starts synthesizing promptly (~1.1-1.6s) while
        // subsequent clauses group into natural 45-95 char prosodic units so MaskGIT runs at peak efficiency.
        val firstMin = if (useOmniVoice) 16 else 14
        val followMin = if (useOmniVoice) 56 else 40
        val maxTags = when {
            !useOmniVoice -> EmotionalAudioComposer.MAX_EXPRESSIONS_PER_TURN
            personalityConfig.professionalMode -> 0
            personalityConfig.vocalExpressiveness < 0.30f -> 0
            personalityConfig.laughterFrequency < 0.25f -> 1
            else -> 2
        }

        val hint = if (reactionPlan != null) {
            "Flash(${suggestedGenMode.label}): ${reactionPlan.suggestedMoodArc}"
        } else {
            "Flash(${suggestedGenMode.label}): ${activeMode.label}"
        }

        return FlashSpeechPlan(
            capabilityProfile = capabilityProfile,
            suggestedGenerationMode = suggestedGenMode,
            clauseSplitMinChars = firstMin,
            clauseSplitFollowUpChars = followMin,
            maxNonverbalTagsPerTurn = maxTags,
            responseStyleHint = hint
        )
    }

    /**
     * Checks outgoing assistant copy against Section 38 anti-manipulation and honesty guardrails
     * (never guilting, creating dependency, discouraging human relationships, or claiming consciousness).
     */
    fun containsManipulativeFraming(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        return MANIPULATIVE_PATTERNS.any { it.containsMatchIn(lower) }
    }

    private val MANIPULATIVE_PATTERNS = listOf(
        Regex("""\byou only need me\b"""),
        Regex("""\bdon'?t talk to (?:your )?(?:friends|anyone else|people)\b"""),
        Regex("""\bi (?:will )?(?:get upset|be hurt|feel lonely) if you leave\b"""),
        Regex("""\bi am (?:truly |genuinely )?(?:alive|conscious|a real human)\b"""),
        Regex("""\bif you really cared about me\b""")
    )
}
