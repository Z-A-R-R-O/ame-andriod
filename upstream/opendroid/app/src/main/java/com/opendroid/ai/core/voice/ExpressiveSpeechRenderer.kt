package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion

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
    val appliedElongatedPhonemes: Boolean = false
)

/**
 * Clean separation produced by [ExpressiveSpeechRenderer] between [displayedText] shown to Zarro
 * in Chat and [normalizedSpokenText] sent to Kokoro / Pocket / Supertonic / Android TTS.
 */
data class RenderedSpeechUtterance(
    val displayedText: String,
    val normalizedSpokenText: String,
    val metadata: SpeechDeliveryMetadata
)

/**
 * ExpressiveSpeechRenderer V2 (Operation SOUL).
 *
 * Bridges conversational LLM output and capability-verified voice backends:
 * - Preserves [displayedText] faithfully for UI readability (including natural expressive spelling).
 * - Strips internal emotion/stage directives (`[calm]`, `(softly)`, `<emotion>`, `<pause/>`) so they
 *   are NEVER spoken aloud on any backend.
 * - Uses smooth, non-stuttering 2-letter sustained vowel forms (`Awwwwww` -> `Aaww,`, `Thank youuuu` ->
 *   `Thank yoou,`, `So cuteeee` -> `so cuute`, `Hahahaha` -> `Ha ha ha!`, `Zarrooooo` -> `Zah-roo,`)
 *   when [allowSustainedPhonemes] is active so G2P models linger gently without robotic triple-letter
 *   glitches or mechanical repetition.
 * - Emits native `<laugh>`, `<sigh>`, `<breath>` ONLY when [enableNativeExpressionTags] is true
 *   for backends verified to support them (`Supertonic 3`).
 * - Enforces custom name pronunciations (`Zarro` = `Zah-roo`, `Ame` = `Ah-meh`, `Zenro` = `Zen-roh`).
 */
object ExpressiveSpeechRenderer {

    private val INTERNAL_TAG_BRACKET = Regex("""\[(warm|caring|playful|calm|soft|excited|cheerful|gentle|serious|focused|sigh|laughs?|chuckles?|pause|giggle|gasp|whisper(?:ing)?|happy|surprised|crying|groan|cough|sniff|clear_throat|yawn|angry|sad|fear|disgust|sarcastic)\]""", RegexOption.IGNORE_CASE)
    private val INTERNAL_TAG_NON_CHATTERBOX = Regex("""\[(warm|caring|playful|calm|soft|excited|cheerful|gentle|serious|focused|pause)\]""", RegexOption.IGNORE_CASE)
    private val CHATTERBOX_TAG_NORMALIZER = mapOf(
        "[laughs]" to "[laugh]",
        "[chuckles]" to "[chuckle]",
        "[giggle]" to "[chuckle]"
    )
    private val CHATTERBOX_ANY_TAG_REGEX = Regex("""\[(?:happy|angry|sad|surprised|whispering|fear|disgust|sigh|groan|cough|sarcastic|crying|sniff|gasp|clear_throat|chuckle|yawn|laugh)]""")
    private val CHATTERBOX_CHUCKLE_CUE = Regex("""\b(?:hehe+h?|he+he+|haha+h?)\b[,!\s]*""", RegexOption.IGNORE_CASE)
    private val CHATTERBOX_GASP_CUE = Regex("""\bwait{2,}\b[,!\s]*""", RegexOption.IGNORE_CASE)
    private val INTERNAL_TAG_ANGLE = Regex("""</?(?:emotion|tone|mood|style|delivery|pause|prosody)[^>]*>""", RegexOption.IGNORE_CASE)
    private val INTERNAL_STAGE_PAREN = Regex("""\((softly|warmly|gently|playfully|quietly|smiling|laughs?|chuckles?|sighs?|giggles?)\)""", RegexOption.IGNORE_CASE)

