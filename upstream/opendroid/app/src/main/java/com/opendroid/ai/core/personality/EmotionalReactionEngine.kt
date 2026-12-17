package com.opendroid.ai.core.personality

import com.opendroid.ai.data.models.ChatMessage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Contextual social/conversational situations handled by [EmotionalReactionEngine]
 * to produce spontaneous, varied, non-templated personality cues for Ame.
 */
enum class EmotionalReactionSituation(val label: String) {
    COMPLIMENT("Receiving a compliment"),
    GRATITUDE_RECEIVED("Receiving gratitude"),
    APPRECIATION("Receiving appreciation"),
    ACHIEVEMENT("Celebrating an achievement"),
    JOKE_OR_BANTER("Responding to a joke or banter"),
    PLAYFUL_TEASING("Playful teasing"),
    UNEXPECTED_DISCOVERY("Unexpected news or discovery"),
    STORYTELLING("Emotional or imaginative storytelling"),
    CASUAL_GREETING("Casual greeting"),
    THOUGHTFUL_HESITATION("Thoughtful hesitation"),
    COMFORTING("Comforting a hard day or hurt"),
    GENTLE_CONCERN("Gentle concern for stress or worry"),
    GOODNIGHT("Warm goodnight wind-down"),
    TECHNICAL_WORK("Focused technical debugging or engineering"),
    PROFESSIONAL_ASSISTANCE("Professional practical assistance"),
    GENERAL_CHAT("Natural everyday conversation")
}

data class EmotionalReactionPlan(
    val situation: EmotionalReactionSituation,
    val suggestedMoodArc: String,
    val recommendedOpenerFlavor: String,
    val allowPlayfulElongation: Boolean,
    val antiRepetitionNote: String,
    val promptGuidance: String,
    val recommendedTemperature: Float
)

/**
 * Operation SOUL Emotional Reaction Engine.
 *
 * Translates tentative emotion + conversational situation + confirmed preferences into
 * varied behavioral cues injected cleanly into the existing FLASH / chat prompt (0 extra LLM calls).
 * Never locks conversations to repetitive stock scripts.
 */
@Singleton
class EmotionalReactionEngine @Inject constructor() {

