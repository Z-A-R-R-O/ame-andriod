package com.opendroid.ai.core.cognition

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.db.dao.MacroDao
import com.opendroid.ai.data.db.entities.MacroEntity
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PROJECT EVOLUTION — Unified Adaptive Personal Intelligence Subsystem Coordinator.
 *
 * Unifies:
 * - MNEMOSYNE: Persistent long-term semantic/episodic/procedural memory
 * - CURIOSITY: Confidence-aware knowledge-gap detection & follow-up proposals
 * - MENTOR: Direct owner teaching (facts, corrections, preferences, step-by-step procedures)
 * - CODEX: Persistent procedural skills backed by Room `macros` + versioned execution ledger
 * - SCHOLAR: Privacy-gated web/Chrome research & offline Gemma distillation
 * - ASCENSION: Measurable performance telemetry & bounded self-improvement proposals
 * - NEURALIS X: Honest adapter gatekeeping (656-param auxiliary LoRA vs desktop Gemma 4 PEFT checkpoints,
 *   held-out evaluation gate, before/after comparison, and automatic rollback)
 * - DREAM: Resource-aware consolidation only during safe idle windows
 */

@Serializable
enum class GapStatus {
    OPEN,
    RESOLVED_BY_MENTOR,
    RESOLVED_BY_SCHOLAR,
    DISMISSED
}

@Serializable
data class CuriosityGapRecord(
    val id: String = UUID.randomUUID().toString(),
    val topic: String,
    val userQuery: String,
    val reason: String,
    val suggestedQuestion: String,
    val confidence: Float,
    val status: GapStatus = GapStatus.OPEN,
    val createdAtMs: Long = System.currentTimeMillis(),
    val resolvedAtMs: Long? = null,
    val resolutionSummary: String? = null
)

