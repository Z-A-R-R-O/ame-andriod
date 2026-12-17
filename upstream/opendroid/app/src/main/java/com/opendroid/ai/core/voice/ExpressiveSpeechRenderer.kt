package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion

/**
 * Audition & runtime synthesis tiers for Project ALIVE:
 * - [ORIGINAL_WHITE]: Unmodified baseline Kokoro af_heart.
 * - [ENHANCED_PROSODY]: White Prosody (clean phrasing, safe sustained vowels, calibrated pace, natural pauses).
 * - [WHITE_ALIVE_HYBRID]: White Prosody + curated offline ALIVE vocalization assets on one continuous 24 kHz AudioTrack.
 */
enum class WhiteExpressionMode(val id: String, val label: String, val subtitle: String) {
    ORIGINAL_WHITE("original_white", "Original White", "Baseline Kokoro af_heart with plain cleanup"),
    ENHANCED_PROSODY("enhanced_prosody", "Enhanced Prosody", "Natural phrasing, safe vowels & calibrated cadence"),
    WHITE_ALIVE_HYBRID("white_alive_hybrid", "White ALIVE Hybrid", "GPU Kokoro White + curated vocalizations on 1 track")
}

/**
 * Genuine backend-supported delivery hints separating displayed chat text from spoken audio synthesis.
 */
data class SpeechDeliveryMetadata(
    val emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
    val personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
    val expressivenessIntensity: Float = 0.70f,
    val clausePauseHintMs: Int = 0,
    val strippedInternalTagCount: Int = 0,
    val usedNativeExpressionTags: Boolean = false,
    val appliedElongatedPhonemes: Boolean = false,
    val expressionMode: WhiteExpressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID
)

/**
 * Clean separation produced by [ExpressiveSpeechRenderer] between [displayedText] shown to Zarro
 * in Chat and [normalizedSpokenText] sent to Kokoro White or Android TTS.
 */
data class RenderedSpeechUtterance(
    val displayedText: String,
    val normalizedSpokenText: String,
    val metadata: SpeechDeliveryMetadata
)

/**
 * ExpressiveSpeechRenderer V3 (Project ALIVE — WHITE PROSODY).
 *
 * Bridges conversational LLM output and capability-verified Kokoro White playback:
 * - Preserves [displayedText] faithfully for UI readability (including natural expressive spelling).
 * - Strips internal emotion/stage directives (`[calm]`, `(softly)`, `<emotion>`, `<pause/>`, `[laugh]`)
 *   so raw directive markup is NEVER spoken literally aloud.
 * - Uses smooth, Kokoro-eSpeak-verified phonetic forms (`Thank yoou,`, `so cuute`, `Zah-roh,`)
 *   while avoiding known eSpeak distortions observed during pilot benchmarks
 *   (`Aaww` -> "I owe", `Hmm-mm` -> "Hello", `Hmm.` -> "Hamilton", `Ooh` -> "You").
 * - Enforces custom name pronunciations (`Zarro` = `Zah-roh`, `Ame` = `Ah-meh`, `Zenro` = `Zen-roh`).
 */
object ExpressiveSpeechRenderer {

    private val INTERNAL_TAG_BRACKET = Regex(
        """\[(warm|caring|playful|calm|soft|excited|cheerful|gentle|serious|focused|sighs?|laughs?|laughter|chuckles?|pause|giggles?|gasps?|aww|hmm|whisper(?:ing)?|happy|surprised|crying|groans?|cough|sniff|clear_throat|yawn|angry|sad|fear|disgust|sarcastic|confirmation-en|question-[a-z]+|surprise-[a-z]+|dissatisfaction-hnn)]""",
        RegexOption.IGNORE_CASE
    )
    private val INTERNAL_TAG_ANGLE = Regex("""</?(?:emotion|tone|mood|style|delivery|pause|prosody|laugh|sigh|breath)[^>]*>""", RegexOption.IGNORE_CASE)
    private val INTERNAL_STAGE_PAREN = Regex("""\((softly|warmly|gently|playfully|quietly|smiling|laughs?|chuckles?|sighs?|giggles?|gasps?)\)""", RegexOption.IGNORE_CASE)

    private val OMNIVOICE_LAUGH_TRIGGER = Regex("""\b(?:hahaha+|hehe+|haha+)\b[!.,\s]*|\[(?:laughs?|laughter|chuckles?|giggles?)]""", RegexOption.IGNORE_CASE)
    private val OMNIVOICE_SIGH_TRIGGER = Regex("""\[sighs?]|^(?:phew)\b[.,\s]*""", RegexOption.IGNORE_CASE)
    private val OMNIVOICE_SURPRISE_TRIGGER = Regex("""\[gasps?]|^(?:whaa+t|oh+)[!?.,\s]+""", RegexOption.IGNORE_CASE)

