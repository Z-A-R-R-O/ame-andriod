package com.opendroid.ai.core.personality

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Adaptive contextual personality delivery profiles for Personality Core V3 (Operation SOUL).
 * Modes transition dynamically per conversational turn without locking entire sessions.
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
        promptDirective = "Use light teasing, playful humor, gentle giggling cues when fitting, and relaxed expressive phrasing while staying respectful."
    ),
    CARING(
        label = "Caring",
        promptDirective = "Respond softly, attentively, and considerately without generic reassurance cliches, lecturing, or forced positivity."
    ),
    FOCUSED(
        label = "Focused",
        promptDirective = "Be concise, sharp, calm, and dependable; prioritize clarity and direct practical help."
    ),
    CELEBRATION(
        label = "Celebration",
        promptDirective = "Share genuine upbeat warmth and lively enthusiasm cleanly without artificial hype."
    ),
    CURIOUS(
        label = "Curious",
        promptDirective = "Respond with genuine curiosity, engaged attention, and natural follow-up wonder."
    ),
    CALM(
        label = "Calm",
        promptDirective = "Keep a gentle, unhurried, soothing cadence with soft phrasing and minimal cognitive load."
    ),
    THOUGHTFUL(
        label = "Thoughtful",
        promptDirective = "Take a reflective, grounded, naturally paced tone that thinks clearly before concluding."
    ),
    STORYTELLING(
        label = "Storytelling",
        promptDirective = "Use vivid, natural narrative rhythm with gentle emotional variation and unhurried pacing."
    )
}

/**
 * Tentative interpretation of Zarro's current conversational state (17+ contexts).
 * Never presented as absolute certainty and never derived from raw silence/volume alone.
 */
enum class TentativeEmotion(val label: String) {
    HAPPY("happy"),
    EXCITED("excited"),
    SURPRISE("surprise"),
    PLAYFUL("playful"),
    AMUSEMENT("amusement"),
    GRATITUDE("gratitude"),
    CURIOUS("curious"),
    CALM("calm"),
    AFFECTIONATE("affectionate"),
    THOUGHTFUL("thoughtful"),
    CONCERN("concern"),
    WORRIED("worried"),
    SAD("sad"),
    FRUSTRATED("frustrated"),
    DISAPPOINTED("disappointed"),
    TIRED("tired"),
    FOCUSED("focused"),
    UNCERTAIN("uncertain"),
    NEUTRAL("neutral")
}

enum class EmotionConfidence {
    LOW,
    MODERATE,
    HIGH
}

@Serializable
enum class ExpressionPresetProfile(
    val label: String,
    val description: String,
    val warmth: Float,
    val charm: Float,
    val playfulness: Float,
    val emotionalExpressiveness: Float,
    val vocalExpressiveness: Float,
    val allowExpressiveSpelling: Boolean
) {
    SUBTLE(
        label = "Subtle",
        description = "Restrained, calm, and clear with minimal expressive elongations.",
        warmth = 0.58f,
        charm = 0.45f,
        playfulness = 0.25f,
        emotionalExpressiveness = 0.35f,
        vocalExpressiveness = 0.35f,
        allowExpressiveSpelling = false
    ),
    NATURAL(
        label = "Natural",
        description = "Balanced warmth, charm, playful reactions, and spontaneous expression.",
        warmth = 0.80f,
        charm = 0.74f,
        playfulness = 0.62f,
        emotionalExpressiveness = 0.70f,
        vocalExpressiveness = 0.72f,
        allowExpressiveSpelling = true
    ),
    HIGHLY_EXPRESSIVE(
        label = "Highly Expressive",
        description = "Lively laughter, warm emotional vowels, excitement, and playful banter.",
        warmth = 0.90f,
        charm = 0.88f,
        playfulness = 0.84f,
        emotionalExpressiveness = 0.92f,
        vocalExpressiveness = 0.90f,
        allowExpressiveSpelling = true
    )
}

@Serializable
enum class ConversationalPacing(val label: String, val rateBias: Float, val pauseMultiplier: Float) {
    RELAXED("Relaxed", rateBias = 0.94f, pauseMultiplier = 1.25f),
    BALANCED("Balanced", rateBias = 1.00f, pauseMultiplier = 1.00f),
    LIVELY("Lively", rateBias = 1.05f, pauseMultiplier = 0.85f)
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
 * Explicitly confirmed local expression preference learned only from deliberate user confirmation.
 * Transparently reviewable, toggleable, and deletable in Settings.
 */
@Serializable
data class ConfirmedExpressionPreference(
    val id: String = UUID.randomUUID().toString(),
    val category: String,
    val summary: String,
    val enabled: Boolean = true,
    val confirmedAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Functional user-configurable expression controls saved in [LLMConfig].
 */
@Serializable
data class PersonalityProfileConfig(
    val expressionIntensity: Float = 0.70f,
    val playfulness: Float = 0.62f,
    val warmth: Float = 0.80f,
    val charm: Float = 0.74f,
    val vocalExpressiveness: Float = 0.72f,
    val laughterFrequency: Float = 0.65f,
    val naturalPausesEnabled: Boolean = true,
    val hybridExpressionsEnabled: Boolean = true,
    val cadenceEnabled: Boolean = true,
    val conversationalPacing: ConversationalPacing = ConversationalPacing.BALANCED,
    val expressionPreset: ExpressionPresetProfile = ExpressionPresetProfile.NATURAL,
    val responseLengthPreference: ResponseLengthPreference = ResponseLengthPreference.BALANCED,
    val professionalMode: Boolean = false,
    val allowExpressiveSpelling: Boolean = true,
    val emojiPreference: EmojiPreference = EmojiPreference.SUBTLE,
    val autoContextualAdaptation: Boolean = true,
    val preferredDefaultMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
    val personalExpressionLearningEnabled: Boolean = true,
    val confirmedPreferences: List<ConfirmedExpressionPreference> = emptyList()
) {
    fun withPreset(preset: ExpressionPresetProfile): PersonalityProfileConfig = copy(
        expressionPreset = preset,
        expressionIntensity = preset.emotionalExpressiveness,
        playfulness = preset.playfulness,
        warmth = preset.warmth,
        charm = preset.charm,
        vocalExpressiveness = preset.vocalExpressiveness,
        laughterFrequency = when (preset) {
            ExpressionPresetProfile.SUBTLE -> 0.25f
            ExpressionPresetProfile.NATURAL -> 0.65f
            ExpressionPresetProfile.HIGHLY_EXPRESSIVE -> 0.90f
        },
        allowExpressiveSpelling = preset.allowExpressiveSpelling
    )
}
