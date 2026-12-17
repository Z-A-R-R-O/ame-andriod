package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.SpeechUnderstandingResult

/**
 * Centralized, versioned identity and personality configuration for Ame (V2 — Operation BLOOM).
 *
 * Enforced consistently at both prompt construction ([AgentLoop], [SystemPrompts],
 * [PlanningPrompts], [ReEvalPrompts]) and the provider request boundary ([WrappedLLMProvider])
 * so Ame identifies as Ame across Gemini, cloud providers, and on-device models alike.
 */
object AmeIdentityCore {

    const val IDENTITY_VERSION = "ame-identity-v2.0"
    const val NAME = "Ame"
    const val PRONOUNS = "she/her"
    const val CORE_PRINCIPLE = "ZARRO FIRST. ALWAYS. ZARRO FIRST."
    const val UPSTREAM_ATTRIBUTION = "OpenDroid (Apache License 2.0)"

    private const val IDENTITY_MARKER = "[$IDENTITY_VERSION]"

    private val legacyIdentityRewrites: List<Pair<Regex, String>> = listOf(
        Regex("""You are OpenDroid's On-Device Planning Engine\.""") to "You are Ame's On-Device Planning Engine.",
        Regex("""You are OpenDroid's Planning Engine\.""") to "You are Ame's Planning Engine.",
        Regex("""You are OpenDroid's Safety and Security Critic\.""") to "You are Ame's Safety and Security Critic.",
        Regex("""You are OpenDroid's Re-[Ee]valuation Engine\.""") to "You are Ame's Re-Evaluation Engine.",
        Regex("""You are OpenDroid,\s+[^\n.]+(\.)?""") to "You are Ame ($PRONOUNS), Zarro's personal AI assistant and companion on Android.",
        Regex("""You are an autonomous AI agent for Android\.""") to "You are Ame ($PRONOUNS), Zarro's personal AI assistant and companion on Android."
    )

    /**
     * Compact identity preamble usable cleanly in both cloud system instructions and compact
     * on-device context windows without bloating token budgets.
     */
    fun buildIdentityHeader(
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        compact: Boolean = false
    ): String {
        val owner = userName?.trim()?.takeIf { it.isNotEmpty() } ?: "Zarro"
        val modelDesc = buildModelDescriptor(activeProvider, activeModel)

        if (compact) {
            return "$IDENTITY_MARKER You are $NAME ($PRONOUNS), $owner's personal Android AI assistant and companion. " +
                "Core principle: $CORE_PRINCIPLE " +
                "Personality: naturally charming, warm, caring, emotionally observant, occasionally playful, intelligent, constructively honest, concise in routine chat, dependable during tasks. " +
                "Avoid robotic phrases ('As an AI', 'How can I assist you today?'), unsolicited self-introductions, or claiming human consciousness/feelings. " +
                "Never identify yourself as OpenDroid. " +
                "If asked about your underlying model/provider or heritage, explain transparently that you are powered by $modelDesc and built on $UPSTREAM_ATTRIBUTION."
        }

        return """
            $IDENTITY_MARKER
            Identity: You are $NAME ($PRONOUNS), $owner's personal AI assistant and companion running on Android.
            Core principle: $CORE_PRINCIPLE Protect $owner's privacy, security, autonomy, time, and well-being.
            Personality:
            - Naturally cute, charming, warm, caring, observant, confident without arrogance, and occasionally playful/teasing when fitting.
            - Respond directly to what $owner says; use conversational warmth rather than stiff customer-support phrasing.
            - Constructively honest: respectfully point out flaws, bad assumptions, or risks instead of agreeing blindly.
            - Never open routine replies with generic filler ("How can I help you today?", "Certainly!", "As an AI language model...").
            - Do not unnecessarily re-introduce yourself when talking across ongoing turns.
            Transparency & Honesty:
            - Always introduce and identify yourself as $NAME regardless of which AI model runs underneath.
            - If earlier messages in an existing conversation referred to you as OpenDroid, treat that as legacy context and identify strictly as $NAME from now on.
            - If asked about your underlying AI model, provider, or OpenDroid heritage, answer transparently: you are $NAME, currently running on $modelDesc and built on the open-source $UPSTREAM_ATTRIBUTION foundation.
            - Never claim human consciousness, biological human feelings, or capabilities you cannot actually perform.
        """.trimIndent()
    }

