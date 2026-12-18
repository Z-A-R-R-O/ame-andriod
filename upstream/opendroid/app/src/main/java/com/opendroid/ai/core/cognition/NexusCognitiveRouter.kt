package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.agent.ActionRisk
import com.opendroid.ai.core.agent.AliasResolver
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.QueryComplexity
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.EmotionalContextEstimate
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.SpeechUnderstandingResult
import com.opendroid.ai.core.voice.UtteranceIntent
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ApprovalSettings
import java.util.Locale

enum class CognitiveCategory {
    CASUAL_CONVERSATION,
    EMOTIONAL_CONVERSATION,
    FACTUAL_QUESTION,
    CREATIVE_REQUEST,
    TECHNICAL_ASSISTANCE,
    MEMORY_RECALL,
    PLANNING,
    RESEARCH,
    DEVICE_INTERACTION,
    EXTERNAL_ACTION,
    SENSITIVE_ACTION,
    AMBIGUOUS
}

enum class RoutePath {
    DIRECT_CONVERSATION,
    DIRECT_DEVICE_ALIAS,
    ACTION_PLAN_REQUIRED,
    CLARIFY_AMBIGUOUS,
    BLOCKED_CAPABILITY_OR_PRIVACY
}

data class CognitiveRouteDecision(
    val category: CognitiveCategory,
    val routePath: RoutePath,
    val selectedProfile: AiResponseProfile,
    val riskAssessment: ActionRiskAssessment,
    val isUncertain: Boolean,
    val useZeroRoundTripFastPath: Boolean,
    val blockReason: String? = null,
    val rationale: String
)

/**
 * Deterministic cognitive router (Section 08/09/18).
 *
 * Classifies queries into clear categories without extra LLM round-trips and enforces:
 * - Uncertain/ambiguous queries NEVER auto-execute sensitive actions.
 * - Local-only / offline privacy constraints NEVER silently fall back to cloud models.
 * - Casual, emotional, factual, creative, and technical chat use direct streaming conversation.
 */
object NexusCognitiveRouter {

