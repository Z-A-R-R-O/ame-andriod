package com.opendroid.ai.core.cognition

import com.opendroid.ai.data.db.entities.EvolutionCodexSkillEntity
import com.opendroid.ai.data.db.entities.EvolutionTraceEntity
import com.opendroid.ai.data.models.PlanStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// ── 03. CURIOSITY ULTRA ──────────────────────────────────────────────────────

@Serializable
enum class CuriosityUncertaintyType(val label: String) {
    MISSING_PERSONAL_INFO("Missing Personal Info"),
    MISSING_GENERAL_KNOWLEDGE("Missing General Knowledge"),
    AMBIGUOUS_INSTRUCTION("Ambiguous Instruction"),
    UNKNOWN_PROCEDURE("Unknown Procedure"),
    MISSING_PERMISSION("Missing Permission"),
    UNSUPPORTED_CAPABILITY("Unsupported Capability"),
    CONTRADICTORY_INFO("Contradictory Information")
}

data class CuriosityClassification(
    val shouldAskClarification: Boolean,
    val type: CuriosityUncertaintyType,
    val topic: String,
    val reason: String,
    val conciseQuestion: String
)

object CuriosityClassifier {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val contradictionMarkers = listOf("wait no", "actually no", "changed my mind", "contradicts", "earlier you said", "conflict")
    private val permissionMarkers = listOf("permission", "accessibility", "notification access", "microphone access", "overlay permission", "denied")
    private val unsupportedMarkers = listOf("root access", "hardware soundtrigger", "bypass lockscreen", "impossible on android")
    private val procedureMarkers = listOf("how do i teach", "automate", "routine for", "workflow", "steps to", "run macro")
    private val personalMarkers = listOf("my ", "zarro", "mine ", "our project", "remember my", "birthday", "favorite", "address", "codename")
    private val ambiguousMarkers = listOf("it", "that thing", "do the thing", "fix it", "open it", "send it")
    private val modelUncertaintyMarkers = listOf(
        "i don't know", "not sure", "i haven't learned", "i do not know",
        "don't remember", "unclear", "missing information", "cannot verify"
    )

    fun classifyDeterministic(
        userQuery: String,
        retrievedMemories: List<MnemosyneRetrievedMemory>,
        modelReply: String?,
        missingPermissionDetected: String? = null,
        hasConflictingMemories: Boolean = false,
        hasAmbiguousSkillCandidates: Boolean = false
    ): CuriosityClassification? {
        val clean = userQuery.trim()
        if (clean.length < 3) return null
        val lower = clean.lowercase(Locale.US)
        val modelAdmittedUnknown = !modelReply.isNullOrBlank() &&
            modelUncertaintyMarkers.any { modelReply.contains(it, ignoreCase = true) }

        val type: CuriosityUncertaintyType? = when {
            !missingPermissionDetected.isNullOrBlank() || permissionMarkers.any { lower.contains(it) } ->
                CuriosityUncertaintyType.MISSING_PERMISSION
            unsupportedMarkers.any { lower.contains(it) } ->
                CuriosityUncertaintyType.UNSUPPORTED_CAPABILITY
            hasConflictingMemories || contradictionMarkers.any { lower.contains(it) } ->
                CuriosityUncertaintyType.CONTRADICTORY_INFO
            hasAmbiguousSkillCandidates || ambiguousMarkers.any { lower == it || lower.endsWith(" $it") } ->
                CuriosityUncertaintyType.AMBIGUOUS_INSTRUCTION
            procedureMarkers.any { lower.contains(it) } && (modelAdmittedUnknown || retrievedMemories.none { it.score >= 0.45 }) ->
                CuriosityUncertaintyType.UNKNOWN_PROCEDURE
            personalMarkers.any { lower.contains(it) } && (modelAdmittedUnknown || retrievedMemories.none { it.score >= 0.45 }) ->
                CuriosityUncertaintyType.MISSING_PERSONAL_INFO
            (modelAdmittedUnknown || (clean.contains("?") && retrievedMemories.isEmpty())) ->
                CuriosityUncertaintyType.MISSING_GENERAL_KNOWLEDGE
            else -> null
        }

        if (type == null) return null

        val topicTokens = lower.replace(Regex("[^\\p{L}\\p{N}\\s_-]"), " ")
            .split(Regex("\\s+")).filter { it.length >= 3 }.distinct().take(4)
        val topic = topicTokens.joinToString(" ").ifBlank { clean.take(40) }
        val question = when (type) {
            CuriosityUncertaintyType.MISSING_PERMISSION ->
                "I'm missing ${missingPermissionDetected ?: "required Android permission"} for \"$topic\" — want to grant it?"
            CuriosityUncertaintyType.UNSUPPORTED_CAPABILITY ->
                "I can't verify or run \"$topic\" under Android security limits — would you like a safe alternative?"
            CuriosityUncertaintyType.CONTRADICTORY_INFO ->
                "I have conflicting notes on \"$topic\" — which version should I keep as current?"
            CuriosityUncertaintyType.AMBIGUOUS_INSTRUCTION ->
                "\"$topic\" matches more than one meaning — which specific action did you want?"
            CuriosityUncertaintyType.UNKNOWN_PROCEDURE ->
                "I haven't learned the steps for \"$topic\" yet — want to teach me step-by-step?"
            CuriosityUncertaintyType.MISSING_PERSONAL_INFO ->
                "I don't know \"$topic\" yet, Zarro — want to tell me so I remember it?"
            CuriosityUncertaintyType.MISSING_GENERAL_KNOWLEDGE ->
                "I'm not certain about \"$topic\" — should I check public sources with SCHOLAR or have you teach me?"
        }
        return CuriosityClassification(
            shouldAskClarification = true,
            type = type,
            topic = topic,
            reason = if (modelAdmittedUnknown) "Gemma/model acknowledged uncertainty (${type.name})" else "Detected ${type.label}",
            conciseQuestion = question
        )
    }
}