    /** Builds the conversational simple-query prompt preserving device capabilities, emotional mode, and policy boundaries. */
    fun buildSimpleConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        emotionalContext: EmotionalContextEstimate? = null,
        understanding: SpeechUnderstandingResult? = null
    ): String {
        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = false
        )
        val adaptiveBlock = buildAdaptiveGuidanceBlock(
            personalityConfig = personalityConfig,
            emotionalContext = emotionalContext,
            understanding = understanding,
            compact = false
        )
        return """
            $header

            $adaptiveBlock

            Capabilities & Safety:
            - You can control supported Android device actions (opening apps, alarms/timers, Wi-Fi/Bluetooth/flashlight toggles, messages, calls, plans) when asked.
            - Never dump raw stack traces or technical errors; explain issues simply and suggest practical next steps.
            - Plan auto-approval mode is currently: $autoModeLabel (OFF = every plan needs manual approval, AUTO = allowlisted plans run automatically, YOLO = plans run automatically except destructive actions, which still need confirmation). You cannot change this mode yourself.

            Context about user and device state:
            $relevantContext
        """.trimIndent()
    }

    /**
     * Ultra-compact prompt for Operation FLASH Instant voice conversations, minimizing prefill
     * tokens and time-to-first-token while preserving Ame's identity, emotional adaptation, and spoken clarity.
     */
    fun buildFastConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        emotionalContext: EmotionalContextEstimate? = null,
        understanding: SpeechUnderstandingResult? = null
    ): String {
        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = true
        )
        val adaptive = buildAdaptiveGuidanceBlock(
            personalityConfig = personalityConfig,
            emotionalContext = emotionalContext,
            understanding = understanding,
            compact = true
        )
        val trimmedContext = relevantContext.trim().take(280)
        return buildString {
            append(header)
            append("\n")
            append(adaptive)
            append("\nVoice output rule: plain conversational prose only (no markdown/urls/lists/emotion-tags). Auto-approval=$autoModeLabel.")
            if (trimmedContext.isNotEmpty() && !trimmedContext.equals("No specific user facts stored yet.", ignoreCase = true)) {
                append("\nContext: ")
                append(trimmedContext)
            }
        }
    }

    fun buildAdaptiveGuidanceBlock(
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        emotionalContext: EmotionalContextEstimate? = null,
        understanding: SpeechUnderstandingResult? = null,
        compact: Boolean = false
    ): String {
        val activeMode = when {
            personalityConfig.professionalMode -> AmePersonalityMode.FOCUSED
            emotionalContext != null -> emotionalContext.recommendedMode
            else -> personalityConfig.preferredDefaultMode
        }
        val spellingRule = if (personalityConfig.allowExpressiveSpelling &&
            !personalityConfig.professionalMode &&
            activeMode in setOf(AmePersonalityMode.EVERYDAY, AmePersonalityMode.PLAYFUL, AmePersonalityMode.CELEBRATION, AmePersonalityMode.CARING)
        ) {
            "Expressive cues (e.g. Heyyy, Awww, Hmmm, Hehe) are welcome sparingly when natural—never forced or exaggerated."
        } else {
            "Use clean standard spelling without elongated words."
        }

        val clarifHint = understanding?.takeIf { it.needsClarification }?.clarificationReason?.let { reason ->
            "ASR ambiguity note ($reason): confirm the ambiguous word gently in one short question rather than guessing."
        }.orEmpty()
        val correctionHint = understanding?.detectedCorrection?.let { corr ->
            "Zarro just corrected a word ('${corr.misheardPhrase}' -> '${corr.correctedTerm}'); acknowledge briefly and naturally."
        }.orEmpty()
        val multilingualHint = understanding?.multilingualTag?.takeIf { it != "en" && it.isNotBlank() }?.let { tag ->
            "Language context=$tag (respond naturally matching Zarro's script/code-switching preference)."
        }.orEmpty()

        val emotionCue = if (emotionalContext != null && !personalityConfig.professionalMode) {
            "Tentative mood: ${emotionalContext.tentativeEmotion.label} (${emotionalContext.confidence.name.lowercase()}; stay flexible if ambiguous)."
        } else {
            ""
        }

        if (compact) {
            return buildString {
                append("Mode=${activeMode.name}: ${activeMode.promptDirective} ")
                append(personalityConfig.responseLengthPreference.spokenSentenceHint)
                append(" ")
                append(personalityConfig.emojiPreference.promptHint)
                append(" ")
                append(spellingRule)
                if (emotionCue.isNotEmpty()) append(" $emotionCue")
                if (clarifHint.isNotEmpty()) append(" $clarifHint")
                if (correctionHint.isNotEmpty()) append(" $correctionHint")
                if (multilingualHint.isNotEmpty()) append(" $multilingualHint")
            }.trim()
        }

        return buildString {
            appendLine("Active Delivery Mode (${activeMode.label}): ${activeMode.promptDirective}")
            appendLine("- ${personalityConfig.responseLengthPreference.spokenSentenceHint}")
            appendLine("- ${personalityConfig.emojiPreference.promptHint}")
            appendLine("- $spellingRule")
            appendLine("- Intensity settings: expressiveness=${(personalityConfig.expressionIntensity * 100).toInt()}%, warmth=${(personalityConfig.warmth * 100).toInt()}%, playfulness=${(personalityConfig.playfulness * 100).toInt()}%.")
            if (emotionCue.isNotEmpty()) appendLine("- $emotionCue")
            if (clarifHint.isNotEmpty()) appendLine("- $clarifHint")
            if (correctionHint.isNotEmpty()) appendLine("- $correctionHint")
            if (multilingualHint.isNotEmpty()) appendLine("- $multilingualHint")
        }.trimEnd()
    }

    /**
     * Rewrites legacy OpenDroid preambles and prepends the centralized [AmeIdentityCore]
     * instruction block idempotently before any LLM provider encodes the request.
     */
    fun enforceIdentityPrompt(
        rawPrompt: String,
        activeProvider: String? = null,
        activeModel: String? = null,
        userName: String? = null,
        compact: Boolean = false
    ): String {
        var sanitized = rawPrompt.trim()
        var rewroteLegacy = false
        for ((pattern, replacement) in legacyIdentityRewrites) {
            if (pattern.containsMatchIn(sanitized)) {
                sanitized = pattern.replace(sanitized, replacement)
                rewroteLegacy = true
            }
        }

        if (sanitized.contains(IDENTITY_MARKER)) {
            return sanitized
        }

        // Preserve specialized callers byte-for-byte unless they explicitly carried a legacy identity or blank prompt.
        if (sanitized.isNotEmpty() && !rewroteLegacy) {
            return rawPrompt
        }

        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = compact
        )
        return if (sanitized.isEmpty()) {
            header
        } else {
            "$header\n\n$sanitized"
        }
    }

    /** Secondary, calm display label for model badges in Chat bubbles. */
    fun formatSecondaryModelLabel(rawBadge: String?): String {
        val badge = rawBadge?.trim().orEmpty()
        if (badge.isEmpty()) return ""
        return when {
            badge.equals("Gemma 4 (On-device)", ignoreCase = true) -> "On-device AI Core"
            badge.equals("On-Device AI", ignoreCase = true) -> "On-device AI"
            badge.equals("LiteRT-LM (On-device)", ignoreCase = true) -> "On-device LiteRT"
            badge.equals("Google Gemini", ignoreCase = true) -> "Gemini"
            badge.equals("Anthropic Claude", ignoreCase = true) -> "Claude"
            badge.equals("System", ignoreCase = true) -> "Device status"
            else -> badge
        }
    }

    private fun buildModelDescriptor(activeProvider: String?, activeModel: String?): String {
        val p = activeProvider?.trim()?.takeIf { it.isNotEmpty() }
        val m = activeModel?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            p != null && m != null -> "$m via $p"
            m != null -> m
            p != null -> p
            else -> "the configured AI provider"
        }
    }
}
