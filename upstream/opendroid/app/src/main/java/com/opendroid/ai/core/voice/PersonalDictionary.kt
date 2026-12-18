package com.opendroid.ai.core.voice

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Semantic category for a user-defined personal dictionary entry.
 */
@Serializable
enum class PersonalDictionaryCategory(val label: String) {
    NAME("Personal Name"),
    ASSISTANT("Assistant Alias"),
    CONTACT("Contact"),
    APP("App / Tool"),
    PROJECT("Project / Topic"),
    MULTILINGUAL("Multilingual / Slang"),
    CUSTOM("Custom Term")
}

/**
 * Controls when an alias may be normalized to [PersonalDictionaryEntry.canonicalTerm].
 */
@Serializable
enum class AliasNormalizationScope {
    /** Normalize whenever the alias matches as a whole word (e.g. `Zara` -> `Zarro`). */
    ALWAYS,
    /**
     * Normalize only when conversational context indicates addressing/referring to the assistant
     * (e.g. `"Hey Amy, set a timer"` -> `"Hey Ame, set a timer"`), while leaving `"Call Amy"` intact.
     */
    ASSISTANT_CONTEXT_ONLY
}

/**
 * User-editable entry in Zarro's Personal Dictionary.
 * Stored cleanly in app settings without ever saving raw microphone audio.
 */
@Serializable
data class PersonalDictionaryEntry(
    val id: String = UUID.randomUUID().toString(),
    val canonicalTerm: String,
    val aliases: List<String> = emptyList(),
    val category: PersonalDictionaryCategory = PersonalDictionaryCategory.CUSTOM,
    val phoneticHint: String = "",
    val scope: AliasNormalizationScope = AliasNormalizationScope.ALWAYS
)

/**
 * Textual speech recognition correction learned automatically or explicitly when Zarro corrects Ame
 * (e.g. `"No Ame, I said Zarro"` or `"my name is Zarro not Zara"`).
 * Contains only short text mappings — zero raw audio is persisted.
 */
