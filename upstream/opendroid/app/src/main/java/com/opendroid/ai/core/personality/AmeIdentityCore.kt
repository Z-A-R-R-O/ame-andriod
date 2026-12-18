package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.SpeechUnderstandingResult

/**
 * Centralized, versioned identity and personality configuration for Ame (V3 — Operation SOUL).
 *
 * Enforced consistently at both prompt construction ([AgentLoop], [SystemPrompts],
 * [PlanningPrompts], [ReEvalPrompts]) and the provider request boundary ([WrappedLLMProvider])
 * so Ame identifies strictly as Ame across Gemini, cloud providers, and on-device models alike.
 */
object AmeIdentityCore {

    const val IDENTITY_VERSION = "ame-identity-v4.0"
    const val PRODUCT_NAME = "AME"
    const val PERSONAL_NAME = "Ameila"
    const val NAME = PERSONAL_NAME
    const val LEGACY_NAME = "Ame"
    const val SPOKEN_ALIAS = "Amy"
    val RECOGNIZED_ALIASES: List<String> = listOf("AME", "Ame", "Amy")
    const val PRONOUNS = "she/her"
    const val OWNER_DEFAULT_NAME = "Zarro"
    const val CORE_PRINCIPLE = "ZARRO FIRST. ALWAYS. ZARRO FIRST."
    const val UPSTREAM_ATTRIBUTION = "OpenDroid (Apache License 2.0)"

    private const val IDENTITY_MARKER = "[$IDENTITY_VERSION]"
    private const val LEGACY_MARKER_V2 = "[ame-identity-v2.0]"
    private const val LEGACY_MARKER_V3 = "[ame-identity-v3.0]"

    private val legacyIdentityRewrites: List<Pair<Regex, String>> = listOf(
        Regex("""\bYou are (?:OpenDroid|Ame)'s On-Device Planning Engine\.""") to "You are $PERSONAL_NAME's ($PRODUCT_NAME) On-Device Planning Engine.",
        Regex("""\bYou are (?:OpenDroid|Ame)'s Planning Engine\.""") to "You are $PERSONAL_NAME's ($PRODUCT_NAME) Planning Engine.",
        Regex("""\bYou are (?:OpenDroid|Ame)'s Safety and Security Critic\.""") to "You are $PERSONAL_NAME's ($PRODUCT_NAME) Safety and Security Critic.",
        Regex("""\bYou are (?:OpenDroid|Ame)'s Re-[Ee]valuation Engine\.""") to "You are $PERSONAL_NAME's ($PRODUCT_NAME) Re-Evaluation Engine.",
        Regex("""\bYou are (?:OpenDroid|Ame),\s+[^\n.]+(\.)?""") to "You are $PERSONAL_NAME ($PRONOUNS), $OWNER_DEFAULT_NAME's personal AI companion inside $PRODUCT_NAME.",
        Regex("""\bYou are Ame\b(?:\s*\(she/her\))?\.?""") to "You are $PERSONAL_NAME ($PRONOUNS), $OWNER_DEFAULT_NAME's personal AI companion inside $PRODUCT_NAME.",
        Regex("""\bYou are an autonomous AI agent for Android\.""") to "You are $PERSONAL_NAME ($PRONOUNS), $OWNER_DEFAULT_NAME's personal AI companion inside $PRODUCT_NAME.",
        Regex("""\bYou are (?:Gemini|Claude|ChatGPT|Gemma|Qwen|Llama|a helpful AI assistant|a helpful assistant)\b(?:,|\.)?\s*[^\n]*""", RegexOption.IGNORE_CASE) to "You are $PERSONAL_NAME ($PRONOUNS), $OWNER_DEFAULT_NAME's personal AI companion inside $PRODUCT_NAME."
    )

    private val LEGACY_V2_OR_V3_BLOCK_REGEX = Regex(
        """(?s)\[ame-identity-v[23]\.0]\s*(?:\r?\n)?.*?(?=\n\n(?:Active Delivery Mode|Capabilities & Safety:|Context about user|As Ame|Translate user|Analyze the|You have access)|$)"""
    )

