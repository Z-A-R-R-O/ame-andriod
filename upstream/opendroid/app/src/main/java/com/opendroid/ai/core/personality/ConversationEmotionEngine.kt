package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.SpeechUnderstandingResult
import com.opendroid.ai.core.voice.UtteranceIntent
import com.opendroid.ai.data.models.ChatMessage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional, strictly tentative supplementary acoustic signal.
 * Never infers sadness from quiet microphone levels or silence alone.
 */
data class AcousticEmotionHint(
    val estimatedRmsDb: Float = Float.NEGATIVE_INFINITY,
    val estimatedSnrDb: Float = 0f,
    val speakingDurationMs: Long = 0L,
    val silenceBeforeEndMs: Long = 0L
)

data class EmotionalContextEstimate(
    val tentativeEmotion: TentativeEmotion,
    val confidence: EmotionConfidence,
    val recommendedMode: AmePersonalityMode,
    val isAmbiguous: Boolean = false,
    val signals: List<String> = emptyList(),
    val previousEmotion: TentativeEmotion? = null,
    val transitionNote: String = ""
)

/**
 * Contextual emotional intelligence engine for Operation SOUL (extended from BLOOM V2).
 *
 * Evaluates wording, explicit feelings, conversational momentum across recent turns,
 * task urgency, humor/sarcasm cues, multi-turn emotional transitions, and Zarro's
 * expression settings.
 *
 * Strict honesty rules:
 * - Emits explicitly TENTATIVE emotional interpretations (never absolute certainty).
 * - Never infers sadness solely from silence or quiet speech.
 * - Acoustic telemetry (when passed) is strictly a tentative supplementary signal.
 */
@Singleton
class ConversationEmotionEngine @Inject constructor() {

