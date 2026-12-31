package com.opendroid.ai.core.voice

import com.opendroid.ai.data.models.ChatMessage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight conversational intent classification derived from transcribed/typed input.
 */
enum class UtteranceIntent {
    GREETING,
    QUESTION,
    DEVICE_ACTION,
    CORRECTION,
    EMOTIONAL_SHARING,
    CASUAL_CONVERSATION,
    UNCLEAR
}

/**
 * Provenance record explaining any non-destructive normalization applied by [SpeechUnderstandingEngine].
 */
data class TranscriptTransformation(
    val fromText: String,
    val toText: String,
    val ruleSource: String
)

data class SpeechUnderstandingInput(
    val rawTranscript: String,
    val alternativeTranscript: String? = null,
    val detectedLanguage: String = "",
    val preferredLanguage: String = "",
    val confidenceSignal: AsrConfidenceSignal? = null,
    val personalDictionary: List<PersonalDictionaryEntry> = PersonalDictionaryDefaults.defaultEntries(),
    val learnedCorrections: List<LearnedSpeechCorrection> = emptyList(),
    val legacyCustomVocabulary: List<String> = emptyList(),
    val recentMessages: List<ChatMessage> = emptyList(),
    val isVoiceWakeTriggered: Boolean = false,
    val stripLeadingWakePrefix: Boolean = false
)

data class SpeechUnderstandingResult(
    val originalTranscript: String,
    val normalizedTranscript: String,
    val inferredIntent: UtteranceIntent,
    val ambiguousEntities: List<String> = emptyList(),
    val needsClarification: Boolean = false,
    val clarificationReason: String? = null,
    val confidenceSignal: AsrConfidenceSignal? = null,
    val appliedTransformations: List<TranscriptTransformation> = emptyList(),
    val multilingualTag: String = "en",
    val detectedCorrection: SpeechCorrectionLearner.ExtractedCorrection? = null
)

/**
 * Central speech-understanding layer for Operation HEAR II.
 *
 * Bridges raw ASR output to intelligent companion behavior by:
 * 1. Always preserving [SpeechUnderstandingResult.originalTranscript].
 * 2. Contextually resolving `"Amy"` -> `"Ame"` ONLY when addressed/referred to as the assistant,
 *    never modifying unrelated mentions of third-person `"Amy"`.
 * 3. Applying Zarro's Personal Dictionary and learned corrections deterministically with provenance.
 * 4. Detecting multilingual scripts & code-switching (Tamil/Tanglish, Hindi/Hinglish, Tagalog/Taglish)
 *    without distorting non-English words.
 * 5. Surfacing genuine ambiguity / low-confidence clarification hints instead of silently guessing.
 */
@Singleton
class SpeechUnderstandingEngine @Inject constructor() {

