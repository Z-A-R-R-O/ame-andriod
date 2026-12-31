package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AliasResolver
import com.opendroid.ai.core.personality.EnglishOutputPolicy
import java.util.Locale

enum class FlowIntentKind {
    OPEN_APP,
    OPEN_BROWSER,
    WEB_SEARCH,
    STOP_SPEAKING,
    CANCEL_TASK,
    NEGATED_ABORT,
    CONVERSATION,
    WAKE_ONLY,
    UNCLEAR
}

data class FlowStructuredIntent(
    val kind: FlowIntentKind,
    val actionName: String? = null,
    val targetAppName: String? = null,
    val queryText: String? = null,
    val params: Map<String, String> = emptyMap(),
    val isNegated: Boolean = false,
    val correctedFromClause: String? = null,
    val confidence: Float = 0f,
    val isOrdinaryAppLaunch: Boolean = false
)

data class FlowConfidenceEvidence(
    val level: AsrConfidenceLevel,
    val matchedWakePhrase: String? = null,
    val languageTag: String = "en",
    val ambiguousEntities: List<String> = emptyList(),
    val needsClarification: Boolean = false,
    val clarificationPromptEnglish: String? = null,
    val usedDictionaryRecovery: Boolean = false,
    val isFinal: Boolean = true
)

/**
 * PROJECT FLOW — Separate 5-part representation of user voice understanding:
 * 1. [rawTranscript]
 * 2. [alternativeCandidates]
 * 3. [correctedTranscript]
 * 4. [structuredIntent]
 * 5. [confidenceEvidence]
 */
data class FlowTranscriptUnderstanding(
    val rawTranscript: String,
    val alternativeCandidates: List<String> = emptyList(),
    val correctedTranscript: String,
    val commandWithoutWake: String,
    val structuredIntent: FlowStructuredIntent,
    val confidenceEvidence: FlowConfidenceEvidence
)

/**
 * Independent offline-first contextual transcription, LINGUA ULTRA Tamil/Tanglish adaptation,
 * wake-phrase isolation, negation/correction resolution, and deterministic command understanding
 * inspired by documented Wispr Flow patterns (strictly on-device, zero proprietary external calls).
 */
object FlowUnderstandingAndLinguaEngine {

    private val LEADING_WAKE_PREFIX_REGEX = Regex(
        """^\s*(?:hey[,.\s]+(?:ameila|amelia|amela|amaylah|ameela|ame|amy|ammy|ah[- ]?meh|ah[- ]?may)|(?:ameila|amelia|amela|amaylah|ameela|ame|amy|ammy|ah[- ]?meh|ah[- ]?may))(?:[,:\.\-!\s]+|$)""",
        RegexOption.IGNORE_CASE
    )

    // Mid-utterance self-correction splitters in English & Tanglish ("Open Chrome... actually WhatsApp",
    // "Open Chrome... illa, WhatsApp open pannu", "wait no", "sorry").
    private val CORRECTION_PIVOT_REGEX = Regex(
        """(?i)(?:\.\.\.|[,.;\s]+)\b(?:illa+|illai|actually|wait\s+no|no\s+wait|i\s+mean|i\s+meant|sorry|correction)\b[,:\s]+"""
    )

    private val NEGATION_SUFFIX_OR_PHRASE = Regex(
        """(?i)\b(?:panna\s+vendaa?m|pannaa?dha|vendaa?m|vendam|don['’]?t|do\s+not|dont|didn['’]?t\s+mean|shouldn['’]?t|wouldn['’]?t|won['’]?t|never\s+(?:mind|open|launch|start|search|call|send)|not\s+(?:now|needed|opening)|cancel\s+that|stop\s+it|no\s+need|wait\s+no|no\s+wait|instead\s+of\s+(?:open|opening|launch|launching|search|searching))\b|,\s*no[.!?]*$"""
    )