    // Smooth sustained-vowel rules verified against Whisper pilot benchmarks (zero distorted tokens).
    private val SUSTAINED_PHONEME_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\bthank\s+you{3,}\b""", RegexOption.IGNORE_CASE) to "Thank yoou,",
        Regex("""\byou{3,}\b""", RegexOption.IGNORE_CASE) to "yoou",
        Regex("""\bcute{3,}\b""", RegexOption.IGNORE_CASE) to "cuute",
        Regex("""\bso+o{3,}\b""", RegexOption.IGNORE_CASE) to "soo",
        Regex("""\bwhaa+t\b""", RegexOption.IGNORE_CASE) to "What",
        Regex("""\bno{3,}\b""", RegexOption.IGNORE_CASE) to "No!",
        Regex("""\bwelcome{3,}\b""", RegexOption.IGNORE_CASE) to "welcoome"
    )

    // Non-stuttering normalization rules preventing Kokoro eSpeak hallucinations.
    private val EXPRESSIVE_SPEECH_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\bhe+y{2,}\b""", RegexOption.IGNORE_CASE) to "Hey,",
        Regex("""\bhi{2,}\b""", RegexOption.IGNORE_CASE) to "Hi,",
        Regex("""\bz+a+r+o{2,}\b""", RegexOption.IGNORE_CASE) to "Zah-roh",
        Regex("""\bame+e+\b""", RegexOption.IGNORE_CASE) to "Ah-meh",
        Regex("""\ba+w{2,}\b""", RegexOption.IGNORE_CASE) to "Aww,",
        Regex("""\bo+h{2,}\b""", RegexOption.IGNORE_CASE) to "Oh,",
        Regex("""\b(?:h+m{2,}|mm{2,})\b""", RegexOption.IGNORE_CASE) to "Mm,",
        Regex("""\by+e+s{2,}\b""", RegexOption.IGNORE_CASE) to "Yes!",
        Regex("""\b(?:he){2,}h?\b""", RegexOption.IGNORE_CASE) to "Hehe,",
        Regex("""\b(?:ha){2,}h?\b""", RegexOption.IGNORE_CASE) to "Ha ha!",
        Regex("""\bu+g+h{2,}\b""", RegexOption.IGNORE_CASE) to "Ugh,",
        Regex("""\bwait{2,}\b""", RegexOption.IGNORE_CASE) to "Wait,",
        Regex("""\breall+y{2,}\b""", RegexOption.IGNORE_CASE) to "Really",
        Regex("""\bgood\s*night{2,}\b""", RegexOption.IGNORE_CASE) to "Goodnight,",
        Regex("""\bnight{2,}\b""", RegexOption.IGNORE_CASE) to "night,",
        Regex("""\bso{3,}\b""", RegexOption.IGNORE_CASE) to "so",
        Regex("""\byay{2,}\b""", RegexOption.IGNORE_CASE) to "Yay!"
    )

    private val TRIPLE_LETTER_RUN = Regex("""(\p{L})\1{2,}""")
    private val REDUNDANT_PUNCT = Regex("""([,!?.])\1+""")
    private val COMMA_PERIOD_FIX = Regex(""",+\s*([!?.])""")
    private val DOUBLE_COMMA_FIX = Regex(""",(?:\s*,)+""")
    private val MULTI_SPACE = Regex("""[ \t]{2,}""")

    fun render(
        rawResponseText: String,
        emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
        personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
        expressivenessIntensity: Float = 0.65f,
        forKokoroBackend: Boolean = true,
        allowSustainedPhonemes: Boolean = true,
        expressionMode: WhiteExpressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
        forOmniVoiceBackend: Boolean = false
    ): RenderedSpeechUtterance {
        if (rawResponseText.isBlank()) {
            return RenderedSpeechUtterance(
                displayedText = rawResponseText,
                normalizedSpokenText = "",
                metadata = SpeechDeliveryMetadata(
                    emotion = emotion,
                    personalityMode = personalityMode,
                    expressivenessIntensity = expressivenessIntensity,
                    expressionMode = expressionMode
                )
            )
        }

        var tagCount = 0
        fun stripTagsForDisplay(input: String): String {
            var s = input
            s = INTERNAL_TAG_BRACKET.replace(s) { tagCount++; "" }
            s = INTERNAL_TAG_ANGLE.replace(s) { tagCount++; "" }
            s = INTERNAL_STAGE_PAREN.replace(s) { tagCount++; "" }
            return s.replace(MULTI_SPACE, " ").trim()
        }

        val cleanDisplay = stripTagsForDisplay(rawResponseText)
        if (forOmniVoiceBackend) {
            return renderOmniVoiceInternal(
                rawInput = rawResponseText,
                cleanDisplay = cleanDisplay,
                strippedTagCount = tagCount,
                emotion = emotion,
                personalityMode = personalityMode,
                expressivenessIntensity = expressivenessIntensity,
                expressionMode = expressionMode
            )
        }
        var spoken = SpokenTextPreparer.prepareForSpeech(cleanDisplay)

        var appliedSustained = false
        if (expressionMode != WhiteExpressionMode.ORIGINAL_WHITE &&
            allowSustainedPhonemes &&
            expressivenessIntensity >= 0.45f
        ) {
            for ((pattern, replacement) in SUSTAINED_PHONEME_RULES) {
                if (pattern.containsMatchIn(spoken)) {
                    spoken = pattern.replace(spoken, replacement)
                    appliedSustained = true
                }
            }
        }

        if (expressionMode != WhiteExpressionMode.ORIGINAL_WHITE) {
            for ((pattern, replacement) in EXPRESSIVE_SPEECH_RULES) {
                spoken = pattern.replace(spoken, replacement)
            }
            spoken = TRIPLE_LETTER_RUN.replace(spoken) { m ->
                val ch = m.groupValues[1]
                if (ch.equals("w", ignoreCase = true) || ch.equals("m", ignoreCase = true)) {
                    ch + ch
                } else {
                    ch
                }
            }

            if (expressivenessIntensity >= 0.4f &&
                (personalityMode == AmePersonalityMode.CALM ||
                    emotion == TentativeEmotion.TIRED ||
                    emotion == TentativeEmotion.SAD)
            ) {
                spoken = spoken.replace('!', '.')
            }

            spoken = COMMA_PERIOD_FIX.replace(spoken) { it.groupValues[1] }
            spoken = DOUBLE_COMMA_FIX.replace(spoken, ",")
            spoken = REDUNDANT_PUNCT.replace(spoken) { it.groupValues[1] }
            spoken = spoken.replace(MULTI_SPACE, " ").trim()
        }

        if (forKokoroBackend && spoken.isNotEmpty()) {
            spoken = SpokenTextPreparer.applyKokoroCustomPronunciations(spoken)
        }

        val pauseHintMs = when {
            expressionMode == WhiteExpressionMode.ORIGINAL_WHITE -> 0
            personalityMode == AmePersonalityMode.CALM || personalityMode == AmePersonalityMode.CARING -> 140
            personalityMode == AmePersonalityMode.STORYTELLING -> 150
            personalityMode == AmePersonalityMode.THOUGHTFUL -> 160
            personalityMode == AmePersonalityMode.CELEBRATION || personalityMode == AmePersonalityMode.PLAYFUL -> 45
            else -> 80
        }

        return RenderedSpeechUtterance(
            displayedText = cleanDisplay,
            normalizedSpokenText = spoken,
            metadata = SpeechDeliveryMetadata(
                emotion = emotion,
                personalityMode = personalityMode,
                expressivenessIntensity = expressivenessIntensity.coerceIn(0f, 1f),
                clausePauseHintMs = pauseHintMs,
                strippedInternalTagCount = tagCount,
                usedNativeExpressionTags = false,
                appliedElongatedPhonemes = appliedSustained,
                expressionMode = expressionMode
            )
        )
    }

    private fun renderOmniVoiceInternal(
        rawInput: String,
        cleanDisplay: String,
        strippedTagCount: Int,
        emotion: TentativeEmotion,
        personalityMode: AmePersonalityMode,
        expressivenessIntensity: Float,
        expressionMode: WhiteExpressionMode
    ): RenderedSpeechUtterance {
        var spoken = SpokenTextPreparer.prepareForSpeech(cleanDisplay)
        // HARMONY vowel preservation: keep gentle 3-4 letter expressive stretches ("Awwww", "youuuu", "Yesss")
        // matching Golden ANGELIC delivery when expressiveness is enabled; only clamp extreme 5+ letter runs
        // down to 3-4 letters or flatten when FOCUSED / ORIGINAL_WHITE.
        val keepExpressiveVowels = expressionMode != WhiteExpressionMode.ORIGINAL_WHITE &&
            personalityMode != AmePersonalityMode.FOCUSED &&
            expressivenessIntensity >= 0.40f
        if (!keepExpressiveVowels) {
            for ((pattern, replacement) in EXPRESSIVE_SPEECH_RULES) {
                val cleanReplacement = replacement
                    .replace("uh-may-la", "Ameila")
                    .replace("Zah-roh", "Zarro")
                    .replace("Ah-meh", "Ame")
                spoken = pattern.replace(spoken, cleanReplacement)
            }
            spoken = TRIPLE_LETTER_RUN.replace(spoken) { m -> m.groupValues[1] }
        } else {
            spoken = Regex("""([A-Za-z])\1{4,}""").replace(spoken) { m ->
                val ch = m.groupValues[1]
                ch + ch + ch + ch
            }
        }
        spoken = VoicePronunciationGuard.applyValidatedPronunciations(spoken)
        spoken = spoken.replace("..", ".")
        spoken = spoken.replace("!.", "!").replace("?.", "?").replace(".!", "!")
        spoken = COMMA_PERIOD_FIX.replace(spoken) { it.groupValues[1] }
        spoken = DOUBLE_COMMA_FIX.replace(spoken, ",")
        spoken = REDUNDANT_PUNCT.replace(spoken) { it.groupValues[1] }
        spoken = spoken.replace(MULTI_SPACE, " ").trim()

        // Emit AT MOST one verified OmniVoice native tag when mood & expressiveness fit cleanly.
        var usedNativeTag = false
        val allowTags = expressionMode != WhiteExpressionMode.ORIGINAL_WHITE &&
            expressivenessIntensity >= 0.48f &&
            personalityMode != AmePersonalityMode.FOCUSED
        if (allowTags && spoken.isNotEmpty()) {
            val wantsLaugh = OMNIVOICE_LAUGH_TRIGGER.containsMatchIn(rawInput) ||
                ((emotion == TentativeEmotion.AMUSEMENT || emotion == TentativeEmotion.PLAYFUL || personalityMode == AmePersonalityMode.CELEBRATION) &&
                    expressivenessIntensity >= 0.72f)
            val wantsSigh = !wantsLaugh && OMNIVOICE_SIGH_TRIGGER.containsMatchIn(rawInput)
            val wantsSurprise = !wantsLaugh && !wantsSigh && OMNIVOICE_SURPRISE_TRIGGER.containsMatchIn(rawInput)

            when {
                wantsLaugh -> {
                    // Clean up standalone written laugh tokens anywhere before emitting native [laughter].
                    spoken = spoken
                        .replace(Regex("""\b(?:Hehe|Ha\s*ha)\b[,!.]*\s*""", RegexOption.IGNORE_CASE), " ")
                        .replace(Regex("""^[,\s.!]+"""), "")
                        .replace(MULTI_SPACE, " ")
                        .trim()
                    spoken = if (spoken.isEmpty()) "[laughter]" else "[laughter] $spoken"
                    usedNativeTag = true
                }
                wantsSigh -> {
                    spoken = spoken
                        .replace(Regex("""^(?:Phew)\b[,!.\s]*""", RegexOption.IGNORE_CASE), "")
                        .trim()
                    spoken = if (spoken.isEmpty()) "[sigh]" else "[sigh] $spoken"
                    usedNativeTag = true
                }
                wantsSurprise && spoken.contains(Regex("""^Oh[!,.\s]+""", RegexOption.IGNORE_CASE)) -> {
                    spoken = "[surprise-oh] " + spoken.replaceFirst(Regex("""^Oh[!,.\s]+""", RegexOption.IGNORE_CASE), "").trimStart()
                    usedNativeTag = true
                }
            }
        }
        // Preserve natural comma before greeting words ("Aww, thank you" rather than "Aww. thank you")
        spoken = spoken
            .replace(Regex("""^(Aww|Mm|Oh)[.!]\s+(?=[a-z])"""), "$1, ")
            .replace(Regex("""([!?]),+"""), "$1")
            .replace(MULTI_SPACE, " ")
            .trim()

        val pauseHintMs = when {
            personalityMode == AmePersonalityMode.CALM || personalityMode == AmePersonalityMode.CARING -> 120
            personalityMode == AmePersonalityMode.STORYTELLING -> 130
            personalityMode == AmePersonalityMode.THOUGHTFUL -> 140
            else -> 65
        }

        return RenderedSpeechUtterance(
            displayedText = cleanDisplay,
            normalizedSpokenText = spoken.trim(),
            metadata = SpeechDeliveryMetadata(
                emotion = emotion,
                personalityMode = personalityMode,
                expressivenessIntensity = expressivenessIntensity.coerceIn(0f, 1f),
                clausePauseHintMs = pauseHintMs,
                strippedInternalTagCount = strippedTagCount,
                usedNativeExpressionTags = usedNativeTag,
                appliedElongatedPhonemes = false,
                expressionMode = expressionMode
            )
        )
    }
}
