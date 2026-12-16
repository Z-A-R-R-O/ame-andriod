package com.opendroid.ai.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * Lightweight native Markdown formatter rendering bold, inline code, italics, headings, and
 * bullets cleanly into an [AnnotatedString] without external UI dependencies.
 */
object AmeMarkdown {

    fun parse(raw: String, codeBg: Color, accentColor: Color): AnnotatedString {
        if (raw.isEmpty()) return AnnotatedString("")
        return buildAnnotatedString {
            val lines = raw.lines()
            lines.forEachIndexed { lineIdx, rawLine ->
                val trimmed = rawLine.trimStart()
                val formattedLine = when {
                    trimmed.startsWith("### ") -> {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = accentColor)) {
                            appendInlineTokens(trimmed.removePrefix("### "), codeBg)
                        }
                        true
                    }
                    trimmed.startsWith("## ") -> {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            appendInlineTokens(trimmed.removePrefix("## "), codeBg)
                        }
                        true
                    }
                    trimmed.startsWith("# ") -> {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            appendInlineTokens(trimmed.removePrefix("# "), codeBg)
                        }
                        true
                    }
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                        append("•  ")
                        appendInlineTokens(trimmed.drop(2), codeBg)
                        true
                    }
                    else -> false
                }
                if (!formattedLine) {
                    appendInlineTokens(rawLine, codeBg)
                }
                if (lineIdx < lines.lastIndex) {
                    append("\n")
                }
            }
        }
    }

    private fun AnnotatedString.Builder.appendInlineTokens(line: String, codeBg: Color) {
        var i = 0
        while (i < line.length) {
            when {
                line.startsWith("**", i) -> {
                    val close = line.indexOf("**", i + 2)
                    if (close > i + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                            append(line.substring(i + 2, close))
                        }
                        i = close + 2
                    } else {
                        append("**")
                        i += 2
                    }
                }
                line[i] == '`' -> {
                    val close = line.indexOf('`', i + 1)
                    if (close > i + 1) {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = codeBg
                            )
                        ) {
                            append(" ${line.substring(i + 1, close)} ")
                        }
                        i = close + 1
                    } else {
                        append('`')
                        i += 1
                    }
                }
                line[i] == '*' && (i + 1 < line.length && line[i + 1] != ' ') -> {
                    val close = line.indexOf('*', i + 1)
                    if (close > i + 1) {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(line.substring(i + 1, close))
                        }
                        i = close + 1
                    } else {
                        append('*')
                        i += 1
                    }
                }
                else -> {
                    append(line[i])
                    i += 1
                }
            }
        }
    }
}