    private val DICTATION_PREFIX_REGEX = Regex(
        """(?i)^\s*(?:dictate|quote|transcribe|read\s+this\s+aloud|write\s+(?:a\s+)?(?:note|message|draft)\s+(?:saying|that)|note\s*:|text\s*:|say\s*:)\b[:\s]*"""
    )

    private val AMBIGUOUS_TARGET_TOKEN_REGEX = Regex(
        """(?i)\b(?:or|if|unless|when|whenever|maybe|perhaps|later|tomorrow|probably|instead|never|not|don['’]?t)\b"""
    )

    private val ABORT_ONLY_CORRECTION_REGEX = Regex(
        """(?i)^(?:no|nope|nah|never\s+mind|cancel|abort|stop|wait\s+no|no\s+wait|forget\s+it|leave\s+it|vendaa?m|illa+|illai|panna\s+vendaa?m)[.!?]*$"""
    )

    private val POLITE_REQUEST_PREFIX_REGEX = Regex(
        """(?i)^\s*(?:can|could|would|will)\s+you\b"""
    )

    private val TANGLISH_CHROME_SEARCH = Regex(
        """(?i)^(?:chrome|browser)\s+(?:la|lo|in|on)\s+(.+?)\s+(?:pathi|about|for)\s+search\s+(?:pannu|pannungo|panu|karo)?[.!?]*$"""
    )

    private val TANGLISH_SEARCH_DIRECT = Regex(
        """(?i)^(?:chrome|browser)\s+(?:la|lo)\s+search\s+(?:pannu|pannungo|panu)?\s+(.+?)[.!?]*$"""
    )

    private val ENGLISH_CHROME_SEARCH = Regex(
        """(?i)^search\s+(?:for\s+)?(.+?)\s+(?:on|in)\s+(?:chrome|browser)[.!?]*$"""
    )

    private val TANGLISH_OPEN_APP = Regex(
        """(?i)^([a-z0-9][a-z0-9 .+\-]{1,36}?)\s+(?:app\s+)?open\s+(?:pannu|pannungo|panu|seyyi|karo|now|please)[.!?]*$"""
    )

    private val ENGLISH_OPEN_APP = Regex(
        """(?i)^(?:please\s+|can\s+you\s+|could\s+you\s+)?(?:open|launch|start)\s+(?:the\s+)?(?:app\s+)?([a-z0-9][a-z0-9 .+\-]{1,36}?)(?:\s+app)?(?:\s+please)?[.!?]*$"""
    )

    private val STOP_SPEAKING_PATTERNS = Regex(
        """(?i)^(?:stop\s+speaking|stop\s+talking|be\s+quiet|quiet\s+please|shut\s+up|pesadha|pesaadha|pothum\s+niruthu|niruthu)[.!?]*$"""
    )

    private val CANCEL_TASK_PATTERNS = Regex(
        """(?i)^(?:cancel(?:\s+that|\s+current\s+task|\s+task)?|abort|stop\s+everything|vendam\s+vidunga)[.!?]*$"""
    )

    private val TAMIL_ACTION_GLOSSARY = listOf(
        "open pannu" to "open",
        "open pannungo" to "open",
        "open panu" to "open",
        "search pannu" to "search",
        "panna vendaam" to "don't do",
        "panna vendam" to "don't do",
        "vendaam" to "don't",
        "vendam" to "don't",
        "pathi" to "about",
        "illa" to "actually / no",
        "sollu" to "tell",
        "niruthu" to "stop"
    )