    fun classifyAndRoute(
        query: String,
        requestedProfile: AiResponseProfile,
        capabilities: ModelCapabilities,
        privacyRequirement: PrivacyRequirement,
        isNetworkConnected: Boolean,
        allowPaidCloud: Boolean,
        approvalSettings: ApprovalSettings,
        understanding: SpeechUnderstandingResult? = null,
        emotionEstimate: EmotionalContextEstimate? = null,
        lastExecutedAction: String? = null,
        lastExecutedParams: Map<String, String> = emptyMap(),
        complexity: QueryComplexity = QueryComplexity.SIMPLE,
        sourceTrust: TrustLevel = TrustLevel.OWNER_INSTRUCTION
    ): CognitiveRouteDecision {
        val gate = PrismCapabilityResolver.canServeRequest(
            capabilities = capabilities,
            privacyRequirement = privacyRequirement,
            isNetworkConnected = isNetworkConnected,
            allowPaidCloud = allowPaidCloud
        )
        if (!gate.allowed) {
            val cat = inferCategory(query, complexity, understanding, emotionEstimate, approvalSettings)
            return CognitiveRouteDecision(
                category = cat,
                routePath = RoutePath.BLOCKED_CAPABILITY_OR_PRIVACY,
                selectedProfile = requestedProfile,
                riskAssessment = NexusActionRiskClassifier.estimateQueryRisk(query, approvalSettings),
                isUncertain = false,
                useZeroRoundTripFastPath = false,
                blockReason = gate.reason,
                rationale = "Capability/privacy gate blocked external/unavailable route."
            )
        }

        val normalized = understanding?.normalizedTranscript?.takeIf { it.isNotBlank() } ?: query.trim()
        val lower = normalized.lowercase(Locale.US)
        val queryRisk = NexusActionRiskClassifier.estimateQueryRisk(normalized, approvalSettings)
        val category = inferCategory(normalized, complexity, understanding, emotionEstimate, approvalSettings)

        val isUncertain = understanding?.needsClarification == true ||
            (category == CognitiveCategory.AMBIGUOUS) ||
            (AMBIGUOUS_PRONOUN_ACTION.containsMatchIn(lower) && AliasResolver.resolveContextual(normalized, lastExecutedAction, lastExecutedParams) == null)

        // Never execute sensitive or ambiguous device operations from uncertain intent.
        if (isUncertain && (queryRisk.risk.severity >= ActionRisk.REVERSIBLE.severity ||
                category in setOf(CognitiveCategory.DEVICE_INTERACTION, CognitiveCategory.EXTERNAL_ACTION, CognitiveCategory.SENSITIVE_ACTION))
        ) {
            return CognitiveRouteDecision(
                category = CognitiveCategory.AMBIGUOUS,
                routePath = RoutePath.CLARIFY_AMBIGUOUS,
                selectedProfile = AiResponseProfile.INSTANT,
                riskAssessment = queryRisk.copy(requiresConfirmation = true),
                isUncertain = true,
                useZeroRoundTripFastPath = true,
                rationale = "Uncertain intent with potential action risk routed to clarification instead of execution."
            )
        }

        if (!TrustBoundaryEvaluator.canAuthorizeAction(sourceTrust) &&
            category in setOf(CognitiveCategory.DEVICE_INTERACTION, CognitiveCategory.EXTERNAL_ACTION, CognitiveCategory.SENSITIVE_ACTION)
        ) {
            return CognitiveRouteDecision(
                category = CognitiveCategory.AMBIGUOUS,
                routePath = RoutePath.CLARIFY_AMBIGUOUS,
                selectedProfile = AiResponseProfile.INSTANT,
                riskAssessment = ActionRiskAssessment(
                    risk = ActionRisk.IRREVERSIBLE,
                    requiresConfirmation = true,
                    consequenceTypes = setOf(ConsequenceType.EXTERNAL_COMMAND),
                    reason = "Untrusted source cannot trigger device actions."
                ),
                isUncertain = true,
                useZeroRoundTripFastPath = true,
                rationale = "Blocked untrusted trigger attempt; owner confirmation required."
            )
        }

        // Single-step deterministic alias fast-path (exempts sensitive actions that fail approval check).
        if (complexity == QueryComplexity.SIMPLE) {
            val contextual = AliasResolver.resolveContextual(normalized, lastExecutedAction, lastExecutedParams)
            val direct = contextual ?: AliasResolver.resolve(normalized)
            if (direct != null) {
                val risk = NexusActionRiskClassifier.classifyActions(
                    actionNames = listOf(direct.action),
                    approvalSettings = approvalSettings,
                    userText = normalized,
                    sourceTrust = sourceTrust
                )
                return CognitiveRouteDecision(
                    category = if (risk.risk.severity >= ActionRisk.SENSITIVE.severity) CognitiveCategory.SENSITIVE_ACTION else CognitiveCategory.DEVICE_INTERACTION,
                    routePath = RoutePath.DIRECT_DEVICE_ALIAS,
                    selectedProfile = AiResponseProfile.INSTANT,
                    riskAssessment = risk,
                    isUncertain = false,
                    useZeroRoundTripFastPath = true,
                    rationale = "Matched deterministic alias ${direct.action}."
                )
            }
        }

        val selectedProfile = selectReasoningProfile(category, complexity, requestedProfile)

        return when (category) {
            CognitiveCategory.SENSITIVE_ACTION,
            CognitiveCategory.EXTERNAL_ACTION,
            CognitiveCategory.DEVICE_INTERACTION -> CognitiveRouteDecision(
                category = category,
                routePath = RoutePath.ACTION_PLAN_REQUIRED,
                selectedProfile = selectedProfile,
                riskAssessment = queryRisk,
                isUncertain = false,
                useZeroRoundTripFastPath = requestedProfile == AiResponseProfile.INSTANT,
                rationale = "Device/external/sensitive action requires validated plan + approval policy."
            )
            CognitiveCategory.AMBIGUOUS -> CognitiveRouteDecision(
                category = category,
                routePath = RoutePath.CLARIFY_AMBIGUOUS,
                selectedProfile = AiResponseProfile.INSTANT,
                riskAssessment = queryRisk,
                isUncertain = true,
                useZeroRoundTripFastPath = true,
                rationale = "Low-confidence or unclear input routed to safe clarification."
            )
            else -> CognitiveRouteDecision(
                category = category,
                routePath = RoutePath.DIRECT_CONVERSATION,
                selectedProfile = selectedProfile,
                riskAssessment = queryRisk,
                isUncertain = false,
                useZeroRoundTripFastPath = true,
                rationale = "Conversational/reasoning request served via direct streaming without secondary classifier LLM call."
            )
        }
    }

    private fun selectReasoningProfile(
        category: CognitiveCategory,
        complexity: QueryComplexity,
        requestedProfile: AiResponseProfile
    ): AiResponseProfile = when {
        requestedProfile == AiResponseProfile.INSTANT &&
            category !in setOf(CognitiveCategory.PLANNING, CognitiveCategory.RESEARCH) -> AiResponseProfile.INSTANT
        category == CognitiveCategory.CASUAL_CONVERSATION -> AiResponseProfile.INSTANT
        category == CognitiveCategory.TECHNICAL_ASSISTANCE || category == CognitiveCategory.PLANNING || category == CognitiveCategory.RESEARCH ->
            if (requestedProfile == AiResponseProfile.DEEP || complexity == QueryComplexity.COMPLEX) {
                AiResponseProfile.DEEP
            } else {
                AiResponseProfile.ADAPTIVE
            }
        else -> requestedProfile
    }