@Serializable
data class LearnedSpeechCorrection(
    val id: String = UUID.randomUUID().toString(),
    val misheardPhrase: String,
    val correctedTerm: String,
    val usageCount: Int = 1,
    val helpedCount: Int = 0,
    val revertedCount: Int = 0,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

object PersonalDictionaryDefaults {

    fun defaultEntries(): List<PersonalDictionaryEntry> = listOf(
        PersonalDictionaryEntry(
            id = "builtin-ameila",
            canonicalTerm = "Ameila",
            aliases = listOf("Amelia", "Amela", "Amayla", "Emayla", "Ameela", "Uh-may-la", "Ah-may-lah", "Amiyla"),
            category = PersonalDictionaryCategory.ASSISTANT,
            phoneticHint = "uh-MAY-luh (/əˈmeɪlə/)",
            scope = AliasNormalizationScope.ASSISTANT_CONTEXT_ONLY
        ),
        PersonalDictionaryEntry(
            id = "builtin-ame",
            canonicalTerm = "Ame",
            aliases = listOf("Amy", "Ami", "Ammy", "Ah-meh", "Ah-may", "Amme", "aim", "am i", "Amit"),
            category = PersonalDictionaryCategory.ASSISTANT,
            phoneticHint = "Ah-meh",
            scope = AliasNormalizationScope.ASSISTANT_CONTEXT_ONLY
        ),
        PersonalDictionaryEntry(
            id = "builtin-zarro",
            canonicalTerm = "Zarro",
            aliases = listOf("Zara", "Zaro", "Zarow", "Sarro", "Zaaroo", "Zaarro", "Zero", "Hazaro", "Hezaro", "Heyzaro", "Jaaro"),
            category = PersonalDictionaryCategory.NAME,
            phoneticHint = "Zaa - Roo",
            scope = AliasNormalizationScope.ALWAYS
        ),
        PersonalDictionaryEntry(
            id = "builtin-zenro",
            canonicalTerm = "Zenro",
            aliases = listOf("Zeno", "Zenrow", "Xenro"),
            category = PersonalDictionaryCategory.PROJECT,
            phoneticHint = "Zen-roh",
            scope = AliasNormalizationScope.ALWAYS
        ),
        PersonalDictionaryEntry(
            id = "builtin-opendroid",
            canonicalTerm = "OpenDroid",
            aliases = listOf("open droid", "open android"),
            category = PersonalDictionaryCategory.PROJECT,
            phoneticHint = "Open-Droid",
            scope = AliasNormalizationScope.ALWAYS
        ),
        PersonalDictionaryEntry(
            id = "builtin-whatsapp",
            canonicalTerm = "WhatsApp",
            aliases = listOf("wattsapp", "watsapp", "whatsup", "what's app"),
            category = PersonalDictionaryCategory.APP,
            phoneticHint = "WhatsApp Messenger",
            scope = AliasNormalizationScope.ALWAYS
        ),
        PersonalDictionaryEntry(
            id = "builtin-gemma",
            canonicalTerm = "Gemma",
            aliases = listOf("jemma", "gema", "gamma"),
            category = PersonalDictionaryCategory.PROJECT,
            phoneticHint = "Gemma 4 E2B",
            scope = AliasNormalizationScope.ALWAYS
        )
    )

    /**
     * Merges user-saved dictionary entries cleanly with built-in defaults only when not
     * explicitly deleted/overridden (pass `customEntries` when non-null).
     */
    fun resolveEntries(savedEntries: List<PersonalDictionaryEntry>?): List<PersonalDictionaryEntry> =
        savedEntries ?: defaultEntries()
}

/**
 * Extracts structured `(misheardPhrase -> correctedTerm)` pairs from natural conversational feedback
 * without ever transmitting data to the cloud or storing raw audio.
 */
object SpeechCorrectionLearner {

    data class ExtractedCorrection(
        val misheardPhrase: String,
        val correctedTerm: String,
        val sourcePattern: String
    )

    private val patternNot = Regex(
        """(?i)(?:no(?:\s+(?:ameila|ame|amy))?,\s*)?(?:i\s+(?:said|meant)|my\s+name\s+is|call\s+(?:me|it)|it['’]?s)\s+["']?([^"',.!?]{2,40}?)["']?\s*,?\s+not\s+["']?([^"',.!?]{2,40}?)["']?(?:\s|[.!?]|$)"""
    )

    private val patternChangeTo = Regex(
        """(?i)(?:change|replace|correct|fix)\s+["']?([^"',.!?]{2,40}?)["']?\s+(?:to|with|as)\s+["']?([^"',.!?]{2,40}?)["']?(?:\s|[.!?]|$)"""
    )

    private val patternIMeantAlone = Regex(
        """(?i)(?:no(?:\s+(?:ameila|ame|amy))?,\s*)?(?:i\s+(?:said|meant)|actually\s+i\s+said)\s+["']?([^"',.!?]{2,48}?)["']?\s*[.!?]?$"""
    )

    private val disallowedGenericTerms = setOf(
        "yes", "no", "ok", "okay", "that", "this", "it", "there", "here", "stop", "cancel"
    )

    /**
     * Inspects an explicit user utterance plus the immediately preceding user message (if needed)
     * to identify a genuine speech correction.
     */
    fun extractCorrection(
        userUtterance: String,
        previousUserTranscript: String? = null
    ): ExtractedCorrection? {
        val text = userUtterance.trim()
        if (text.isEmpty() || text.length > 140) return null

        patternNot.find(text)?.let { match ->
            val corrected = cleanPhrase(match.groupValues[1])
            val misheard = cleanPhrase(match.groupValues[2])
            if (isValidPair(misheard, corrected)) {
                return ExtractedCorrection(misheard, corrected, "explicit_not_pair")
            }
        }

        patternChangeTo.find(text)?.let { match ->
            val misheard = cleanPhrase(match.groupValues[1])
            val corrected = cleanPhrase(match.groupValues[2])
            if (isValidPair(misheard, corrected)) {
                return ExtractedCorrection(misheard, corrected, "change_to_pair")
            }
        }

        patternIMeantAlone.find(text)?.let { match ->
            val corrected = cleanPhrase(match.groupValues[1])
            val prevTokens = previousUserTranscript
                ?.trim()
                ?.split(Regex("""\s+"""))
                ?.filter { it.isNotBlank() }
                .orEmpty()
            // Only infer misheard -> corrected when previous utterance was a concise single/double-word mismatch.
            if (corrected.length in 2..36 &&
                !corrected.lowercase().let { it in disallowedGenericTerms } &&
                prevTokens.size in 1..2
            ) {
                val prevClean = cleanPhrase(prevTokens.joinToString(" "))
                if (isValidPair(prevClean, corrected) &&
                    levenshteinDistance(prevClean.lowercase(), corrected.lowercase()) <= maxOf(4, corrected.length / 2)
                ) {
                    return ExtractedCorrection(prevClean, corrected, "single_turn_follow_up")
                }
            }
        }

        return null
    }

    /**
     * Inserts or increments a learned correction, deduplicating case-insensitively and bounding
     * stored entries to prevent unbounded settings growth.
     */
    fun recordCorrection(
        existing: List<LearnedSpeechCorrection>,
        misheardPhrase: String,
        correctedTerm: String,
        nowMs: Long = System.currentTimeMillis(),
        maxEntries: Int = 80
    ): List<LearnedSpeechCorrection> {
        val misheardClean = cleanPhrase(misheardPhrase)
        val correctedClean = cleanPhrase(correctedTerm)
        if (!isValidPair(misheardClean, correctedClean)) return existing

        val updated = existing.toMutableList()
        val matchIdx = updated.indexOfFirst {
            it.misheardPhrase.equals(misheardClean, ignoreCase = true)
        }
        if (matchIdx >= 0) {
            val prev = updated[matchIdx]
            updated[matchIdx] = prev.copy(
                correctedTerm = correctedClean,
                usageCount = prev.usageCount + 1,
                updatedAtEpochMs = nowMs
            )
        } else {
            updated += LearnedSpeechCorrection(
                misheardPhrase = misheardClean,
                correctedTerm = correctedClean,
                usageCount = 1,
                updatedAtEpochMs = nowMs
            )
        }
        return updated
            .sortedByDescending { it.updatedAtEpochMs }
            .take(maxEntries)
    }

    /** Builds up to date dictionary entries when Zarro adds or edits a canonical spelling. */
    fun upsertDictionaryEntry(
        existing: List<PersonalDictionaryEntry>,
        canonicalTerm: String,
        aliases: List<String>,
        category: PersonalDictionaryCategory,
        phoneticHint: String = "",
        scope: AliasNormalizationScope = AliasNormalizationScope.ALWAYS,
        entryId: String? = null
    ): List<PersonalDictionaryEntry> {
        val termClean = cleanPhrase(canonicalTerm)
        if (termClean.length < 2) return existing
        val cleanAliases = aliases
            .map { cleanPhrase(it) }
            .filter { it.length >= 2 && !it.equals(termClean, ignoreCase = true) }
            .distinctBy { it.lowercase() }
        val next = existing.toMutableList()
        val idx = when {
            !entryId.isNullOrBlank() -> next.indexOfFirst { it.id == entryId }
            else -> next.indexOfFirst { it.canonicalTerm.equals(termClean, ignoreCase = true) }
        }
        if (idx >= 0) {
            val prev = next[idx]
            next[idx] = prev.copy(
                canonicalTerm = termClean,
                aliases = cleanAliases,
                category = category,
                phoneticHint = phoneticHint.trim(),
                scope = scope
            )
        } else {
            next += PersonalDictionaryEntry(
                id = entryId ?: UUID.randomUUID().toString(),
                canonicalTerm = termClean,
                aliases = cleanAliases,
                category = category,
                phoneticHint = phoneticHint.trim(),
                scope = scope
            )
        }
        return next
    }

    private fun cleanPhrase(raw: String): String =
        raw.trim().replace(Regex("""\s{2,}"""), " ").trimEnd('.', ',', '!', '?')

    private fun isValidPair(misheard: String, corrected: String): Boolean {
        if (misheard.length < 2 || corrected.length < 2) return false
        if (misheard.equals(corrected, ignoreCase = true)) return false
        if (misheard.lowercase() in disallowedGenericTerms) return false
        if (corrected.lowercase() in disallowedGenericTerms) return false
        return misheard.count { it == ' ' } <= 3 && corrected.count { it == ' ' } <= 3
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(
                    curr[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + cost
                )
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
