package com.opendroid.ai.data.db.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "evolution_curiosity_gaps",
    indices = [
        Index(value = ["status", "createdAtMs"]),
        Index(value = ["gapCategory"])
    ]
)
data class EvolutionCuriosityGapEntity(
    @PrimaryKey val id: String,
    val topic: String,
    val gapCategory: String,
    val userQuery: String,
    val reason: String,
    val suggestedQuestion: String,
    val uncalibratedScore: Float?,
    val status: String,
    val createdAtMs: Long,
    val resolvedAtMs: Long? = null,
    val resolutionSummary: String? = null,
    val archived: Boolean = false
)

@Serializable
@Entity(
    tableName = "evolution_mentor_sessions",
    indices = [
        Index(value = ["stage", "updatedAtMs"]),
        Index(value = ["skillId"])
    ]
)
data class EvolutionMentorSessionEntity(
    @PrimaryKey val sessionId: String,
    val title: String,
    val modality: String,
    val targetType: String,
    val skillId: String? = null,
    val stage: String,
    val stepsJson: String,
    val followUpsJson: String,
    val correctionsJson: String,
    val screenDemoJson: String,
    val verificationQuestion: String? = null,
    val verificationPassed: Boolean = false,
    val supervisedPracticePassed: Boolean = false,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val archived: Boolean = false
)

@Serializable
@Entity(
    tableName = "evolution_codex_skills",
    indices = [
        Index(value = ["status", "updatedAtMs"]),
        Index(value = ["triggerPhrase"])
    ]
)
data class EvolutionCodexSkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val triggerPhrase: String,
    val aliasesCsv: String = "",
    val requiredPermissionsCsv: String = "",
    val parameterSchemaJson: String = "{}",
    val preconditionsJson: String = "[]",
    val expectedOutcome: String = "",
    val stepsJson: String,
    val activeVersion: Int = 1,
    val status: String = "PROMOTED",
    val authorized: Boolean = false,
    val originSource: String = "MENTOR",
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastVerifiedAtMs: Long = 0L,
    val lastExecutedAtMs: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val archived: Boolean = false
)

@Serializable
@Entity(
    tableName = "evolution_codex_revisions",
    indices = [
        Index(value = ["skillId", "version"])
    ]
)
data class EvolutionCodexRevisionEntity(
    @PrimaryKey val revisionId: String,
    val skillId: String,
    val version: Int,
    val stepsJson: String,
    val expectedOutcome: String,
    val state: String, // CANDIDATE | PROMOTED | ROLLED_BACK | REJECTED
    val evalPassRate: Float = 0f,
    val evalLatencyMs: Long = 0L,
    val parentRevisionId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "evolution_traces",
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["skillId", "outcomeSuccess"]),
        Index(value = ["archived"])
    ]
)
data class EvolutionTraceEntity(
    @PrimaryKey val traceId: String,
    val sessionId: String? = null,
    val userIntent: String,
    val selectedModelId: String,
    val providerName: String,
    val skillId: String? = null,
    val skillVersion: Int? = null,
    val toolCallsJson: String = "[]",
    val outcomeSuccess: Boolean,
    val failureCause: String? = null,
    val latencyMs: Long,
    val peakPssMb: Double = 0.0,
    val thermalStatus: Int = 0,
    val ownerFeedback: String? = null,
    val correctionApplied: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val archived: Boolean = false
)

@Serializable
@Entity(
    tableName = "evolution_scholar_findings",
    indices = [
        Index(value = ["retrievedAtMs"]),
        Index(value = ["verificationStatus"])
    ]
)
data class EvolutionScholarFindingEntity(
    @PrimaryKey val id: String,
    val query: String,
    val sourceUrl: String,
    val sourceTitle: String,
    val excerpt: String,
    val synthesizedSummary: String,
    val distilledByModelId: String,
    val verificationStatus: String, // VERIFIED_SOURCE | UNVERIFIED_CLAIM
    val injectionSanitized: Boolean = true,
    val persistedMemoryId: String? = null,
    val retrievedAtMs: Long = System.currentTimeMillis(),
    val archived: Boolean = false
)

@Serializable
@Entity(
    tableName = "evolution_ascension_candidates",
    indices = [
        Index(value = ["status", "createdAtMs"])
    ]
)
data class EvolutionAscensionCandidateEntity(
    @PrimaryKey val id: String,
    val targetType: String, // CODEX_REVISION | ROUTING_POLICY | MEMORY_CORRECTION
    val targetId: String,
    val title: String,
    val evidenceSummary: String,
    val baselineScore: Float,
    val candidateScore: Float,
    val heldOutTaskCount: Int,
    val status: String, // PROPOSED | PROMOTED | REJECTED | ROLLED_BACK
    val rollbackPayloadJson: String = "{}",
    val createdAtMs: Long = System.currentTimeMillis(),
    val evaluatedAtMs: Long? = null
)

@Serializable
@Entity(
    tableName = "evolution_neural_gates",
    indices = [
        Index(value = ["evaluatedAtMs"]),
        Index(value = ["accepted"])
    ]
)
data class EvolutionNeuralGateEntity(
    @PrimaryKey val checkpointId: String,
    val checkpointKind: String,
    val baseModelId: String,
    val baseModelSha256: String,
    val artifactPath: String,
    val artifactSha256: String,
    val manifestHmacSha256: String,
    val consentVerified: Boolean,
    val heldOutSamples: Int,
    val heldOutBaselineScore: Float,
    val heldOutCandidateScore: Float,
    val behavioralEvalScore: Float,
    val accepted: Boolean,
    val rolledBack: Boolean,
    val note: String,
    val evaluatedAtMs: Long = System.currentTimeMillis()
)