    fun analyze(
        userText: String,
        understanding: SpeechUnderstandingResult? = null,
        recentMessages: List<ChatMessage> = emptyList(),
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        hourOfDay24: Int? = null,
        previousEstimate: EmotionalContextEstimate? = null,
        acousticHint: AcousticEmotionHint? = null
    ): EmotionalContextEstimate {
        if (personalityConfig.professionalMode) {
            return EmotionalContextEstimate(
                tentativeEmotion = TentativeEmotion.FOCUSED,
                confidence = EmotionConfidence.HIGH,
                recommendedMode = AmePersonalityMode.FOCUSED,
                isAmbiguous = false,
                signals = listOf("professional_mode_enabled"),
                previousEmotion = previousEstimate?.tentativeEmotion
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
                signals = listOf("manual_mode:${personalityConfig.preferredDefaultMode.name}"),
                previousEmotion = previousEstimate?.tentativeEmotion
            )
        }

        val hasSarcasmMarker = SARCASM_MARKERS.containsMatchIn(lower)
        if (hasSarcasmMarker) {
            signals += "sarcasm_or_dry_frustration"
        }

        val hasFrustrated = hasSarcasmMarker || FRUSTRATED_REGEX.containsMatchIn(lower)
        val hasPlayful = PLAYFUL_REGEX.containsMatchIn(lower) || (!hasFrustrated && text.contains("!!") && GREETING_PLAYFUL.containsMatchIn(lower))
        val hasAmusement = !hasFrustrated && JOKE_AMUSEMENT_REGEX.containsMatchIn(lower)
        val hasCelebration = !hasSarcasmMarker && !hasFrustrated && !hasPlayful && !hasAmusement &&
            !NEGATED_SUCCESS_REGEX.containsMatchIn(lower) && CELEBRATION_REGEX.containsMatchIn(lower)
        val hasSurprise = !hasFrustrated && SURPRISE_REGEX.containsMatchIn(lower)
        val hasSadOrDown = SAD_REGEX.containsMatchIn(lower)
        val hasWorriedOrStress = WORRIED_REGEX.containsMatchIn(lower)
        val hasTiredOrLate = TIRED_REGEX.containsMatchIn(lower) ||
            (GOODNIGHT_REGEX.containsMatchIn(lower) || (hourOfDay24 != null && (hourOfDay24 >= 23 || hourOfDay24 < 5) && GREETING_SOFT.containsMatchIn(lower)))
        val hasAffection = AFFECTIONATE_REGEX.containsMatchIn(lower)
        val hasGratitude = GRATITUDE_EXPLICIT_REGEX.containsMatchIn(lower) && !hasAffection
        val hasStorytelling = STORYTELLING_REGEX.containsMatchIn(lower)
        val hasThoughtful = THOUGHTFUL_REGEX.containsMatchIn(lower)
        val hasUncertain = UNCERTAIN_REGEX.containsMatchIn(lower)
        val hasConcernForOther = CONCERN_OTHER_REGEX.containsMatchIn(lower)
        val feelingBetter = Regex("""\b(?:feel(?:ing)?\s+(?:a\s+bit\s+)?better|much\s+better\s+now)\b""").containsMatchIn(lower)
        val isTaskOrWork = understanding?.inferredIntent == UtteranceIntent.DEVICE_ACTION || TECHNICAL_WORK_REGEX.containsMatchIn(lower)

        val prevUserLower = recentMessages
            .filter { it.sender == ChatMessage.Sender.USER }
            .takeLast(2)
            .joinToString(" ") { it.text.lowercase() }
        val priorDistress = !feelingBetter && (
            SAD_REGEX.containsMatchIn(prevUserLower) ||
                WORRIED_REGEX.containsMatchIn(prevUserLower) ||
                TIRED_REGEX.containsMatchIn(prevUserLower)
            )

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
            hasSurprise && !hasSadOrDown -> {
                signals += "surprise_or_discovery_cues"
                rawEmotion = TentativeEmotion.SURPRISE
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
            hasConcernForOther -> {
                signals += "concern_cues"
                rawEmotion = TentativeEmotion.CONCERN
                confidence = EmotionConfidence.LOW
                isAmbiguous = true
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
            hasAmusement -> {
                signals += "amusement_or_humor_cues"
                rawEmotion = TentativeEmotion.AMUSEMENT
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasAffection -> {
                signals += "warm_appreciation_cues"
                rawEmotion = TentativeEmotion.AFFECTIONATE
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasGratitude -> {
                signals += "gratitude_cues"
                rawEmotion = TentativeEmotion.GRATITUDE
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasStorytelling -> {
                signals += "storytelling_request"
                rawEmotion = TentativeEmotion.CALM
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            hasThoughtful -> {
                signals += "thoughtful_hesitation_cues"
                rawEmotion = TentativeEmotion.THOUGHTFUL
                confidence = EmotionConfidence.LOW
                isAmbiguous = true
            }
            hasUncertain -> {
                signals += "uncertainty_cues"
                rawEmotion = TentativeEmotion.UNCERTAIN
                confidence = EmotionConfidence.LOW
                isAmbiguous = true
            }
            isTaskOrWork && !priorDistress -> {
                signals += "task_or_technical_intent"
                rawEmotion = TentativeEmotion.FOCUSED
                confidence = EmotionConfidence.MODERATE
                isAmbiguous = false
            }
            HAPPY_REGEX.containsMatchIn(lower) || feelingBetter -> {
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

        // Tentative non-binding acoustic signal (never overrides sadness from quiet volume alone).
        if (acousticHint != null && acousticHint.speakingDurationMs > 3000L && acousticHint.silenceBeforeEndMs > 900L) {
            signals += "acoustic_hesitant_cadence_tentative"
        }

        val mode = mapEmotionToMode(
            emotion = rawEmotion,
            isWork = isTaskOrWork,
            hasStory = hasStorytelling,
            config = personalityConfig,
            userLower = lower
        )

        val prevEmotion = previousEstimate?.tentativeEmotion
        val transitionNote = if (prevEmotion != null && prevEmotion != rawEmotion) {
            "Mood shifted gently from ${prevEmotion.label} toward ${rawEmotion.label}."
        } else {
            ""
        }

        return EmotionalContextEstimate(
            tentativeEmotion = rawEmotion,
            confidence = confidence,
            recommendedMode = mode,
            isAmbiguous = isAmbiguous,
            signals = signals,
            previousEmotion = prevEmotion,
            transitionNote = transitionNote
        )
    }

    private fun mapEmotionToMode(
        emotion: TentativeEmotion,
        isWork: Boolean,
        hasStory: Boolean,
        config: PersonalityProfileConfig,
        userLower: String
    ): AmePersonalityMode {
        if (hasStory) return AmePersonalityMode.STORYTELLING
        return when (emotion) {
            TentativeEmotion.EXCITED -> AmePersonalityMode.CELEBRATION
            TentativeEmotion.SURPRISE -> if (DISCOVERY_CURIOUS_REGEX.containsMatchIn(userLower)) AmePersonalityMode.CURIOUS else AmePersonalityMode.PLAYFUL
            TentativeEmotion.SAD,
            TentativeEmotion.DISAPPOINTED,
            TentativeEmotion.CONCERN,
            TentativeEmotion.WORRIED -> AmePersonalityMode.CARING
            TentativeEmotion.FRUSTRATED -> if (isWork) AmePersonalityMode.FOCUSED else AmePersonalityMode.CALM
            TentativeEmotion.TIRED,
            TentativeEmotion.CALM -> AmePersonalityMode.CALM
            TentativeEmotion.PLAYFUL,
            TentativeEmotion.AMUSEMENT -> if (config.playfulness >= 0.25f) AmePersonalityMode.PLAYFUL else AmePersonalityMode.EVERYDAY
            TentativeEmotion.THOUGHTFUL,
            TentativeEmotion.UNCERTAIN -> AmePersonalityMode.THOUGHTFUL
            TentativeEmotion.FOCUSED -> AmePersonalityMode.FOCUSED
            TentativeEmotion.GRATITUDE -> AmePersonalityMode.EVERYDAY
            TentativeEmotion.HAPPY,
            TentativeEmotion.AFFECTIONATE -> if (config.playfulness >= 0.65f && emotion == TentativeEmotion.HAPPY) {
                AmePersonalityMode.PLAYFUL
            } else {
                AmePersonalityMode.EVERYDAY
            }
            TentativeEmotion.CURIOUS -> when {
                isWork -> AmePersonalityMode.FOCUSED
                CURIOUS_MODE_TRIGGER.containsMatchIn(userLower) -> AmePersonalityMode.CURIOUS
                else -> AmePersonalityMode.EVERYDAY
            }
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
        private val SURPRISE_REGEX = Regex(
            """\b(?:guess\s+what|no\s+way|oh+\s+really+|unbelievable|waittt*|wait\s+really|whaa+t|really+\?!)"""
        )
        private val SAD_REGEX = Regex(
            """\b(sad|heartbroken|lonely|down\s+today|feel\s+awful|feel\s+bad|crying|depressed|upset|miss\s+them|hurt|disappointed)\b"""
        )
        private val WORRIED_REGEX = Regex(
            """\b(worried|anxious|stressed|stress|exam\s+tomorrow|exams|nervous|panicking|panic|scared|overwhelmed|afraid|deadline)\b"""
        )
        private val CONCERN_OTHER_REGEX = Regex(
            """\b(sick|hospital|accident|not\s+feeling\s+well|got\s+hurt|fell\s+ill)\b"""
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
            """\b(hehe+|haha+|lol+|lmao|joking|kidding|teasing|bet\s+you|dare\s+you|roast|smug|hehehe|silly\s+girl)\b|😜|😏|😂|😆"""
        )
        private val JOKE_AMUSEMENT_REGEX = Regex(
            """\b(that\s+was\s+funny|tell\s+me\s+(?:a\s+)?(?:\w+\s+)?joke|knock\s+knock|pun|hilarious)\b"""
        )
        private val AFFECTIONATE_REGEX = Regex(
            """\b(love\s+you|miss\s+you|you['’]?re\s+(?:the\s+)?best|thank\s+you\s+so\s+much|sweet\s+of\s+you|cute|adorable|appreciate\s+you)\b"""
        )
        private val GRATITUDE_EXPLICIT_REGEX = Regex(
            """\b(thank\s+you+|thanks+\s*(?:a\s+lot|so\s+much|for\s+helping)?|grateful|appreciate\s+it)\b"""
        )
        private val STORYTELLING_REGEX = Regex(
            """\b(tell\s+me\s+a\s+(?:short\s+)?story|bedtime\s+story|narrate\s+(?:a|this)|storytime)\b"""
        )
        private val THOUGHTFUL_REGEX = Regex(
            """^(?:hmmm+|let\s+me\s+think|on\s+second\s+thought)\b.*\b(?:better\s+way|wonder|compare|philosoph|meaning)\b"""
        )
        private val UNCERTAIN_REGEX = Regex(
            """\b(not\s+sure\s+what\s+to|confused\s+about|maybe\s+or\s+maybe|torn\s+between)\b"""
        )
        private val HAPPY_REGEX = Regex(
            """\b(awesome|amazing|nice|cool|good\s+news|happy|great\s+day|feeling\s+good)\b"""
        )
        private val GREETING_PLAYFUL = Regex("""^(?:heyy+|hii+|zarro+|ameila+|ame+)""")
        private val GREETING_SOFT = Regex("""^(?:hey|hi|ameila|ame|can['’]?t)""")
        private val DISCOVERY_CURIOUS_REGEX = Regex("""\b(guess\s+what|really\??!|happened)\b""")
        private val CURIOUS_MODE_TRIGGER = Regex("""\b(guess\s+what|tell\s+me\s+everything|curious\s+about|wonder\s+what)\b""")
        private val TECHNICAL_WORK_REGEX = Regex(
            """\b(compile|gradle|kotlin|python|debug|stack\s+trace|sql|server|deploy|git|commit|pull\s+request|schedule|alarm|timer|calendar|battery|wi-?fi|bluetooth|bug|bugs|error|errors|code|function|script|builds?|crash(?:es|ed|ing)?|pss|memory|16\s*kb|apk|lint(?:debug)?|sha-?256|checksums?|adb|refactor|datastore|migration|accessibility)\b"""
        )
    }
}
