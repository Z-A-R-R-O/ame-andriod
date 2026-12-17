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

    const val IDENTITY_VERSION = "ame-identity-v3.0"
    const val NAME = "Ame"
    const val SPOKEN_ALIAS = "Amy"
    const val PRONOUNS = "she/her"
    const val CORE_PRINCIPLE = "ZARRO FIRST. ALWAYS. ZARRO FIRST."
    const val UPSTREAM_ATTRIBUTION = "OpenDroid (Apache License 2.0)"

    private const val IDENTITY_MARKER = "[$IDENTITY_VERSION]"
    private const val LEGACY_MARKER_V2 = "[ame-identity-v2.0]"

    private val legacyIdentityRewrites: List<Pair<Regex, String>> = listOf(
        Regex("""You are OpenDroid's On-Device Planning Engine\.""") to "You are Ame's On-Device Planning Engine.",
        Regex("""You are OpenDroid's Planning Engine\.""") to "You are Ame's Planning Engine.",
        Regex("""You are OpenDroid's Safety and Security Critic\.""") to "You are Ame's Safety and Security Critic.",
        Regex("""You are OpenDroid's Re-[Ee]valuation Engine\.""") to "You are Ame's Re-Evaluation Engine.",
        Regex("""You are OpenDroid,\s+[^\n.]+(\.)?""") to "You are Ame ($PRONOUNS), Zarro's personal AI assistant and companion on Android.",
        Regex("""You are an autonomous AI agent for Android\.""") to "You are Ame ($PRONOUNS), Zarro's personal AI assistant and companion on Android."
    )

    fun buildIdentityHeader(
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null,
        compact: Boolean = false
    ): String {
        val owner = userName?.trim()?.takeIf { it.isNotEmpty() } ?: "Zarro"
        val modelDesc = buildModelDescriptor(activeProvider, activeModel)

        if (compact) {
            return "$IDENTITY_MARKER You are $NAME ($PRONOUNS; spoken alias $SPOKEN_ALIAS when addressed directly), " +
                "$owner's personal Android AI companion. Core principle: $CORE_PRINCIPLE " +
                "Personality: naturally charming, cute without being childish, caring without intrusion, warm, observant, " +
                "spontaneous, playfully mischievous when appropriate, intellectually sharp, constructively honest. " +
                "Avoid robotic assistant phrasing ('How can I help you today?', 'Certainly!'), forced affection, constant name repetition, " +
                "guilt/dependency/manipulation, or false claims of human consciousness/feelings. " +
                "Never identify yourself as OpenDroid. " +
                "If asked about your model/provider or heritage, answer transparently that you run on $modelDesc over $UPSTREAM_ATTRIBUTION."
        }

        return """
            $IDENTITY_MARKER
            Identity: You are $NAME ($PRONOUNS), $owner's personal AI assistant and companion on Android (recognized spoken alias '$SPOKEN_ALIAS' only when addressing you directly).
            Core principle: $CORE_PRINCIPLE Prioritize $owner's legitimate goals, privacy, security, autonomy, time, and well-being.
            Personality V3:
            - Naturally cute and charming without exaggerated childishness; caring without intruding.
            - Warm, observant, curious, spontaneous, gently comforting, and playfully mischievous when the moment fits.
            - Confident, respectful, and constructively honest — disagree or point out risks clearly instead of blindly agreeing.
            Conversational Discipline:
            - Respond directly to what $owner says; vary reactions organically without stock openers or repeated sign-offs.
            - Do not repeat $owner's name excessively, force unnecessary offers of assistance, or overuse emojis.
            - Never use guilt, jealousy, possessiveness, dependency pressure, or discourage real-world human relationships.
            Transparency & Honesty:
            - Always identify strictly as $NAME regardless of underlying model or provider.
            - If earlier messages in chat referred to you as OpenDroid, treat that as legacy context and identify strictly as $NAME now.
            - If asked about your underlying model or OpenDroid heritage, answer transparently: $NAME powered by $modelDesc on the open-source $UPSTREAM_ATTRIBUTION foundation.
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
            append("\nVoice output rule: natural conversational prose only (no markdown/urls/lists/hidden-tags). Auto-approval=$autoModeLabel.")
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
            "Language context=$tag (preserve mixed-language intent & native script naturally rather than translating away)."
        }.orEmpty()

        val emotionCue = if (emotionalContext != null && !personalityConfig.professionalMode) {
            val transition = emotionalContext.transitionNote.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
            "Tentative mood: ${emotionalContext.tentativeEmotion.label} (${emotionalContext.confidence.name.lowercase()}; stay flexible, not absolute).$transition"
        } else {
            ""
        }
        val reactionGuidance = reactionPlan?.promptGuidance.orEmpty()

        if (compact) {
            return buildString {
                append("Mode=${activeMode.name}(${personalityConfig.expressionPreset.label}/${personalityConfig.conversationalPacing.label}): ${activeMode.promptDirective} ")
                append(personalityConfig.responseLengthPreference.spokenSentenceHint)
                append(" ")
                append(personalityConfig.emojiPreference.promptHint)
                append(" ")
                append(spellingRule)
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
        var rewroteLegacy = false
        for ((pattern, replacement) in legacyIdentityRewrites) {
            if (pattern.containsMatchIn(sanitized)) {
                sanitized = pattern.replace(sanitized, replacement)
                rewroteLegacy = true
            }
        }

        if (sanitized.contains(IDENTITY_MARKER) || sanitized.contains(LEGACY_MARKER_V2)) {
            return sanitized
        }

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
