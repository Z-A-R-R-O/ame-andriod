package com.opendroid.ai.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.opendroid.ai.data.db.entities.MnemosyneFtsEntity
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import com.opendroid.ai.data.db.entities.MnemosyneSummaryEntity
import kotlinx.coroutines.flow.Flow

data class MnemosyneVectorProjection(
    val id: String,
    val category: String,
    val logicalKey: String,
    val projectTag: String?,
    val provenance: String,
    val confidence: Float,
    val accessScope: String,
    val updatedAtMs: Long,
    val validUntilMs: Long?,
    val dueAtMs: Long?,
    val isCurrentValid: Boolean,
    val embeddingInt8: ByteArray
)

@Dao
interface MnemosyneDao {

    @Query("SELECT COUNT(*) FROM mnemosyne_memories")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM mnemosyne_memories WHERE isCurrentValid = 1")
    suspend fun countValid(): Int

    @Query("SELECT * FROM mnemosyne_memories ORDER BY updatedAtMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<MnemosyneMemoryEntity>>

    @Query("SELECT * FROM mnemosyne_memories ORDER BY updatedAtMs DESC")
    suspend fun getAll(): List<MnemosyneMemoryEntity>

    @Query("SELECT id, category, logicalKey, projectTag, provenance, confidence, accessScope, updatedAtMs, validUntilMs, dueAtMs, isCurrentValid, embeddingInt8 FROM mnemosyne_memories")
    suspend fun loadVectorProjections(): List<MnemosyneVectorProjection>

    @Query("SELECT * FROM mnemosyne_memories WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<MnemosyneMemoryEntity>

    @Query("SELECT * FROM mnemosyne_memories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MnemosyneMemoryEntity?

    @Query("SELECT * FROM mnemosyne_memories WHERE logicalKey = :logicalKey AND isCurrentValid = 1 ORDER BY updatedAtMs DESC")
    suspend fun getCurrentByLogicalKey(logicalKey: String): List<MnemosyneMemoryEntity>

    @Query("SELECT * FROM mnemosyne_memories WHERE projectTag = :projectTag ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun getByProject(projectTag: String, limit: Int = 60): List<MnemosyneMemoryEntity>

    @Query(
        """
        SELECT * FROM mnemosyne_memories
        WHERE isCurrentValid = 1
          AND (category = 'PREFERENCE' OR category = 'PROSPECTIVE' OR category = 'EXPLICIT_CORRECTION' OR projectTag = :projectTag)
        ORDER BY updatedAtMs DESC
        LIMIT :limit
        """
    )
    suspend fun getPriorityStructured(projectTag: String?, limit: Int = 60): List<MnemosyneMemoryEntity>

    @Query("SELECT * FROM mnemosyne_memories WHERE category = 'PROSPECTIVE' AND isCurrentValid = 1 AND dueAtMs IS NOT NULL ORDER BY dueAtMs ASC")
    suspend fun getUpcomingCommitments(): List<MnemosyneMemoryEntity>

    @Query("SELECT memoryId FROM mnemosyne_fts WHERE mnemosyne_fts MATCH :matchQuery LIMIT :limit")
    suspend fun searchFtsIds(matchQuery: String, limit: Int = 120): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(entity: MnemosyneMemoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllMemories(entities: List<MnemosyneMemoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFts(fts: MnemosyneFtsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllFts(ftsList: List<MnemosyneFtsEntity>)

    @Query("DELETE FROM mnemosyne_fts WHERE memoryId = :memoryId")
    suspend fun deleteFtsForMemory(memoryId: String)

    @Query("UPDATE mnemosyne_memories SET isCurrentValid = 0, supersededById = :supersededById, validUntilMs = :nowMs, updatedAtMs = :nowMs WHERE logicalKey = :logicalKey AND id != :supersededById AND isCurrentValid = 1")
    suspend fun markSupersededByLogicalKey(logicalKey: String, supersededById: String, nowMs: Long)

    @Query("DELETE FROM mnemosyne_memories WHERE id = :id")
    suspend fun deleteMemoryById(id: String)

    @Query("DELETE FROM mnemosyne_summaries WHERE projectTag = :projectTag OR summaryKey LIKE :keyPattern")
    suspend fun deleteAffectedSummaries(projectTag: String?, keyPattern: String)

    @Query("SELECT * FROM mnemosyne_summaries ORDER BY updatedAtMs DESC")
    suspend fun getAllSummaries(): List<MnemosyneSummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSummary(summary: MnemosyneSummaryEntity)

    @Query("DELETE FROM mnemosyne_memories")
    suspend fun clearAllMemories()

    @Query("DELETE FROM mnemosyne_fts")
    suspend fun clearAllFts()

    @Query("DELETE FROM mnemosyne_summaries")
    suspend fun clearAllSummaries()

    @Transaction
    suspend fun upsertIndexedMemory(entity: MnemosyneMemoryEntity, supersedeSameKey: Boolean) {
        insertMemory(entity)
        deleteFtsForMemory(entity.id)
        insertFts(
            MnemosyneFtsEntity(
                memoryId = entity.id,
                logicalKey = entity.logicalKey,
                content = entity.content,
                entitiesCsv = entity.entitiesCsv,
                projectTag = entity.projectTag.orEmpty()
            )
        )
        if (supersedeSameKey && entity.logicalKey.isNotBlank()) {
            markSupersededByLogicalKey(
                logicalKey = entity.logicalKey,
                supersededById = entity.id,
                nowMs = entity.updatedAtMs
            )
        }
    }

    @Transaction
    suspend fun upsertBatchIndexed(entities: List<MnemosyneMemoryEntity>) {
        insertAllMemories(entities)
        val fts = entities.map {
            MnemosyneFtsEntity(
                memoryId = it.id,
                logicalKey = it.logicalKey,
                content = it.content,
                entitiesCsv = it.entitiesCsv,
                projectTag = it.projectTag.orEmpty()
            )
        }
        insertAllFts(fts)
    }

    @Transaction
    suspend fun cascadeDeleteMemory(id: String) {
        val existing = getById(id)
        deleteMemoryById(id)
        deleteFtsForMemory(id)
        deleteAffectedSummaries(
            projectTag = existing?.projectTag,
            keyPattern = "%${existing?.projectTag.orEmpty()}%"
        )
    }

    @Transaction
    suspend fun wipeAllWithIndexes() {
        clearAllMemories()
        clearAllFts()
        clearAllSummaries()
    }
}