    /**
     * Strips ONLY the leading wake phrase when either a verified wake trigger occurred or a wake
     * vocative explicitly precedes a clause, preserving everything spoken after the wake phrase.
     */
    fun stripWakePrefix(
        rawText: String,
        wakeTriggered: Boolean = true
    ): Pair<String, String?> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return "" to null
        val match = LEADING_WAKE_PREFIX_REGEX.find(trimmed) ?: return trimmed to null
        if (!wakeTriggered && trimmed == match.value.trim()) {
            // In plain typed chat, "Hey Ameila" alone is a greeting rather than a stripped command.
            return trimmed to null
        }
        val matchedWake = match.value.trim().trimEnd(',', ':', '.', '-', '!')
        val remainder = trimmed.substring(match.range.last + 1).trim()
        return remainder to matchedWake
    }

    private val TAMIL_SCRIPT_TO_TANGLISH_GLOSSES = listOf(
        "வாட்ஸ்அப்" to "WhatsApp",
        "குரோம்" to "Chrome",
        "ஓபன் பண்ணுங்க" to "open pannungo",
        "ஓபன் பண்ணு" to "open pannu",
        "திறந்து வை" to "open pannu",
        "பண்ண வேண்டாம்" to "panna vendam",
        "வேண்டாம்" to "vendam",
        "இல்ல" to "illa",
        "இல்லை" to "illa",
        "நிறுத்து" to "niruthu"
    )

    private fun normalizeTamilScriptCommands(text: String): String {
        var normalized = text
        for ((ta, lat) in TAMIL_SCRIPT_TO_TANGLISH_GLOSSES) {
            if (normalized.contains(ta)) {
                normalized = normalized.replace(ta, lat)
            }
        }
        return normalized
    }

    fun analyze(
        rawTranscript: String,
        alternativeCandidates: List<String> = emptyList(),
        installedAppNames: List<String> = emptyList(),
        understanding: SpeechUnderstandingResult? = null,
        wakeTriggered: Boolean = false,
        isFinal: Boolean = true
    ): FlowTranscriptUnderstanding {
        val rawPrepped = normalizeTamilScriptCommands(rawTranscript)
        val understoodPrepped = understanding?.normalizedTranscript?.takeIf { it.isNotBlank() }?.let(::normalizeTamilScriptCommands)
        val baseCorrected = understoodPrepped ?: rawPrepped.trim()
        val (commandOnly, matchedWake) = stripWakePrefix(baseCorrected, wakeTriggered = wakeTriggered || LEADING_WAKE_PREFIX_REGEX.containsMatchIn(baseCorrected))

        if (!isFinal) {
            return FlowTranscriptUnderstanding(
                rawTranscript = rawTranscript,
                alternativeCandidates = alternativeCandidates.toList(),
                correctedTranscript = baseCorrected,
                commandWithoutWake = commandOnly,
                structuredIntent = FlowStructuredIntent(
                    kind = FlowIntentKind.UNCLEAR,
                    confidence = 0f
                ),
                confidenceEvidence = FlowConfidenceEvidence(
                    level = understanding?.confidenceSignal?.level ?: AsrConfidenceLevel.LOW,
                    matchedWakePhrase = matchedWake,
                    languageTag = detectLanguageTag(commandOnly, understanding?.multilingualTag ?: "en"),
                    ambiguousEntities = understanding?.ambiguousEntities.orEmpty(),
                    needsClarification = false,
                    clarificationPromptEnglish = null,
                    usedDictionaryRecovery = understanding?.appliedTransformations?.isNotEmpty() == true,
                    isFinal = false
                )
            )
        }

        if (wakeTriggered && commandOnly.isEmpty() && matchedWake != null) {
            return FlowTranscriptUnderstanding(
                rawTranscript = rawTranscript,
                alternativeCandidates = alternativeCandidates.toList(),
                correctedTranscript = baseCorrected,
                commandWithoutWake = "",
                structuredIntent = FlowStructuredIntent(
                    kind = FlowIntentKind.WAKE_ONLY,
                    confidence = 0.9f
                ),
                confidenceEvidence = FlowConfidenceEvidence(
                    level = understanding?.confidenceSignal?.level ?: AsrConfidenceLevel.MEDIUM,
                    matchedWakePhrase = matchedWake,
                    languageTag = understanding?.multilingualTag ?: "en",
                    isFinal = true
                )
            )
        }

        val activeClauseAndPrior = extractLatestCorrectedClause(commandOnly)
        val activeClause = recoverInstalledAppNameIfFuzzy(activeClauseAndPrior.first, installedAppNames)
        val correctedFrom = activeClauseAndPrior.second
        val langTag = detectLanguageTag(activeClause, understanding?.multilingualTag ?: "en")
        val dictionaryUsed = (understanding?.appliedTransformations?.isNotEmpty() == true) ||
            !activeClause.equals(activeClauseAndPrior.first, ignoreCase = true)

        val intent = classifyCommandIntent(activeClause, correctedFrom)
        val confidenceLevel = understanding?.confidenceSignal?.level ?: if (intent.kind != FlowIntentKind.UNCLEAR) AsrConfidenceLevel.HIGH else AsrConfidenceLevel.LOW
        val isExecutableIntent = intent.kind == FlowIntentKind.OPEN_APP ||
            intent.kind == FlowIntentKind.OPEN_BROWSER ||
            intent.kind == FlowIntentKind.WEB_SEARCH
        val clarificationNeeded = intent.kind == FlowIntentKind.UNCLEAR ||
            (understanding?.needsClarification == true && (intent.kind == FlowIntentKind.CONVERSATION || isExecutableIntent)) ||
            (confidenceLevel == AsrConfidenceLevel.LOW && isExecutableIntent)
        val clarifEnglish = if (clarificationNeeded) {
            EnglishOutputPolicy.enforceAssistantText(
                understanding?.clarificationReason ?: "I didn't catch that clearly—could you repeat what you'd like me to do?",
                "Could you repeat that briefly so I can help?"
            )
        } else {
            null
        }

        return FlowTranscriptUnderstanding(
            rawTranscript = rawTranscript,
            alternativeCandidates = alternativeCandidates.toList(),
            correctedTranscript = baseCorrected,
            commandWithoutWake = activeClause,
            structuredIntent = intent,
            confidenceEvidence = FlowConfidenceEvidence(
                level = confidenceLevel,
                matchedWakePhrase = matchedWake,
                languageTag = langTag,
                ambiguousEntities = understanding?.ambiguousEntities.orEmpty(),
                needsClarification = clarificationNeeded,
                clarificationPromptEnglish = clarifEnglish,
                usedDictionaryRecovery = dictionaryUsed,
                isFinal = true
            )
        )
    }

    private fun extractLatestCorrectedClause(command: String): Pair<String, String?> {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return "" to null
        val matches = CORRECTION_PIVOT_REGEX.findAll(trimmed).toList()
        if (matches.isEmpty()) return trimmed to null
        val lastPivot = matches.last()
        val before = trimmed.substring(0, lastPivot.range.first).trim()
        val after = trimmed.substring(lastPivot.range.last + 1).trim()
        if (after.isEmpty()) return trimmed to null
        // Never prepend an implicit "open" verb when the corrected clause is a negation/abort/cancel word.
        if (ABORT_ONLY_CORRECTION_REGEX.matches(after) || NEGATION_SUFFIX_OR_PHRASE.containsMatchIn(after)) {
            val normalizedAbort = if (after.trim().trimEnd('.', '!', '?').equals("no", ignoreCase = true) ||
                after.trim().trimEnd('.', '!', '?').equals("nope", ignoreCase = true) ||
                after.trim().trimEnd('.', '!', '?').equals("nah", ignoreCase = true)
            ) {
                "cancel that"
            } else {
                after
            }
            return normalizedAbort to before.takeIf { it.isNotEmpty() }
        }
        // Preserve implicit verb if speaker trimmed to noun target ("Open Chrome... actually WhatsApp").
        val enhancedAfter = if (after.split(Regex("""\s+""")).size <= 2 &&
            !after.contains("open", ignoreCase = true) &&
            !after.contains("pannu", ignoreCase = true) &&
            Regex("""(?i)^(?:open|launch|start)\b""").containsMatchIn(before)
        ) {
            "open $after"
        } else {
            after
        }
        return enhancedAfter to before.takeIf { it.isNotEmpty() }
    }

    private fun classifyCommandIntent(
        clause: String,
        correctedFrom: String?
    ): FlowStructuredIntent {
        val clean = clause.trim()
        if (clean.isEmpty()) {
            return FlowStructuredIntent(kind = FlowIntentKind.UNCLEAR, confidence = 0f)
        }

        if (STOP_SPEAKING_PATTERNS.matches(clean)) {
            return FlowStructuredIntent(
                kind = FlowIntentKind.STOP_SPEAKING,
                actionName = "STOP_SPEAKING",
                correctedFromClause = correctedFrom,
                confidence = 0.98f
            )
        }

        if (CANCEL_TASK_PATTERNS.matches(clean)) {
            return FlowStructuredIntent(
                kind = FlowIntentKind.CANCEL_TASK,
                actionName = "CANCEL_TASK",
                correctedFromClause = correctedFrom,
                confidence = 0.96f
            )
        }

        // Dictation / quoted meta-speech must never auto-execute embedded command phrases.
        if (DICTATION_PREFIX_REGEX.containsMatchIn(clean) ||
            (clean.startsWith("\"") && clean.endsWith("\"")) ||
            (clean.startsWith("“") && clean.endsWith("”"))
        ) {
            return FlowStructuredIntent(
                kind = FlowIntentKind.CONVERSATION,
                correctedFromClause = correctedFrom,
                confidence = 0.7f
            )
        }

        // Strict negation protection: "don't open WhatsApp" / "WhatsApp open panna vendaam" NEVER executes!
        if (NEGATION_SUFFIX_OR_PHRASE.containsMatchIn(clean)) {
            val targetMention = extractAppTargetForNegation(clean)
            return FlowStructuredIntent(
                kind = FlowIntentKind.NEGATED_ABORT,
                targetAppName = targetMention,
                isNegated = true,
                correctedFromClause = correctedFrom,
                confidence = 0.97f
            )
        }

        // Bare interrogatives (e.g., "open WhatsApp?") are ambiguous confirmations, not commands.
        if (clean.endsWith("?") && !POLITE_REQUEST_PREFIX_REGEX.containsMatchIn(clean)) {
            return FlowStructuredIntent(
                kind = FlowIntentKind.CONVERSATION,
                correctedFromClause = correctedFrom,
                confidence = 0.6f
            )
        }

        // Avoid catching compound multi-step actions ("open whatsapp and message dad") in single-action shortcut
        val lower = clean.lowercase(Locale.US)
        if (lower.contains(" and then ") || lower.contains(" then ") ||
            (lower.contains(" and ") && (lower.contains("send") || lower.contains("message") || lower.contains("call")))
        ) {
            return FlowStructuredIntent(
                kind = FlowIntentKind.CONVERSATION,
                correctedFromClause = correctedFrom,
                confidence = 0.7f
            )
        }

        // Tanglish / English browser search: "Chrome la Gemma pathi search pannu" / "Search Gemma on Chrome"
        TANGLISH_CHROME_SEARCH.find(clean)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty()) {
                return FlowStructuredIntent(
                    kind = FlowIntentKind.WEB_SEARCH,
                    actionName = "WEB_SEARCH",
                    targetAppName = "Chrome",
                    queryText = q,
                    params = mapOf("query" to q),
                    correctedFromClause = correctedFrom,
                    confidence = 0.95f
                )
            }
        }
        TANGLISH_SEARCH_DIRECT.find(clean)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty()) {
                return FlowStructuredIntent(
                    kind = FlowIntentKind.WEB_SEARCH,
                    actionName = "WEB_SEARCH",
                    targetAppName = "Chrome",
                    queryText = q,
                    params = mapOf("query" to q),
                    correctedFromClause = correctedFrom,
                    confidence = 0.92f
                )
            }
        }
        ENGLISH_CHROME_SEARCH.find(clean)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty()) {
                return FlowStructuredIntent(
                    kind = FlowIntentKind.WEB_SEARCH,
                    actionName = "WEB_SEARCH",
                    targetAppName = "Chrome",
                    queryText = q,
                    params = mapOf("query" to q),
                    correctedFromClause = correctedFrom,
                    confidence = 0.94f
                )
            }
        }

        // Tanglish app open: "WhatsApp open pannu" / "Chrome open pannu"
        TANGLISH_OPEN_APP.find(clean)?.let { m ->
            val rawTarget = m.groupValues[1].trim()
            if (AMBIGUOUS_TARGET_TOKEN_REGEX.containsMatchIn(rawTarget)) {
                return FlowStructuredIntent(
                    kind = FlowIntentKind.CONVERSATION,
                    correctedFromClause = correctedFrom,
                    confidence = 0.6f
                )
            }
            val target = normalizeAppTargetName(rawTarget)
            return buildOpenAppIntent(target, correctedFrom, 0.96f)
        }

        // English app open: "open WhatsApp", "launch Chrome", "open Settings", "open AME"
        ENGLISH_OPEN_APP.find(clean)?.let { m ->
            val rawTarget = m.groupValues[1].trim()
            if (AMBIGUOUS_TARGET_TOKEN_REGEX.containsMatchIn(rawTarget)) {
                return FlowStructuredIntent(
                    kind = FlowIntentKind.CONVERSATION,
                    correctedFromClause = correctedFrom,
                    confidence = 0.6f
                )
            }
            if (!isNonAppSystemObject(rawTarget)) {
                val target = normalizeAppTargetName(rawTarget)
                return buildOpenAppIntent(target, correctedFrom, 0.95f)
            }
        }

        // Fallback check via AliasResolver for standard device shortcuts
        AliasResolver.resolve(clean)?.let { hint ->
            return when (hint.action) {
                "OPEN_APP" -> {
                    val aliasTarget = hint.baseParams["appName"].orEmpty()
                    if (AMBIGUOUS_TARGET_TOKEN_REGEX.containsMatchIn(aliasTarget)) {
                        FlowStructuredIntent(
                            kind = FlowIntentKind.CONVERSATION,
                            correctedFromClause = correctedFrom,
                            confidence = 0.6f
                        )
                    } else {
                        buildOpenAppIntent(aliasTarget, correctedFrom, 0.95f)
                    }
                }
                "OPEN_BROWSER" -> FlowStructuredIntent(
                    kind = FlowIntentKind.OPEN_BROWSER,
                    actionName = "OPEN_BROWSER",
                    targetAppName = "Chrome",
                    correctedFromClause = correctedFrom,
                    confidence = 0.95f,
                    isOrdinaryAppLaunch = true
                )
                else -> FlowStructuredIntent(
                    kind = FlowIntentKind.CONVERSATION,
                    actionName = hint.action,
                    params = hint.baseParams,
                    correctedFromClause = correctedFrom,
                    confidence = 0.90f
                )
            }
        }

        return FlowStructuredIntent(
            kind = FlowIntentKind.CONVERSATION,
            correctedFromClause = correctedFrom,
            confidence = 0.75f
        )
    }

    private fun paramsMapFallback(q: String): Map<String, String> = mapOf("query" to q)

    private fun buildOpenAppIntent(
        target: String,
        correctedFrom: String?,
        confidence: Float
    ): FlowStructuredIntent {
        val isChromeAlias = target.equals("Browser", ignoreCase = true)
        return if (isChromeAlias) {
            FlowStructuredIntent(
                kind = FlowIntentKind.OPEN_BROWSER,
                actionName = "OPEN_BROWSER",
                targetAppName = "Chrome",
                correctedFromClause = correctedFrom,
                confidence = confidence,
                isOrdinaryAppLaunch = true
            )
        } else {
            FlowStructuredIntent(
                kind = FlowIntentKind.OPEN_APP,
                actionName = "OPEN_APP",
                targetAppName = target,
                params = mapOf("appName" to target),
                correctedFromClause = correctedFrom,
                confidence = confidence,
                isOrdinaryAppLaunch = true
            )
        }
    }

    private fun normalizeAppTargetName(raw: String): String {
        val t = raw.trim().replace(Regex("""\s+"""), " ")
        return when (t.lowercase(Locale.US)) {
            "what's up", "what's app", "whats up", "watsapp", "wattsapp", "whatsup" -> "WhatsApp"
            "whatsapp" -> "WhatsApp"
            "whatsapp business", "wa business" -> "WhatsApp Business"
            "chrome", "google chrome" -> "Chrome"
            "settings", "system settings" -> "Settings"
            "ame", "ami", "ameila" -> "AME"
            else -> t.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        }
    }

    private fun isNonAppSystemObject(rawTarget: String): Boolean {
        val l = rawTarget.lowercase(Locale.US)
        return l in setOf("wifi", "wi-fi", "bluetooth", "bt", "flash", "flashlight", "torch", "incognito", "clipboard")
    }

    private fun extractAppTargetForNegation(clean: String): String? {
        val m = Regex("""(?i)\b(?:open|launch)\s+([a-z0-9 ]{2,24})|([a-z0-9 ]{2,24})\s+open\b""").find(clean)
        val found = (m?.groupValues?.getOrNull(1)?.ifBlank { m.groupValues.getOrNull(2).orEmpty() })?.trim()
        return found?.takeIf { it.isNotBlank() }?.let(::normalizeAppTargetName)
    }

    private fun recoverInstalledAppNameIfFuzzy(
        clause: String,
        installedApps: List<String>
    ): String {
        // Phonetic Whisper mishearings commonly heard with Indian English accents for "WhatsApp"
        // (Use explicit capturing groups instead of variable-length lookbehind for Android ICU Regex compatibility.)
        var out = Regex("""(?i)\bwhat['’]?s\s+up(?=\s+(?:open|app|pannu|pannungo)\b)""")
            .replace(clause, "WhatsApp")
        out = Regex("""(?i)\b(open|launch|start)\s+what['’]?s\s+up\b""")
            .replace(out) { "${it.groupValues[1]} WhatsApp" }
        if (installedApps.isEmpty()) return out
        val openMatch = ENGLISH_OPEN_APP.find(out) ?: TANGLISH_OPEN_APP.find(out) ?: return out
        val spokenTarget = openMatch.groupValues[1].trim()
        if (spokenTarget.length < 3) return out
        val exact = installedApps.firstOrNull { it.equals(spokenTarget, ignoreCase = true) }
        if (exact != null) return out

        val closest = installedApps
            .map { it to editDistance(spokenTarget.lowercase(Locale.US), it.lowercase(Locale.US)) }
            .filter { (candidate, dist) -> dist <= 2 && candidate.length >= 4 }
            .minByOrNull { it.second }
            ?.first
            ?: return out

        return out.replaceFirst(spokenTarget, closest, ignoreCase = true)
    }

    private fun detectLanguageTag(text: String, baselineTag: String): String {
        val lower = text.lowercase(Locale.US)
        val hasTanglishToken = TAMIL_ACTION_GLOSSARY.any { (tok, _) ->
            lower.contains(tok)
        } || Regex("""\b(?:pannu|pannungo|vendaam|vendam|pathi|illa|sollu|pesadha|niruthu)\b""").containsMatchIn(lower)
        val hasTamilScript = text.any { it.code in 0x0B80..0x0BFF }
        return when {
            hasTamilScript && text.any { it in 'a'..'z' || it in 'A'..'Z' } -> "ta-en"
            hasTamilScript -> "ta"
            hasTanglishToken -> "ta-en"
            else -> baselineTag.ifBlank { "en" }
        }
    }

    private fun editDistance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val cur = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = cur
            }
        }
        return dp[b.length]
    }
}
