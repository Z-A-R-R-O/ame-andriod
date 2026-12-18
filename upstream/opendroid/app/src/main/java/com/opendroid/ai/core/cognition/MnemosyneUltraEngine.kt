package com.opendroid.ai.core.cognition

import com.opendroid.ai.data.db.dao.MnemosyneDao
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import com.opendroid.ai.data.db.entities.MnemosyneSummaryEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Local 64-dim INT8 quantized lexical-semantic embedding encoder.
 * Combines whole-word stems, character 3/4-grams, and synonym-anchor projections so
 * semantic similarity works 100% offline with 64 bytes/record storage cost.
 */
object LocalSemanticEmbedder {
    const val DIM = 64

    private val synonymBuckets: Map<String, String> = mapOf(
        "coffee" to "beverage", "latte" to "beverage", "espresso" to "beverage", "tea" to "beverage", "matcha" to "beverage",
        "chai" to "beverage", "kape" to "beverage", "caapi" to "beverage", "kapeng" to "beverage",
        "drink" to "beverage", "drinks" to "beverage", "drinking" to "beverage", "beverage" to "beverage",
        "deadline" to "schedule", "meeting" to "schedule", "tomorrow" to "schedule", "remind" to "schedule", "appointment" to "schedule",
        "overdue" to "schedule", "commitment" to "schedule", "bukas" to "schedule", "nalai" to "schedule",
        "gpu" to "hardware", "vulkan" to "hardware", "exynos" to "hardware", "battery" to "hardware", "thermal" to "hardware",
        "voice" to "audio", "angelic" to "audio", "kokoro" to "audio", "whisper" to "audio", "microphone" to "audio",
        "project" to "work", "milestone" to "work", "release" to "work", "architecture" to "work", "repo" to "work",
        "prefer" to "preference", "favorite" to "preference", "like" to "preference", "hate" to "preference", "dislike" to "preference",
        "friend" to "relationship", "sister" to "relationship", "brother" to "relationship", "family" to "relationship",
        "partner" to "relationship", "colleague" to "relationship", "mentor" to "relationship",
        "நண்பன்" to "relationship", "காபி" to "beverage", "चाय" to "beverage", "कॉफी" to "beverage"
    )

    fun embedInt8(text: String): ByteArray {
        val fVec = FloatArray(DIM)
        val norm = text.lowercase(Locale.US).replace(Regex("[^\\p{L}\\p{N}\\s_-]"), " ").trim()
        if (norm.isNotEmpty()) {
            val tokens = norm.split(Regex("\\s+")).filter { it.length >= 2 }
            for (tok in tokens) {
                addWeighted(fVec, tok, 1.0f)
                synonymBuckets[tok]?.let { anchor -> addWeighted(fVec, "SYN_$anchor", 0.85f) }
                if (tok.length >= 4) {
                    val stem = tok.take(tok.length - 1)
                    addWeighted(fVec, "ST_$stem", 0.55f)
                    for (i in 0..(tok.length - 3)) {
                        addWeighted(fVec, tok.substring(i, i + 3), 0.35f)
                    }
                }
            }
        }
        var sumSq = 0.0f
        for (v in fVec) sumSq += v * v
        val inv = if (sumSq > 1e-8f) 1.0f / sqrt(sumSq) else 1.0f
        val out = ByteArray(DIM)
        for (i in 0 until DIM) {
            val scaled = (fVec[i] * inv * 127.0f).roundToInt().coerceIn(-127, 127)
            out[i] = scaled.toByte()
        }
        return out
    }

    private fun addWeighted(vec: FloatArray, feature: String, weight: Float) {
        val h1 = (feature.hashCode() and 0x7fffffff) % DIM
        val sign = if (((feature.hashCode() ushr 16) and 1) == 0) 1.0f else -1.0f
        vec[h1] += sign * weight
    }