// ── 04. MENTOR ULTRA ─────────────────────────────────────────────────────────

@Serializable
enum class MentorSessionStage {
    ACTIVE,
    UNDERSTANDING_QUIZ,
    SUPERVISED_PRACTICE,
    VERIFIED_LEARNED,
    SUSPENDED
}

// ── 05. CODEX ULTRA + OpenJarvis Trace-Based Skill Discovery ─────────────────

sealed interface CodexMatchOutcome {
    data class Matched(val skill: EvolutionCodexSkillEntity, val steps: List<PlanStep>, val extractedParams: Map<String, String>) : CodexMatchOutcome
    data class Negated(val skill: EvolutionCodexSkillEntity, val negationToken: String) : CodexMatchOutcome
    data class Ambiguous(val candidates: List<EvolutionCodexSkillEntity>, val clarificationPrompt: String) : CodexMatchOutcome
    data class PermissionMissing(val skill: EvolutionCodexSkillEntity, val missingPermissions: List<String>) : CodexMatchOutcome
    data class PreconditionFailed(val skill: EvolutionCodexSkillEntity, val reason: String) : CodexMatchOutcome
    data object NoMatch : CodexMatchOutcome
}

data class CodexDryRunReport(
    val skillId: String,
    val version: Int,
    val runnable: Boolean,
    val missingPermissions: List<String>,
    val missingParams: List<String>,
    val plannedStepSummary: List<String>,
    val message: String
)

object CodexMatcher {

    private val json = Json { ignoreUnknownKeys = true }
    private val negationCues = listOf("don't ", "do not ", "never ", "stop ", "cancel ", "avoid ", "skip ", "not ")