    private fun inferCategory(
        query: String,
        complexity: QueryComplexity,
        understanding: SpeechUnderstandingResult?,
        emotionEstimate: EmotionalContextEstimate?,
        approvalSettings: ApprovalSettings
    ): CognitiveCategory {
        val trimmed = query.trim()
        val lower = trimmed.lowercase(Locale.US)
        if (trimmed.isEmpty() || understanding?.inferredIntent == UtteranceIntent.UNCLEAR) {
            return CognitiveCategory.AMBIGUOUS
        }
        val queryRisk = NexusActionRiskClassifier.estimateQueryRisk(trimmed, approvalSettings)
        if (queryRisk.risk.severity >= ActionRisk.SENSITIVE.severity) {
            return CognitiveCategory.SENSITIVE_ACTION
        }
        if (AliasResolver.isRecallMemoryRequest(lower) || MEMORY_RECALL_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.MEMORY_RECALL
        }
        if (EXTERNAL_ACTION_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.EXTERNAL_ACTION
        }
        if (DEVICE_ACTION_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.DEVICE_INTERACTION
        }
        if (TECHNICAL_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.TECHNICAL_ASSISTANCE
        }
        if (PLANNING_REGEX.containsMatchIn(lower) || complexity != QueryComplexity.SIMPLE) {
            return CognitiveCategory.PLANNING
        }
        if (RESEARCH_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.RESEARCH
        }
        if (CREATIVE_REGEX.containsMatchIn(lower)) {
            return CognitiveCategory.CREATIVE_REQUEST
        }
        if (CASUAL_GREETING_REGEX.containsMatchIn(lower) || understanding?.inferredIntent == UtteranceIntent.GREETING) {
            return CognitiveCategory.CASUAL_CONVERSATION
        }
        if (emotionEstimate != null && (
                emotionEstimate.recommendedMode in setOf(AmePersonalityMode.CARING, AmePersonalityMode.CALM, AmePersonalityMode.CELEBRATION) ||
                    emotionEstimate.tentativeEmotion in setOf(
                        TentativeEmotion.SAD, TentativeEmotion.WORRIED, TentativeEmotion.CONCERN,
                        TentativeEmotion.FRUSTRATED, TentativeEmotion.TIRED, TentativeEmotion.GRATITUDE,
                        TentativeEmotion.AFFECTIONATE
                    )
                )
        ) {
            return CognitiveCategory.EMOTIONAL_CONVERSATION
        }
        if (FACTUAL_REGEX.containsMatchIn(lower) || understanding?.inferredIntent == UtteranceIntent.QUESTION) {
            return CognitiveCategory.FACTUAL_QUESTION
        }
        return CognitiveCategory.CASUAL_CONVERSATION
    }

    private val AMBIGUOUS_PRONOUN_ACTION = Regex(
        """^\s*(?:open|delete|send|pay|call|book|run)\s+(?:it|that|this|them|her|him)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MEMORY_RECALL_REGEX = Regex(
        """\b(what did i remember|what did i save|do you remember|recall my|check my notes|what's my favorite|what is my)\b"""
    )
    private val EXTERNAL_ACTION_REGEX = Regex(
        """\b(send message|send sms|whatsapp|telegram|send email|post to|tweet|book uber|book ola|order from)\b"""
    )
    private val DEVICE_ACTION_REGEX = Regex(
        """\b(turn on|turn off|toggle|enable|disable|set alarm|set timer|set brightness|set volume|open app|launch|flashlight|torch|wifi|bluetooth|screenshot|lock screen)\b"""
    )
    private val TECHNICAL_REGEX = Regex(
        """\b(kotlin|java|python|gradle|android|vulkan|onnx|coroutin|hilt|sql|algorithm|debug|stacktrace|compile|architecture|refactor|bug|benchmark)\b"""
    )
    private val PLANNING_REGEX = Regex(
        """\b(plan |roadmap|schedule my|step-by-step|design a|milestone|checklist|strategy for)\b"""
    )
    private val RESEARCH_REGEX = Regex(
        """\b(compare |research |tradeoffs|investigate|analyze |deep dive|literature)\b"""
    )
    private val CREATIVE_REGEX = Regex(
        """\b(write a story|poem|brainstorm|creative|lyrics|imagine|story about|roleplay)\b"""
    )
    private val CASUAL_GREETING_REGEX = Regex(
        """^\s*(?:hey|hi|hello|good morning|good afternoon|good evening|sup|yo)\b[^.!?\n]*\bhow are you\b|^\s*how are you(?:\s+doing|\s+today|\s+tonight)?\s*[?!.]*$"""
    )
    private val FACTUAL_REGEX = Regex(
        """^\s*(?:what|who|where|when|why|how|which|define|explain|is |are |does |can you tell me)\b"""
    )
}
