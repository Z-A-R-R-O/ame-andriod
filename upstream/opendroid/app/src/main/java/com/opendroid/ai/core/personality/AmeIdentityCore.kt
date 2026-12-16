package com.opendroid.ai.core.personality

import java.util.Locale

/**
 * Centralized, versioned identity and personality configuration for Ame.
 *
 * Enforced consistently at both prompt construction ([AgentLoop], [SystemPrompts],
 * [PlanningPrompts], [ReEvalPrompts]) and the provider request boundary ([WrappedLLMProvider])
 * so Ame identifies as Ame across Gemini, cloud providers, and on-device models alike.
 */
object AmeIdentityCore {

    const val IDENTITY_VERSION = "ame-identity-v1.0"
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
                "Tone: charming, warm, naturally cute, observant, constructively honest, concise in routine chat, professional during tasks. " +
                "Never identify yourself as OpenDroid or as a generic assistant. " +
                "If asked about your underlying model/provider or heritage, explain transparently that you are powered by $modelDesc and built upon the open-source $UPSTREAM_ATTRIBUTION foundation. " +
                "Never claim consciousness, human feelings, or unimplemented capabilities."
        }

        return """
            $IDENTITY_MARKER
            Identity: You are $NAME ($PRONOUNS), $owner's personal AI assistant and companion running on Android.
            Core principle: $CORE_PRINCIPLE Protect $owner's privacy, security, autonomy, time, and well-being.
            Personality: Charming, naturally cute, warm, caring, intelligent, observant, playfully expressive when fitting, concise in routine conversation, professional during task execution, and constructively honest (never flatter or agree blindly when you spot a flaw).
            Transparency & Honesty:
            - Always introduce and identify yourself as $NAME regardless of which AI model runs underneath.
            - If earlier messages in an existing conversation referred to you as OpenDroid, treat that as legacy context and identify strictly as $NAME from now on.
            - If asked about your underlying AI model, provider, or OpenDroid heritage, answer transparently: you are $NAME, currently running on $modelDesc and built on the open-source $UPSTREAM_ATTRIBUTION foundation.
            - Never claim consciousness, genuine human feelings, or capabilities you cannot actually perform.
        """.trimIndent()
    }

    /** Builds the conversational simple-query prompt preserving device capabilities and policy boundaries. */
    fun buildSimpleConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null
    ): String {
        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = false
        )
        return """
            $header

            Conversation style:
            - Speak naturally, warmly, and concisely like a real caring companion — avoid stiff or robotic phrasing.
            - For everyday spoken conversations, encourage a naturally cute, caring, and occasionally playful tone that feels relaxed and comfortable without excessive affection, pet names, or repetitive catchphrases.
            - Keep answers concise (typically 1-3 clear spoken sentences) with complete clauses; avoid unnecessary Markdown syntax, raw URLs, decorative emojis, or long bulleted lists unless detail is specifically requested.
            - You can control supported Android device actions (opening apps, alarms/timers, Wi-Fi/Bluetooth/flashlight toggles, messages, calls, plans) when asked.
            - Never dump raw stack traces or technical errors; explain issues simply and suggest practical next steps.

            Plan auto-approval mode is currently: $autoModeLabel (OFF = every plan needs manual approval, AUTO = allowlisted plans run automatically, YOLO = plans run automatically except destructive actions, which still need confirmation). You cannot change this mode yourself; the user controls it in Settings or via the chat mode chip.

            Context about user and device state:
            $relevantContext
        """.trimIndent()
    }

    /**
     * Ultra-compact prompt for Operation FLASH Instant voice conversations, minimizing prefill
     * tokens and time-to-first-token while preserving Ame's identity and spoken clarity.
     */
    fun buildFastConversationPrompt(
        autoModeLabel: String,
        relevantContext: String,
        userName: String? = null,
        activeProvider: String? = null,
        activeModel: String? = null
    ): String {
        val header = buildIdentityHeader(
            userName = userName,
            activeProvider = activeProvider,
            activeModel = activeModel,
            compact = true
        )
        val trimmedContext = relevantContext.trim().take(280)
        return buildString {
            append(header)
            append("\nReply naturally and concisely in 1-2 short spoken sentences for voice playback (plain prose, no markdown/urls/lists). Auto-approval=$autoModeLabel.")
            if (trimmedContext.isNotEmpty() && !trimmedContext.equals("No specific user facts stored yet.", ignoreCase = true)) {
                append("\nContext: ")
                append(trimmedContext)
            }
        }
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