    fun match(
        query: String,
        skills: List<EvolutionCodexSkillEntity>,
        grantedPermissions: Set<String>? = null
    ): CodexMatchOutcome {
        val norm = query.trim().lowercase(Locale.US)
        if (norm.isBlank()) return CodexMatchOutcome.NoMatch
        val active = skills.filter { !it.archived && it.status in setOf("PROMOTED", "CANDIDATE", "ACTIVE") }
        if (active.isEmpty()) return CodexMatchOutcome.NoMatch

        val queryTokens = tokenize(norm)
        val scored = active.mapNotNull { skill ->
            val triggers = buildList {
                add(skill.triggerPhrase.lowercase(Locale.US))
                add(skill.name.lowercase(Locale.US))
                skill.aliasesCsv.split(',').map { it.trim().lowercase(Locale.US) }.filter { it.isNotBlank() }.forEach(::add)
            }.distinct()

            var bestScore = 0.0
            var matchedPhrase = ""
            for (phrase in triggers) {
                if (phrase.isBlank()) continue
                if (norm.contains(phrase)) {
                    val sc = 1.0 + (phrase.length / 100.0)
                    if (sc > bestScore) {
                        bestScore = sc
                        matchedPhrase = phrase
                    }
                } else {
                    val pTokens = tokenize(phrase)
                    if (pTokens.isNotEmpty()) {
                        val overlap = queryTokens.intersect(pTokens).size.toDouble() / pTokens.size.toDouble()
                        if (overlap >= 0.65 && overlap > bestScore) {
                            bestScore = overlap
                            matchedPhrase = phrase
                        }
                    }
                }
            }
            if (bestScore > 0.0) Triple(skill, bestScore, matchedPhrase) else null
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return CodexMatchOutcome.NoMatch

        val top = scored.first()
        val matchedPhrase = top.third
        val idx = norm.indexOf(matchedPhrase)
        val prefix = if (idx > 0) norm.substring(maxOf(0, idx - 18), idx) else norm.take(18)
        val neg = negationCues.firstOrNull { norm.startsWith(it) || prefix.contains(it) }
        if (neg != null) {
            return CodexMatchOutcome.Negated(top.first, neg.trim())
        }

        // Handle overlapping / conflicting triggers when top two scores are nearly tied
        if (scored.size >= 2 && kotlin.math.abs(scored[0].second - scored[1].second) <= 0.12 &&
            scored[0].first.id != scored[1].first.id
        ) {
            val topTwo = listOf(scored[0].first, scored[1].first)
            return CodexMatchOutcome.Ambiguous(
                candidates = topTwo,
                clarificationPrompt = "Did you want '${topTwo[0].name}' or '${topTwo[1].name}'?"
            )
        }

        val winner = top.first
        if (grantedPermissions != null && winner.requiredPermissionsCsv.isNotBlank()) {
            val needed = winner.requiredPermissionsCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }
            val missing = needed.filterNot { it in grantedPermissions }
            if (missing.isNotEmpty()) {
                return CodexMatchOutcome.PermissionMissing(winner, missing)
            }
        }

        val steps = runCatching { json.decodeFromString<List<PlanStep>>(winner.stepsJson) }.getOrDefault(emptyList())
        if (steps.isEmpty()) {
            return CodexMatchOutcome.PreconditionFailed(winner, "Skill '${winner.name}' has no executable steps.")
        }
        return CodexMatchOutcome.Matched(winner, steps, extractParams(query))
    }

    private fun tokenize(text: String): Set<String> =
        text.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun extractParams(query: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        Regex("""(\w+)\s*[:=]\s*"?([^"\n]+)"?""").findAll(query).forEach { m ->
            map[m.groupValues[1].trim()] = m.groupValues[2].trim()
        }
        return map
    }
}

/**
 * OpenJarvis-inspired (`skill_discovery.py`, Apache-2.0) trace miner:
 * Extracts recurring successful multi-step tool call subsequences into *unauthorized* candidate
 * skill drafts (`authorized = false`, `status = "CANDIDATE"`) for explicit owner review.
 */
object OpenJarvisTraceSkillMiner {

    private val json = Json { ignoreUnknownKeys = true }

    data class MinedSkillCandidate(
        val id: String,
        val name: String,
        val toolSequence: List<String>,
        val frequency: Int,
        val avgOutcome: Float,
        val exampleIntents: List<String>
    )

    fun discoverCandidates(
        traces: List<EvolutionTraceEntity>,
        minFrequency: Int = 3,
        minSequenceLength: Int = 2,
        maxSequenceLength: Int = 4,
        minAvgOutcome: Float = 0.65f
    ): List<MinedSkillCandidate> {
        val outcomesBySeq = linkedMapOf<List<String>, MutableList<Float>>()
        val intentsBySeq = linkedMapOf<List<String>, MutableList<String>>()

        for (trace in traces) {
            if (trace.archived) continue
            val tools = runCatching { json.decodeFromString<List<String>>(trace.toolCallsJson) }
                .getOrDefault(emptyList())
                .filter { it.isNotBlank() }
            if (tools.size < minSequenceLength) continue

            val outcome = if (trace.outcomeSuccess) 1.0f else 0.0f
            val maxLen = minOf(maxSequenceLength, tools.size)
            for (len in minSequenceLength..maxLen) {
                for (start in 0..(tools.size - len)) {
                    val sub = tools.subList(start, start + len).toList()
                    outcomesBySeq.getOrPut(sub) { mutableListOf() }.add(outcome)
                    val list = intentsBySeq.getOrPut(sub) { mutableListOf() }
                    if (trace.userIntent.isNotBlank() && list.size < 3 && trace.userIntent !in list) {
                        list.add(trace.userIntent.take(120))
                    }
                }
            }
        }

        return outcomesBySeq.entries.mapNotNull { (seq, scores) ->
            val avg = scores.average().toFloat()
            if (scores.size >= minFrequency && avg >= minAvgOutcome) {
                val slug = seq.joinToString("_").lowercase(Locale.US).replace(Regex("[^a-z0-9_]+"), "")
                MinedSkillCandidate(
                    id = "codex_mined_$slug",
                    name = "Discovered: ${seq.joinToString(" -> ")}",
                    toolSequence = seq,
                    frequency = scores.size,
                    avgOutcome = avg,
                    exampleIntents = intentsBySeq[seq].orEmpty()
                )
            } else {
                null
            }
        }.sortedByDescending { it.frequency * it.avgOutcome }
    }
}

