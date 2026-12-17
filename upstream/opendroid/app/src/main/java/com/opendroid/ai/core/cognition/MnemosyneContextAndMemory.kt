package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.memory.MemoryManager
import kotlinx.coroutines.CancellationException

/**
 * Conceptual MNEMOSYNE memory domain separation for COGNITION-02+.
 * Keeps working/conversational state distinct from explicit preferences, projects,
 * episodic events, and long-term facts.
 */
enum class MemoryDomain {
    WORKING,
    CONVERSATION,
    EXPLICIT_PREFERENCE,
    PROJECT,
    EPISODIC,
    LONG_TERM_FACTUAL
}

data class ContextSlice(
    val domain: MemoryDomain,
    val sourceId: String,
    val trustLevel: TrustLevel,
    val timestampMs: Long,
    val summary: String,
    val provenance: String,
    val revocable: Boolean = true,
    val deletable: Boolean = true
) {
    fun formatted(maxChars: Int = 240): String {
        val body = if (trustLevel.isUntrustedExternal) {
            TrustBoundaryEvaluator.sanitize(summary, trustLevel, sourceId, maxChars).renderFenced()
        } else {
            summary.trim().take(maxChars)
        }
        return "[${domain.name}|${provenance}] $body"
    }
}

/**
 * Bounded typed context envelope injected selectively per cognitive request.
 * Never dumps full conversation logs or unfiltered third-party notifications.
 */
data class UnifiedContextEnvelope(
    val recentConversation: List<ContextSlice> = emptyList(),
    val relevantPreferences: List<ContextSlice> = emptyList(),
    val explicitlyRetrievedMemories: List<ContextSlice> = emptyList(),
    val currentTask: ContextSlice? = null,
    val activeProject: ContextSlice? = null,
    val authorizedDeviceContext: ContextSlice? = null,
    val relevantToolResults: List<ContextSlice> = emptyList(),
    val maxTotalChars: Int = 900
) {
    fun allSlices(): List<ContextSlice> = buildList {
        addAll(relevantPreferences)
        currentTask?.let(::add)
        activeProject?.let(::add)
        addAll(explicitlyRetrievedMemories)
        addAll(relevantToolResults)
        authorizedDeviceContext?.let(::add)
        addAll(recentConversation)
    }

    fun sourceDomains(): List<String> =
        allSlices().map { it.domain.name }.distinct()

    fun toPromptContext(maxChars: Int = maxTotalChars): String {
        val slices = allSlices()
        if (slices.isEmpty()) return ""
        val sb = StringBuilder()
        for (slice in slices) {
            val rendered = slice.formatted(maxChars = 280)
            if (sb.length + rendered.length + 1 > maxChars) {
                val rem = maxChars - sb.length
                if (rem > 24) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(rendered.take(rem))
                }
                break
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(rendered)
        }
        return sb.toString()
    }

    companion object {
        val EMPTY = UnifiedContextEnvelope()
    }
}

// ── MNEMOSYNE Preparation Ports (no large vector DB or uncontrolled audio collection) ──

data class MemoryRecallQuery(
    val query: String,
    val domains: Set<MemoryDomain> = setOf(MemoryDomain.LONG_TERM_FACTUAL, MemoryDomain.EXPLICIT_PREFERENCE),
    val maxResults: Int = 4,
    val includeSensitive: Boolean = false
)

data class MemoryWriteCandidate(
    val domain: MemoryDomain,
    val key: String,
    val value: String,
    val provenance: String,
    val explicitUserConsent: Boolean
)

data class MemoryCorrectionRequest(
    val domain: MemoryDomain,
    val targetIdOrKey: String,
    val correctedValue: String,
    val provenance: String
)

data class MemoryDeletionRequest(
    val domain: MemoryDomain,
    val targetIdOrKey: String,
    val reason: String
)

data class MemoryGovernanceResult(
    val accepted: Boolean,
    val note: String
)

interface MemoryGovernancePort {
    suspend fun recall(query: MemoryRecallQuery): List<ContextSlice>
    suspend fun proposeWrite(candidate: MemoryWriteCandidate): MemoryGovernanceResult
    suspend fun correct(request: MemoryCorrectionRequest): MemoryGovernanceResult
    suspend fun delete(request: MemoryDeletionRequest): MemoryGovernanceResult
}

/**
 * Lightweight bridge from MNEMOSYNE contracts to existing [MemoryManager] without background
 * audio recording or speculative heavyweight indexing during COGNITION-01.
 */
class SelectiveMemoryBridge(
    private val memoryManager: MemoryManager,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) : MemoryGovernancePort {

    override suspend fun recall(query: MemoryRecallQuery): List<ContextSlice> {
        if (query.query.isBlank()) return emptyList()
        return try {
            memoryManager.recall(query.query)
                .take(query.maxResults.coerceIn(1, 8))
                .map { mem ->
                    ContextSlice(
                        domain = MemoryDomain.LONG_TERM_FACTUAL,
                        sourceId = mem.key,
                        trustLevel = TrustLevel.RETRIEVED_MEMORY,
                        timestampMs = mem.timestamp,
                        summary = "${mem.key}: ${mem.value}",
                        provenance = "memory_repo",
                        revocable = true,
                        deletable = true
                    )
                }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun proposeWrite(candidate: MemoryWriteCandidate): MemoryGovernanceResult {
        if (!candidate.explicitUserConsent && candidate.domain == MemoryDomain.EPISODIC) {
            return MemoryGovernanceResult(false, "Uncontrolled automatic episodic storage is disabled in COGNITION-01.")
        }
        if (candidate.key.contains("raw_audio", ignoreCase = true)) {
            return MemoryGovernanceResult(false, "Private audio persistence is prohibited by default.")
        }
        return MemoryGovernanceResult(true, "Accepted for bounded session context (${nowMs()}).")
    }

    override suspend fun correct(request: MemoryCorrectionRequest): MemoryGovernanceResult =
        MemoryGovernanceResult(false, "Persistent graph/fact mutation reserved for COGNITION-02 MNEMOSYNE.")

    override suspend fun delete(request: MemoryDeletionRequest): MemoryGovernanceResult =
        MemoryGovernanceResult(false, "Selective deletion workflow reserved for COGNITION-02 MNEMOSYNE.")
}