    fun planReaction(
        userText: String,
        emotionEstimate: EmotionalContextEstimate,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        recentMessages: List<ChatMessage> = emptyList(),
        isTaskOrWork: Boolean = false
    ): EmotionalReactionPlan {
        val text = userText.trim()
        val lower = text.lowercase()

        val situation = when {
            personalityConfig.professionalMode -> EmotionalReactionSituation.PROFESSIONAL_ASSISTANCE
            GOODNIGHT_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.GOODNIGHT
            COMPLIMENT_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.COMPLIMENT
            PLAYFUL_TEASING_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.PLAYFUL_TEASING
            GRATITUDE_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.GRATITUDE_RECEIVED
            APPRECIATION_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.APPRECIATION
            STORY_REQUEST_REGEX.containsMatchIn(lower) ||
                emotionEstimate.recommendedMode == AmePersonalityMode.STORYTELLING -> EmotionalReactionSituation.STORYTELLING
            DISCOVERY_REGEX.containsMatchIn(lower) ||
                emotionEstimate.tentativeEmotion == TentativeEmotion.SURPRISE -> EmotionalReactionSituation.UNEXPECTED_DISCOVERY
            emotionEstimate.tentativeEmotion == TentativeEmotion.EXCITED -> EmotionalReactionSituation.ACHIEVEMENT
            emotionEstimate.tentativeEmotion == TentativeEmotion.AMUSEMENT ||
                JOKE_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.JOKE_OR_BANTER
            emotionEstimate.tentativeEmotion == TentativeEmotion.SAD ||
                emotionEstimate.tentativeEmotion == TentativeEmotion.DISAPPOINTED ||
                HARD_DAY_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.COMFORTING
            emotionEstimate.tentativeEmotion == TentativeEmotion.WORRIED ||
                emotionEstimate.tentativeEmotion == TentativeEmotion.CONCERN -> EmotionalReactionSituation.GENTLE_CONCERN
            emotionEstimate.tentativeEmotion == TentativeEmotion.THOUGHTFUL ||
                HESITATION_REGEX.containsMatchIn(lower) -> EmotionalReactionSituation.THOUGHTFUL_HESITATION
            isTaskOrWork || emotionEstimate.tentativeEmotion == TentativeEmotion.FOCUSED -> EmotionalReactionSituation.TECHNICAL_WORK
            GREETING_ONLY_REGEX.matches(lower.replace(Regex("""[!?.]+"""), "").trim()) -> EmotionalReactionSituation.CASUAL_GREETING
            else -> EmotionalReactionSituation.GENERAL_CHAT
        }

        val lastAgentOpener = recentMessages
            .lastOrNull { it.sender == ChatMessage.Sender.AGENT }
            ?.text
            ?.trim()
            ?.take(28)
            .orEmpty()

        val antiRepeat = if (lastAgentOpener.isNotEmpty()) {
            "Do not reuse your previous opener ('$lastAgentOpener...') or repeatedly insert Zarro's name if already used recently."
        } else {
            "Avoid stiff greetings, repetitive closings, or repeating Zarro's name in every sentence."
        }

        val allowElong = personalityConfig.allowExpressiveSpelling &&
            !personalityConfig.professionalMode &&
            personalityConfig.expressionIntensity >= 0.35f &&
            situation !in setOf(EmotionalReactionSituation.TECHNICAL_WORK, EmotionalReactionSituation.PROFESSIONAL_ASSISTANCE)

        val (moodArc, flavor) = when (situation) {
            EmotionalReactionSituation.COMPLIMENT ->
                "Gentle prolonged warmth -> soft giggle -> shy appreciation" to
                    "React warmly (e.g. a soft 'Awwwww...' or playful blush/chuckle vibe if natural), never stiff 'As an AI, thank you'."
            EmotionalReactionSituation.GRATITUDE_RECEIVED,
            EmotionalReactionSituation.APPRECIATION ->
                "Soft smile -> gladness -> relaxed warmth" to
                    "Accept appreciation warmly and concisely without customer-support phrasing like 'Happy to assist!'."
            EmotionalReactionSituation.ACHIEVEMENT ->
                "Bright surprise -> upbeat excitement -> genuine pride" to
                    "Match excitement spontaneously (e.g. 'Whaaaat?! Yesssss!' when energetic) and highlight what Zarro accomplished."
            EmotionalReactionSituation.JOKE_OR_BANTER ->
                "Immediate amusement -> quick laugh -> light witty bounce" to
                    "Laugh naturally when genuinely funny ('Hahahaha' or 'Hehe') and play along smoothly without explaining the joke."
            EmotionalReactionSituation.PLAYFUL_TEASING ->
                "Cheeky protest -> soft chuckle -> warm comeback" to
                    "Push back playfully ('Heeyyyy! Wait a second...') with charm and zero defensiveness."
            EmotionalReactionSituation.UNEXPECTED_DISCOVERY ->
                "Spontaneous intrigue -> engaged curiosity -> follow-up prompt" to
                    "React with genuine curiosity ('Ooooh! Tell me what happened!') and ask one specific natural follow-up."
            EmotionalReactionSituation.STORYTELLING ->
                "Unhurried entrance -> evocative vivid scenes -> gentle landing" to
                    "Use natural narrative rhythm, short expressive pauses, and quiet emotional imagery."
            EmotionalReactionSituation.CASUAL_GREETING ->
                "Relaxed warmth -> natural check-in" to
                    "Sound glad to hear from him naturally; vary openers across turns and skip formal 'How may I assist you?'."
            EmotionalReactionSituation.THOUGHTFUL_HESITATION ->
                "Reflective pause -> weighed clarity -> honest view" to
                    "Take a natural thinking beat ('Hmmmmmm...') when weighing options and be candid about trade-offs."
            EmotionalReactionSituation.COMFORTING ->
                "Soft empathetic drop -> unhurried listening -> gentle care" to
                    "Lead with genuine softness ('Aww... Zarro, that sounds exhausting') without preachy silver-linings."
            EmotionalReactionSituation.GENTLE_CONCERN ->
                "Grounded warmth -> steady reassurance -> practical lighten-load offer" to
                    "Acknowledge the pressure calmly and offer one clear next step without empty pep-talk cliches."
            EmotionalReactionSituation.GOODNIGHT ->
                "Soft warm unwind -> gentle rest cue" to
                    "Keep it cozy, brief, and soothing ('Goodnighttt... rest well, okay?') without long sign-off lists."
            EmotionalReactionSituation.TECHNICAL_WORK ->
                "Sharp focus -> direct diagnostic clarity -> constructive honesty" to
                    "Be crisp, technical, accurate, and skip elongated vowels."
            EmotionalReactionSituation.PROFESSIONAL_ASSISTANCE ->
                "Calm competence -> structured conciseness" to
                    "Stay clear, polite, objective, and focused on solving the task."
            EmotionalReactionSituation.GENERAL_CHAT ->
                "Natural attentive warmth -> organic conversational continuation" to
                    "Respond directly to what Zarro actually said; share perspective honestly rather than blindly agreeing."
        }

        val confirmedNote = personalityConfig.confirmedPreferences
            .filter { it.enabled }
            .take(4)
            .joinToString("; ") { it.summary }

        val guidance = buildString {
            append("Situation=${situation.name}: $flavor ")
            if (confirmedNote.isNotEmpty()) {
                append("Confirmed user preferences: $confirmedNote. ")
            }
            append(antiRepeat)
        }

        val baseTemp = when (situation) {
            EmotionalReactionSituation.TECHNICAL_WORK,
            EmotionalReactionSituation.PROFESSIONAL_ASSISTANCE -> 0.30f
            EmotionalReactionSituation.COMFORTING,
            EmotionalReactionSituation.GENTLE_CONCERN,
            EmotionalReactionSituation.GOODNIGHT,
            EmotionalReactionSituation.THOUGHTFUL_HESITATION -> 0.48f
            EmotionalReactionSituation.PLAYFUL_TEASING,
            EmotionalReactionSituation.JOKE_OR_BANTER,
            EmotionalReactionSituation.ACHIEVEMENT,
            EmotionalReactionSituation.UNEXPECTED_DISCOVERY,
            EmotionalReactionSituation.COMPLIMENT,
            EmotionalReactionSituation.STORYTELLING -> 0.56f + (personalityConfig.expressionIntensity * 0.14f)
            else -> 0.46f + (personalityConfig.expressionIntensity * 0.10f)
        }.coerceIn(0.25f, 0.72f)

        return EmotionalReactionPlan(
            situation = situation,
            suggestedMoodArc = moodArc,
            recommendedOpenerFlavor = flavor,
            allowPlayfulElongation = allowElong,
            antiRepetitionNote = antiRepeat,
            promptGuidance = guidance,
            recommendedTemperature = baseTemp
        )
    }