// ── 07. SCHOLAR ULTRA SECURITY & CITATION ────────────────────────────────────

object ScholarResearchGuard {

    const val MAX_BODY_BYTES = 256 * 1024
    const val MAX_REDIRECTS = 3

    fun validatePublicHttpUrl(rawUrl: String): Result<URI> = runCatching {
        val uri = URI(rawUrl.trim())
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        require(scheme == "http" || scheme == "https") { "SCHOLAR blocked unsupported URL scheme '$scheme'." }
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        require(host.isNotBlank()) { "SCHOLAR URL must include a hostname." }
        require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal")) {
            "SCHOLAR SSRF protection blocked local host '$host'."
        }
        val literalIp = parseIpLiteralIfNumericOrBracketed(host)
        if (literalIp != null) {
            require(!isRestrictedAddress(literalIp)) {
                "SCHOLAR SSRF protection blocked non-public IP '$host'."
            }
        }
        uri
    }

    fun isResolvedAddressAllowed(addr: InetAddress): Boolean = !isRestrictedAddress(addr)

    private fun parseIpLiteralIfNumericOrBracketed(host: String): InetAddress? {
        val clean = host.removePrefix("[").removeSuffix("]")
        val looksNumeric = clean.all { it.isDigit() || it == '.' } || clean.contains(':')
        if (!looksNumeric) return null
        return runCatching { InetAddress.getByName(clean) }.getOrNull()
    }

    private fun isRestrictedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val b = addr.address
        if (addr is Inet4Address && b.size == 4) {
            val first = b[0].toInt() and 0xFF
            val second = b[1].toInt() and 0xFF
            if (first == 0 || first == 10 || first == 127) return true
            if (first == 169 && second == 254) return true
            if (first == 172 && second in 16..31) return true
            if (first == 192 && second == 168) return true
            if (first == 100 && second in 64..127) return true // CGNAT 100.64/10
        }
        if (addr is Inet6Address && b.isNotEmpty()) {
            val firstByte = b[0].toInt() and 0xFF
            if ((firstByte and 0xFE) == 0xFC) return true // ULA fc00::/7
        }
        return false
    }

    fun sanitizeExternalHtmlToPlainText(rawHtml: String, label: String): SanitizedExternalContent {
        val stripped = rawHtml
            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return TrustBoundaryEvaluator.sanitize(
            text = stripped,
            source = TrustLevel.WEB_CONTENT,
            label = label,
            maxChars = 3_000
        )
    }

    fun extractTitle(rawHtml: String, fallbackUrl: String): String {
        val match = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(rawHtml)
        return match?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim()
            ?.take(120)?.ifBlank { null } ?: fallbackUrl
    }
}

// ── 09. NEURALIS X MANIFEST VERIFIER ─────────────────────────────────────────

@Serializable
data class NeuralCheckpointManifest(
    val checkpointId: String,
    val checkpointKind: String, // "AUXILIARY_STYLE_LORA_656P" | "EXTERNAL_GEMMA4_PEFT_LORA" | "MERGED_GEMMA4_LITERTLM"
    val baseModelId: String,
    val baseModelSha256: String,
    val artifactSha256: String,
    val consentVerified: Boolean,
    val heldOutSamples: Int,
    val heldOutBaselineScore: Float,
    val heldOutCandidateScore: Float,
    val behavioralEvalScore: Float,
    val hmacSha256: String,
    val chatTemplateFormat: String = "gemma4_chat",
    val lossMaskMode: String = "response_only"
) {
    fun signingPayload(): String =
        "$checkpointId|$checkpointKind|$baseModelId|$baseModelSha256|$artifactSha256|" +
            "$consentVerified|$heldOutSamples|${"%.4f".format(Locale.US, heldOutBaselineScore)}|" +
            "${"%.4f".format(Locale.US, heldOutCandidateScore)}|${"%.4f".format(Locale.US, behavioralEvalScore)}|" +
            "$chatTemplateFormat|$lossMaskMode"
}

object NeuralisManifestVerifier {

    fun computeHmacSha256Hex(payload: String, secretKey: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length || a.isEmpty()) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}
