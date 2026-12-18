package com.opendroid.ai.core.personality

/**
 * Authoritative ENGLISH OUTPUT LOCK policy for PROJECT FLOW.
 *
 * Input supports English, Tamil (script & Romanized/Tanglish), Hindi, and Tagalog.
 * Assistant-authored conversational responses, EDGE text, notifications, clarification prompts,
 * and ANGELIC II speech are strictly locked to natural English while preserving quoted user
 * transcripts, names, app titles, and exact technical identifiers.
 */
object EnglishOutputPolicy {

    const val PROMPT_DIRECTIVE: String =
        "LANGUAGE OUTPUT LOCK (MANDATORY): The user may speak or type in English, Tamil, or mixed Tanglish/code-switching. " +
            "You MUST understand their full multilingual intent accurately, but ALL assistant-authored conversational responses, " +
            "confirmations, clarifications, and action summaries MUST be written and spoken in natural ENGLISH ONLY. " +
            "Do not reply in Tamil script or full Tamil sentences; preserve exact user quotes, names, or app names only when referencing them."

    private val NON_LATIN_SCRIPT_RUN = Regex("""[\u0B80-\u0BFF\u0900-\u097F\u4E00-\u9FFF]+""")

    /** Appends the authoritative English-output lock directive to any provider system prompt if absent. */
    fun enforceSystemPromptDirective(systemPrompt: String): String {
        if (systemPrompt.contains("LANGUAGE OUTPUT LOCK", ignoreCase = true)) {
            return systemPrompt
        }
        return "$systemPrompt\n\n$PROMPT_DIRECTIVE"
    }

    /**
     * Checks whether assistant-authored conversational output stayed cleanly in English
     * (allowing quoted user snippets if explicitly delimited, while blocking unquoted non-English scripts).
     */
    fun isCompliantEnglishResponse(
        responseText: String,
        allowQuotedSource: Boolean = true
    ): Boolean {
        val text = responseText.trim()
        if (text.isEmpty()) return true
        val strippedQuotes = if (allowQuotedSource) {
            text.replace(Regex("\"[^\"]*\"|'[^']*'"), " ")
        } else {
            text
        }
        return !NON_LATIN_SCRIPT_RUN.containsMatchIn(strippedQuotes)
    }

    /**
     * Guards assistant-authored conversational text so an upstream model never switches reply
     * language into Tamil/Devanagari/CJK after multilingual input, preserving quoted transcripts.
     */
    fun enforceAssistantText(
        candidateText: String,
        fallbackEnglish: String = "I understood your request—could you tell me a quick detail so I can help in English?"
    ): String {
        val trimmed = candidateText.trim()
        if (trimmed.isEmpty()) return fallbackEnglish
        if (isCompliantEnglishResponse(trimmed, allowQuotedSource = true)) {
            return trimmed
        }
        // Preserve any quoted segments, strip non-Latin assistant-authored drift cleanly.
        val cleaned = trimmed.replace(NON_LATIN_SCRIPT_RUN, "").replace(Regex("""\s{2,}"""), " ").trim()
        val hasMeaningfulEnglish = cleaned.count { it in 'a'..'z' || it in 'A'..'Z' } >= 8
        return if (hasMeaningfulEnglish) cleaned else fallbackEnglish
    }
}
