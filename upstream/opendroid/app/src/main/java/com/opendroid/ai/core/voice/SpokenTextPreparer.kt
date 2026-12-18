package com.opendroid.ai.core.voice

/**
 * Prepares assistant text for natural spoken playback without mutating the underlying
 * displayed text or changing user-facing meaning.
 *
 * Strips Markdown formatting tokens, code blocks, raw URLs, and decorative emojis while
 * normalizing punctuation for smooth conversational pauses.
 */
object SpokenTextPreparer {

    private val fencedCodeBlockRegex = Regex("""```[\s\S]*?```""")
    private val inlineCodeRegex = Regex("""`([^`]+)`""")
    private val markdownLinkRegex = Regex("""\[([^\]]+)]\(([^)]+)\)""")
    private val bareUrlRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val headingPrefixRegex = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
    private val blockquotePrefixRegex = Regex("""(?m)^\s*>\s?""")
    private val listBulletPrefixRegex = Regex("""(?m)^\s*(?:[-*•]|(?:\d{1,3}[.)]))\s+""")
    private val emphasisMarkersRegex = Regex("""(\*\*|__|~~|\*|_)""")
    private val horizontalRuleRegex = Regex("""(?m)^\s*(?:[-*_]\s*){3,}$""")
    private val multiWhitespaceRegex = Regex("""[ \t]{2,}""")
    private val multiNewlineRegex = Regex("""\n{2,}""")
    private val accidentalDoubleDotRegex = Regex("""(?<!\.)\.{2}(?!\.)""")

    fun prepareForSpeech(rawText: String): String {
        if (rawText.isBlank()) return ""

        var cleaned = rawText
            // Replace fenced code snippets cleanly rather than speaking braces and operators aloud.
            .replace(fencedCodeBlockRegex, " code snippet omitted. ")
            // Keep visible link label, drop raw link target URL.
            .replace(markdownLinkRegex) { match -> match.groupValues[1] }
            // Drop raw URLs so TTS does not spell out https colon slash slash.
            .replace(bareUrlRegex, "")
            // Unwrap inline code ticks cleanly.
            .replace(inlineCodeRegex) { match -> match.groupValues[1] }
            .replace(horizontalRuleRegex, "")
            .replace(headingPrefixRegex, "")
            .replace(blockquotePrefixRegex, "")
            .replace(listBulletPrefixRegex, "")
            .replace(emphasisMarkersRegex, "")

        cleaned = stripDecorativeSymbols(cleaned)

        cleaned = cleaned
            .replace(multiNewlineRegex, ". ")
            .replace('\n', ' ')
            .replace(accidentalDoubleDotRegex, ".")
            .replace(",.", ".")
            .replace(multiWhitespaceRegex, " ")
            .trim()

        return cleaned
    }

    private val customPronunciationRules: List<Pair<Regex, String>> = listOf(
        Regex("""\bAmeila's\b""", RegexOption.IGNORE_CASE) to "uh-may-la's",
        Regex("""\bAmeila\b""", RegexOption.IGNORE_CASE) to "uh-may-la",
        Regex("""\bAme's\b""", RegexOption.IGNORE_CASE) to "Ah-meh's",
        Regex("""\bAme\b""", RegexOption.IGNORE_CASE) to "Ah-meh",
        Regex("""\bZarro's\b""", RegexOption.IGNORE_CASE) to "Zah-roh's",
        Regex("""\bZarro\b""", RegexOption.IGNORE_CASE) to "Zah-roh",
        Regex("""\bZenro's\b""", RegexOption.IGNORE_CASE) to "Zen-roh's",
        Regex("""\bZenro\b""", RegexOption.IGNORE_CASE) to "Zen-roh"
    )

    /**
     * Applies non-destructive phonetic respellings for Ameila (/əˈmeɪlə/), AME, Zarro, and
     * Zenro when routing text through LiteRT Kokoro's embedded English G2P front-end, without mutating UI text.
     */
    fun applyKokoroCustomPronunciations(spokenText: String): String {
        if (spokenText.isBlank()) return spokenText
        var result = spokenText
        for ((pattern, replacement) in customPronunciationRules) {
            result = result.replace(pattern, replacement)
        }
        return result
    }

    /**
     * Lightweight Unicode script detector used to select a matching offline voice locale
     * (e.g., Tamil or Hindi) when speaking non-English responses.
     */
    fun detectSpokenLanguageTag(text: String): String? {
        var tamilChars = 0
        var devanagariChars = 0
        for (ch in text) {
            val code = ch.code
            if (code in 0x0B80..0x0BFF) tamilChars++
            else if (code in 0x0900..0x097F) devanagariChars++
        }
        return when {
            tamilChars >= 2 -> "ta"
            devanagariChars >= 2 -> "hi"
            else -> null
        }
    }

    private fun stripDecorativeSymbols(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = Character.codePointAt(input, i)
            val charCount = Character.charCount(cp)
            val type = Character.getType(cp)
            val isEmojiOrSymbol =
                cp in 0x1F300..0x1FAFF ||
                    cp in 0x2600..0x27BF ||
                    cp == 0xFE0F ||
                    cp == 0x200D ||
                    type == Character.OTHER_SYMBOL.toInt()
            if (!isEmojiOrSymbol) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }
}
