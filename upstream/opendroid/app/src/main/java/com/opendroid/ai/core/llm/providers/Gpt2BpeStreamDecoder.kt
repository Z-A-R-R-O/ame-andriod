package com.opendroid.ai.core.llm.providers

import java.io.ByteArrayOutputStream

/**
 * Stateful incremental decoder for raw GPT-2 / Qwen byte-level BPE pieces sometimes surfaced by
 * LiteRT SentencePiece/Tokenizer JNI bindings (`Ġ` = space `0x20`, `Ċ` = newline `0x0A`,
 * `ĠðŁİ¨` = `" 🎨"`).
 *
 * Leaves normal ASCII, accented Western text, Tamil, Hindi, and valid UTF-8 characters untouched,
 * while buffering split multi-byte UTF-8 BPE byte runs safely across streaming chunk boundaries.
 */
internal class Gpt2BpeStreamDecoder {

    private val pendingBytes = ByteArrayOutputStream(8)
    private var expectedUtf8Len = 0
    private var deferredSingleLeadChar: Char? = null

    fun decodeChunk(chunk: String): String {
        if (chunk.isEmpty()) return ""
        val out = StringBuilder(chunk.length)
        var i = 0
        while (i < chunk.length) {
            val ch = chunk[i]
            val code = ch.code

            deferredSingleLeadChar?.let { lead ->
                deferredSingleLeadChar = null
                val leadByte = lead.code
                val nextByte = UNICODE_TO_BYTE[code]
                if (nextByte != null && (nextByte and 0xC0) == 0x80 &&
                    ((code in 0x0100..0x0143) || i + 1 < chunk.length || expectedUtf8Length(leadByte) == 2)
                ) {
                    pendingBytes.write(leadByte)
                    expectedUtf8Len = expectedUtf8Length(leadByte)
                } else {
                    out.append(lead)
                }
            }

            if (expectedUtf8Len > 0) {
                val b = UNICODE_TO_BYTE[code]
                if (b != null && (b and 0xC0) == 0x80) {
                    pendingBytes.write(b)
                    if (pendingBytes.size() >= expectedUtf8Len) {
                        flushPendingBytesTo(out)
                    }
                    i++
                    continue
                } else {
                    flushPendingBytesAsCharsTo(out)
                }
            }

            if (code in 0x0100..0x0143) {
                val mappedByte = UNICODE_TO_BYTE[code]
                if (mappedByte != null) {
                    val utfLen = expectedUtf8Length(mappedByte)
                    if (utfLen == 1) {
                        out.append(mappedByte.toChar())
                    } else if (utfLen in 2..4) {
                        pendingBytes.write(mappedByte)
                        expectedUtf8Len = utfLen
                    } else {
                        out.append(ch)
                    }
                    i++
                    continue
                }
            }

            if (code in 0x00C2..0x00F4) {
                val nextCode = if (i + 1 < chunk.length) chunk[i + 1].code else -1
                val nextMapped = if (nextCode >= 0) UNICODE_TO_BYTE[nextCode] else null
                if (nextCode == -1) {
                    deferredSingleLeadChar = ch
                    i++
                    continue
                }
                val looksLikeBpeUtf8 = nextCode in 0x0121..0x0142 ||
                    (code >= 0x00E0 && nextMapped != null && (nextMapped and 0xC0) == 0x80 &&
                        hasShiftedBpeContinuationAhead(chunk, i + 1, expectedUtf8Length(code)))
                if (looksLikeBpeUtf8) {
                    pendingBytes.write(code)
                    expectedUtf8Len = expectedUtf8Length(code)
                    i++
                    continue
                }
            }

            out.append(ch)
            i++
        }
        return out.toString()
    }

    fun flush(): String {
        val out = StringBuilder()
        deferredSingleLeadChar?.let {
            out.append(it)
            deferredSingleLeadChar = null
        }
        if (pendingBytes.size() > 0) {
            flushPendingBytesTo(out)
        }
        return out.toString()
    }

    private fun hasShiftedBpeContinuationAhead(s: String, startIdx: Int, totalLen: Int): Boolean {
        val end = minOf(s.length, startIdx + totalLen - 1)
        for (j in startIdx until end) {
            if (s[j].code in 0x0121..0x0143) return true
        }
        return false
    }

    private fun expectedUtf8Length(leadByte: Int): Int = when {
        leadByte in 0x00..0x7F -> 1
        leadByte in 0xC2..0xDF -> 2
        leadByte in 0xE0..0xEF -> 3
        leadByte in 0xF0..0xF4 -> 4
        else -> 0
    }

    private fun flushPendingBytesTo(out: StringBuilder) {
        val raw = pendingBytes.toByteArray()
        pendingBytes.reset()
        expectedUtf8Len = 0
        out.append(String(raw, Charsets.UTF_8))
    }

    private fun flushPendingBytesAsCharsTo(out: StringBuilder) {
        val raw = pendingBytes.toByteArray()
        pendingBytes.reset()
        expectedUtf8Len = 0
        for (b in raw) {
            val cp = BYTE_TO_UNICODE[b.toInt() and 0xFF]
            out.append(cp.toChar())
        }
    }

    companion object {
        private val BYTE_TO_UNICODE: IntArray
        private val UNICODE_TO_BYTE: Map<Int, Int>

        init {
            val bs = ArrayList<Int>(256)
            for (b in 33..126) bs.add(b)
            for (b in 161..172) bs.add(b)
            for (b in 174..255) bs.add(b)
            val cs = ArrayList<Int>(bs)
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n += 1
                }
            }
            BYTE_TO_UNICODE = IntArray(256)
            val rev = HashMap<Int, Int>(256)
            for (k in bs.indices) {
                BYTE_TO_UNICODE[bs[k]] = cs[k]
                rev[cs[k]] = bs[k]
            }
            UNICODE_TO_BYTE = rev
        }
    }
}