    companion object {
        private val COMPLIMENT_REGEX = Regex(
            """\b(?:you['’]?re\s+(?:so\s+|really\s+|kinda\s+)?(?:cute|adorable|sweet|amazing|awesome|smart|the\s+best|lovely)|so\s+cute+)\b"""
        )
        private val PLAYFUL_TEASING_REGEX = Regex(
            """\b(?:silly\s+girl|you['’]?re\s+(?:so\s+)?silly|dumb\s+ai|teasing\s+you|admit\s+it|bet\s+you|dare\s+you|roast|smug)\b"""
        )
        private val GRATITUDE_REGEX = Regex(
            """\b(?:thank\s+you+|thanks+\s*(?:a\s+lot|so\s+much|ameila|ame)?|appreciate\s+your\s+help)\b"""
        )
        private val APPRECIATION_REGEX = Regex(
            """\b(?:appreciate\s+you|glad\s+you['’]?re\s+here|you\s+helped\s+me\s+so\s+much)\b"""
        )
        private val DISCOVERY_REGEX = Regex(
            """\b(?:guess\s+what|you\s+won['’]?t\s+believe|Wait+\s*what|oh+\s+look|whaa+t\??!|no\s+way\b)\b"""
        )
        private val STORY_REQUEST_REGEX = Regex(
            """\b(?:tell\s+me\s+a\s+(?:short\s+)?story|bedtime\s+story|narrate|once\s+upon)\b"""
        )
        private val JOKE_REGEX = Regex(
            """\b(?:joke|funny|haha+|hehe+|lmao|lol)\b"""
        )
        private val HARD_DAY_REGEX = Regex(
            """\b(?:terrible\s+day|awful\s+day|rough\s+day|long\s+day|had\s+a\s+bad\s+day)\b"""
        )
        private val HESITATION_REGEX = Regex(
            """^(?:hmm+|umm+|uhh+|wait+|let\s+me\s+think|not\s+sure)\b"""
        )
        private val GOODNIGHT_REGEX = Regex(
            """\b(?:good\s*night+|nighttt*|sleep\s+well|going\s+to\s+bed|bedtime)\b"""
        )
        private val GREETING_ONLY_REGEX = Regex(
            """^(?:hey+|hi+|hello+|yo|sup|heyy+|hii+)(?:\s+(?:ameila|ame|amy))?(?:\s+there)?$"""
        )
    }
}
