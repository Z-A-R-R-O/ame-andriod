package com.opendroid.ai.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.opendroid.ai.data.db.entities.EvolutionAscensionCandidateEntity
import com.opendroid.ai.data.db.entities.EvolutionCodexRevisionEntity
import com.opendroid.ai.data.db.entities.EvolutionCodexSkillEntity
import com.opendroid.ai.data.db.entities.EvolutionCuriosityGapEntity
import com.opendroid.ai.data.db.entities.EvolutionMentorSessionEntity
import com.opendroid.ai.data.db.entities.EvolutionNeuralGateEntity
import com.opendroid.ai.data.db.entities.EvolutionScholarFindingEntity
import com.opendroid.ai.data.db.entities.EvolutionTraceEntity

@Dao
interface EvolutionDao {

    // ── Curiosity Gaps ────────────────────────────────────────────────────────
    @Query("SELECT * FROM evolution_curiosity_gaps WHERE archived = 0 ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun listActiveGaps(limit: Int = 200): List<EvolutionCuriosityGapEntity>

    @Query("SELECT * FROM evolution_curiosity_gaps WHERE id = :id LIMIT 1")
    suspend fun getGapById(id: String): EvolutionCuriosityGapEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGap(entity: EvolutionCuriosityGapEntity)

    @Query("UPDATE evolution_curiosity_gaps SET archived = 1 WHERE status != 'OPEN' AND createdAtMs < :cutoffMs")
    suspend fun archiveResolvedGapsOlderThan(cutoffMs: Long): Int

    // ── Mentor Teaching Sessions ──────────────────────────────────────────────
    @Query("SELECT * FROM evolution_mentor_sessions WHERE archived = 0 ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun listMentorSessions(limit: Int = 100): List<EvolutionMentorSessionEntity>

    @Query("SELECT * FROM evolution_mentor_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getMentorSession(sessionId: String): EvolutionMentorSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMentorSession(entity: EvolutionMentorSessionEntity)

    // ── Codex Procedural Skills & Revisions ───────────────────────────────────
    @Query("SELECT * FROM evolution_codex_skills WHERE archived = 0 ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun listActiveCodexSkills(limit: Int = 250): List<EvolutionCodexSkillEntity>

    @Query("SELECT * FROM evolution_codex_skills WHERE id = :id LIMIT 1")
    suspend fun getCodexSkill(id: String): EvolutionCodexSkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCodexSkill(entity: EvolutionCodexSkillEntity)

    @Query("SELECT * FROM evolution_codex_revisions WHERE skillId = :skillId ORDER BY version DESC")
    suspend fun listRevisionsForSkill(skillId: String): List<EvolutionCodexRevisionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCodexRevision(entity: EvolutionCodexRevisionEntity)

    @Transaction
    suspend fun saveSkillAndRevision(
        skill: EvolutionCodexSkillEntity,
        revision: EvolutionCodexRevisionEntity
    ) {
        upsertCodexSkill(skill)
        upsertCodexRevision(revision)
    }

    // ── Structured Execution Traces ───────────────────────────────────────────
    @Query("SELECT * FROM evolution_traces WHERE archived = 0 ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun listActiveTraces(limit: Int = 500): List<EvolutionTraceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrace(trace: EvolutionTraceEntity)

    @Query("UPDATE evolution_traces SET archived = 1 WHERE timestampMs < :cutoffMs")
    suspend fun archiveTracesOlderThan(cutoffMs: Long): Int

    // ── Scholar Findings ──────────────────────────────────────────────────────
    @Query("SELECT * FROM evolution_scholar_findings WHERE archived = 0 ORDER BY retrievedAtMs DESC LIMIT :limit")
    suspend fun listActiveScholarFindings(limit: Int = 200): List<EvolutionScholarFindingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScholarFinding(finding: EvolutionScholarFindingEntity)

    // ── Ascension Candidates & Neural Gates ───────────────────────────────────
    @Query("SELECT * FROM evolution_ascension_candidates ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun listAscensionCandidates(limit: Int = 100): List<EvolutionAscensionCandidateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAscensionCandidate(candidate: EvolutionAscensionCandidateEntity)

    @Query("SELECT * FROM evolution_neural_gates ORDER BY evaluatedAtMs DESC LIMIT :limit")
    suspend fun listNeuralGates(limit: Int = 60): List<EvolutionNeuralGateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNeuralGate(gate: EvolutionNeuralGateEntity)

    @Transaction
    suspend fun upsertRestoreBundleAtomic(
        gaps: List<EvolutionCuriosityGapEntity>,
        mentorSessions: List<EvolutionMentorSessionEntity>,
        codexSkills: List<EvolutionCodexSkillEntity>,
        codexRevisions: List<EvolutionCodexRevisionEntity>,
        scholarFindings: List<EvolutionScholarFindingEntity>,
        ascensionCandidates: List<EvolutionAscensionCandidateEntity>,
        neuralGates: List<EvolutionNeuralGateEntity>
    ) {
        gaps.forEach { upsertGap(it) }
        mentorSessions.forEach { upsertMentorSession(it) }
        codexSkills.forEach { upsertCodexSkill(it) }
        codexRevisions.forEach { upsertCodexRevision(it) }
        scholarFindings.forEach { upsertScholarFinding(it) }
        ascensionCandidates.forEach { upsertAscensionCandidate(it) }
        neuralGates.forEach { upsertNeuralGate(it) }
    }
}