    fun understand(input: SpeechUnderstandingInput): SpeechUnderstandingResult {
        val rawOriginal = input.rawTranscript
        val original = rawOriginal.trim()
        if (original.isEmpty()) {
            return SpeechUnderstandingResult(
                originalTranscript = rawOriginal,
                normalizedTranscript = "",
                inferredIntent = UtteranceIntent.UNCLEAR,
                needsClarification = true,
                clarificationReason = "No speech text captured",
                confidenceSignal = input.confidenceSignal
            )
        }

        val transformations = mutableListOf<TranscriptTransformation>()
        var working = original

        // 1. Check if this utterance itself is a user correction ("No Ame, I said Zarro not Zara").
        val prevUserMsg = input.recentMessages.lastOrNull { it.sender == ChatMessage.Sender.USER }?.text
        val extractedCorrection = SpeechCorrectionLearner.extractCorrection(original, prevUserMsg)

        // 2. Apply explicit learned corrections first (exact whole-phrase match), unless this turn IS defining a new correction.
        if (extractedCorrection == null) {
            for (learned in input.learnedCorrections) {
                val pattern = wholePhraseRegex(learned.misheardPhrase)
                if (pattern.containsMatchIn(working)) {
                    val replaced = pattern.replace(working, Regex.escapeReplacement(learned.correctedTerm))
                    if (replaced != working) {
                        transformations += TranscriptTransformation(
                            fromText = learned.misheardPhrase,
                            toText = learned.correctedTerm,
                            ruleSource = "learned_correction"
                        )
                        working = replaced
                    }
                }
            }
        }

        // 3. Apply Personal Dictionary entries with scope guards (assistant-only vs always).
        if (extractedCorrection == null) {
            for (entry in input.personalDictionary) {
                val target = entry.canonicalTerm.trim()
                if (target.length < 2) continue

                if (entry.scope == AliasNormalizationScope.ASSISTANT_CONTEXT_ONLY) {
                    val normalized = applyAssistantScopedAliases(
                        text = working,
                        canonicalTerm = target,
                        aliases = entry.aliases,
                        isVoiceWakeTriggered = input.isVoiceWakeTriggered,
                        transformations = transformations
                    )
                    working = normalized
                } else {
                    for (alias in entry.aliases) {
                        val cleanedAlias = alias.trim()
                        if (cleanedAlias.length < 2) continue
                        // Guard: do not map common English "zero" to Zarro if numerical context exists (e.g. "zero percent", "ten zero").
                        if (cleanedAlias.equals("zero", ignoreCase = true) && hasNumericContextNearZero(working)) {
                            continue
                        }
                        // Guard: protect legitimate standalone/third-person/media uses of "Zorro".
                        if (cleanedAlias.equals("zorro", ignoreCase = true) && !hasOwnerSelfIdentityNearZorro(working)) {
                            continue
                        }
                        val regex = wholePhraseRegex(cleanedAlias)
                        if (regex.containsMatchIn(working)) {
                            val updated = regex.replace(working, Regex.escapeReplacement(target))
                            if (updated != working) {
                                transformations += TranscriptTransformation(
                                    fromText = cleanedAlias,
                                    toText = target,
                                    ruleSource = "personal_dictionary:${entry.category.name.lowercase()}"
                                )
                                working = updated
                            }
                        }
                    }
                }

                // Selective owner-identity disambiguation for "Zorro" -> "Zarro": keep legitimate
                // references like "watch Zorro" / "Mask of Zorro" / "call Zorro" untouched, and only
                // normalize when the speaker is identifying themselves as Zarro.
                if (target.equals("Zarro", ignoreCase = true) && hasOwnerSelfIdentityNearZorro(working)) {
                    val zorroRegex = wholePhraseRegex("Zorro")
                    if (zorroRegex.containsMatchIn(working)) {
                        val updatedZorro = zorroRegex.replace(working, Regex.escapeReplacement(target))
                        if (updatedZorro != working) {
                            transformations += TranscriptTransformation(
                                fromText = "Zorro",
                                toText = target,
                                ruleSource = "personal_dictionary:speaker_identity_zorro"
                            )
                            working = updatedZorro
                        }
                    }
                }

                // Canonical capitalization normalization.
                val canonicalRegex = wholePhraseRegex(target)
                if (canonicalRegex.containsMatchIn(working)) {
                    val recased = canonicalRegex.replace(working, Regex.escapeReplacement(target))
                    if (recased != working) {
                        transformations += TranscriptTransformation(
                            fromText = target.lowercase(),
                            toText = target,
                            ruleSource = "canonical_casing"
                        )
                        working = recased
                    }
                }
            }
        }

        // 4. Preserve legacy custom vocabulary casing safely (exact case restoration only).
        for (term in input.legacyCustomVocabulary) {
            val cleaned = term.trim()
            if (cleaned.length < 2) continue
            val regex = wholePhraseRegex(cleaned)
            working = regex.replace(working, Regex.escapeReplacement(cleaned))
        }

        // 5. Optionally strip accidental wake bleed after dictionary resolution when handing off pre-roll.
        if (input.stripLeadingWakePrefix) {
            val stripped = LEADING_WAKE_PREFIX.replaceFirst(working, "").trim()
            if (stripped.isNotEmpty() && stripped != working) {
                transformations += TranscriptTransformation(
                    fromText = working.substring(0, (working.length - stripped.length).coerceAtLeast(0)).trim(),
                    toText = "",
                    ruleSource = "wake_prefix_trim"
                )
                working = stripped
            }
        }

        val multilingualTag = classifyMultilingualTag(
            text = working,
            detectedLang = input.detectedLanguage,
            preferredLang = input.preferredLanguage
        )

        val ambiguous = detectAmbiguousEntities(working, input.personalDictionary)
        val intent = classifyUtteranceIntent(working, extractedCorrection != null)
        val clarificationReason = evaluateClarificationNeed(
            normalized = working,
            alternative = input.alternativeTranscript,
            confidence = input.confidenceSignal,
            ambiguousEntities = ambiguous,
            intent = intent
        )

        return SpeechUnderstandingResult(
            originalTranscript = rawOriginal,
            normalizedTranscript = working,
            inferredIntent = intent,
            ambiguousEntities = ambiguous,
            needsClarification = clarificationReason != null,
            clarificationReason = clarificationReason,
            confidenceSignal = input.confidenceSignal,
            appliedTransformations = transformations,
            multilingualTag = multilingualTag,
            detectedCorrection = extractedCorrection
        )
    }

