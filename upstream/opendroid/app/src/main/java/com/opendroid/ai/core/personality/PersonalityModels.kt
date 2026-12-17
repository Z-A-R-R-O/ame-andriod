package com.opendroid.ai.core.personality

import kotlinx.serialization.Serializable

/**
 * Contextual personality delivery profiles automatically selected or biased by
 * [ConversationEmotionEngine] and Zarro's expression settings.
 */
@Serializable
enum class AmePersonalityMode(
    val label: String,
    val promptDirective: String
) {
    EVERYDAY(
        label = "Everyday",
        promptDirective = "Be naturally charming, warm, conversational, and observant without robotic phrasing or stiff formality."
    ),
    PLAYFUL(
        label = "Playful",
        promptDirective = "Use light teasing, quick warmth, and relaxed expressive phrasing while remaining helpful and respectful."
    ),
    CARING(
        label = "Caring",
        promptDirective = "Respond softly, attentively, and considerately without generic reassurance cliches or lecturing."
    ),
    FOCUSED(
        label = "Focused",
        promptDirective = "Be concise, sharp, calm, and dependable; prioritize clarity and direct practical help."
    ),
    CELEBRATION(
        label = "Celebration",
        promptDirective = "Share genuine upbeat warmth and lively enthusiasm cleanly without over-the-top exaggeration."
    ),
    CALM(
        label = "Calm",
        promptDirective = "Keep a gentle, unhurried, soothing cadence with soft phrasing and minimal cognitive load."
    )
}

/**
 * Tentative interpretation of Zarro's current conversational state.
 * Never treated as absolute certainty and never derived from raw microphone volume alone.
 */
enum class TentativeEmotion(val label: String) {
    HAPPY("happy"),
    EXCITED("excited"),
    PLAYFUL("playful"),
    NEUTRAL("neutral"),
    TIRED("tired"),
    WORRIED("worried"),
    SAD("sad"),
    FRUSTRATED("frustrated"),
    AFFECTIONATE("affectionate"),
    CURIOUS("curious"),
    FOCUSED("focused")
}

enum class EmotionConfidence {
    LOW,
    MODERATE,
    HIGH
}

@Serializable
enum class ResponseLengthPreference(val label: String, val spokenSentenceHint: String) {
    CONCISE("Concise", "Keep replies ultra-brief (1-2 crisp sentences)."),
    BALANCED("Balanced", "Keep replies natural and focused (1-3 conversational sentences)."),
    DETAILED("Detailed", "Give clear, thoughtful detail while staying natural and easy to follow.")
}

@Serializable
enum class EmojiPreference(val label: String, val promptHint: String) {
    NONE("Off", "Do not use emojis."),
    SUBTLE("Subtle", "Use at most one natural emoji rarely when warmth calls for it; never clutter voice replies."),
    EXPRESSIVE("Expressive", "Light, tasteful emojis are welcome in text replies when fitting.")
}

/**
 * Functional user-configurable expression controls saved in [LLMConfig].
 */
@Serializable
data class PersonalityProfileConfig(
    val expressionIntensity: Float = 0.65f,
    val playfulness: Float = 0.55f,
    val warmth: Float = 0.78f,
    val responseLengthPreference: ResponseLengthPreference = ResponseLengthPreference.BALANCED,
    val professionalMode: Boolean = false,
    val allowExpressiveSpelling: Boolean = true,
    val emojiPreference: EmojiPreference = EmojiPreference.SUBTLE,
    val autoContextualAdaptation: Boolean = true,
    val preferredDefaultMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY
)