    fun cosineSimilarityInt8(a: ByteArray, b: ByteArray, bOffset: Int = 0): Float {
        if (a.size < DIM || b.size < bOffset + DIM) return 0f
        var dot = 0
        var normA = 0
        var normB = 0
        for (i in 0 until DIM) {
            val va = a[i].toInt()
            val vb = b[bOffset + i].toInt()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA.toFloat()) * sqrt(normB.toFloat())
        return if (denom > 1e-5f) (dot / denom).coerceIn(-1f, 1f) else 0f
    }
}

data class MnemosyneRetrievedMemory(
    val entity: MnemosyneMemoryEntity,
    val score: Double,
    val vectorScore: Double,
    val lexicalHit: Boolean,
    val isHistoricalSuperseded: Boolean
)

data class MnemosyneHybridQueryResult(
    val items: List<MnemosyneRetrievedMemory>,
    val latencyMs: Long,
    val corpusSize: Int,
    val ftsCandidates: Int,
    val vectorCandidates: Int,
    val historicalQuery: Boolean,
    val cacheHit: Boolean = false
)

data class MnemosyneMultiTurnSynthesis(
    val query: String,
    val distinctSessionCount: Int,
    val groundedMemories: List<MnemosyneRetrievedMemory>,
    val associatedMemories: List<MnemosyneMemoryEntity>,
    val hasContradictionHistory: Boolean,
    val abstentionRecommended: Boolean,
    val synthesizedContext: String
)

@Serializable
data class MnemosyneExportEnvelope(
    val exportedAtMs: Long,
    val count: Int,
    val records: List<MnemosyneExportRecord>
)

@Serializable
data class MnemosyneExportRecord(
    val id: String,
    val category: String,
    val logicalKey: String,
    val content: String,
    val entitiesCsv: String,
    val projectTag: String?,
    val provenance: String,
    val accessScope: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val isCurrentValid: Boolean
)

/**
 * MNEMOSYNE ULTRA — Durable Room + SQLite FTS4 + Contiguous INT8 Vector Hybrid Memory Engine.
 *
 * Supports all 8 NEURALIS memory types (Episodic, Semantic, Project, Preference, Procedural,
 * Prospective, Temporal, Explicit Correction), strict provenance, historical vs. current query
 * resolution, cloud privacy filtering, and cascading index/summary deletion.
 */
