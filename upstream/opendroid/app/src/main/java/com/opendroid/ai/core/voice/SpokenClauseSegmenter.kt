package com.opendroid.ai.core.voice

/**
 * Incrementally extracts natural, stable speakable clauses from streamed LLM text tokens
 * without speaking half-formed words, decimals (`3.14`), abbreviations (`Dr.`), URLs,
 * or unfinished fenced code blocks.
 *
 * First clause flushes earlier (`firstClauseMinChars`) so neural speech begins promptly,
 * while follow-up clauses group smoothly up to sentence endings to avoid choppy stalls.
 */
class SpokenClauseSegmenter(
    private val firstClauseMinChars: Int = 14,
    private val followUpClauseMinChars: Int = 40,
    private val maxClauseChars: Int = 160
) {
    private val rawBuffer = StringBuilder()
    private var insideCodeFence = false
    private var hasEmittedClause = false

    fun appendDelta(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        rawBuffer.append(delta)
        val ready = mutableListOf<String>()
        while (true) {
            val next = popNextClauseLocked(flushIncomplete = false) ?: break
            if (next.isNotBlank()) {
                ready += next
                hasEmittedClause = true
            }
        }
        return ready
    }

    fun flush(): List<String> {
        val ready = mutableListOf<String>()
        while (true) {
            val next = popNextClauseLocked(flushIncomplete = true) ?: break
            if (next.isNotBlank()) {
                ready += next
                hasEmittedClause = true
            }
        }
        insideCodeFence = false
        return ready
    }

    fun reset() {
        rawBuffer.setLength(0)
        insideCodeFence = false
        hasEmittedClause = false
    }

    private fun popNextClauseLocked(flushIncomplete: Boolean): String? {
        if (rawBuffer.isEmpty()) return null

        val text = rawBuffer.toString()

        // Wait cleanly if a fenced code block starts and isn't closed yet.
        val fenceIdx = text.indexOf("```")
        if (fenceIdx >= 0) {
            if (fenceIdx > 0 && !insideCodeFence) {
                val beforeFence = text.substring(0, fenceIdx)
                rawBuffer.delete(0, fenceIdx)
                val prepared = SpokenTextPreparer.prepareForSpeech(beforeFence)
                return if (prepared.isNotBlank()) prepared else popNextClauseLocked(flushIncomplete)
            }
            val closeIdx = text.indexOf("```", startIndex = 3)
            if (closeIdx >= 0) {
                rawBuffer.delete(0, closeIdx + 3)
                insideCodeFence = false
                return "code snippet omitted."
            }
            if (!flushIncomplete) {
                insideCodeFence = true
                return null
            }
            // Stream ended inside unclosed code fence.
            rawBuffer.setLength(0)
            insideCodeFence = false
            return "code snippet omitted."
        }

        // Hold partial trailing markdown link `[label](url` or bare `http...` URL until whitespace/close.
        if (!flushIncomplete) {
            val lastOpenBracket = text.lastIndexOf('[')
            val lastCloseParen = text.lastIndexOf(')')
            if (lastOpenBracket >= 0 && lastOpenBracket > lastCloseParen && text.length - lastOpenBracket < 120) {
                return null
            }
            val lastHttp = text.lastIndexOf("http", ignoreCase = true)
            if (lastHttp >= 0) {
                val tailAfterHttp = text.substring(lastHttp)
                if (!tailAfterHttp.any { it.isWhitespace() }) {
                    return null
                }
            }
        }

        val minChars = if (!hasEmittedClause) firstClauseMinChars else followUpClauseMinChars
        val splitIndex = findBestBoundary(text, minChars, maxClauseChars, allowCommaPause = !hasEmittedClause || text.length >= 64)

        if (splitIndex > 0) {
            val rawSlice = text.substring(0, splitIndex)
            rawBuffer.delete(0, splitIndex)
            val prepared = SpokenTextPreparer.prepareForSpeech(rawSlice)
            return if (prepared.isNotBlank()) prepared else popNextClauseLocked(flushIncomplete)
        }

        if (flushIncomplete) {
            rawBuffer.setLength(0)
            val prepared = SpokenTextPreparer.prepareForSpeech(text)
            return prepared.takeIf { it.isNotBlank() }
        }

        return null
    }

    private fun findBestBoundary(
        text: String,
        minChars: Int,
        maxChars: Int,
        allowCommaPause: Boolean
    ): Int {
        var i = 0
        var lastSoftBoundary = -1
        while (i < text.length) {
            val ch = text[i]
            val endPos = i + 1

            // Hard sentence endings or paragraph newline breaks.
            if (ch == '\n') {
                if (endPos >= minChars) return endPos
            } else if (ch == '.' || ch == '!' || ch == '?') {
                val next = text.getOrNull(i + 1)
                val prev = text.getOrNull(i - 1)
                // Do not break on decimals ("3.14"), version numbers ("0.1.0"), or ellipses ("...") mid-token.
                val isDecimal = ch == '.' && prev?.isDigit() == true && next?.isDigit() == true
                val isMoreDots = ch == '.' && next == '.'
                val hasTrailingBoundary = next == null || next.isWhitespace() || next == '"' || next == '\'' || next == ')'
                val isAbbrev = ch == '.' && isCommonAbbreviation(text, i)
                if (!isDecimal && !isMoreDots && hasTrailingBoundary && !isAbbrev && next != null && endPos >= minChars) {
                    // Keep short single-word emotional interjections ("Oh!", "Hey!", "Yes!", "Haha!") grouped
                    // with the immediately following linked clause when concise, preserving natural rhythm.
                    val sliceWordCount = text.substring(0, endPos).trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }
                    if (sliceWordCount >= 2 || endPos >= 24) {
                        return endPos
                    }
                }
            } else if (allowCommaPause && (ch == ',' || ch == ';' || ch == ':' || ch == '—')) {
                val next = text.getOrNull(i + 1)
                if (next != null && next.isWhitespace() && endPos >= minChars + 10) {
                    val sliceWordCount = text.substring(0, endPos).trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }
                    if (sliceWordCount >= 3 || endPos >= 28) {
                        lastSoftBoundary = endPos
                        if (!hasEmittedClause) return endPos
                    }
                }
            } else if (ch.isWhitespace() && endPos >= maxChars) {
                return if (lastSoftBoundary > 0) lastSoftBoundary else endPos
            }
            i++
        }
        return -1
    }

    private fun isCommonAbbreviation(text: String, dotIdx: Int): Boolean {
        val start = (dotIdx - 6).coerceAtLeast(0)
        val prefix = text.substring(start, dotIdx + 1).trimStart().lowercase()
        val lastWord = prefix.takeLastWhile { it.isLetter() || it == '.' }
        return lastWord in ABBREVIATIONS
    }

    private companion object {
        val WHITESPACE_REGEX = Regex("""\s+""")
        val ABBREVIATIONS = setOf("dr.", "mr.", "mrs.", "ms.", "prof.", "e.g.", "i.e.", "vs.", "etc.", "st.")
    }
}
