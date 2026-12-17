package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion

/**
 * Genuine backend-supported delivery hints separating displayed chat text from spoken audio synthesis.
 */
data class SpeechDeliveryMetadata(
    val emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
    val personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
    val expressivenessIntensity: Float = 0.65f,
    val clausePauseHintMs: Int = 0,
    val strippedInternalTagCount: Int = 0,
    val usedNativeExpressionTags: Boolean = false
)

/**
 * Clean separation produced by [ExpressiveSpeechRenderer] between [displayedText] shown to Zarro
 * in Chat and [normalizedSpokenText] sent to Kokoro / Android TTS.
 */
data class RenderedSpeechUtterance(
    val displayedText: String,
    val normalizedSpokenText: String,
    val metadata: SpeechDeliveryMetadata
)

/**
 * Bridges conversational LLM output and the WHITE III GPU Kokoro (`af_heart`) pipeline.
 *
 * Responsibilities:
 * - Preserves [displayedText] faithfully for UI readability (including natural expressive spelling).
 * - Strips internal emotion/stage directives (`[calm]`, `(softly)`, `<caring>`) so they are NEVER spoken aloud.
 * - Normalizes expressive vowel/consonant elongations (`Heyyy`, `Zarrooo`, `Awww`, `Hmmmm`, `Yessss`,
 *   `Ohhh`, `Goodnighttt`, `Reallyyy?`) into smooth, non-stuttering phonetic spellings that Kokoro G2P
 *   speaks warmly and naturally with zero latency regression.
 * - Enforces custom name pronunciations (`Zarro` = `Zah-roo`, `Ame` = `Ah-meh`, `Zenro` = `Zen-roh`).
 */
object ExpressiveSpeechRenderer {

    private val INTERNAL_TAG_BRACKET = Regex("""\[(warm|caring|playful|calm|soft|excited|cheerful|gentle|serious|focused|sigh|laughs?|chuckles?|pause|whisper(?:ing)?)\]""", RegexOption.IGNORE_CASE)
    private val INTERNAL_TAG_ANGLE = Regex("""</?(?:emotion|tone|mood|style|delivery|pause)[^>]*>""", RegexOption.IGNORE_CASE)
    private val INTERNAL_STAGE_PAREN = Regex("""\((softly|warmly|gently|playfully|quietly|smiling|laughs?|chuckles?|sighs?)\)""", RegexOption.IGNORE_CASE)