@Singleton
class MnemosyneUltraEngine @Inject constructor(
    private val dao: MnemosyneDao
) {
    private val cacheMutex = Mutex()
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    private val secretPatterns = listOf(
        Regex("""sk-[A-Za-z0-9_-]{12,}"""),
        Regex("""AIza[0-9A-Za-z_-]{20,}"""),
        Regex("""password\s*[:=]""", RegexOption.IGNORE_CASE)
    )

    // Flat contiguous warm index: N * 64 bytes -> scanning 10k-100k vectors with zero allocations.
    private class FlatVectorIndex {
        var ids: Array<String> = emptyArray()
        var validFlags: BooleanArray = BooleanArray(0)
        var cloudAllowedFlags: BooleanArray = BooleanArray(0)
        var confirmedFlags: BooleanArray = BooleanArray(0)
        var projectTags: Array<String?> = emptyArray()
        var updatedAtMs: LongArray = LongArray(0)
        var vectors: ByteArray = ByteArray(0)
        var size: Int = 0
        var idToSlot: HashMap<String, Int> = HashMap()
    }

    @Volatile
    private var warmIndex: FlatVectorIndex? = null

    private val mutationEpoch = AtomicLong(0L)
    private val queryCache = ConcurrentHashMap<String, MnemosyneHybridQueryResult>()

    suspend fun recordMemory(
        category: MnemosyneCategory,
        logicalKey: String,
        content: String,
        entities: List<String> = emptyList(),
        projectTag: String? = null,
        provenance: MemoryProvenance = MemoryProvenance.OWNER_CONFIRMED,
        confidence: Float = 1.0f,
        accessScope: MemoryAccessScope = MemoryAccessScope.ALL_ALLOWED_PROVIDERS,
        validFromMs: Long = System.currentTimeMillis(),
        validUntilMs: Long? = null,
        dueAtMs: Long? = null,
        sessionId: String? = null,
        supersedeSameKey: Boolean = category in setOf(
            MnemosyneCategory.PREFERENCE,
            MnemosyneCategory.EXPLICIT_CORRECTION,
            MnemosyneCategory.SEMANTIC,
            MnemosyneCategory.PROJECT
        )
    ): MnemosyneMemoryEntity? {
        val cleanContent = content.trim()
        if (cleanContent.isEmpty() || secretPatterns.any { it.containsMatchIn(cleanContent) }) {
            return null
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val emb = LocalSemanticEmbedder.embedInt8(
            "$logicalKey $cleanContent ${entities.joinToString(" ")} ${projectTag.orEmpty()}"
        )
        val entity = MnemosyneMemoryEntity(
            id = id,
            category = category.name,
            logicalKey = logicalKey.trim().lowercase(Locale.US),
            content = cleanContent,
            entitiesCsv = entities.joinToString(",") { it.trim() },
            projectTag = projectTag?.trim()?.takeIf { it.isNotEmpty() },
            provenance = provenance.name,
            confidence = confidence.coerceIn(0f, 1f),
            accessScope = accessScope.name,
            createdAtMs = now,
            updatedAtMs = now,
            validFromMs = validFromMs,
            validUntilMs = validUntilMs,
            dueAtMs = dueAtMs,
            isCurrentValid = true,
            supersededById = null,
            embeddingInt8 = emb,
            sessionId = sessionId
        )
        dao.upsertIndexedMemory(entity, supersedeSameKey = supersedeSameKey)
        invalidateWarmIndex()
        return entity
    }

    /**
     * Bulk-inserts prebuilt rows (used for corpus scaling benchmarks at 1k, 10k, 100k records).
     */
    suspend fun insertBatchForBenchmark(entities: List<MnemosyneMemoryEntity>) {
        val chunkSize = 500
        for (start in entities.indices step chunkSize) {
            val sub = entities.subList(start, minOf(start + chunkSize, entities.size))
            dao.upsertBatchIndexed(sub)
        }
        invalidateWarmIndex()
    }

    suspend fun ensureWarmIndexLoaded(): Int {
        if (warmIndex != null) return warmIndex!!.size
        return cacheMutex.withLock {
            warmIndex?.let { return@withLock it.size }
            val rows = dao.loadVectorProjections()
            val n = rows.size
            val idx = FlatVectorIndex().apply {
                ids = Array(n) { "" }
                validFlags = BooleanArray(n)
                cloudAllowedFlags = BooleanArray(n)
                confirmedFlags = BooleanArray(n)
                projectTags = arrayOfNulls(n)
                updatedAtMs = LongArray(n)
                vectors = ByteArray(n * LocalSemanticEmbedder.DIM)
                size = n
                idToSlot = HashMap(n * 2)
            }
            for (i in 0 until n) {
                val r = rows[i]
                idx.ids[i] = r.id
                idx.validFlags[i] = r.isCurrentValid && (r.validUntilMs == null || r.validUntilMs > System.currentTimeMillis())
                idx.cloudAllowedFlags[i] = r.accessScope != MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name
                idx.confirmedFlags[i] = r.provenance == MemoryProvenance.OWNER_CONFIRMED.name ||
                    r.provenance == MemoryProvenance.OWNER_CORRECTION.name
                idx.projectTags[i] = r.projectTag
                idx.updatedAtMs[i] = r.updatedAtMs
                idx.idToSlot[r.id] = i
                if (r.embeddingInt8.size >= LocalSemanticEmbedder.DIM) {
                    System.arraycopy(
                        r.embeddingInt8,
                        0,
                        idx.vectors,
                        i * LocalSemanticEmbedder.DIM,
                        LocalSemanticEmbedder.DIM
                    )
                }
            }
            warmIndex = idx
            n
        }
    }

    fun invalidateWarmIndex() {
        warmIndex = null
        mutationEpoch.incrementAndGet()
        queryCache.clear()
    }

    /**
     * Hybrid 2-stage retrieval combining SQLite FTS4 inverted search, flat INT8 vector scan,
     * structured priority records, temporal decay, confirmed provenance, and project affinity.
     */
    suspend fun queryHybrid(
        queryText: String,
        projectTag: String? = null,
        maxResults: Int = 6,
        allowLocalOnlyMemories: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): MnemosyneHybridQueryResult {
        val t0 = System.nanoTime()
        val epoch = mutationEpoch.get()
        val cacheKey = "$epoch|${queryText.trim().lowercase(Locale.US)}|${projectTag.orEmpty()}|$maxResults|$allowLocalOnlyMemories"
        queryCache[cacheKey]?.let { cached ->
            val hitMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(0L)
            return cached.copy(latencyMs = hitMs, cacheHit = true)
        }
        val corpusSize = ensureWarmIndexLoaded()
        val idx = warmIndex ?: return MnemosyneHybridQueryResult(emptyList(), 0L, 0, 0, 0, false)
        val historicalQuery = isHistoricalQuery(queryText)

        // Stage 1A: SQLite FTS4 candidate IDs
        val ftsTokens = buildFtsMatchQuery(queryText)
        val ftsIds = if (ftsTokens.isNotEmpty()) {
            runCatching { dao.searchFtsIds(ftsTokens, limit = 100) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val ftsSet = ftsIds.toHashSet()

        // Stage 1B: Contiguous INT8 embedding scan across flat ByteArray (no per-row allocations)
        val qVec = LocalSemanticEmbedder.embedInt8(queryText)
        var qNormSq = 0
        for (k in 0 until LocalSemanticEmbedder.DIM) {
            val v = qVec[k].toInt()
            qNormSq += v * v
        }
        val qNorm = sqrt(qNormSq.toFloat()).coerceAtLeast(1e-5f)

        val topK = 90
        val topSlots = IntArray(topK) { -1 }
        val topScores = DoubleArray(topK) { Double.NEGATIVE_INFINITY }
        var minTopIdx = 0
        var minTopVal = Double.NEGATIVE_INFINITY

        for (i in 0 until idx.size) {
            if (!historicalQuery && !idx.validFlags[i]) continue
            if (!allowLocalOnlyMemories && !idx.cloudAllowedFlags[i]) continue

            val baseOff = i * LocalSemanticEmbedder.DIM
            var dot = 0
            var rowNormSq = 0
            for (d in 0 until LocalSemanticEmbedder.DIM) {
                val qb = qVec[d].toInt()
                val rb = idx.vectors[baseOff + d].toInt()
                dot += qb * rb
                rowNormSq += rb * rb
            }
            val cos = if (rowNormSq > 0) (dot / (qNorm * sqrt(rowNormSq.toFloat()))).toDouble() else 0.0
            val ageHours = ((nowMs - idx.updatedAtMs[i]).coerceAtLeast(0L)) / 3_600_000.0
            val recency = exp(-ageHours / 720.0) // ~30-day gentle decay
            val provBoost = if (idx.confirmedFlags[i]) 0.14 else 0.0
            val projBoost = if (projectTag != null && projectTag.equals(idx.projectTags[i], ignoreCase = true)) 0.18 else 0.0
            val ftsBoost = if (idx.ids[i] in ftsSet) 0.28 else 0.0
            val validBoost = if (idx.validFlags[i]) 0.10 else -0.05

            val score = cos * 0.45 + ftsBoost + recency * 0.12 + provBoost + projBoost + validBoost
            if (score > minTopVal) {
                topSlots[minTopIdx] = i
                topScores[minTopIdx] = score
                // Find new smallest slot in topK
                var newMinIdx = 0
                var newMinVal = topScores[0]
                for (k in 1 until topK) {
                    if (topScores[k] < newMinVal) {
                        newMinVal = topScores[k]
                        newMinIdx = k
                    }
                }
                minTopIdx = newMinIdx
                minTopVal = newMinVal
            }
        }

        // Union top vector hits + FTS hits
        val candidateIds = LinkedHashSet<String>(topK + ftsIds.size)
        val scoreMap = HashMap<String, Pair<Double, Double>>(topK + ftsIds.size)
        for (k in 0 until topK) {
            val slot = topSlots[k]
            if (slot >= 0) {
                val id = idx.ids[slot]
                candidateIds.add(id)
                scoreMap[id] = topScores[k] to topScores[k]
            }
        }
        for (id in ftsIds) {
            candidateIds.add(id)
            if (id !in scoreMap) {
                scoreMap[id] = 0.35 to 0.0
            }
        }

        val fetched = if (candidateIds.isEmpty()) {
            emptyList()
        } else {
            dao.getByIds(candidateIds.take(150)).filter { row ->
                val scopeOk = allowLocalOnlyMemories || row.accessScope != MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name
                val validityOk = historicalQuery || (row.isCurrentValid && (row.validUntilMs == null || row.validUntilMs > nowMs))
                scopeOk && validityOk
            }
        }

        val ranked = fetched.map { row ->
            val computedCos = LocalSemanticEmbedder.cosineSimilarityInt8(qVec, row.embeddingInt8).toDouble()
            val ageHours = ((nowMs - row.updatedAtMs).coerceAtLeast(0L)) / 3_600_000.0
            val recency = exp(-ageHours / 720.0)
            val confirmed = row.provenance == MemoryProvenance.OWNER_CONFIRMED.name ||
                row.provenance == MemoryProvenance.OWNER_CORRECTION.name
            val provBoost = if (confirmed) 0.14 else 0.0
            val projBoost = if (projectTag != null && projectTag.equals(row.projectTag, ignoreCase = true)) 0.18 else 0.0
            val ftsHit = row.id in ftsSet
            val ftsBoost = if (ftsHit) 0.28 else 0.0
            val validBoost = if (row.isCurrentValid) 0.10 else -0.05
            val catBoost = if (row.category == MnemosyneCategory.EXPLICIT_CORRECTION.name ||
                row.category == MnemosyneCategory.PREFERENCE.name
            ) 0.08 else 0.0
            val finalScore = computedCos * 0.45 + ftsBoost + recency * 0.12 + provBoost + projBoost + validBoost + catBoost
            MnemosyneRetrievedMemory(
                entity = row,
                score = finalScore,
                vectorScore = computedCos,
                lexicalHit = ftsHit,
                isHistoricalSuperseded = !row.isCurrentValid
            )
        }.sortedByDescending { it.score }
            .take(maxResults)

        val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        val result = MnemosyneHybridQueryResult(
            items = ranked,
            latencyMs = elapsedMs,
            corpusSize = corpusSize,
            ftsCandidates = ftsIds.size,
            vectorCandidates = topSlots.count { it >= 0 },
            historicalQuery = historicalQuery,
            cacheHit = false
        )
        if (queryCache.size > 64) {
            queryCache.clear()
        }
        queryCache[cacheKey] = result
        return result
    }

    /**
     * Edits an existing memory record cleanly (updating SQLite, FTS4, INT8 embedding, and caches).
     */
    suspend fun editMemory(
        id: String,
        newContent: String,
        newCategory: MnemosyneCategory? = null,
        newProjectTag: String? = null
    ): MnemosyneMemoryEntity? {
        val clean = newContent.trim()
        if (clean.isEmpty() || secretPatterns.any { it.containsMatchIn(clean) }) return null
        val existing = dao.getById(id) ?: return null
        val cat = newCategory?.name ?: existing.category
        val proj = if (newProjectTag != null) newProjectTag.trim().takeIf { it.isNotEmpty() } else existing.projectTag
        val newEmb = LocalSemanticEmbedder.embedInt8("${existing.logicalKey} $clean ${existing.entitiesCsv} ${proj.orEmpty()}")
        val updated = existing.copy(
            category = cat,
            content = clean,
            projectTag = proj,
            provenance = MemoryProvenance.OWNER_CORRECTION.name,
            updatedAtMs = System.currentTimeMillis(),
            embeddingInt8 = newEmb
        )
        dao.upsertIndexedMemory(updated, supersedeSameKey = false)
        invalidateWarmIndex()
        return updated
    }

    /**
     * Soft-forgets a memory (excluded from active retrieval while remaining auditable via historical queries).
     */
    suspend fun softForgetMemory(id: String): Boolean {
        val existing = dao.getById(id) ?: return false
        val now = System.currentTimeMillis()
        val forgotten = existing.copy(
            isCurrentValid = false,
            validUntilMs = now,
            updatedAtMs = now
        )
        dao.upsertIndexedMemory(forgotten, supersedeSameKey = false)
        invalidateWarmIndex()
        return true
    }

    /**
     * Records a bidirectional contextual association between two memories without altering SQLite schema v12.
     */
    suspend fun associateMemories(sourceId: String, targetId: String, relationLabel: String): Boolean {
        val src = dao.getById(sourceId) ?: return false
        val dst = dao.getById(targetId) ?: return false
        val tagSrc = "rel:${relationLabel.trim()}:${dst.id}"
        val tagDst = "rel:${relationLabel.trim()}:${src.id}"
        val srcEntities = (src.entitiesCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() } + tagSrc).distinct().joinToString(",")
        val dstEntities = (dst.entitiesCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() } + tagDst).distinct().joinToString(",")
        val now = System.currentTimeMillis()
        dao.upsertIndexedMemory(src.copy(entitiesCsv = srcEntities, updatedAtMs = now), supersedeSameKey = false)
        dao.upsertIndexedMemory(dst.copy(entitiesCsv = dstEntities, updatedAtMs = now), supersedeSameKey = false)
        invalidateWarmIndex()
        return true
    }

    /**
     * Multi-conversation grounded synthesis with anti-fabrication abstention guard.
     * Prevents hallucinated recollections when no verified memory reaches similarity/relevance threshold.
     */
    suspend fun synthesizeMultiConversationContext(
        query: String,
        allowLocalOnlyMemories: Boolean = true,
        maxResults: Int = 6,
        minGroundingScore: Double = 0.35
    ): MnemosyneMultiTurnSynthesis {
        val res = queryHybrid(
            queryText = query,
            maxResults = maxResults,
            allowLocalOnlyMemories = allowLocalOnlyMemories
        )
        val stopWords = setOf("what", "was", "were", "does", "did", "when", "where", "which", "who", "whom", "the", "a", "an", "in", "on", "of", "for", "and", "or", "is", "are", "zarro", "zarros", "ame", "ameila", "now")
        val contentTokens = query.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stopWords }
        val grounded = res.items.filter { hit ->
            val textBlob = "${hit.entity.content} ${hit.entity.entitiesCsv} ${hit.entity.logicalKey} ${hit.entity.projectTag.orEmpty()}".lowercase(Locale.US)
            val topicTokenOverlap = contentTokens.any { tok -> textBlob.contains(tok) }
            hit.score >= minGroundingScore && (topicTokenOverlap || hit.vectorScore >= 0.32)
        }
        val assocIds = grounded.flatMap { hit ->
            hit.entity.entitiesCsv.split(',')
                .map { it.trim() }
                .filter { it.startsWith("rel:") }
                .mapNotNull { it.substringAfterLast(':').takeIf { id -> id.isNotBlank() } }
        }.distinct().filter { id -> grounded.none { it.entity.id == id } }
        val associated = if (assocIds.isEmpty()) emptyList() else dao.getByIds(assocIds.take(10)).filter { row ->
            row.isCurrentValid && (allowLocalOnlyMemories || row.accessScope != MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name)
        }
        val sessionCount = grounded.mapNotNull { it.entity.sessionId }.distinct().size.coerceAtLeast(if (grounded.isNotEmpty()) 1 else 0)
        val hasContradictions = grounded.any { it.isHistoricalSuperseded }
        val abstain = grounded.isEmpty()
        val summary = if (abstain) {
            "NO_VERIFIED_MEMORY_MATCH"
        } else {
            val primaryLines = grounded.joinToString("\n") { hit ->
                val stateLabel = if (hit.isHistoricalSuperseded) "SUPERSEDED" else hit.entity.category
                "- [$stateLabel|${hit.entity.provenance}] ${hit.entity.content}"
            }
            val linkedLines = if (associated.isEmpty()) "" else {
                "\nLinked context:\n" + associated.joinToString("\n") { "- [${it.category}] ${it.content}" }
            }
            primaryLines + linkedLines
        }
        return MnemosyneMultiTurnSynthesis(
            query = query,
            distinctSessionCount = sessionCount,
            groundedMemories = grounded,
            associatedMemories = associated,
            hasContradictionHistory = hasContradictions,
            abstentionRecommended = abstain,
            synthesizedContext = summary
        )
    }

    suspend fun deleteMemoryAndIndexes(id: String) {
        dao.cascadeDeleteMemory(id)
        invalidateWarmIndex()
    }

    suspend fun wipeAllMemories() {
        dao.wipeAllWithIndexes()
        invalidateWarmIndex()
    }

    suspend fun updateProjectSummary(projectTag: String, summaryText: String, sourceCount: Int, localOnly: Boolean) {
        dao.insertSummary(
            MnemosyneSummaryEntity(
                summaryKey = "proj_${projectTag.lowercase(Locale.US)}",
                projectTag = projectTag,
                summaryText = summaryText,
                sourceCount = sourceCount,
                updatedAtMs = System.currentTimeMillis(),
                localOnlyRestricted = localOnly
            )
        )
    }

    suspend fun exportAllJson(): String {
        val all = dao.getAll().map {
            MnemosyneExportRecord(
                id = it.id,
                category = it.category,
                logicalKey = it.logicalKey,
                content = it.content,
                entitiesCsv = it.entitiesCsv,
                projectTag = it.projectTag,
                provenance = it.provenance,
                accessScope = it.accessScope,
                createdAtMs = it.createdAtMs,
                updatedAtMs = it.updatedAtMs,
                isCurrentValid = it.isCurrentValid
            )
        }
        return json.encodeToString(
            MnemosyneExportEnvelope(
                exportedAtMs = System.currentTimeMillis(),
                count = all.size,
                records = all
            )
        )
    }

    /**
     * Restores exported MNEMOSYNE records into Room (FTS4 + embeddings) cleanly.
     * By default ([overwriteNewerOwnerKnowledge] = false), skips imported entries whose
     * local existing record has a strictly newer `updatedAtMs` so stale backups cannot
     * silently overwrite recent owner corrections or confirmed knowledge.
     */
    suspend fun restoreExportJson(
        payload: String,
        overwriteNewerOwnerKnowledge: Boolean = false
    ): Int {
        val env = json.decodeFromString(MnemosyneExportEnvelope.serializer(), payload)
        if (env.records.isEmpty()) return 0
        val existingById = if (overwriteNewerOwnerKnowledge) emptyMap() else dao.getAll().associateBy { it.id }
        val existingLatestByKey = if (overwriteNewerOwnerKnowledge) {
            emptyMap()
        } else {
            dao.getAll()
                .filter { it.isCurrentValid && it.logicalKey.isNotBlank() }
                .groupBy { it.logicalKey }
                .mapValues { (_, list) -> list.maxOf { it.updatedAtMs } }
        }
        val entities = env.records.mapNotNull { rec ->
            if (!overwriteNewerOwnerKnowledge) {
                val idNewer = existingById[rec.id]?.let { it.updatedAtMs > rec.updatedAtMs } == true
                val keyNewer = existingLatestByKey[rec.logicalKey]?.let { it > rec.updatedAtMs } == true
                if (idNewer || keyNewer) return@mapNotNull null
            }
            val vec = LocalSemanticEmbedder.embedInt8("${rec.logicalKey} ${rec.content}")
            MnemosyneMemoryEntity(
                id = rec.id,
                category = rec.category,
                logicalKey = rec.logicalKey,
                content = rec.content,
                entitiesCsv = rec.entitiesCsv,
                projectTag = rec.projectTag,
                provenance = rec.provenance,
                confidence = if (rec.provenance == MemoryProvenance.OWNER_CORRECTION.name) 1.0f else 0.9f,
                accessScope = rec.accessScope,
                embeddingInt8 = vec,
                createdAtMs = rec.createdAtMs,
                updatedAtMs = rec.updatedAtMs,
                validFromMs = rec.createdAtMs,
                isCurrentValid = rec.isCurrentValid
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertBatchIndexed(entities)
            invalidateWarmIndex()
        }
        return entities.size
    }

    /**
     * Automatically persists durable explicit preferences, corrections, project decisions, or
     * commitments detected directly in Zarro's messages (Section 05 Memory Learning -> immediate effect).
     */
    suspend fun ingestUserTurn(userText: String, sessionId: String, activeProjectTag: String? = null) {
        val trimmed = userText.trim()
        if (trimmed.length < 6) return
        val lower = trimmed.lowercase(Locale.US)

        when {
            lower.contains("actually ") || lower.contains("correction:") || lower.contains("no, my ") || lower.contains("i switched to ") || lower.contains("now i prefer ") -> {
                val key = extractTopicKey(lower)
                recordMemory(
                    category = MnemosyneCategory.EXPLICIT_CORRECTION,
                    logicalKey = key,
                    content = trimmed,
                    projectTag = activeProjectTag,
                    provenance = MemoryProvenance.OWNER_CORRECTION,
                    sessionId = sessionId,
                    supersedeSameKey = true
                )
            }
            lower.contains("my favorite") ||
                lower.contains("i prefer") ||
                lower.contains("call me ") ||
                lower.contains("remember that") ||
                lower.contains("remember my ") ||
                lower.startsWith("remember ") ||
                lower.startsWith("please remember ") ||
                lower.contains("i always ") -> {
                val key = extractTopicKey(lower)
                recordMemory(
                    category = MnemosyneCategory.PREFERENCE,
                    logicalKey = key,
                    content = trimmed,
                    projectTag = activeProjectTag,
                    provenance = MemoryProvenance.OWNER_CONFIRMED,
                    sessionId = sessionId,
                    supersedeSameKey = true
                )
            }
            lower.contains("project ") || lower.contains("milestone ") || lower.contains("decided to ") -> {
                val key = extractTopicKey(lower)
                recordMemory(
                    category = MnemosyneCategory.PROJECT,
                    logicalKey = key,
                    content = trimmed,
                    projectTag = activeProjectTag ?: "AME",
                    provenance = MemoryProvenance.OWNER_CONFIRMED,
                    sessionId = sessionId,
                    supersedeSameKey = true
                )
            }
        }
    }

    private fun extractTopicKey(lowerText: String): String {
        val stop = setOf("my", "i", "the", "a", "an", "to", "is", "are", "was", "actually", "now", "please", "remember", "that", "that's")
        val significant = lowerText
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stop }
            .take(4)
        return if (significant.isEmpty()) "general_${abs(lowerText.hashCode())}" else significant.joinToString("_")
    }

    private fun isHistoricalQuery(query: String): Boolean {
        val l = query.lowercase(Locale.US)
        return l.contains("used to") || l.contains("previously") || l.contains("earlier preference") ||
            l.contains("before i switched") || l.contains("old preference") || l.contains("history of")
    }

    private fun buildFtsMatchQuery(raw: String): String {
        val tokens = raw.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .distinct()
            .take(8)
        return tokens.joinToString(" OR ") { tok ->
            // FTS4 tokenizer indexes ASCII reliably; skip pure non-ASCII glob if empty, otherwise prefix-match
            val ascii = tok.replace(Regex("[^a-z0-9]"), "")
            if (ascii.length >= 2) "$ascii*" else tok
        }.trim()
    }
}