@Serializable
data class CodexSkillRecord(
    val id: String,
    val name: String,
    val triggerPhrase: String,
    val steps: List<PlanStep>,
    val source: String = "MENTOR",
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastExecutedAtMs: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class ScholarResearchNote(
    val id: String = UUID.randomUUID().toString(),
    val query: String,
    val sourceUrl: String,
    val extractedSummary: String,
    val distilledByModelId: String,
    val persistedMemoryId: String? = null,
    val fetchedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class AscensionOutcomeRecord(
    val id: String = UUID.randomUUID().toString(),
    val modelId: String,
    val providerName: String,
    val latencyMs: Long,
    val succeeded: Boolean,
    val ownerCorrected: Boolean = false,
    val codexSkillId: String? = null,
    val recordedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class AscensionProposal(
    val id: String = UUID.randomUUID().toString(),
    val area: String,
    val recommendation: String,
    val metricBefore: String,
    val metricAfterTarget: String,
    val applied: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class NeuralisXEvalRecord(
    val checkpointId: String,
    val checkpointKind: String, // "AUXILIARY_STYLE_LORA_656P" or "EXTERNAL_GEMMA4_PEFT_LORA"
    val baseModelId: String,
    val sha256: String,
    val heldOutBaselineScore: Float,
    val heldOutCandidateScore: Float,
    val accepted: Boolean,
    val rolledBack: Boolean = false,
    val note: String = "",
    val evaluatedAtMs: Long = System.currentTimeMillis()
)

data class EvolutionSnapshot(
    val openCuriosityGaps: Int = 0,
    val codexSkillCount: Int = 0,
    val scholarNoteCount: Int = 0,
    val ascensionProposals: Int = 0,
    val activeNeuralGateAccepted: Boolean? = null,
    val lastDreamReport: DreamMaintenanceReport? = null
)

/**
 * Pure Kotlin persistent store for EVOLUTION state files under `files/evolution/`.
 * Keeps all learned artifacts cleanly decoupled from transient caches so they survive
 * process death, reboot, app upgrades, and model switches.
 */
class EvolutionFileStore(val rootDir: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val gapsFile = File(rootDir, "curiosity_gaps.json")
    private val codexFile = File(rootDir, "codex_skills.json")
    private val scholarFile = File(rootDir, "scholar_notes.json")
    private val outcomesFile = File(rootDir, "ascension_outcomes.json")
    private val proposalsFile = File(rootDir, "ascension_proposals.json")
    private val neuralFile = File(rootDir, "neuralis_x_evals.json")

    @Synchronized
    fun loadGaps(): List<CuriosityGapRecord> = readList(gapsFile)

    @Synchronized
    fun saveGaps(items: List<CuriosityGapRecord>) = writeList(gapsFile, items.take(200))

    @Synchronized
    fun loadCodex(): List<CodexSkillRecord> = readList(codexFile)

    @Synchronized
    fun saveCodex(items: List<CodexSkillRecord>) = writeList(codexFile, items.take(250))

    @Synchronized
    fun loadScholarNotes(): List<ScholarResearchNote> = readList(scholarFile)

    @Synchronized
    fun saveScholarNotes(items: List<ScholarResearchNote>) = writeList(scholarFile, items.take(150))

    @Synchronized
    fun loadOutcomes(): List<AscensionOutcomeRecord> = readList(outcomesFile)

    @Synchronized
    fun saveOutcomes(items: List<AscensionOutcomeRecord>) = writeList(outcomesFile, items.takeLast(300))

    @Synchronized
    fun loadProposals(): List<AscensionProposal> = readList(proposalsFile)

    @Synchronized
    fun saveProposals(items: List<AscensionProposal>) = writeList(proposalsFile, items.take(80))

    @Synchronized
    fun loadNeuralEvals(): List<NeuralisXEvalRecord> = readList(neuralFile)

    @Synchronized
    fun saveNeuralEvals(items: List<NeuralisXEvalRecord>) = writeList(neuralFile, items.take(60))

    private inline fun <reified T> readList(file: File): List<T> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<T>>(file.readText()) }.getOrDefault(emptyList())
    }

    private inline fun <reified T> writeList(file: File, items: List<T>) {
        rootDir.mkdirs()
        file.writeText(json.encodeToString(items))
    }
}

@Singleton
class EvolutionEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mnemosyne: MnemosyneUltraEngine,
    private val macroDao: MacroDao,
    private val originLocalEngine: OriginLocalEngine,
    private val dreamConsolidator: DreamConsolidator,
    private val settingsRepository: SettingsRepository,
    private val okHttpClient: OkHttpClient
) {
    val fileStore = EvolutionFileStore(File(context.filesDir, "evolution"))
    private val learnDir: File get() = File(context.filesDir, "origin_learn")
    private val json = Json { ignoreUnknownKeys = true }

    private val _snapshot = MutableStateFlow(computeSnapshot())
    val snapshot: StateFlow<EvolutionSnapshot> = _snapshot.asStateFlow()

    // ── CURIOSITY: Knowledge-gap detection ────────────────────────────────────

    /**
     * Detects genuine knowledge or capability gaps from low memory coverage, explicit uncertainty
     * markers in Gemma/model output, or unresolved references, persisting actionable follow-ups.
     */
    suspend fun evaluateCuriosityGap(
        userQuery: String,
        retrievedMemories: List<MnemosyneRetrievedMemory>,
        modelReply: String? = null,
        privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD
    ): CuriosityGapRecord? {
        val clean = userQuery.trim()
        if (clean.length < 4) return null
        // Never persist secret-like payloads as gaps
        if (clean.contains("sk-", ignoreCase = true) || clean.contains("password", ignoreCase = true)) {
            return null
        }

        val lowMemoryCoverage = retrievedMemories.isEmpty() ||
            retrievedMemories.none { it.score >= 0.48f }
        val uncertaintyMarkers = listOf(
            "i don't know", "not sure", "i haven't learned", "don't remember",
            "cannot find", "missing information", "what does that mean"
        )
        val modelUncertain = modelReply?.let { reply ->
            uncertaintyMarkers.any { reply.contains(it, ignoreCase = true) }
        } ?: false

        val questionLike = clean.contains("?") ||
            clean.lowercase(Locale.US).startsWith("what ") ||
            clean.lowercase(Locale.US).startsWith("who ") ||
            clean.lowercase(Locale.US).startsWith("how ") ||
            clean.lowercase(Locale.US).startsWith("remember my ")

        if (!modelUncertain && !(lowMemoryCoverage && questionLike)) {
            return null
        }

        val topicTokens = clean.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}\\s_-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 }
            .distinct()
            .take(4)
        val topic = topicTokens.joinToString(" ").ifBlank { clean.take(40) }
        val existingOpen = fileStore.loadGaps().firstOrNull {
            it.status == GapStatus.OPEN && it.topic.equals(topic, ignoreCase = true)
        }
        if (existingOpen != null) return existingOpen

        val question = if (modelUncertain) {
            "Hey Zarro, I realized I don't know \"$topic\" yet — want to teach me or should I look it up?"
        } else {
            "Want me to remember details about \"$topic\" for next time?"
        }
        val gap = CuriosityGapRecord(
            topic = topic,
            userQuery = clean.take(240),
            reason = if (modelUncertain) "Model signaled uncertainty" else "Low MNEMOSYNE retrieval coverage",
            suggestedQuestion = question,
            confidence = if (modelUncertain) 0.85f else 0.62f
        )
        val updated = listOf(gap) + fileStore.loadGaps()
        fileStore.saveGaps(updated)
        if (privacyRequirement == PrivacyRequirement.STANDARD) {
            mnemosyne.recordMemory(
                category = MnemosyneCategory.EPISODIC,
                logicalKey = "curiosity:gap:${topic.take(36)}",
                content = "Open knowledge gap detected: $topic (${gap.reason})",
                provenance = MemoryProvenance.SYSTEM_TOOL,
                accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD
            )
        }
        refreshSnapshot()
        return gap
    }

    // ── MENTOR: Direct Manual Teaching ────────────────────────────────────────

    /**
     * Records direct manual instruction from Zarro as an authoritative confirmed memory,
     * resolves matching open CURIOSITY gaps, and optionally stages sanitized preference pairs
     * for NEURALIS X if opt-in is enabled.
     */
    suspend fun teachFactOrCorrection(
        logicalKey: String,
        factContent: String,
        category: MnemosyneCategory = MnemosyneCategory.EXPLICIT_CORRECTION,
        projectTag: String? = null,
        localOnly: Boolean = true,
        preferredReplyHint: String? = null
    ): Boolean {
        val stored = mnemosyne.recordMemory(
            category = category,
            logicalKey = logicalKey,
            content = factContent,
            projectTag = projectTag,
            provenance = MemoryProvenance.OWNER_CORRECTION,
            confidence = 1.0f,
            accessScope = if (localOnly) MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD else MemoryAccessScope.ALL_ALLOWED_PROVIDERS,
            supersedeSameKey = true
        ) ?: return false

        resolveMatchingGaps(
            matchText = "$logicalKey $factContent",
            status = GapStatus.RESOLVED_BY_MENTOR,
            summary = factContent.take(180)
        )

        val cfg = settingsRepository.llmConfig.first()
        if (cfg.originDatasetOptIn && !preferredReplyHint.isNullOrBlank()) {
            OriginLearnManager(learnDir).datasetStore.addOrUpdate(
                OriginDatasetItem(
                    inputText = logicalKey,
                    preferredResponseHint = preferredReplyHint,
                    targetClass = OriginTrainingClass.CONCISE_DIRECT,
                    contradictionGroup = logicalKey.lowercase(Locale.US)
                ),
                maxItems = cfg.originMaxDatasetItems
            )
        }
        refreshSnapshot()
        return stored.id.isNotBlank()
    }

    // ── CODEX: Persistent Learned Procedural Skills ───────────────────────────

    /**
     * Teaches and persists a reusable procedural skill into BOTH Room `macros` table and
     * `evolution/codex_skills.json`, surviving process death, reboot, app upgrades, and model switches.
     */
    suspend fun teachProceduralSkill(
        skillName: String,
        triggerPhrase: String,
        steps: List<PlanStep>,
        source: String = "MENTOR"
    ): CodexSkillRecord? {
        if (skillName.isBlank() || triggerPhrase.isBlank() || steps.isEmpty()) return null
        val id = "codex_${skillName.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')}"
        val normalizedTrigger = triggerPhrase.trim().lowercase(Locale.US)
        val stepsJson = json.encodeToString(steps)

        macroDao.insertMacro(
            MacroEntity(
                id = id,
                name = skillName.trim(),
                trigger = normalizedTrigger,
                stepsJson = stepsJson,
                isSystem = false,
                isEnabled = true
            )
        )
        val existing = fileStore.loadCodex().firstOrNull { it.id == id }
        val record = CodexSkillRecord(
            id = id,
            name = skillName.trim(),
            triggerPhrase = normalizedTrigger,
            steps = steps,
            source = source,
            successCount = existing?.successCount ?: 0,
            failureCount = existing?.failureCount ?: 0,
            lastExecutedAtMs = existing?.lastExecutedAtMs ?: 0L,
            updatedAtMs = System.currentTimeMillis()
        )
        val updated = listOf(record) + fileStore.loadCodex().filterNot { it.id == id }
        fileStore.saveCodex(updated)

        mnemosyne.recordMemory(
            category = MnemosyneCategory.PROCEDURAL,
            logicalKey = "codex:$id",
            content = "Learned skill '${record.name}' on trigger '$normalizedTrigger' (${steps.size} steps)",
            provenance = MemoryProvenance.OWNER_CONFIRMED,
            confidence = 1.0f,
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD,
            supersedeSameKey = true
        )
        resolveMatchingGaps(
            matchText = "$skillName $normalizedTrigger",
            status = GapStatus.RESOLVED_BY_MENTOR,
            summary = "Learned procedural CODEX skill '${record.name}'"
        )
        refreshSnapshot()
        return record
    }

    /**
     * Resolves matching learned skill directly from Room `macros` + CODEX ledger regardless of
     * which AI model/provider is currently active.
     */
    suspend fun matchCodexSkill(query: String): CodexSkillRecord? {
        val norm = query.trim().lowercase(Locale.US)
        if (norm.isBlank()) return null
        val dbMacros = macroDao.getAllMacros().filter { it.isEnabled }
        val codexMap = fileStore.loadCodex().associateBy { it.id }

        val hit = dbMacros.firstOrNull { macro ->
            norm.contains(macro.trigger.lowercase(Locale.US)) ||
                norm.contains(macro.name.lowercase(Locale.US))
        } ?: return null

        val steps = runCatching { json.decodeFromString<List<PlanStep>>(hit.stepsJson) }
            .getOrDefault(emptyList())
        return codexMap[hit.id]?.copy(steps = steps.ifEmpty { codexMap[hit.id]?.steps.orEmpty() })
            ?: CodexSkillRecord(
                id = hit.id,
                name = hit.name,
                triggerPhrase = hit.trigger,
                steps = steps
            )
    }

    fun recordSkillOutcome(skillId: String, succeeded: Boolean) {
        val list = fileStore.loadCodex().map { rec ->
            if (rec.id == skillId) {
                rec.copy(
                    successCount = rec.successCount + if (succeeded) 1 else 0,
                    failureCount = rec.failureCount + if (succeeded) 0 else 1,
                    lastExecutedAtMs = System.currentTimeMillis(),
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                rec
            }
        }
        fileStore.saveCodex(list)
        refreshSnapshot()
    }

    // ── SCHOLAR: Authorized Chrome & Resource Research ────────────────────────

    fun buildOpenInChromeIntent(url: String): Intent =
        Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /**
     * Fetches public authorized resource text via OkHttp, summarizes/distills it locally using
     * Gemma 4 E2B (or offline fallback), persists distilled findings in MNEMOSYNE, and closes
     * matching open CURIOSITY gaps. Blocked strictly for STRICT_LOCAL/offline privacy modes.
     */
    suspend fun researchResourceAndDistill(
        query: String,
        url: String,
        privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD,
        summarizeWithLocalModel: Boolean = true
    ): Result<ScholarResearchNote> = withContext(Dispatchers.IO) {
        if (privacyRequirement != PrivacyRequirement.STANDARD) {
            return@withContext Result.failure(
                IllegalStateException("SCHOLAR external fetch blocked under ${privacyRequirement.name} privacy guard.")
            )
        }
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Unsupported SCHOLAR URL scheme."))
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AME-Scholar/1.0")
            .build()
        val rawBody = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
        }.getOrElse { return@withContext Result.failure(it) }

        val plainText = rawBody
            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(2_500)
        if (plainText.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Empty extractable text at $url"))
        }

        val activeSpec = originLocalEngine.resolvePreferredInstalledModel()
        var modelUsed = activeSpec?.id ?: "extractive-local"
        val distilled = if (summarizeWithLocalModel && activeSpec != null) {
            runCatching {
                val (env, _) = originLocalEngine.streamAndMeasure(
                    promptText = "Summarize accurately in 2 concise sentences for query '$query':\n$plainText",
                    systemPrompt = "You are Ameila distilling verified factual notes for Zarro. Be concise and factual.",
                    messages = listOf(
                        ChatMessage(
                            id = "scholar_${System.currentTimeMillis()}",
                            text = "Summarize accurately in 2 concise sentences for query '$query':\n$plainText",
                            sender = ChatMessage.Sender.USER
                        )
                    ),
                    modelId = activeSpec.id
                )
                env.displayText.trim()
            }.getOrElse {
                modelUsed = "extractive-fallback"
                plainText.take(360)
            }
        } else {
            plainText.take(360)
        }

        val mem = mnemosyne.recordMemory(
            category = MnemosyneCategory.SEMANTIC,
            logicalKey = "scholar:${query.trim().lowercase(Locale.US).take(40)}",
            content = "$distilled (Source: $url)",
            provenance = MemoryProvenance.SYSTEM_TOOL,
            confidence = 0.88f,
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD
        )
        val note = ScholarResearchNote(
            query = query,
            sourceUrl = url,
            extractedSummary = distilled,
            distilledByModelId = modelUsed,
            persistedMemoryId = mem?.id
        )
        fileStore.saveScholarNotes(listOf(note) + fileStore.loadScholarNotes())
        resolveMatchingGaps(
            matchText = query,
            status = GapStatus.RESOLVED_BY_SCHOLAR,
            summary = distilled.take(180)
        )
        refreshSnapshot()
        Result.success(note)
    }

    // ── ASCENSION: Performance-Based Self-Improvement ─────────────────────────

    fun recordTurnOutcome(
        modelId: String,
        providerName: String,
        latencyMs: Long,
        succeeded: Boolean,
        ownerCorrected: Boolean = false,
        codexSkillId: String? = null
    ): List<AscensionProposal> {
        val next = fileStore.loadOutcomes() + AscensionOutcomeRecord(
            modelId = modelId,
            providerName = providerName,
            latencyMs = latencyMs,
            succeeded = succeeded,
            ownerCorrected = ownerCorrected,
            codexSkillId = codexSkillId
        )
        fileStore.saveOutcomes(next)

        val proposals = evaluateAscensionProposals(next)
        if (proposals.isNotEmpty()) {
            fileStore.saveProposals(proposals)
        }
        refreshSnapshot()
        return proposals
    }

    private fun evaluateAscensionProposals(outcomes: List<AscensionOutcomeRecord>): List<AscensionProposal> {
        if (outcomes.size < 3) return fileStore.loadProposals()
        val recent = outcomes.takeLast(20)
        val existing = fileStore.loadProposals().toMutableList()

        val meanLatency = recent.map { it.latencyMs }.average()
        if (meanLatency > 3_500.0 && existing.none { it.area == "CONVERSATION_LATENCY" }) {
            existing.add(
                0,
                AscensionProposal(
                    area = "CONVERSATION_LATENCY",
                    recommendation = "Prefer prewarmed Gemma 4 E2B INSTANT profile & CODEX fast-path shortcuts on recurring commands.",
                    metricBefore = "${meanLatency.toLong()} ms mean latency",
                    metricAfterTarget = "< 2000 ms warm response onset"
                )
            )
        }

        val correctionRate = recent.count { it.ownerCorrected }.toFloat() / recent.size
        if (correctionRate >= 0.25f && existing.none { it.area == "ACCURACY_MENTOR_GAP" }) {
            existing.add(
                0,
                AscensionProposal(
                    area = "ACCURACY_MENTOR_GAP",
                    recommendation = "Elevated correction rate detected: prioritize MNEMOSYNE OWNER_CORRECTION retrieval boost & desktop PEFT calibration.",
                    metricBefore = "${(correctionRate * 100).toInt()}% owner corrections",
                    metricAfterTarget = "< 10% correction rate"
                )
            )
        }
        return existing
    }

    // ── NEURALIS X: Honest Verification, Held-Out Eval & Rollback Gate ────────

    /**
     * Evaluates an imported external Gemma 4 LoRA/PEFT bundle (or local auxiliary adapter)
     * strictly against held-out baseline vs candidate metrics. Never promotes a regressing
     * checkpoint, and logs SHA-256 + honest component scope.
     */
    fun verifyAndGateNeuralCheckpoint(
        checkpointId: String,
        checkpointFile: File,
        checkpointKind: String,
        baseModelId: String,
        heldOutBaselineScore: Float,
        heldOutCandidateScore: Float,
        note: String = ""
    ): NeuralisXEvalRecord {
        val sha = if (checkpointFile.exists()) sha256Hex(checkpointFile) else ""
        val accepted = checkpointFile.exists() &&
            sha.isNotBlank() &&
            heldOutCandidateScore >= heldOutBaselineScore

        val record = NeuralisXEvalRecord(
            checkpointId = checkpointId,
            checkpointKind = checkpointKind,
            baseModelId = baseModelId,
            sha256 = sha,
            heldOutBaselineScore = heldOutBaselineScore,
            heldOutCandidateScore = heldOutCandidateScore,
            accepted = accepted,
            rolledBack = !accepted,
            note = if (accepted) {
                note.ifBlank { "Held-out gate passed ($heldOutBaselineScore -> $heldOutCandidateScore)" }
            } else {
                "Rejected/rolled back: held-out regressed ($heldOutBaselineScore -> $heldOutCandidateScore) or missing file"
            }
        )
        fileStore.saveNeuralEvals(listOf(record) + fileStore.loadNeuralEvals())
        refreshSnapshot()
        return record
    }

    fun exportOptInPeftDatasetJsonl(outFile: File): Result<Int> = runCatching {
        val items = OriginLearnManager(learnDir).datasetStore.listItems()
        outFile.parentFile?.mkdirs()
        val lines = items.map { item ->
            json.encodeToString(
                mapOf(
                    "instruction" to item.inputText,
                    "response" to item.preferredResponseHint,
                    "style_class" to item.targetClass.label,
                    "held_out" to item.isHeldOutValidation.toString()
                )
            )
        }
        outFile.writeText(lines.joinToString("\n"))
        items.size
    }

    // ── DREAM: Resource-Aware Consolidation ───────────────────────────────────

    suspend fun runDreamConsolidationIfSafe(
        audioState: AudioSessionState,
        thermalStatus: Int,
        batteryPercent: Int,
        lowMemory: Boolean
    ): DreamMaintenanceReport {
        val report = dreamConsolidator.runMaintenanceIfAllowed(
            audioState = audioState,
            thermalStatus = thermalStatus,
            batteryPercent = batteryPercent,
            lowMemory = lowMemory
        )
        _snapshot.value = computeSnapshot(lastDream = report)
        return report
    }

    private fun resolveMatchingGaps(matchText: String, status: GapStatus, summary: String) {
        val lower = matchText.lowercase(Locale.US)
        val now = System.currentTimeMillis()
        val updated = fileStore.loadGaps().map { gap ->
            if (gap.status == GapStatus.OPEN &&
                gap.topic.split(" ").any { tok -> tok.length >= 3 && lower.contains(tok.lowercase(Locale.US)) }
            ) {
                gap.copy(status = status, resolvedAtMs = now, resolutionSummary = summary)
            } else {
                gap
            }
        }
        fileStore.saveGaps(updated)
    }

    fun refreshSnapshot() {
        _snapshot.value = computeSnapshot(lastDream = _snapshot.value.lastDreamReport)
    }

    private fun computeSnapshot(lastDream: DreamMaintenanceReport? = null): EvolutionSnapshot {
        val gaps = fileStore.loadGaps()
        val codex = fileStore.loadCodex()
        val notes = fileStore.loadScholarNotes()
        val proposals = fileStore.loadProposals()
        val evals = fileStore.loadNeuralEvals()
        return EvolutionSnapshot(
            openCuriosityGaps = gaps.count { it.status == GapStatus.OPEN },
            codexSkillCount = codex.size,
            scholarNoteCount = notes.size,
            ascensionProposals = proposals.count { !it.applied },
            activeNeuralGateAccepted = evals.firstOrNull()?.accepted,
            lastDreamReport = lastDream
        )
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
