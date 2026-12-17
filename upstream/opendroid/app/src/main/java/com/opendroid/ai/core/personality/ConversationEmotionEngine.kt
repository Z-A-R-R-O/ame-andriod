package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.SpeechUnderstandingResult
import com.opendroid.ai.core.voice.UtteranceIntent
import com.opendroid.ai.data.models.ChatMessage
import javax.inject.Inject
import javax.inject.Singleton

data class EmotionalContextEstimate(
    val tentativeEmotion: TentativeEmotion,
    val confidence: EmotionConfidence,
    val recommendedMode: AmePersonalityMode,
    val isAmbiguous: Boolean = false,
    val signals: List<String> = emptyList()
)

/**
 * Contextual emotional interpretation engine for Operation BLOOM.
 *
 * Evaluates wording, explicit feelings, conversational momentum across recent turns,
 * task urgency, humor/sarcasm cues, and Zarro's expression settings.
 *
 * Strict honesty rules:
 * - Emits explicitly TENTATIVE emotional interpretations (never absolute certainty).
 * - Never fabricates emotions from raw microphone amplitude/volume.
 */
@Singleton
class ConversationEmotionEngine @Inject constructor() {

    fun analyze(
        userText: String,
        understanding: SpeechUnderstandingResult? = null,
        recentMessages: List<ChatMessage> = emptyList(),
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        hourOfDay24: Int? = null
    ): EmotionalContextEstimate {
        if (personalityConfig.professionalMode) {
            return EmotionalContextEstimate(
                tentativeEmotion = TentativeEmotion.FOCUSED,
                confidence = EmotionConfidence.HIGH,
                recommendedMode = AmePersonalityMode.FOCUSED,
                isAmbiguous = false,
                signals = listOf("professional_mode_enabled")
            )
        }

        val text = userText.trim()
        val lower = text.lowercase()
        val signals = mutableListOf<String>()

        if (!personalityConfig.autoContextualAdaptation) {
            return EmotionalContextEstimate(
                tentativeEmotion = TentativeEmotion.NEUTRAL,
                confidence = EmotionConfidence.LOW,
                recommendedMode = personalityConfig.preferredDefaultMode,
                isAmbiguous = false,
                signals = listOf("manual_mode:${personalityConfig.preferredDefaultMode.name}")
            )
        }

        // Check sarcastic positivity first ("oh great, another crash", "yay, broken again", "yeah right...")
        val hasSarcasmMarker = SARCASM_MARKERS.containsMatchIn(lower)
        if (hasSarcasmMarker) {
            signals += "sarcasm_or_dry_frustration"
        }

        val hasFrustrated = hasSarcasmMarker || FRUSTRATED_REGEX.containsMatchIn(lower)
        val hasCelebration = !hasSarcasmMarker && !hasFrustrated && !NEGATED_SUCCESS_REGEX.containsMatchIn(lower) && CELEBRATION_REGEX.containsMatchIn(lower)
        val hasSadOrDown = SAD_REGEX.containsMatchIn(lower)
        val hasWorriedOrStress = WORRIED_REGEX.containsMatchIn(lower)
        val hasTiredOrLate = TIRED_REGEX.containsMatchIn(lower) ||
            (GOODNIGHT_REGEX.containsMatchIn(lower) || (hourOfDay24 != null && (hourOfDay24 >= 23 || hourOfDay24 < 5) && GREETING_SOFT.containsMatchIn(lower)))
        val hasAffection = AFFECTIONATE_REGEX.containsMatchIn(lower)
        val hasPlayful = PLAYFUL_REGEX.containsMatchIn(lower) || (!hasFrustrated && text.contains("!!") && GREETING_PLAYFUL.containsMatchIn(lower))
        val isTaskOrWork = understanding?.inferredIntent == UtteranceIntent.DEVICE_ACTION || TECHNICAL_WORK_REGEX.containsMatchIn(lower)

        // Check multi-turn carry-over from recent user messages so Ame stays emotionally consistent across turns.
        val prevUserLower = recentMessages
            .filter { it.sender == ChatMessage.Sender.USER }
            .takeLast(2)
            .joinToString(" ") { it.text.lowercase() }
        val priorDistress = SAD_REGEX.containsMatchIn(prevUserLower) ||
            WORRIED_REGEX.containsMatchIn(prevUserLower) ||
            TIRED_REGEX.containsMatchIn(prevUserLower)

        val rawEmotion: TentativeEmotion
        val confidence: EmotionConfidence
        val isAmbiguous: Boolean

        when {
            hasCelebration && !hasWorriedOrStress -> {
                signals += "achievement_or_joy_words"
                rawEmotion = TentativeEmotion.EXCITED
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasFrustrated -> {
                signals += "frustration_cues"
                rawEmotion = TentativeEmotion.FRUSTRATED
                confidence = if (hasSarcasmMarker) EmotionConfidence.LOW else EmotionConfidence.MODERATE
                isAmbiguous = hasSarcasmMarker
            }
            hasSadOrDown -> {
                signals += "sadness_cues"
                rawEmotion = TentativeEmotion.SAD
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasWorriedOrStress -> {
                signals += "worry_or_exam_stress_cues"
                rawEmotion = TentativeEmotion.WORRIED
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasTiredOrLate -> {
                signals += "fatigue_or_late_night_cues"
                rawEmotion = TentativeEmotion.TIRED
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasPlayful -> {
                signals += "playful_or_teasing_cues"
                rawEmotion = TentativeEmotion.PLAYFUL
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasAffection -> {
                signals += "warm_appreciation_cues"
                rawEmotion = TentativeEmotion.AFFECTIONATE
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            isTaskOrWork && !priorDistress -> {
                signals += "task_or_technical_intent"
                rawEmotion = TentativeEmotion.FOCUSED
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            HAPPY_REGEX.containsMatchIn(lower) -> {
                signals += "positive_mood_cues"
                rawEmotion = TentativeEmotion.HAPPY
                confidence = EmotionConfidence.LOW
                isAmbiguous = text.length < 10
            }
            priorDistress -> {
                signals += "multi_turn_caring_continuity"
                rawEmotion = TentativeEmotion.TIRED
                confidence = EmotionConfidence.LOW
                isAmbiguous = true
            }
            understanding?.inferredIntent == UtteranceIntent.QUESTION -> {
                signals += "curious_question"
                rawEmotion = TentativeEmotion.CURIOUS
                confidence = EmotionConfidence.LOW
                isAmbiguous = false
            }
            else -> {
                signals += "neutral_default"
                rawEmotion = TentativeEmotion.NEUTRAL
                confidence = EmotionConfidence.LOW
                isAmbiguous = text.split(Regex("""\s+""")).size <= 2
            }
        }

        val mode = mapEmotionToMode(
            emotion = rawEmotion,
            isWork = isTaskOrWork,
            config = personalityConfig
        )

        return EmotionalContextEstimate(
            tentativeEmotion = rawEmotion,
            confidence = confidence,
            recommendedMode = mode,
            isAmbiguous = isAmbiguous,
            signals = signals
        )
    }

    private fun mapEmotionToMode(
        emotion: TentativeEmotion,
        isWork: Boolean,
        config: PersonalityProfileConfig
    ): AmePersonalityMode {
        return when (emotion) {
            TentativeEmotion.EXCITED -> AmePersonalityMode.CELEBRATION
            TentativeEmotion.SAD,
            TentativeEmotion.WORRIED -> AmePersonalityMode.CARING
            TentativeEmotion.FRUSTRATED -> if (isWork) AmePersonalityMode.FOCUSED else AmePersonalityMode.CALM
            TentativeEmotion.TIRED -> AmePersonalityMode.CALM
            TentativeEmotion.PLAYFUL -> if (config.playfulness >= 0.25f) AmePersonalityMode.PLAYFUL else AmePersonalityMode.EVERYDAY
            TentativeEmotion.FOCUSED -> AmePersonalityMode.FOCUSED
            TentativeEmotion.HAPPY,
            TentativeEmotion.AFFECTIONATE -> if (config.playfulness >= 0.65f && emotion == TentativeEmotion.HAPPY) {
                AmePersonalityMode.PLAYFUL
            } else {
                AmePersonalityMode.EVERYDAY
            }
            TentativeEmotion.CURIOUS -> if (isWork) AmePersonalityMode.FOCUSED else AmePersonalityMode.EVERYDAY
            TentativeEmotion.NEUTRAL -> config.preferredDefaultMode
        }
    }

    companion object {
        private val SARCASM_MARKERS = Regex(
            """\b(?:oh\s+great|just\s+great|wonderful.*(?:broken|crash|again|failed)|yay.*(?:bug|error|broken|failed|crash)|yeah\s+right|totally\s+fine|sure\s+it\s+is)\b"""
        )
        private val NEGATED_SUCCESS_REGEX = Regex(
            """\b(?:not|never|didn['’]?t|couldn['’]?t|won['’]?t|haven['’]?t)\s+(?:pass(?:ed)?|work(?:ed)?|fix(?:ed)?|win|won|succeed)\b"""
        )
        private val CELEBRATION_REGEX = Regex(
            """\b(passed|nailed|aced|got\s+the\s+job|selected|won(?!['’]?t)|victory|finally\s+did\s+it|worked|fixed\s+it|yess+|yay+|woohoo|congrats|achieved|celebrate|promoted)\b"""
        )
        private val SAD_REGEX = Regex(
            """\b(sad|heartbroken|lonely|down\s+today|feel\s+awful|feel\s+bad|crying|depressed|upset|miss\s+them|hurt|disappointed)\b"""
        )
        private val WORRIED_REGEX = Regex(
            """\b(worried|anxious|stressed|stress|exam\s+tomorrow|exams|nervous|panicking|panic|scared|overwhelmed|afraid|deadline)\b"""
        )
        private val TIRED_REGEX = Regex(
            """\b(tired|exhausted|sleepy|burnt\s+out|burnout|drained|no\s+energy|can['’]?t\s+sleep|long\s+day|so\s+done)\b"""
        )
        private val GOODNIGHT_REGEX = Regex(
            """\b(good\s*night+|nighttt*|going\s+to\s+sleep|time\s+for\s+bed|bedtime)\b"""
        )
        private val FRUSTRATED_REGEX = Regex(
            """\b(frustrated|annoyed|angry|pissed|irritated|ugh+|wtf|stupid\s+bug|keeps\s+failing|not\s+working|broken\s+again)\b"""
        )
        private val PLAYFUL_REGEX = Regex(
            """\b(hehe+|haha+|lol+|lmao|joking|kidding|teasing|bet\s+you|dare\s+you|roast|smug|hehehe)\b|😜|😏|😂|😆"""
        )
        private val AFFECTIONATE_REGEX = Regex(
            """\b(love\s+you|miss\s+you|you['’]?re\s+(?:the\s+)?best|thank\s+you\s+so\s+much|sweet\s+of\s+you|cute|adorable|appreciate\s+you)\b"""
        )
        private val HAPPY_REGEX = Regex(
            """\b(awesome|amazing|nice|cool|good\s+news|happy|great\s+day|feeling\s+good)\b"""
        )
        private val GREETING_PLAYFUL = Regex("""^(?:heyy+|hii+|zarro+|ame+)""")
        private val GREETING_SOFT = Regex("""^(?:hey|hi|ame|can['’]?t)""")
        private val TECHNICAL_WORK_REGEX = Regex(
            """\b(compile|gradle|kotlin|python|debug|stack\s+trace|sql|server|deploy|git|commit|pull\s+request|schedule|alarm|timer|calendar|battery|wifi|bluetooth|bug|bugs|error|errors|code|function|script|builds?|crash(?:es|ed|ing)?)\b"""
        )
    }
}
