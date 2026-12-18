package com.opendroid.ai.data.db.entities

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
enum class MnemosyneCategory {
    EPISODIC,
    SEMANTIC,
    PROJECT,
    PREFERENCE,
    PROCEDURAL,
    PROSPECTIVE,
    TEMPORAL,
    EXPLICIT_CORRECTION,
    RELATIONSHIP
}

@Serializable
enum class MemoryProvenance {
    OWNER_CONFIRMED,
    OWNER_CORRECTION,
    AGENT_INFERRED,
    SYSTEM_TOOL,
    DREAM_CONSOLIDATED
}

@Serializable
enum class MemoryAccessScope {
    ALL_ALLOWED_PROVIDERS,
    LOCAL_ONLY_NEVER_CLOUD
}

/**
 * Durable MNEMOSYNE ULTRA personal memory record stored in SQLite/Room (`version >= 12`).
 */
@Entity(
    tableName = "mnemosyne_memories",
    indices = [
        Index(value = ["category", "isCurrentValid"]),
        Index(value = ["projectTag", "isCurrentValid"]),
        Index(value = ["logicalKey", "isCurrentValid"]),
        Index(value = ["createdAtMs"]),
        Index(value = ["dueAtMs"])
    ]
)
data class MnemosyneMemoryEntity(
    @PrimaryKey val id: String,
    val category: String, // MnemosyneCategory.name
    val logicalKey: String,
    val content: String,
    val entitiesCsv: String = "",
    val projectTag: String? = null,
    val provenance: String = MemoryProvenance.OWNER_CONFIRMED.name,
    val confidence: Float = 1.0f,
    val accessScope: String = MemoryAccessScope.ALL_ALLOWED_PROVIDERS.name,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val validFromMs: Long,
    val validUntilMs: Long? = null,
    val dueAtMs: Long? = null,
    val isCurrentValid: Boolean = true,
    val supersededById: String? = null,
    /** Compact INT8-quantized 64-dim L2 embedding (64 bytes). */
    val embeddingInt8: ByteArray = ByteArray(0),
    val sessionId: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MnemosyneMemoryEntity) return false
        return id == other.id &&
            category == other.category &&
            logicalKey == other.logicalKey &&
            content == other.content &&
            updatedAtMs == other.updatedAtMs &&
            isCurrentValid == other.isCurrentValid
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + category.hashCode()
        result = 31 * result + content.hashCode()
        result = 31 * result + updatedAtMs.hashCode()
        return result
    }
}

/**
 * Genuine SQLite FTS4 inverted full-text index mirroring active/historical MNEMOSYNE records.
 * Deleted transactionally alongside source rows when memories are purged.
 */
@Fts4
@Entity(tableName = "mnemosyne_fts")
data class MnemosyneFtsEntity(
    val memoryId: String,
    val logicalKey: String,
    val content: String,
    val entitiesCsv: String,
    val projectTag: String
)

/**
 * Derived project / category consolidated summaries maintained by DREAM and invalidated
 * automatically whenever underlying records are deleted or updated.
 */
@Entity(tableName = "mnemosyne_summaries")
data class MnemosyneSummaryEntity(
    @PrimaryKey val summaryKey: String,
    val projectTag: String?,
    val summaryText: String,
    val sourceCount: Int,
    val updatedAtMs: Long,
    val localOnlyRestricted: Boolean = false
)
