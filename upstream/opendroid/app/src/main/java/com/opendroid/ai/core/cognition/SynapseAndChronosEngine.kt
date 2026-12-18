package com.opendroid.ai.core.cognition

import com.opendroid.ai.data.db.dao.MnemosyneDao
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import javax.inject.Inject
import javax.inject.Singleton

data class ProjectContinuityBundle(
    val projectTag: String,
    val confirmedDecisions: List<MnemosyneMemoryEntity>,
    val agentInferences: List<MnemosyneMemoryEntity>,
    val latestSummary: String?
)

/**
 * SYNAPSE & CHRONOS ULTRA — Associative Project Continuity, Provenance Separation & Temporal Validity.
 *
 * Ensures:
 * - Decisions remain bound to explicit project milestones cleanly across sessions.
 * - Confirmed owner statements take strict precedence over agent-inferred hypotheses.
 * - Outdated / superseded entries never Masquerade as current, yet remain queryable for historical audits.
 */
@Singleton
class SynapseAndChronosEngine @Inject constructor(
    private val mnemosyne: MnemosyneUltraEngine,
    private val dao: MnemosyneDao
) {
    /**
     * Records a project decision or milestone note with strict provenance protection:
     * an [MemoryProvenance.AGENT_INFERRED] write cannot silently overwrite an existing
     * [MemoryProvenance.OWNER_CONFIRMED] or [MemoryProvenance.OWNER_CORRECTION] entry on the same key.
     */
    suspend fun recordWithProvenanceGuard(
        category: MnemosyneCategory,
        logicalKey: String,
        content: String,
        projectTag: String?,
        provenance: MemoryProvenance,
        accessScope: MemoryAccessScope = MemoryAccessScope.ALL_ALLOWED_PROVIDERS,
        validUntilMs: Long? = null,
        dueAtMs: Long? = null
    ): MnemosyneMemoryEntity? {
        val normKey = logicalKey.trim().lowercase()
        val existing = dao.getCurrentByLogicalKey(normKey)
        val hasConfirmedOwnerFact = existing.any {
            it.provenance == MemoryProvenance.OWNER_CONFIRMED.name ||
                it.provenance == MemoryProvenance.OWNER_CORRECTION.name
        }
        if (provenance == MemoryProvenance.AGENT_INFERRED && hasConfirmedOwnerFact) {
            return null // Agent inference must never supersede confirmed owner truth
        }
        return mnemosyne.recordMemory(
            category = category,
            logicalKey = normKey,
            content = content,
            projectTag = projectTag,
            provenance = provenance,
            accessScope = accessScope,
            validUntilMs = validUntilMs,
            dueAtMs = dueAtMs,
            supersedeSameKey = true
        )
    }

    suspend fun getProjectContinuity(projectTag: String, allowLocalOnly: Boolean = true): ProjectContinuityBundle {
        val rows = dao.getByProject(projectTag, limit = 80).filter { row ->
            row.isCurrentValid && (allowLocalOnly || row.accessScope != MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name)
        }
        val confirmed = rows.filter {
            it.provenance == MemoryProvenance.OWNER_CONFIRMED.name ||
                it.provenance == MemoryProvenance.OWNER_CORRECTION.name
        }
        val inferred = rows.filter { it.provenance == MemoryProvenance.AGENT_INFERRED.name }
        val summary = dao.getAllSummaries()
            .firstOrNull { it.projectTag.equals(projectTag, ignoreCase = true) && (allowLocalOnly || !it.localOnlyRestricted) }
            ?.summaryText
        return ProjectContinuityBundle(
            projectTag = projectTag,
            confirmedDecisions = confirmed,
            agentInferences = inferred,
            latestSummary = summary
        )
    }

    suspend fun getDueCommitments(withinHorizonMs: Long, nowMs: Long = System.currentTimeMillis()): List<MnemosyneMemoryEntity> {
        return dao.getUpcomingCommitments().filter {
            val due = it.dueAtMs ?: return@filter false
            due in (nowMs - 60_000L)..(nowMs + withinHorizonMs)
        }
    }

    suspend fun getOverdueCommitments(nowMs: Long = System.currentTimeMillis()): List<MnemosyneMemoryEntity> {
        return dao.getUpcomingCommitments().filter {
            val due = it.dueAtMs ?: return@filter false
            it.isCurrentValid && due < nowMs
        }
    }

    suspend fun getUnfinishedProjects(allowLocalOnly: Boolean = true): List<MnemosyneMemoryEntity> {
        return dao.getAll().filter { row ->
            row.isCurrentValid &&
                row.category == MnemosyneCategory.PROJECT.name &&
                (allowLocalOnly || row.accessScope != MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name) &&
                !row.content.contains("[DONE]", ignoreCase = true) &&
                !row.content.contains("completed", ignoreCase = true)
        }.take(60)
    }
}
