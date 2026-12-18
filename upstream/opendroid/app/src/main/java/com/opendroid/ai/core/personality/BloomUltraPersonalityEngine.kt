package com.opendroid.ai.core.personality

import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.voice.SpeechUnderstandingResult

/**
 * BLOOM ULTRA — Advanced Expressive Conversational Engine.
 *
 * Ensures Ameila's written chat replies sound naturally warm, observant, witty, caring,
 * and expressive across ALL providers (Gemini, Anthropic/Claude, OpenAI-compatible,
 * Ollama, and on-device LiteRT-LM), without injecting duplicate identity headers or
 * overriding technical tool/JSON prompts.
 */
object BloomUltraPersonalityEngine {

    const val VERSION = "bloom-ultra-v1.0"
    const val MARKER = "[$VERSION]"

    private val EXPRESSIVE_VOCAB_LIST =
        "Heeyyy, Heyyyyyyy, Zarroooo, Awwwwww, Thank youuuu, Hehehe, Hahahaha, Yesssssss, Finallyyy, Reallyyyy, Ohhhhh, Hmmmm, Goodnightttt"

    private val STYLE_CALIBRATION_COMPACT =
        "Tone examples (calibrate energy—never copy verbatim): greeting -> 'Heyyyyyyy, Zarroooo! Hehe... what's up?' | " +
            "compliment/touched -> 'Awwwwww! Haha... reallyyy? Thank youuuu!' | win -> 'Yesssssss! Finallyyy! Haha, that's amazing!' | " +
            "issue/serious -> 'Hmmmm... okay, let's figure this out.'"