    // Exact curated mappings for common expressive conversational spellings tested against Kokoro af_heart.
    private val EXPRESSIVE_SPEECH_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\bhe+y{2,}\b""", RegexOption.IGNORE_CASE) to "Hey,",
        Regex("""\bhi{2,}\b""", RegexOption.IGNORE_CASE) to "Hi,",
        Regex("""\bz+a+r+o{2,}\b""", RegexOption.IGNORE_CASE) to "Zah-roo",
        Regex("""\bame+e+\b""", RegexOption.IGNORE_CASE) to "Ah-meh",
        Regex("""\ba+w{2,}\b""", RegexOption.IGNORE_CASE) to "Aww,",
        Regex("""\bo+h{2,}\b""", RegexOption.IGNORE_CASE) to "Oh,",
        Regex("""\bh+m{2,}\b""", RegexOption.IGNORE_CASE) to "Hmm,",
        Regex("""\by+e+s{2,}\b""", RegexOption.IGNORE_CASE) to "Yes!",
        Regex("""\b(?:he){2,}h?\b""", RegexOption.IGNORE_CASE) to "Hehe,",
        Regex("""\bwait{2,}\b""", RegexOption.IGNORE_CASE) to "Wait,",
        Regex("""\breall+y{2,}\b""", RegexOption.IGNORE_CASE) to "Really",
        Regex("""\bgood\s*night{2,}\b""", RegexOption.IGNORE_CASE) to "Goodnight,",
        Regex("""\bnight{2,}\b""", RegexOption.IGNORE_CASE) to "night,",
        Regex("""\bso{3,}\b""", RegexOption.IGNORE_CASE) to "so",
        Regex("""\byay{2,}\b""", RegexOption.IGNORE_CASE) to "Yay!"
    )

    // Catch-all smoothing for arbitrary 3+ repeated trailing letters (e.g. "pleaseee" -> "please", "noooo" -> "no")
    // while keeping English double letters intact.
    private val SUPERTONIC_LAUGH_CUE = Regex("""\b(?:he+he+|ha+ha+|hehehe|hahaha)\b[,!\s]*""", RegexOption.IGNORE_CASE)
    private val SUPERTONIC_SIGH_CUE = Regex("""\ba+w{2,}\b[,.\s]*""", RegexOption.IGNORE_CASE)
    private val SUPERTONIC_BREATH_CUE = Regex("""\bh+m{2,}\b[,.\s]*""", RegexOption.IGNORE_CASE)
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
        enableNativeExpressionTags: Boolean = false
    ): RenderedSpeechUtterance {
        if (rawResponseText.isBlank()) {
            return RenderedSpeechUtterance(
                displayedText = rawResponseText,
                normalizedSpokenText = "",
                metadata = SpeechDeliveryMetadata(
                    emotion = emotion,
                    personalityMode = personalityMode,
                    expressivenessIntensity = expressivenessIntensity
                )
            )
        }

        // Count & strip leaked internal tags from both displayed text and spoken text.
        var tagCount = 0
        fun stripTags(input: String): String {
            var s = input
            s = INTERNAL_TAG_BRACKET.replace(s) { tagCount++; "" }
            s = INTERNAL_TAG_ANGLE.replace(s) { tagCount++; "" }
            s = INTERNAL_STAGE_PAREN.replace(s) { tagCount++; "" }
            return s.replace(MULTI_SPACE, " ").trim()
        }

        val cleanDisplay = stripTags(rawResponseText)
        var spoken = SpokenTextPreparer.prepareForSpeech(cleanDisplay)

        var emittedNativeTag = false
        if (enableNativeExpressionTags && expressivenessIntensity >= 0.25f) {
            if (SUPERTONIC_LAUGH_CUE.containsMatchIn(spoken)) {
                spoken = SUPERTONIC_LAUGH_CUE.replaceFirst(spoken, "<laugh> ")
                emittedNativeTag = true
            }
            if (SUPERTONIC_SIGH_CUE.containsMatchIn(spoken)) {
                spoken = SUPERTONIC_SIGH_CUE.replaceFirst(spoken, "<sigh> ")
                emittedNativeTag = true
            }
            if (SUPERTONIC_BREATH_CUE.containsMatchIn(spoken)) {
                spoken = SUPERTONIC_BREATH_CUE.replaceFirst(spoken, "<breath> ")
                emittedNativeTag = true
            }
        }

        // Normalize expressive elongated spellings so G2P speaks fluidly without stutters.
        for ((pattern, replacement) in EXPRESSIVE_SPEECH_RULES) {
            spoken = pattern.replace(spoken, replacement)
        }
        spoken = TRIPLE_LETTER_RUN.replace(spoken) { m ->
            val ch = m.groupValues[1]
            // Preserve double 'w' in "aww" or double 'm' in "hmm", collapse consonant/vowel triples cleanly.
            if (ch.equals("w", ignoreCase = true) || ch.equals("m", ignoreCase = true)) {
                ch + ch
            } else {
                ch
            }
        }

        // Adjust natural emotional pacing using genuine punctuation cues (supported cleanly without model reload).
        if (expressivenessIntensity >= 0.4f &&
            (personalityMode == AmePersonalityMode.CALM || emotion == TentativeEmotion.TIRED || emotion == TentativeEmotion.SAD)
        ) {
            // Soften harsh exclamation bangs during caring / late-night moments unless celebrating.
            spoken = spoken.replace('!', '.')
        }

        spoken = COMMA_PERIOD_FIX.replace(spoken) { it.groupValues[1] }
        spoken = DOUBLE_COMMA_FIX.replace(spoken, ",")
        spoken = REDUNDANT_PUNCT.replace(spoken) { it.groupValues[1] }
        spoken = spoken.replace(MULTI_SPACE, " ").trim()

        if ((forKokoroBackend || enableNativeExpressionTags) && spoken.isNotEmpty()) {
            spoken = SpokenTextPreparer.applyKokoroCustomPronunciations(spoken)
        }

        val pauseHintMs = when (personalityMode) {
            AmePersonalityMode.CALM, AmePersonalityMode.CARING -> 140
            AmePersonalityMode.CELEBRATION, AmePersonalityMode.PLAYFUL -> 40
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
                usedNativeExpressionTags = emittedNativeTag
            )
        )
    }
}
