package com.opendroid.ai.core.voice

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Pure-Kotlin HuggingFace GPT-2 Byte-Level BPE tokenizer loaded from `tokenizer.json`,
 * with priority exact matching for Chatterbox Turbo's paralinguistic special tokens
 * (`[laugh]`, `[chuckle]`, `[sigh]`, `[gasp]`, `[happy]`, `[surprised]`, `[whispering]`, etc.).
 */
class Gpt2BpeTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val bpeRanks: Map<Pair<String, String>, Int>,
    private val addedTokens: Map<String, Int>,
    private val addedTokenRegex: Regex?,
    private val unkTokenId: Int
) {
    private val bpeCache = HashMap<String, List<String>>(2048)

    fun encode(text: String): LongArray {
        if (text.isEmpty()) return LongArray(0)
        val out = ArrayList<Long>(text.length / 2 + 8)
        val specialRx = addedTokenRegex
        if (specialRx == null) {
            encodePlainSegment(text, out)
            return out.toLongArray()
        }
        var cursor = 0
        for (match in specialRx.findAll(text)) {
            if (match.range.first > cursor) {
                encodePlainSegment(text.substring(cursor, match.range.first), out)
            }
            val tokenStr = match.value
            val id = addedTokens[tokenStr]
            if (id != null) {
                out.add(id.toLong())
            } else {
                encodePlainSegment(tokenStr, out)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            encodePlainSegment(text.substring(cursor), out)
        }
        return out.toLongArray()
    }

    private fun encodePlainSegment(segment: String, out: MutableList<Long>) {
        for (match in GPT2_PRETOKENIZER.findAll(segment)) {
            val tokenBytes = match.value.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder(tokenBytes.size)
            for (b in tokenBytes) {
                sb.append(BYTE_ENCODER[b.toInt() and 0xFF])
            }
            val encodedPiece = sb.toString()
            for (bpeTok in bpe(encodedPiece)) {
                val id = vocab[bpeTok] ?: addedTokens[bpeTok] ?: unkTokenId
                out.add(id.toLong())
            }
        }
    }

    private fun bpe(token: String): List<String> {
        bpeCache[token]?.let { return it }
        if (token.length <= 1) {
            val single = listOf(token)
            bpeCache[token] = single
            return single
        }
        var word = ArrayList<String>(token.length).apply {
            for (ch in token) add(ch.toString())
        }
        while (word.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestPair: Pair<String, String>? = null
            for (i in 0 until word.size - 1) {
                val pair = word[i] to word[i + 1]
                val rank = bpeRanks[pair] ?: Int.MAX_VALUE
                if (rank < bestRank) {
                    bestRank = rank
                    bestPair = pair
                }
            }
            val targetPair = bestPair ?: break
            val merged = ArrayList<String>(word.size)
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == targetPair.first && word[i + 1] == targetPair.second) {
                    merged.add(targetPair.first + targetPair.second)
                    i += 2
                } else {
                    merged.add(word[i])
                    i += 1
                }
            }
            word = merged
        }
        if (bpeCache.size < 8192) {
            bpeCache[token] = word
        }
        return word
    }

    fun supportsTag(tag: String): Boolean = addedTokens.containsKey(tag)

    val supportedTags: Set<String>
        get() = addedTokens.keys.filter { it.startsWith("[") && it.endsWith("]") }.toSet()

    companion object {
        // Standard OpenAI / HuggingFace GPT-2 regex pre-tokenizer.
        private val GPT2_PRETOKENIZER = Regex(
            """'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+"""
        )

        private val BYTE_ENCODER: CharArray by lazy { buildByteToUnicodeTable() }

        private fun buildByteToUnicodeTable(): CharArray {
            val bs = ArrayList<Int>(256)
            for (b in 33..126) bs.add(b)
            for (b in 161..172) bs.add(b)
            for (b in 174..255) bs.add(b)
            val cs = ArrayList<Int>(bs)
            var n = 0
            for (b in 0..255) {
                if (!bs.contains(b)) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            val table = CharArray(256)
            for (i in bs.indices) {
                table[bs[i]] = cs[i].toChar()
            }
            return table
        }

        private val STREAMING_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private object MergePairSerializer : KSerializer<Pair<String, String>> {
            override val descriptor: SerialDescriptor = buildClassSerialDescriptor("BpeMergePair")
            override fun serialize(encoder: Encoder, value: Pair<String, String>) {
                encoder.encodeString("${value.first} ${value.second}")
            }
            override fun deserialize(decoder: Decoder): Pair<String, String> {
                val jsonDec = decoder as? JsonDecoder
                if (jsonDec == null) {
                    val s = decoder.decodeString()
                    val sp = s.indexOf(' ')
                    return if (sp > 0) s.substring(0, sp) to s.substring(sp + 1) else "" to ""
                }
                return when (val el = jsonDec.decodeJsonElement()) {
                    is JsonArray -> if (el.size >= 2) {
                        el[0].jsonPrimitive.content to el[1].jsonPrimitive.content
                    } else "" to ""
                    is JsonPrimitive -> {
                        val s = el.content
                        val sp = s.indexOf(' ')
                        if (sp > 0) s.substring(0, sp) to s.substring(sp + 1) else "" to ""
                    }
                    else -> "" to ""
                }
            }
        }

        @Serializable
        private data class AddedTokenDto(
            val id: Int = -1,
            val content: String = ""
        )

        @Serializable
        private data class ModelDto(
            val vocab: HashMap<String, Int> = HashMap(),
            val merges: List<@Serializable(with = MergePairSerializer::class) Pair<String, String>> = emptyList()
        )

        @Serializable
        private data class TokenizerJsonDto(
            val added_tokens: List<AddedTokenDto> = emptyList(),
            val model: ModelDto
        )

        @OptIn(ExperimentalSerializationApi::class)
        fun fromFile(tokenizerJsonFile: File): Gpt2BpeTokenizer {
            val dto = BufferedInputStream(FileInputStream(tokenizerJsonFile), 32 * 1024).use { bis ->
                STREAMING_JSON.decodeFromStream(TokenizerJsonDto.serializer(), bis)
            }
            return fromDto(dto)
        }

        fun fromJsonString(jsonText: String): Gpt2BpeTokenizer =
            fromDto(STREAMING_JSON.decodeFromString(TokenizerJsonDto.serializer(), jsonText))

        private fun fromDto(dto: TokenizerJsonDto): Gpt2BpeTokenizer {
            val vocabMap = dto.model.vocab
            val ranks = HashMap<Pair<String, String>, Int>(dto.model.merges.size + 16)
            dto.model.merges.forEachIndexed { idx, pair ->
                if (pair.first.isNotEmpty() && pair.second.isNotEmpty()) {
                    ranks[pair] = idx
                }
            }

            val addedMap = LinkedHashMap<String, Int>(dto.added_tokens.size + 8)
            for (tok in dto.added_tokens) {
                if (tok.content.isNotEmpty() && tok.id >= 0) {
                    addedMap[tok.content] = tok.id
                }
            }

            val escapedSorted = addedMap.keys
                .sortedByDescending { it.length }
                .map { Regex.escape(it) }
            val addedRx = if (escapedSorted.isNotEmpty()) {
                Regex(escapedSorted.joinToString("|"))
            } else {
                null
            }
            val unkId = vocabMap["<|endoftext|>"] ?: addedMap["<|endoftext|>"] ?: 50256

            return Gpt2BpeTokenizer(
                vocab = vocabMap,
                bpeRanks = ranks,
                addedTokens = addedMap,
                addedTokenRegex = addedRx,
                unkTokenId = unkId
            )
        }
    }
}