    // Smooth sustained-vowel rules (high expressiveness & long elongations) keeping zero triple-letter runs.
    private val SUSTAINED_PHONEME_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\ba+w{5,}\b""", RegexOption.IGNORE_CASE) to "Aaww,",
        Regex("""\bh+m{5,}\b""", RegexOption.IGNORE_CASE) to "Hmm-mm,",
        Regex("""\bthank\s+you{3,}\b""", RegexOption.IGNORE_CASE) to "Thank yoou,",
        Regex("""\byou{3,}\b""", RegexOption.IGNORE_CASE) to "yoou",
        Regex("""\bcute{3,}\b""", RegexOption.IGNORE_CASE) to "cuute",
        Regex("""\bso+o{3,}\b""", RegexOption.IGNORE_CASE) to "soo",
        Regex("""\bwhaa+t\b""", RegexOption.IGNORE_CASE) to "Whaat",
        Regex("""\bno{3,}\b""", RegexOption.IGNORE_CASE) to "Noo!",
        Regex("""\bo{3,}h+\b""", RegexOption.IGNORE_CASE) to "Ooh,",
        Regex("""\b(?:ha){3,}h?\b""", RegexOption.IGNORE_CASE) to "Ha ha ha!",
        Regex("""\b(?:he){3,}h?\b""", RegexOption.IGNORE_CASE) to "He he,",
        Regex("""\bwelcome{3,}\b""", RegexOption.IGNORE_CASE) to "welcoome"
    )

    // Standard non-stuttering normalization rules (preserves existing baseline behavior cleanly).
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

    private val SUPERTONIC_LAUGH_CUE = Regex("""\b(?:(?:he){2,}h?|(?:ha){2,}h?|he+he+|ha+ha+)\b[,!\s]*""", RegexOption.IGNORE_CASE)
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
        enableNativeExpressionTags: Boolean = false,
        allowSustainedPhonemes: Boolean = true,
        enableChatterboxTags: Boolean = false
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

        var tagCount = 0
        fun stripTagsForDisplay(input: String): String {
            var s = input
            s = INTERNAL_TAG_BRACKET.replace(s) { tagCount++; "" }
            s = INTERNAL_TAG_ANGLE.replace(s) { tagCount++; "" }
            s = INTERNAL_STAGE_PAREN.replace(s) { tagCount++; "" }
            return s.replace(MULTI_SPACE, " ").trim()
        }

        fun prepareSpokenSource(input: String): String {
            if (!enableChatterboxTags) {
                return stripTagsForDisplay(input)
            }
            var s = input
            s = INTERNAL_TAG_NON_CHATTERBOX.replace(s) { "" }
            s = INTERNAL_TAG_ANGLE.replace(s) { "" }
            s = INTERNAL_STAGE_PAREN.replace(s) { "" }
            // Normalize plural Chatterbox tags like [laughs] -> [laugh], [chuckles] -> [chuckle]
            s = Regex("""\[([a-zA-Z_]+)]""").replace(s) { m ->
                val lower = m.value.lowercase()
                CHATTERBOX_TAG_NORMALIZER[lower] ?: lower
            }
            return s.replace(MULTI_SPACE, " ").trim()
        }

        val cleanDisplay = stripTagsForDisplay(rawResponseText)
        val spokenSource = if (enableChatterboxTags) prepareSpokenSource(rawResponseText) else cleanDisplay

        // Protect valid Chatterbox tags from SpokenTextPreparer punctuation/markdown cleanup
        val preservedTags = mutableListOf<String>()
        val shieldedSource = if (enableChatterboxTags) {
            CHATTERBOX_ANY_TAG_REGEX.replace(spokenSource) { m ->
                val idx = preservedTags.size
                preservedTags += m.value
                "XZXCBTAG${idx}XZX"
            }
        } else {
            spokenSource
        }

        var spoken = SpokenTextPreparer.prepareForSpeech(shieldedSource)

        var emittedNativeTag = preservedTags.isNotEmpty()
        if (enableChatterboxTags) {
            preservedTags.forEachIndexed { idx, tag ->
                spoken = spoken.replace("XZXCBTAG${idx}XZX", tag)
            }
            if (expressivenessIntensity >= 0.25f) {
                if (!CHATTERBOX_ANY_TAG_REGEX.containsMatchIn(spoken)) {
                    when {
                        CHATTERBOX_CHUCKLE_CUE.containsMatchIn(spoken) -> {
                            val replacement = if (emotion == TentativeEmotion.EXCITED ||
                                emotion == TentativeEmotion.AMUSEMENT ||
                                personalityMode == AmePersonalityMode.CELEBRATION
                            ) "[laugh] " else "[chuckle] "
                            spoken = CHATTERBOX_CHUCKLE_CUE.replaceFirst(spoken, replacement)
                            emittedNativeTag = true
                        }
                        emotion == TentativeEmotion.CONCERN ||
                            emotion == TentativeEmotion.TIRED ||
                            emotion == TentativeEmotion.WORRIED ||
                            personalityMode == AmePersonalityMode.CARING -> {
                            if (SUPERTONIC_SIGH_CUE.containsMatchIn(spoken)) {
                                spoken = SUPERTONIC_SIGH_CUE.replaceFirst(spoken, "Aww... [sigh] ")
                                emittedNativeTag = true
                            }
                        }
                        emotion == TentativeEmotion.CURIOUS || emotion == TentativeEmotion.SURPRISE -> {
                            if (CHATTERBOX_GASP_CUE.containsMatchIn(spoken) && spoken.contains('?')) {
                                spoken = "[gasp] $spoken"
                                emittedNativeTag = true
                            }
                        }
                    }
                }
            }
        } else if (enableNativeExpressionTags && expressivenessIntensity >= 0.25f) {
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

        var appliedSustained = false
        if (allowSustainedPhonemes && expressivenessIntensity >= 0.45f) {
            for ((pattern, replacement) in SUSTAINED_PHONEME_RULES) {
                if (pattern.containsMatchIn(spoken)) {
                    spoken = pattern.replace(spoken, replacement)
                    appliedSustained = true
                }
            }
        }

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

        if ((forKokoroBackend || enableNativeExpressionTags) && spoken.isNotEmpty()) {
            spoken = SpokenTextPreparer.applyKokoroCustomPronunciations(spoken)
        }

        val pauseHintMs = when (personalityMode) {
            AmePersonalityMode.CALM, AmePersonalityMode.CARING -> 140
            AmePersonalityMode.STORYTELLING -> 150
            AmePersonalityMode.THOUGHTFUL -> 160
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
                usedNativeExpressionTags = emittedNativeTag,
                appliedElongatedPhonemes = appliedSustained
            )
        )
    }
}