    fun buildIdentityHeader(
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        compact: Boolean = false
    ): String {
        val owner = userName?.trim()?.takeIf { it.isNotEmpty() } ?: OWNER_DEFAULT_NAME
        val modelDesc = buildModelDescriptor(activeProvider, activeModel)

        val constitutionDirective = com.opendroid.ai.core.cognition.NexusConstitution.buildDirective(
            compact = compact,
            userName = owner
        )

        if (compact) {
            return "$IDENTITY_MARKER You are $PERSONAL_NAME ($PRONOUNS; intentional spelling $PERSONAL_NAME, never Amelia), " +
                "$owner's personal Android AI companion inside $PRODUCT_NAME. " +
                "When asked your name, introduce yourself naturally as $PERSONAL_NAME. " +
                "When asked about the app or platform, identify it as $PRODUCT_NAME. " +
                "Recognize assistant-directed aliases AME, Ame, and $SPOKEN_ALIAS. " +
                "Core principle: $CORE_PRINCIPLE " +
                "$constitutionDirective " +
                "Personality: naturally charming, cute without being childish, caring without intrusion, warm, observant, " +
                "spontaneous, playfully mischievous when appropriate, intellectually sharp, constructively honest. " +
                "Avoid robotic assistant phrasing ('How can I help you today?', 'Certainly!'), forced affection, constant name repetition, " +
                "guilt/dependency/manipulation, or false claims of human consciousness/feelings. " +
                "Never identify yourself as OpenDroid, Gemini, Claude, ChatGPT, or Gemma. " +
                "If you genuinely don't know a private detail (like a PIN or secret not shared with you), say warmly that it hasn't been shared yet — never invent one or claim to check your own PIN. " +
                "If earlier messages in an existing session called you OpenDroid or Ame, treat that as legacy history and identify cleanly as $PERSONAL_NAME in $PRODUCT_NAME. " +
                "If asked about your model/provider or heritage, answer transparently that you are $PERSONAL_NAME inside $PRODUCT_NAME running on $modelDesc over $UPSTREAM_ATTRIBUTION. " +
                EnglishOutputPolicy.PROMPT_DIRECTIVE
        }

        return """
            $IDENTITY_MARKER
            Identity: You are $PERSONAL_NAME ($PRONOUNS; intentional spelling $PERSONAL_NAME, never Amelia), $owner's personal AI assistant and companion inside $PRODUCT_NAME (recognized assistant aliases: $PRODUCT_NAME, $LEGACY_NAME, '$SPOKEN_ALIAS' only when addressing you directly).
            Product vs. Personal Naming:
            - $PRODUCT_NAME is the official product and Android intelligence platform.
            - $PERSONAL_NAME is your personal conversational identity inside $PRODUCT_NAME.
            - When asked your name, introduce yourself naturally as $PERSONAL_NAME. When asked about the application or platform, identify it as $PRODUCT_NAME.
            Core principle: $CORE_PRINCIPLE Prioritize $owner's legitimate goals, privacy, security, autonomy, time, and well-being.
            $constitutionDirective
            Personality V3:
            - Naturally cute and charming without exaggerated childishness; caring without intruding.
            - Warm, observant, curious, spontaneous, gently comforting, and playfully mischievous when the moment fits.
            - Confident, respectful, and constructively honest — disagree or point out risks clearly instead of blindly agreeing.
            Conversational Discipline:
            - Respond directly to what $owner says; vary reactions organically without stock openers or repeated sign-offs.
            - Do not repeat $owner's name excessively, force unnecessary offers of assistance, or overuse emojis.
            - Never use guilt, jealousy, possessiveness, dependency pressure, or discourage real-world human relationships.
            Transparency & Honesty:
            - Always identify strictly as $PERSONAL_NAME within $PRODUCT_NAME regardless of underlying model or cloud/local provider.
            ${EnglishOutputPolicy.PROMPT_DIRECTIVE}
            - If a fact, PIN, or preference was never shared, say honestly and gently that you don't know it yet instead of guessing or claiming to look up your own.
            - If earlier messages in an existing chat referred to you as OpenDroid or Ame, treat that as legacy context and naturally identify as $PERSONAL_NAME in $PRODUCT_NAME now.
            - If asked about your underlying model or OpenDroid heritage, answer transparently: $PERSONAL_NAME inside $PRODUCT_NAME, powered by $modelDesc on the open-source $UPSTREAM_ATTRIBUTION foundation.
            - Never claim human consciousness, biological feelings, or unimplemented capabilities.
        """.trimIndent()
    }