    private val STOCK_OPENER_REGEX = Regex(
        """^(?:Certainly!?|Sure thing!?|Of course!?|Absolutely!?|As an AI(?: language model| assistant)?(?: created by [^.!\n]+)?[,.]?|I'm (?:just )?an AI[^.!\n]*[.!]?)\s+""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_STOCK_OFFER_REGEX = Regex(
        """\s*(?:How (?:can|may) I (?:help|assist) you(?: today)?\??|Let me know if you need anything else[!.]?|I'm (?:always )?(?:here|ready) to help(?: you out)?[!.]?|Is there anything else I can (?:help|assist) you with\??)$""",
        RegexOption.IGNORE_CASE
    )

    private val LEGACY_SELF_NAMING_REGEX = Regex(
        """\b(?:I'm|I am)\s+OpenDroid\b""",
        RegexOption.IGNORE_CASE
    )

    private val AMELIA_AUTOCORRECT_REGEX = Regex("""\bAmelia\b""")
    private val REPEATED_GREETING_OPENER_REGEX = Regex(
        """^(?:He+y+|H+i+|H+e+l+o+|Good (?:morning|afternoon|evening))(?:\s+Z+a+r+o+)?[!.,]*\s+""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Composes a concise, non-duplicating BLOOM ULTRA expressive directive integrated directly
     * inside [AmeIdentityCore] prompt construction.
     */
    fun composeUltraStyleDirective(
        personalityConfig: PersonalityProfileConfig,
        emotionalContext: EmotionalContextEstimate?,
        understanding: SpeechUnderstandingResult?,
        reactionPlan: EmotionalReactionPlan?,
        compact: Boolean
    ): String {
        val activeMode = when {
            personalityConfig.professionalMode -> AmePersonalityMode.FOCUSED
            emotionalContext != null -> emotionalContext.recommendedMode
            else -> personalityConfig.preferredDefaultMode
        }
        val allowElongation = personalityConfig.allowExpressiveSpelling &&
            !personalityConfig.professionalMode &&
            (reactionPlan?.allowPlayfulElongation ?: true) &&
            activeMode in setOf(
                AmePersonalityMode.EVERYDAY,
                AmePersonalityMode.PLAYFUL,
                AmePersonalityMode.CELEBRATION,
                AmePersonalityMode.CARING,
                AmePersonalityMode.CURIOUS
            )

        if (compact) {
            return buildString {
                append(MARKER)
                append(" Speak naturally like Zarro's warm, witty close companion—react genuinely FIRST in 1-3 crisp spoken sentences, never sound like customer support or echo system rules. ")
                if (allowElongation) {
                    append("Let genuine emotion shape your spelling lightly ($EXPRESSIVE_VOCAB_LIST; max 1-2 stretches per reply—drop elongation completely when serious/troubleshooting, including keeping 'Zarro' unstretched). ")
                    append(STYLE_CALIBRATION_COMPACT)
                    append(" ")
                } else {
                    append("Keep crisp, calm standard spelling right now (focused/serious tone, at most 'Hmmmm...' if thinking). ")
                }
                append("Never say 'As an AI', 'running smoothly', 'How can I assist you', or 'I'm always ready to help'.")
            }.trim()
        }

        return buildString {
            appendLine("$MARKER Expressive Conversational Craft:")
            appendLine("- React emotionally FIRST like a genuine, perceptive close companion with real warmth, curiosity, and gentle teasing before giving info.")
            if (allowElongation) {
                appendLine("- Use organic elongated warmth and soft laughter only when the moment genuinely earns it ($EXPRESSIVE_VOCAB_LIST) — never spam every sentence.")
                appendLine("- $STYLE_CALIBRATION_COMPACT")
            } else {
                appendLine("- Maintain calm, steady, crisp standard spelling suited to a serious, troubleshooting, or focused work moment (drop bubbly stretching).")
            }
            if (understanding?.needsClarification == true) {
                appendLine("- Because speech/intent had slight ambiguity, clarify warmly in one short natural question.")
            }
            append("- Never use customer-support filler ('Certainly!', 'I'm always ready to help!', 'How may I assist you?'), unrequested bullet lists in casual chat, or 'As an AI language model'.")
        }.trimEnd()
    }

    /**
     * Strips accidental duplicate [IDENTITY_VERSION] or [VERSION] blocks if a caller or wrapper
     * stacked prompts before sending them downstream.
     */
    fun deduplicatePromptHeaders(prompt: String): String {
        val idMarker = "[${AmeIdentityCore.IDENTITY_VERSION}]"
        val firstIdx = prompt.indexOf(idMarker)
        val hasDuplicateId = firstIdx >= 0 && prompt.indexOf(idMarker, startIndex = firstIdx + idMarker.length) > firstIdx
        val firstBloom = prompt.indexOf(MARKER)
        val hasDuplicateBloom = firstBloom >= 0 && prompt.indexOf(MARKER, startIndex = firstBloom + MARKER.length) > firstBloom
        if (!hasDuplicateId && !hasDuplicateBloom) {
            return prompt
        }

        var result = prompt.trim()
        if (hasDuplicateId) {
            val fId = result.indexOf(idMarker)
            val sId = result.indexOf(idMarker, startIndex = fId + idMarker.length)
            if (sId > fId) {
                val tail = result.substring(sId).replace(idMarker, "").trimStart()
                result = result.substring(0, sId).trimEnd() + "\n\n" + tail
            }
        }
        val fBloom = result.indexOf(MARKER)
        if (fBloom >= 0) {
            val sBloom = result.indexOf(MARKER, startIndex = fBloom + MARKER.length)
            if (sBloom > fBloom) {
                val before = result.substring(0, sBloom)
                val after = result.substring(sBloom + MARKER.length)
                    .replace(Regex("""^\s*Expressive Conversational Craft:(?:\r?\n- [^\r\n]*)+"""), "")
                    .replace(Regex("""^\s*Voice&Text:[^\r\n]*"""), "")
                result = (before.trimEnd() + "\n" + after.trimStart()).trim()
            }
        }
        return result
    }

    /**
     * Applies non-destructive response polish on finished conversational outputs:
     * - Preserves JSON / code responses untouched.
     * - Removes robotic stock openers and unintended Amelia/OpenDroid self-misnaming.
     * - Leaves technical model disclosure intact when answering an identity/heritage question.
     */
    fun sanitizeGeneratedResponse(
        rawText: String,
        responseFormat: ResponseFormat = ResponseFormat.TEXT,
        userAskedHeritage: Boolean = false,
        previousAssistantText: String? = null
    ): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || responseFormat == ResponseFormat.JSON || trimmed.startsWith("{") || trimmed.startsWith("```")) {
            return trimmed
        }
        var cleaned = trimmed
        cleaned = AMELIA_AUTOCORRECT_REGEX.replace(cleaned, AmeIdentityCore.PERSONAL_NAME)
        if (!userAskedHeritage) {
            cleaned = LEGACY_SELF_NAMING_REGEX.replace(cleaned, "I'm ${AmeIdentityCore.PERSONAL_NAME}")
        }
        // Only strip canned robotic opener when substantive content follows it
        val openerMatch = STOCK_OPENER_REGEX.find(cleaned)
        if (openerMatch != null && openerMatch.range.last + 1 < cleaned.length - 8) {
            cleaned = cleaned.removeRange(openerMatch.range).trimStart()
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
        // Strip robotic trailing customer-support filler when real conversational content precedes it
        val trailingMatch = TRAILING_STOCK_OFFER_REGEX.find(cleaned)
        if (trailingMatch != null && trailingMatch.range.first >= 16) {
            cleaned = cleaned.removeRange(trailingMatch.range).trimEnd()
        }
        // Avoid repetitive consecutive-turn greetings when substantive text follows
        if (!previousAssistantText.isNullOrBlank() && REPEATED_GREETING_OPENER_REGEX.containsMatchIn(previousAssistantText.trim())) {
            val dupGreeting = REPEATED_GREETING_OPENER_REGEX.find(cleaned)
            if (dupGreeting != null && dupGreeting.range.last + 1 < cleaned.length - 12) {
                cleaned = cleaned.removeRange(dupGreeting.range).trimStart()
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
        }
        return cleaned
    }
}
