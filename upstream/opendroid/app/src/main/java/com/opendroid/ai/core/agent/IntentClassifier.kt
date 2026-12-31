package com.opendroid.ai.core.agent

import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.data.models.ChatMessage
import java.util.UUID
import java.util.regex.Pattern
import javax.inject.Inject
import javax.inject.Singleton

enum class QueryComplexity {
    SIMPLE, MEDIUM, COMPLEX
}

@Singleton
class IntentClassifier @Inject constructor(
    private val llmProviderFactory: dagger.Lazy<LLMProviderFactory>
) {
    suspend fun requiresAction(query: String): Boolean =
        classifyRouteRequiresAction(query, com.opendroid.ai.data.models.AiResponseProfile.ADAPTIVE)

    /**
     * Fast zero-round-trip intent router for Operation FLASH:
     * - Forced device actions resolve immediately without an LLM round-trip.
     * - Queries with no word-boundary action keywords go directly to streaming conversation (0 ms overhead).
     * - In [AiResponseProfile.INSTANT], obvious conversational questions with words like "get"/"make"/"show"
     *   also bypass extra classification round-trips so TTFT starts on the primary streaming request.
     */
    suspend fun classifyRouteRequiresAction(
        query: String,
        profile: com.opendroid.ai.data.models.AiResponseProfile
    ): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()

        // Conversational memory statements ("Remember my workspace code is LAB-7",
        // "Please remember I prefer oat milk") are personal memory updates handled
        // cleanly by conversational MNEMOSYNE ingestion, NOT device UI action plans.
        if (isConversationalMemoryStatement(lower) &&
            !AliasResolver.isReadAndRememberRequest(lower) &&
            classifyComplexity(trimmed) == QueryComplexity.SIMPLE
        ) {
            return false
        }

        // Negated single-command utterances and dictation/quoted prefixes must never
        // force the device action route.
        if (isDictationOrQuotedUtterance(lower) || isNegatedCommand(lower)) {
            return false
        }

        val forcedActionPatterns = listOf(
            "weather", "search", "search for", "google", "look up", "find",
            "call", "dial", "ring",
            "sms", "whatsapp", "send",
            "open", "launch",
            "navigate", "directions", "take me to",
            "play", "music", "youtube",
            "set alarm", "set timer", "set reminder",
            "screenshot", "flashlight", "torch", "flash",
            "wifi", "bluetooth", "brightness", "volume", "dnd", "hotspot",
            "news", "translate", "convert", "calculate",
            "book uber", "book ola",
            "read screen", "remember this", "save this", "save to notes", "read notes", "my notes",
            "what did i save", "what did i remember",
            "social media", "social performance", "create post", "draft post",
            "social report", "create campaign", "social inbox"
        )
        val isForcedAction = forcedActionPatterns.any { ACTION_WORD_BOUNDARY_CACHE[it]?.containsMatchIn(lower) ?: lower.contains(it) }
        if (isForcedAction) return true

        val hasActionKeyword = ACTION_WORD_REGEX.containsMatchIn(lower)
        if (!hasActionKeyword) return false

        val clearlyConversationalQuestion = CONVERSATIONAL_STARTERS.containsMatchIn(lower)
        if (clearlyConversationalQuestion) return false

        if (profile == com.opendroid.ai.data.models.AiResponseProfile.INSTANT) {
            return IMPERATIVE_ACTION_START.containsMatchIn(lower)
        }

        return try {
            val provider = llmProviderFactory.get().getActiveProvider()
            val prompt = """
                Classify the user's intent: "$trimmed".
                Does this request require executing one or more device/app actions (e.g. opening an app, toggling a setting like flashlight/wifi/bluetooth, setting volume/brightness, sending a message/email, making a call, setting an alarm/timer/reminder, playing music, booking a ride, checking weather/news, paying via UPI, etc.)?
                Return strictly "ACTION" if it requires executing an action, or "CONVERSATIONAL" if it is a general chat, question, or statement that can be answered directly with a conversational text response.
            """.trimIndent()

            val response = provider.complete(
                LLMRequest(
                    systemPrompt = "You are an intent classification routing helper.",
                    messages = listOf(
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            text = prompt,
                            sender = ChatMessage.Sender.USER
                        )
                    ),
                    temperature = 0.0f,
                    maxTokens = 5,
                    responseFormat = ResponseFormat.TEXT,
                    thinkingBudget = 0
                )
            )
            val responseText = response.content.uppercase()
            when {
                responseText.contains("ACTION") -> true
                responseText.contains("CONVERSATIONAL") -> false
                else -> hasActionKeyword
            }
        } catch (_: Exception) {
            hasActionKeyword
        }
    }

    fun classifyComplexity(query: String): QueryComplexity {
        val lowercaseQuery = query.lowercase()

        val compoundIndicators = listOf(
            " and then ", " then ", " after that ", " after ",
            " also ", " plus ", "and send", "and message",
            "and call", "and tell", "and notify", "and text",
            "and book", "and set", "and create", "and open",
            "then send", "then call", "then message",
            "then open", "then set", "then play",
            "and also ", "followed by", "afterwards"
        )
        val compoundCount = compoundIndicators.count { lowercaseQuery.contains(it) }

        // A conditional ("if it rains, text my wife …") needs a step that checks the
        // condition before the action, so it never gets the 1-step SIMPLE cap or a
        // single-action shortcut. Checked before every SIMPLE fast-path below.
        // MEDIUM is a floor: several actions behind the condition still score COMPLEX.
        if (hasConditionalMarker(lowercaseQuery)) {
            if (compoundCount >= 2) return QueryComplexity.COMPLEX
            return maxOf(QueryComplexity.MEDIUM, scoreComplexity(query, lowercaseQuery))
        }

        // ── Fast-path: "open youtube and search X" / "youtube search X" /
        //    "search X on youtube" style phrasings. These LOOK compound (an "and"
        //    with an action verb on both sides, e.g. "open" + "search") and would
        //    otherwise fall through to the LLM planner, which has no way to wait for
        //    YouTube to cold-start or submit a typed search. AliasResolver resolves
        //    the exact same phrasing straight to the working single-shot PLAY_YOUTUBE
        //    action, so this must be checked BEFORE the compound-indicator check below.
        if (AliasResolver.extractYoutubeQuery(lowercaseQuery) != null) {
            return QueryComplexity.SIMPLE
        }

        // ── Fast-path: Recall memory queries
        if (AliasResolver.isRecallMemoryRequest(lowercaseQuery)) {
            return QueryComplexity.SIMPLE
        }

        // Check for compound indicators FIRST — these always indicate multi-step tasks
        val isCompound = compoundCount > 0

        // Additionally check for " and " with action verbs on both sides
        val andWithActions = hasActionsAroundAnd(lowercaseQuery)

        if (isCompound || andWithActions) {
            // Compound tasks are ALWAYS at least MEDIUM
            // Check if it's complex (3+ actions)
            return if (compoundCount >= 2) QueryComplexity.COMPLEX else QueryComplexity.MEDIUM
        }

        // ── Fast-path: Read & Remember screen. Checked after the compound check so
        //    "remember this and then text mom" keeps its second half.
        if (AliasResolver.isReadAndRememberRequest(lowercaseQuery)) {
            return QueryComplexity.SIMPLE
        }

        // ── Fast-path: known single-intent patterns that happen to contain
        //    multiple action keywords (e.g. "set" + "brightness").
        //    These must be classified as SIMPLE so the AliasResolver handles them.
        //    Only checked AFTER confirming there are no compound indicators.
        val singleIntentPatterns = listOf(
            "set brightness", "set volume", "set alarm", "set timer", "set reminder",
            "turn on flashlight", "turn off flashlight", "turn on wifi", "turn off wifi",
            "turn on bluetooth", "turn off bluetooth", "turn on hotspot", "turn off hotspot",
            "turn on dnd", "turn off dnd", "turn on torch", "turn off torch",
            "take screenshot", "take a screenshot", "take ss",
            "enable wifi", "disable wifi", "enable bluetooth", "disable bluetooth",
            "enable hotspot", "disable hotspot", "enable dnd", "disable dnd",
            "toggle flashlight", "toggle wifi", "toggle bluetooth", "toggle hotspot", "toggle dnd",
            "open settings", "open camera", "lock screen", "lock phone",
            "play music", "pause music", "resume music", "next song", "previous song",
            "mute phone", "unmute phone", "set wallpaper"
        )
        if (singleIntentPatterns.any { lowercaseQuery.startsWith(it) || lowercaseQuery == it }) {
            return QueryComplexity.SIMPLE
        }

        // ONLY then check for complexity scoring using original logic
        return scoreComplexity(query, lowercaseQuery)
    }

    private fun scoreComplexity(query: String, lowercaseQuery: String): QueryComplexity {
        val actionTriggers = listOf(
            "open", "launch", "start", "turn", "toggle", "enable", "disable", "set", "lock", "restart",
            "take", "record", "send", "make", "play", "pause", "resume", "next", "prev", "order", "search",
            "pay", "check", "split", "run", "create", "schedule", "list", "read", "write", "delete", "click",
            "type", "scroll", "get", "show", "whatsapp", "call", "sms", "email", "alarm", "timer", "reminder",
            "note", "notes", "calendar", "weather", "news", "flashlight", "flash", "wifi", "bluetooth",
            "brightness", "volume", "screenshot", "dnd", "mute", "unmute"
        )
        
        val sequenceConjunctions = listOf(
            "and then", "then", "after that", "next", "also", "followed by", "afterwards", "later"
        )
        
        // Check for multiple commands separated by punctuation
        val commandSeparators = Pattern.compile("[,.;]")
        val matcher = commandSeparators.matcher(query)
        var separatorCount = 0
        while (matcher.find()) {
            separatorCount++
        }

        val triggerCount = actionTriggers.count { lowercaseQuery.contains(it) }
        val conjunctionCount = sequenceConjunctions.count { lowercaseQuery.contains(it) }
        
        val totalComplexityScore = triggerCount + conjunctionCount + (separatorCount * 0.5)

        return when {
            totalComplexityScore >= 4.0 || lowercaseQuery.contains("loop") || lowercaseQuery.contains("repeat") -> QueryComplexity.COMPLEX
            totalComplexityScore >= 2.0 -> QueryComplexity.MEDIUM
            else -> QueryComplexity.SIMPLE
        }
    }

    private fun hasActionsAroundAnd(query: String): Boolean {
        // Detect patterns like "open X and send Y" where "and" connects two action verbs
        val actionVerbs = listOf(
            "open", "send", "call", "message", "set", "play", "book",
            "create", "make", "turn", "toggle", "take", "record",
            "search", "order", "pay", "check", "read", "write"
        )
        val andIndex = query.indexOf(" and ")
        if (andIndex == -1) return false

        val before = query.substring(0, andIndex)
        val after = query.substring(andIndex + 5)

        val hasActionBefore = actionVerbs.any { before.contains(it) }
        val hasActionAfter = actionVerbs.any { after.contains(it) }

        return hasActionBefore && hasActionAfter
    }

    companion object {
        private val CONDITIONAL_MARKER = Regex("""\b(if|unless|in case|when)\b""")
        private val WHEN_QUESTION = Regex("""^\s*when\s+(is|are|was|were|do|does|did|will|should|can)\b""")
        private val ACTION_WORDS = listOf(
            "open", "launch", "start", "turn", "toggle", "enable", "disable", "set", "lock", "restart",
            "take", "record", "send", "make", "play", "pause", "resume", "next", "prev", "order", "search",
            "pay", "check", "split", "run", "create", "schedule", "list", "read", "write", "delete", "click",
            "type", "scroll", "get", "show", "whatsapp", "call", "sms", "email", "alarm", "timer", "reminder",
            "note", "notes", "calendar", "weather", "news", "flashlight", "flash", "wifi", "bluetooth",
            "brightness", "volume", "screenshot", "dnd", "mute", "unmute", "save", "extract",
            "post", "tweet", "social", "campaign"
        )
        private val ACTION_WORD_REGEX = Regex("""\b(${ACTION_WORDS.joinToString("|")})\b""")
        private val CONVERSATIONAL_STARTERS = Regex(
            """^\s*(what|why|who|where|when|how|explain|tell me|can you explain|do you|are you|hi|hello|hey|good morning|good afternoon|good evening|thanks|thank you|give a)\b"""
        )
        private val IMPERATIVE_ACTION_START = Regex(
            """^\s*(please\s+)?(${ACTION_WORDS.joinToString("|")})\b"""
        )
        private val ACTION_WORD_BOUNDARY_CACHE: Map<String, Regex> = listOf(
            "weather", "search", "search for", "google", "look up", "find",
            "call", "dial", "ring",
            "sms", "whatsapp", "send",
            "open", "launch",
            "navigate", "directions", "take me to",
            "play", "music", "youtube",
            "set alarm", "set timer", "set reminder",
            "screenshot", "flashlight", "torch", "flash",
            "wifi", "bluetooth", "brightness", "volume", "dnd", "hotspot",
            "news", "translate", "convert", "calculate",
            "book uber", "book ola",
            "read screen", "remember this", "save this", "save to notes", "read notes", "my notes",
            "what did i save", "what did i remember",
            "social media", "social performance", "create post", "draft post",
            "social report", "create campaign", "social inbox"
        ).associateWith { pattern -> Regex("""\b${Regex.escape(pattern)}\b""") }

        /**
         * "If it rains, text my wife …" / "… unless I'm busy": the request's action
         * depends on a condition something has to check first. A leading "when is …"
         * question asks for information and is not a condition.
         */
        fun hasConditionalMarker(query: String): Boolean {
            val lowercaseQuery = query.lowercase()
            val markers = CONDITIONAL_MARKER.findAll(lowercaseQuery).map { it.value }.toList()
            if (markers.isEmpty()) return false
            return markers.any { it != "when" } || !WHEN_QUESTION.containsMatchIn(lowercaseQuery)
        }

        /**
         * Returns true for personal memory-storage conversational statements such as
         * "Remember my workspace code is LAB-7" or "Please remember that I take black coffee",
         * while excluding device screen-capture commands ("remember this screen") and questions
         * ("what did I remember?").
         */
        fun isConversationalMemoryStatement(lowercaseQuery: String): Boolean {
            val q = lowercaseQuery.trim()
            if (q.endsWith("?")) return false
            if (q.contains("screen") || q.contains("to my notes") || q.contains("to notes")) return false
            return CONVERSATIONAL_MEMORY_REGEX.containsMatchIn(q)
        }

        private val CONVERSATIONAL_MEMORY_REGEX = Regex(
            """^\s*(?:(?:hey|hi|ameila|ame|amy)[,\s]+)*(?:please\s+)?remember\s+(?:that\s+|my\s+|i\s+|we\s+|our\s+|this\s*:\s*|[a-z0-9_'"]+\s+(?:is|are|was|will)\b)"""
        )

        private val NEGATED_LEADING_COMMAND_REGEX = Regex(
            """^\s*(?:(?:no|nope|nah|wait|actually|please|hey|hi|ameila|ame|amy)[,.\s]+)*(?:don['’]?t|do\s+not|dont|never|cancel(?:\s+opening|\s+launching|\s+sending|\s+calling)?|stop(?:\s+opening|\s+launching|\s+sending|\s+calling)?|i\s+didn['’]?t\s+(?:say|mean(?:\s+to)?))\b"""
        )

        private val NEGATED_TANGLISH_SUFFIX_REGEX = Regex(
            """\b(?:panna\s+vendaa?m|pannaa?dha|vendaa?m|vendam)[.!?]*$"""
        )

        private val DICTATION_OR_QUOTE_PREFIX_REGEX = Regex(
            """^\s*(?:dictate|quote|transcribe|note\s*:|text\s*:|say\s*:)\b"""
        )

        /**
         * Returns true when the utterance is a negated single command (e.g. "don't open WhatsApp",
         * "never call Rahul", "WhatsApp open panna vendam") so it does not force device execution.
         */
        fun isNegatedCommand(lowercaseQuery: String): Boolean {
            val q = lowercaseQuery.trim()
            if (q.isEmpty()) return false
            val hasLeadingNegation = NEGATED_LEADING_COMMAND_REGEX.containsMatchIn(q)
            val hasTrailingTanglishNegation = NEGATED_TANGLISH_SUFFIX_REGEX.containsMatchIn(q)
            if (!hasLeadingNegation && !hasTrailingTanglishNegation) return false
            // Preserve compound instructions that contain a later non-negated action clause.
            if (q.contains(" and then ") || q.contains(" then ")) return false
            return true
        }

        /**
         * Returns true for explicit dictation or quoted utterances that may embed action keywords.
         */
        fun isDictationOrQuotedUtterance(lowercaseQuery: String): Boolean {
            val q = lowercaseQuery.trim()
            if (q.isEmpty()) return false
            return DICTATION_OR_QUOTE_PREFIX_REGEX.containsMatchIn(q) ||
                (q.startsWith("\"") && q.endsWith("\"")) ||
                (q.startsWith("“") && q.endsWith("”"))
        }
    }
}