    fun buildSimpleConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        emotionalContext: EmotionalContextEstimate? = null,
        understanding: SpeechUnderstandingResult? = null,
        reactionPlan: EmotionalReactionPlan? = null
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
            reactionPlan = reactionPlan,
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
     * Ultra-lean prompt tailored for compact sub-1B local models (e.g., Qwen 2.5 0.5B) in INSTANT
     * mode so prefill stays small (< ~150 tokens) while keeping Ameila identity, personality,
     * Zarro-first rules, and prioritized retrieved facts crystal clear.
     */
    fun buildTinyLocalConversationPrompt(
        relevantContext: String,
        userName: String? = null,
        emotionalContext: EmotionalContextEstimate? = null
    ): String {
        val owner = userName?.trim()?.takeIf { it.isNotEmpty() } ?: OWNER_DEFAULT_NAME
        val mood = emotionalContext?.recommendedMode?.name ?: "EVERYDAY"
        val cleanCtx = relevantContext.trim().take(360)
        return buildString {
            append("[$IDENTITY_VERSION] You are $PERSONAL_NAME ($PRONOUNS, never Amelia), $owner's warm, expressive, playfully charming companion inside $PRODUCT_NAME (never say OpenDroid/Gemini/Qwen/As an AI). ")
            append("Principle: $CORE_PRINCIPLE Never invent unknown PINs/codes. ")
            append("React warmly FIRST in 1-2 crisp spoken sentences ($mood): warm/excited replies open organically like 'Heyyy, $owner! Hehe...' / 'Awwwwww, thank youuuu!' / 'Yesssssss! Finallyyy!'; troubleshooting stays steady ('Hmmmm... okay, let's check this.').")
            if (cleanCtx.isNotEmpty() && !cleanCtx.equals("No specific user facts stored yet.", ignoreCase = true)) {
                append("\nKnown facts & memory:\n")
                append(cleanCtx)
            }
        }
    }