    companion object {
        private val LEADING_WAKE_PREFIX = Regex(
            """^\s*(?:hey[,.\s]+(?:ameila|amelia|amela|ame|amy|ammy|ah[- ]?meh|ah[- ]?may)|(?:ameila|amelia|amela|ame|amy|ammy|ah[- ]?meh|ah[- ]?may))(?:[,:\.\-!\s]+(?=\S)|$)""",
            RegexOption.IGNORE_CASE
        )

        // Third-person contact/human cues where "Amy" or "Amelia" MUST stay human contact name (never rewritten to Ame/Ameila).
        private val THIRD_PERSON_AMY_CUES = Regex(
            """(?i)\b(?:call|text|message|sms|whatsapp|email|mail|ping|ring|dial|meet|met|saw|with|from|for|to|tell|ask|remind|contact|doctor|dr\.?|professor|friend|sister|brother|cousin|colleague|coworker|manager|boss|neighbor|named|called)\s+(?:my\s+(?:friend|sister|cousin|colleague|boss|manager)\s+)?(?:amy|amit|amelia)\b|\b(?:amy|amit|amelia)\s+(?:called|texted|messaged|emailed|sent|said|asked|told|is\s+coming|was\s+here)\b|\b(?:amy|amit|amelia)['’]s\s+(?:number|phone|birthday|meeting|email|message)\b"""
        )

        // Assistant-addressed cues where "Amy" / phonetic variants clearly address Ame (plain templates, compiled with expanded aliases).
        private const val ASSISTANT_VOCATIVE_START_TEMPLATE =
            """^(?:hey|hi|hii+|heyy+|hello|yo|ok|okay|please|listen|sorry|wait|thank\s+you|thanks|good\s+(?:morning|evening|night))(?:,\s*|\s+)({ALIASES})\b"""

        private const val ASSISTANT_DIRECT_END_TEMPLATE =
            """,\s*({ALIASES})[.!?]*$"""

        private const val ASSISTANT_ACTION_FOLLOWUP_TEMPLATE =
            """\b({ALIASES})[,\s]+(?:can\s+you|could\s+you|will\s+you|would\s+you|please|help\s+me|what|how|who|why|when|where|set|open|check|show|tell|explain|play|remind|stop|turn|are\s+you|you['’]?re|check\b)\b"""

        private const val ASSISTANT_META_MENTION_TEMPLATE =
            """\b(?:call\s+yourself|your\s+name\s+is|you\s+are)\s+({ALIASES})\b"""

        private val PHONETIC_ONLY_AME_ALIASES = setOf("ah-meh", "ah-may", "amme", "am+e", "uh-may-la", "ah-may-lah", "amayla", "emayla", "amiyla")

        private val TAMIL_ROMANIZED_MARKERS = setOf(
            "vanakkam", "nandri", "enna", "eppadi", "machan", "nanba", "sollu", "pannu",
            "pannungo", "panna", "vendaam", "vendam", "pathi", "pesadha", "niruthu", "pothum",
            "ponga", "vaanga", "illa", "illai", "aama", "romba", "konjam", "seri", "thambi", "akka", "anna"
        )
        private val HINDI_ROMANIZED_MARKERS = setOf(
            "namaste", "kya", "kaise", "haan", "nahi", "bhai", "yaar", "achha", "accha",
            "theek", "thik", "shukriya", "dhanyavad", "batao", "karo", "mera", "kal", "aaj", "subah"
        )
        private val TAGALOG_MARKERS = setOf(
            "kamusta", "kumusta", "salamat", "oo", "hindi", "naman", "po", "opo", "kasi",
            "bukas", "ngayon", "mahal", "paki", "pakisabi", "magandang", "gabi", "umaga"
        )

        private val ACTION_HINTS = Regex(
            """\b(open|launch|turn\s+(?:on|off)|enable|disable|set\s+(?:a|an)?\s*(?:alarm|timer)|remind|call|text|message|send|read|scroll|tap|click|play|pause|volume|brightness|wifi|bluetooth|flashlight)\b""",
            RegexOption.IGNORE_CASE
        )

        private val EMOTIONAL_WORDS = Regex(
            """\b(happy|excited|tired|exhausted|sleepy|sad|stressed|anxious|worried|nervous|frustrated|angry|annoyed|lonely|miss\s+you|proud|scared|overwhelmed|exam|failed|celebrate|yay)\b""",
            RegexOption.IGNORE_CASE
        )

        private val GREETING_ONLY = Regex(
            """^(?:he+y+|hi+|hii+|hello|good\s+(?:morning|afternoon|evening|night+)|goodnight+|yo|how\s+are\s+you(?:\s+doing)?|what['’]?s\s+up|sup|are\s+you\s+(?:around|there))(?:[,\s!\.?]+(?:ameila|ame|zarro|what['’]?s\s+up|how\s+are\s+you(?:\s+doing)?|are\s+you\s+(?:around|there)))*[,\s!\.?]*$""",
            RegexOption.IGNORE_CASE
        )

        fun applyContextualVocabulary(
            rawText: String,
            entries: List<PersonalDictionaryEntry> = PersonalDictionaryDefaults.defaultEntries(),
            legacyCustomVocabulary: List<String> = emptyList(),
            isVoiceWakeTriggered: Boolean = false
        ): String {
            return SpeechUnderstandingEngine().understand(
                SpeechUnderstandingInput(
                    rawTranscript = rawText,
                    personalDictionary = entries,
                    legacyCustomVocabulary = legacyCustomVocabulary,
                    isVoiceWakeTriggered = isVoiceWakeTriggered
                )
            ).normalizedTranscript
        }

        private fun applyAssistantScopedAliases(
            text: String,
            canonicalTerm: String,
            aliases: List<String>,
            isVoiceWakeTriggered: Boolean,
            transformations: MutableList<TranscriptTransformation>
        ): String {
            var working = text
            // 1. Always normalize unambiguous phonetic mishearings like "Ah-meh" / "Ah-may" / "Amme".
            for (alias in aliases) {
                val lower = alias.trim().lowercase()
                if (lower in PHONETIC_ONLY_AME_ALIASES || lower == "ah-meh" || lower == "ah-may") {
                    val rx = wholePhraseRegex(alias)
                    if (rx.containsMatchIn(working)) {
                        val next = rx.replace(working, Regex.escapeReplacement(canonicalTerm))
                        if (next != working) {
                            transformations += TranscriptTransformation(alias, canonicalTerm, "phonetic_assistant_alias")
                            working = next
                        }
                    }
                }
            }

            // 2. Context-gated normalization for shared human names like "Amy" / "Ammy".
            val contextualAliases = aliases
                .map { it.trim() }
                .filter { it.length >= 2 && it.lowercase() !in PHONETIC_ONLY_AME_ALIASES && it.lowercase() != "ah-meh" && it.lowercase() != "ah-may" }
            if (contextualAliases.isEmpty()) return working

            // Respect third-person human contexts ("Call Amy", "Message Amy", "Amy called me").
            if (THIRD_PERSON_AMY_CUES.containsMatchIn(working)) {
                return working
            }

            val joined = contextualAliases.joinToString("|") { Regex.escape(it) }
            val startVocative = Regex(ASSISTANT_VOCATIVE_START_TEMPLATE.replace("{ALIASES}", joined), RegexOption.IGNORE_CASE)
            val endVocative = Regex(ASSISTANT_DIRECT_END_TEMPLATE.replace("{ALIASES}", joined), RegexOption.IGNORE_CASE)
            val actionFollow = Regex(ASSISTANT_ACTION_FOLLOWUP_TEMPLATE.replace("{ALIASES}", joined), RegexOption.IGNORE_CASE)
            val metaMention = Regex(ASSISTANT_META_MENTION_TEMPLATE.replace("{ALIASES}", joined), RegexOption.IGNORE_CASE)

            fun replaceGroup1(regex: Regex, tag: String, capitalizeStartPrefix: Boolean = false) {
                var replaced: String? = null
                val candidate = regex.replace(working) { match ->
                    val matchedAlias = match.groupValues[1]
                    if (matchedAlias.equals(canonicalTerm, ignoreCase = false)) {
                        match.value
                    } else {
                        replaced = matchedAlias
                        val idx = match.value.indexOf(matchedAlias)
                        if (idx >= 0) {
                            var updatedSlice = match.value.replaceRange(idx, idx + matchedAlias.length, canonicalTerm)
                            // Smooth accidental "Hey, Ami" -> "Hey Ame" while keeping "Hey Amy, ..." vocative commas intact elsewhere.
                            if (capitalizeStartPrefix && updatedSlice.contains(", $canonicalTerm", ignoreCase = true)) {
                                updatedSlice = updatedSlice.replace(Regex("""^(hey|hi|ok|okay),\s+""", RegexOption.IGNORE_CASE)) { m ->
                                    "${m.groupValues[1]} "
                                }
                            }
                            if (capitalizeStartPrefix && match.range.first == 0 && updatedSlice.isNotEmpty() && updatedSlice[0].isLowerCase()) {
                                updatedSlice.replaceFirstChar { it.titlecase() }
                            } else {
                                updatedSlice
                            }
                        } else {
                            match.value
                        }
                    }
                }
                val from = replaced
                if (from != null && candidate != working) {
                    transformations += TranscriptTransformation(from, canonicalTerm, tag)
                    working = candidate
                }
            }

            replaceGroup1(startVocative, "assistant_vocative_start", capitalizeStartPrefix = true)
            replaceGroup1(endVocative, "assistant_vocative_end")
            replaceGroup1(actionFollow, "assistant_action_request")
            replaceGroup1(metaMention, "assistant_identity_mention")

            if (isVoiceWakeTriggered) {
                val bareWakeStart = Regex("""^\s*($joined)\b""", RegexOption.IGNORE_CASE)
                replaceGroup1(bareWakeStart, "wake_triggered_leading_alias")
            }

            return working
        }

        private fun hasNumericContextNearZero(text: String): Boolean {
            return Regex(
                """(?i)\b(?:\d+\s+zero|zero\s+(?:percent|point|degrees|seconds|minutes|hours|times|errors|failures|bugs|cost|delay|\d+)|at\s+zero|below\s+zero|from\s+zero|is\s+zero)\b"""
            ).containsMatchIn(text)
        }

        private fun hasOwnerSelfIdentityNearZorro(text: String): Boolean {
            return Regex(
                """(?i)\b(?:i['’]?m|i\s+am|my\s+name\s+is|call\s+me|this\s+is)\s+zorro\b|\bzorro\s+here\b"""
            ).containsMatchIn(text)
        }

        private fun classifyMultilingualTag(
            text: String,
            detectedLang: String,
            preferredLang: String
        ): String {
            var hasTamilScript = false
            var hasDevanagari = false
            var hasLatin = false
            for (ch in text) {
                val code = ch.code
                when {
                    code in 0x0B80..0x0BFF -> hasTamilScript = true
                    code in 0x0900..0x097F -> hasDevanagari = true
                    ch.isLetter() && code < 0x0250 -> hasLatin = true
                }
            }
            if (hasTamilScript && hasLatin) return "ta-en"
            if (hasTamilScript) return "ta"
            if (hasDevanagari && hasLatin) return "hi-en"
            if (hasDevanagari) return "hi"

            val lowerTokens = text.lowercase().split(Regex("""[^\p{L}]+""")).filter { it.isNotEmpty() }.toSet()
            val hasTamilRoman = lowerTokens.any { it in TAMIL_ROMANIZED_MARKERS }
            val hasHindiRoman = lowerTokens.any { it in HINDI_ROMANIZED_MARKERS }
            val hasTagalog = lowerTokens.any { it in TAGALOG_MARKERS }
            return when {
                hasTamilRoman && hasLatin -> "ta-en"
                hasHindiRoman && hasLatin -> "hi-en"
                hasTagalog && hasLatin -> if (preferredLang.equals("tl", ignoreCase = true) || detectedLang.equals("tl", ignoreCase = true)) "tl" else "tl-en"
                detectedLang.isNotBlank() -> detectedLang.trim().lowercase()
                preferredLang.isNotBlank() -> preferredLang.trim().lowercase()
                else -> "en"
            }
        }

        private fun detectAmbiguousEntities(
            text: String,
            dictionary: List<PersonalDictionaryEntry>
        ): List<String> {
            val found = mutableListOf<String>()
            // If third-person "Amy" remains in text when user also asks something ambiguous about assistant/contact, flag gently.
            if (Regex("""\bamy\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
                dictionary.any { it.canonicalTerm.equals("Ame", ignoreCase = true) }
            ) {
                // Only flag if there's no clear contact verb OR no clear assistant verb -> genuine ambiguity.
                if (!THIRD_PERSON_AMY_CUES.containsMatchIn(text)) {
                    found += "Amy / Ame"
                }
            }
            if (Regex("""\bzero\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) && hasNumericContextNearZero(text)) {
                // Wait: "call zero" vs "zero percent" is already clear, only flag if isolated ambiguous phrase like "ask zero"
                if (Regex("""(?i)\b(?:ask|tell|with|for)\s+zero\b""").containsMatchIn(text)) {
                    found += "Zero / Zenro"
                }
            }
            return found.distinct()
        }

        private fun classifyUtteranceIntent(text: String, isCorrection: Boolean): UtteranceIntent {
            if (isCorrection) return UtteranceIntent.CORRECTION
            if (ACTION_HINTS.containsMatchIn(text)) return UtteranceIntent.DEVICE_ACTION
            if (EMOTIONAL_WORDS.containsMatchIn(text)) return UtteranceIntent.EMOTIONAL_SHARING
            if (GREETING_ONLY.matches(text)) return UtteranceIntent.GREETING
            if (text.contains('?') || Regex("""^(?:what|why|how|who|when|where|which|can|could|would|do|does|is|are)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                return UtteranceIntent.QUESTION
            }
            val letterCount = text.count { it.isLetterOrDigit() }
            if (letterCount <= 1) return UtteranceIntent.UNCLEAR
            return UtteranceIntent.CASUAL_CONVERSATION
        }

        private fun evaluateClarificationNeed(
            normalized: String,
            alternative: String?,
            confidence: AsrConfidenceSignal?,
            ambiguousEntities: List<String>,
            intent: UtteranceIntent
        ): String? {
            if (intent == UtteranceIntent.UNCLEAR) {
                return "Transcript too short or indistinct"
            }
            if (confidence?.level == AsrConfidenceLevel.LOW && normalized.split(Regex("""\s+""")).size <= 3) {
                return "Low acoustic/ASR agreement (${confidence.details})"
            }
            if (!alternative.isNullOrBlank() &&
                !alternative.equals(normalized, ignoreCase = true) &&
                confidence?.level == AsrConfidenceLevel.LOW
            ) {
                return "Competing recognitions: \"$normalized\" vs \"$alternative\""
            }
            if (confidence?.level == AsrConfidenceLevel.LOW && intent == UtteranceIntent.DEVICE_ACTION) {
                return "Low acoustic/ASR agreement for device action (${confidence.details})"
            }
            if (ambiguousEntities.isNotEmpty() && normalized.split(Regex("""\s+""")).size <= 3) {
                return "Potentially ambiguous name: ${ambiguousEntities.joinToString(", ")}"
            }
            return null
        }

        private fun wholePhraseRegex(phrase: String): Regex =
            Regex("""(?<!\p{L})${Regex.escape(phrase.trim())}(?!\p{L})""", RegexOption.IGNORE_CASE)
    }
}