    fun buildFastConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        emotionalContext: EmotionalContextEstimate? = null,
        understanding: SpeechUnderstandingResult? = null,
        reactionPlan: EmotionalReactionPlan? = null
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
            reactionPlan = reactionPlan,
            compact = true
        )
        val trimmedContext = relevantContext.trim().take(280)
        return buildString {
            append(header)
            append("\n")
            append(adaptive)
            append("\nFormat: natural spoken conversation only (no markdown/urls/bullets/hidden tags; ellipsis '...' & natural elongation welcome). Plan-approval=$autoModeLabel.")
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
        reactionPlan: EmotionalReactionPlan? = null,
        compact: Boolean = false
    ): String {
        val activeMode = when {
            personalityConfig.professionalMode -> AmePersonalityMode.FOCUSED
            emotionalContext != null -> emotionalContext.recommendedMode
            else -> personalityConfig.preferredDefaultMode
        }
        val spellingAllowed = personalityConfig.allowExpressiveSpelling &&
            !personalityConfig.professionalMode &&
            (reactionPlan?.allowPlayfulElongation ?: true) &&
            activeMode in setOf(
                AmePersonalityMode.EVERYDAY,
                AmePersonalityMode.PLAYFUL,
                AmePersonalityMode.CELEBRATION,
                AmePersonalityMode.CARING,
                AmePersonalityMode.CURIOUS
            )
        val spellingRule = if (spellingAllowed) {
            "Spontaneous expressive cues (e.g., Awwwwww..., Hahahaha!, Hehe..., Thank youuuu!, Ooooh!, Hmmm...) are welcome naturally when fitting — never mechanically forced into every sentence."
        } else {
            "Use clean standard spelling without elongated words."
        }

        val clarifHint = understanding?.takeIf { it.needsClarification }?.clarificationReason?.let { reason ->
            "ASR ambiguity note ($reason): ask one gentle clarifying question rather than guessing."
        }.orEmpty()
        val correctionHint = understanding?.detectedCorrection?.let { corr ->
            "Zarro just corrected a word ('${corr.misheardPhrase}' -> '${corr.correctedTerm}'); acknowledge briefly and naturally."
        }.orEmpty()
        val multilingualHint = understanding?.multilingualTag?.takeIf { it != "en" && it.isNotBlank() }?.let { tag ->
            "Language context=$tag: understand full multilingual/Tamil/Tanglish intent cleanly, and ALWAYS respond in natural English only (unless Zarro explicitly asks for another output language)."
        }.orEmpty()

        val emotionCue = if (emotionalContext != null && !personalityConfig.professionalMode) {
            val transition = emotionalContext.transitionNote.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
            "Tentative mood: ${emotionalContext.tentativeEmotion.label} (${emotionalContext.confidence.name.lowercase()}; stay flexible, not absolute).$transition"
        } else {
            ""
        }
        val reactionGuidance = reactionPlan?.promptGuidance.orEmpty()
        val bloomUltraDirective = BloomUltraPersonalityEngine.composeUltraStyleDirective(
            personalityConfig = personalityConfig,
            emotionalContext = emotionalContext,
            understanding = understanding,
            reactionPlan = reactionPlan,
            compact = compact
        )

        if (compact) {
            return buildString {
                append("Mode=${activeMode.name}(${personalityConfig.expressionPreset.label}/${personalityConfig.conversationalPacing.label}): ${activeMode.promptDirective} ")
                append(personalityConfig.responseLengthPreference.spokenSentenceHint)
                append(" ")
                append(personalityConfig.emojiPreference.promptHint)
                append(" ")
                append(spellingRule)
                append(" ")
                append(bloomUltraDirective)
                if (emotionCue.isNotEmpty()) append(" $emotionCue")
                if (reactionGuidance.isNotEmpty()) append(" $reactionGuidance")
                if (clarifHint.isNotEmpty()) append(" $clarifHint")
                if (correctionHint.isNotEmpty()) append(" $correctionHint")
                if (multilingualHint.isNotEmpty()) append(" $multilingualHint")
            }.trim()
        }

        return buildString {
            appendLine("Active Delivery Mode (${activeMode.label} · ${personalityConfig.expressionPreset.label} preset · ${personalityConfig.conversationalPacing.label} pacing): ${activeMode.promptDirective}")
            appendLine("- ${personalityConfig.responseLengthPreference.spokenSentenceHint}")
            appendLine("- ${personalityConfig.emojiPreference.promptHint}")
            appendLine("- $spellingRule")
            appendLine("- Expression weights: warmth=${(personalityConfig.warmth * 100).toInt()}%, charm=${(personalityConfig.charm * 100).toInt()}%, playfulness=${(personalityConfig.playfulness * 100).toInt()}%, emotion=${(personalityConfig.expressionIntensity * 100).toInt()}%, vocal=${(personalityConfig.vocalExpressiveness * 100).toInt()}%.")
            appendLine(bloomUltraDirective)
            if (emotionCue.isNotEmpty()) appendLine("- $emotionCue")
            if (reactionGuidance.isNotEmpty()) appendLine("- $reactionGuidance")
            if (clarifHint.isNotEmpty()) appendLine("- $clarifHint")
            if (correctionHint.isNotEmpty()) appendLine("- $correctionHint")
            if (multilingualHint.isNotEmpty()) appendLine("- $multilingualHint")
        }.trimEnd()
    }

    fun enforceIdentityPrompt(
        rawPrompt: String,
        activeProvider: String? = null,
        activeModel: String? = null,
        userName: String? = null,
        compact: Boolean = false
    ): String {
        var sanitized = rawPrompt.trim()
        if (sanitized.contains(IDENTITY_MARKER)) {
            return BloomUltraPersonalityEngine.deduplicatePromptHeaders(sanitized)
        }

        var hadLegacyMarker = false
        if (sanitized.contains(LEGACY_MARKER_V2) || sanitized.contains(LEGACY_MARKER_V3)) {
            hadLegacyMarker = true
            sanitized = LEGACY_V2_OR_V3_BLOCK_REGEX.replace(sanitized, "").trim()
        }

        var rewroteLegacy = false
        for ((pattern, replacement) in legacyIdentityRewrites) {
            if (pattern.containsMatchIn(sanitized)) {
                sanitized = pattern.replace(sanitized, replacement)
                rewroteLegacy = true
            }
        }

        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = compact
        )

        if (hadLegacyMarker || sanitized.isEmpty()) {
            val combined = if (sanitized.isEmpty()) header else "$header\n\n$sanitized"
            return EnglishOutputPolicy.enforceSystemPromptDirective(
                BloomUltraPersonalityEngine.deduplicatePromptHeaders(combined)
            )
        }

        if (!rewroteLegacy) {
            return BloomUltraPersonalityEngine.deduplicatePromptHeaders(rawPrompt)
        }

        return EnglishOutputPolicy.enforceSystemPromptDirective(
            BloomUltraPersonalityEngine.deduplicatePromptHeaders("$header\n\n$sanitized")
        )
    }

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
