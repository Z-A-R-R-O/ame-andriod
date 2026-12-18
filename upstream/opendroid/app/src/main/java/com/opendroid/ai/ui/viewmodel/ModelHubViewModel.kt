package com.opendroid.ai.ui.viewmodel

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.cognition.CodexSkillRecord
import com.opendroid.ai.core.cognition.CuriosityGapRecord
import com.opendroid.ai.core.cognition.DreamConsolidator
import com.opendroid.ai.core.cognition.EvolutionEngine
import com.opendroid.ai.core.cognition.EvolutionSnapshot
import com.opendroid.ai.core.cognition.GapStatus
import com.opendroid.ai.core.cognition.HypermindCoordinator
import com.opendroid.ai.core.cognition.MnemosyneUltraEngine
import com.opendroid.ai.core.cognition.ModelExecutionMode
import com.opendroid.ai.core.cognition.OriginAdapterRecord
import com.opendroid.ai.core.cognition.OriginDatasetItem
import com.opendroid.ai.core.cognition.OriginLearnManager
import com.opendroid.ai.core.cognition.OriginLocalEngine
import com.opendroid.ai.core.cognition.OriginRuntimeSnapshot
import com.opendroid.ai.core.cognition.OriginSuiteComparisonRow
import com.opendroid.ai.core.cognition.OriginTrainingClass
import com.opendroid.ai.core.cognition.PrismModelHub
import com.opendroid.ai.core.cognition.PrismOrchestrationEngine
import com.opendroid.ai.core.cognition.PrismOrchestrationResult
import com.opendroid.ai.core.cognition.ProviderConnectionSpec
import com.opendroid.ai.core.cognition.ProviderRole
import com.opendroid.ai.core.cognition.ReflexEvent
import com.opendroid.ai.core.cognition.ReflexPreferences
import com.opendroid.ai.core.cognition.ReflexQueuedEvent
import com.opendroid.ai.core.cognition.SynapseAndChronosEngine
import com.opendroid.ai.core.cognition.SynchronyStageTrace
import com.opendroid.ai.core.cognition.UnifiedConversationState
import com.opendroid.ai.core.cognition.UnifiedConversationStateStore
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.data.db.dao.MnemosyneDao
import com.opendroid.ai.data.db.entities.EvolutionMentorSessionEntity
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class OriginStudioUiState(
    val datasetCount: Int = 0,
    val datasetItems: List<OriginDatasetItem> = emptyList(),
    val adapters: List<OriginAdapterRecord> = emptyList(),
    val isTraining: Boolean = false,
    val statusMessage: String? = null
)

data class MemoryHubUiState(
    val totalMemories: Int = 0,
    val validMemories: Int = 0,
    val searchQuery: String = "",
    val recentMemories: List<MnemosyneMemoryEntity> = emptyList(),
    val statusNote: String? = null,
    val lastExportJson: String? = null
)

data class SynchronySystemTelemetry(
    val micPermissionGranted: Boolean = false,
    val availableRamMb: Long = 0L,
    val thermalStatusCode: Int = 0
)

@HiltViewModel
class ModelHubViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val originLocalEngine: OriginLocalEngine,
    private val prismOrchestrationEngine: PrismOrchestrationEngine,
    private val hypermindCoordinator: HypermindCoordinator,
    private val audioSessionCoordinator: AudioSessionCoordinator,
    private val mnemosyneUltraEngine: MnemosyneUltraEngine,
    private val mnemosyneDao: MnemosyneDao,
    private val dreamConsolidator: DreamConsolidator,
    private val unifiedStateStore: UnifiedConversationStateStore,
    private val synapseAndChronosEngine: SynapseAndChronosEngine,
    private val evolutionEngine: EvolutionEngine
) : ViewModel() {

    private val learnManager = OriginLearnManager(File(appContext.filesDir, "origin_learn"))

    val llmConfig: StateFlow<LLMConfig> = settingsRepository.llmConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LLMConfig())

    val originSnapshot: StateFlow<OriginRuntimeSnapshot> = originLocalEngine.snapshot

    val lastOrchestration: StateFlow<PrismOrchestrationResult?> =
        prismOrchestrationEngine.lastOrchestration

    val connections: StateFlow<List<ProviderConnectionSpec>> = settingsRepository.llmConfig
        .map { cfg ->
            PrismModelHub.buildCatalog(
                config = cfg,
                originLocalDownloaded = originLocalEngine.isAnyOriginModelReady()
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _originStudio = MutableStateFlow(OriginStudioUiState())
    val originStudio: StateFlow<OriginStudioUiState> = _originStudio.asStateFlow()

    private val _memoryHub = MutableStateFlow(MemoryHubUiState())
    val memoryHub: StateFlow<MemoryHubUiState> = _memoryHub.asStateFlow()

    val reflexPreferences: StateFlow<ReflexPreferences> = hypermindCoordinator.reflexUltra.preferences
    val reflexQueue: StateFlow<List<ReflexQueuedEvent>> = hypermindCoordinator.reflexUltra.pendingQueue
    val unifiedState: StateFlow<UnifiedConversationState> = unifiedStateStore.state
    val latencyHistory: StateFlow<List<SynchronyStageTrace>> = unifiedStateStore.latencyHistory
    val providerSpendUsd: StateFlow<Map<String, Double>> = prismOrchestrationEngine.providerSpendUsd
    val evolutionSnapshot: StateFlow<EvolutionSnapshot> = evolutionEngine.snapshot

    private val _evolutionGaps = MutableStateFlow<List<CuriosityGapRecord>>(emptyList())
    val evolutionGaps: StateFlow<List<CuriosityGapRecord>> = _evolutionGaps.asStateFlow()

    private val _codexSkills = MutableStateFlow<List<CodexSkillRecord>>(emptyList())
    val codexSkills: StateFlow<List<CodexSkillRecord>> = _codexSkills.asStateFlow()

    private val _mentorSessions = MutableStateFlow<List<EvolutionMentorSessionEntity>>(emptyList())
    val mentorSessions: StateFlow<List<EvolutionMentorSessionEntity>> = _mentorSessions.asStateFlow()

    private val _originBenchmarks = MutableStateFlow<List<OriginSuiteComparisonRow>>(emptyList())
    val originBenchmarks: StateFlow<List<OriginSuiteComparisonRow>> = _originBenchmarks.asStateFlow()

    private val _isBenchmarkingOrigin = MutableStateFlow(false)
    val isBenchmarkingOrigin: StateFlow<Boolean> = _isBenchmarkingOrigin.asStateFlow()

    private val _systemTelemetry = MutableStateFlow(SynchronySystemTelemetry())
    val systemTelemetry: StateFlow<SynchronySystemTelemetry> = _systemTelemetry.asStateFlow()

    val recentEvents: StateFlow<List<ReflexEvent>> = MutableStateFlow(emptyList<ReflexEvent>()).also { flow ->
        viewModelScope.launch {
            val acc = ArrayDeque<ReflexEvent>(12)
            hypermindCoordinator.eventBus.events.collect { ev ->
                if (acc.size >= 12) acc.removeLast()
                acc.addFirst(ev)
                flow.value = acc.toList()
            }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = settingsRepository.llmConfig.first()
            originLocalEngine.refreshSnapshot(cfg.preferredOriginModelId, cfg.activeOriginAdapterId)
            refreshOriginStudio()
            refreshMemoryHub()
            refreshSystemTelemetry()
        }
    }

    fun selectExecutionMode(mode: ModelExecutionMode) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(modelExecutionMode = mode) }
            hypermindCoordinator.eventBus.emit(ReflexEvent.ModeChanged(mode))
        }
    }

    fun toggleConnectionEnabled(connection: ProviderConnectionSpec) {
        viewModelScope.launch {
            settingsRepository.updateConfig { cfg ->
                val list = PrismModelHub.buildCatalog(cfg, originLocalEngine.isAnyOriginModelReady())
                    .map { if (it.id == connection.id) it.copy(enabled = !it.enabled) else it }
                cfg.copy(providerConnections = list)
            }
        }
    }

    fun assignRole(role: ProviderRole, connectionId: String) {
        viewModelScope.launch {
            settingsRepository.updateConfig { cfg ->
                cfg.copy(roleModelOverrides = cfg.roleModelOverrides + (role to connectionId))
            }
        }
    }

    fun setMaxCallsPerTurn(limit: Int) {
        val clamped = limit.coerceIn(1, 5)
        viewModelScope.launch {
            settingsRepository.updateConfig { cfg ->
                cfg.copy(budgetGuardConfig = cfg.budgetGuardConfig.copy(maxCallsPerTurn = clamped))
            }
        }
    }

    fun setOriginDatasetOptIn(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(originDatasetOptIn = enabled) }
        }
    }

    fun addTrainingSample(inputText: String, hint: String, targetClass: OriginTrainingClass) {
        if (inputText.isBlank() || hint.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = settingsRepository.llmConfig.first()
            val added = learnManager.datasetStore.addOrUpdate(
                OriginDatasetItem(
                    inputText = inputText.trim(),
                    preferredResponseHint = hint.trim(),
                    targetClass = targetClass
                ),
                maxItems = cfg.originMaxDatasetItems
            )
            refreshOriginStudio(
                statusMessage = if (added != null) "Added private sample to ORIGIN dataset."
                else "Blocked: sample contained credential-like patterns."
            )
        }
    }

    fun deleteTrainingSample(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            learnManager.datasetStore.deleteById(id)
            refreshOriginStudio("Sample deleted.")
        }
    }

    fun runOriginAdapterTraining() {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = settingsRepository.llmConfig.first()
            if (!cfg.originDatasetOptIn) {
                refreshOriginStudio("Enable Dataset Opt-In first before running local adapter training.")
                return@launch
            }
            val resourceDecision = hypermindCoordinator.resourceOrchestrator.canRunBackgroundTraining(
                audioState = audioSessionCoordinator.state.value,
                thermalStatus = originLocalEngine.currentThermalStatus()
            )
            if (!resourceDecision.trainingAllowed) {
                refreshOriginStudio(resourceDecision.blockingReason)
                return@launch
            }
            _originStudio.value = _originStudio.value.copy(isTraining = true, statusMessage = "Training LoRA adapter...")
            hypermindCoordinator.resourceOrchestrator.markTrainingStarted()
            try {
                val spec = OnDeviceModelRegistry.findById(cfg.preferredOriginModelId)
                val baseSha = spec?.managedArtifact?.sha256.orEmpty()
                val res = learnManager.trainFromDataset(
                    baseModelId = cfg.preferredOriginModelId,
                    baseModelSha256 = baseSha,
                    thermalSafe = true,
                    voiceSessionActive = false
                )
                res.onSuccess { record ->
                    settingsRepository.updateConfig { latest ->
                        latest.copy(activeOriginAdapterId = if (record.active) record.adapterId else latest.activeOriginAdapterId)
                    }
                    originLocalEngine.refreshSnapshot(cfg.preferredOriginModelId, record.adapterId)
                    hypermindCoordinator.eventBus.emit(ReflexEvent.AdapterUpdated(record.adapterId, record.finalLoss))
                    refreshOriginStudio(
                        "Trained ${record.adapterId}: loss ${"%.4f".format(record.initialLoss)} -> ${"%.4f".format(record.finalLoss)}"
                    )
                }.onFailure { err ->
                    refreshOriginStudio("Training skipped: ${err.localizedMessage}")
                }
            } finally {
                hypermindCoordinator.resourceOrchestrator.markTrainingFinished()
                _originStudio.value = _originStudio.value.copy(isTraining = false)
            }
        }
    }

    fun rollbackAdapter() {
        viewModelScope.launch(Dispatchers.IO) {
            val prev = learnManager.adapterRegistry.rollbackToPrevious()
            if (prev != null) {
                val cfg = settingsRepository.llmConfig.first()
                settingsRepository.updateConfig { it.copy(activeOriginAdapterId = prev.adapterId) }
                originLocalEngine.refreshSnapshot(cfg.preferredOriginModelId, prev.adapterId)
                refreshOriginStudio("Rolled back to verified adapter ${prev.adapterId}.")
            } else {
                refreshOriginStudio("No previous verified checkpoint available to roll back.")
            }
        }
    }

    fun deleteMemoryRecord(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mnemosyneUltraEngine.deleteMemoryAndIndexes(id)
            refreshMemoryHub("Deleted memory and purged derived FTS/summary indexes.")
        }
    }

    fun editMemoryRecord(id: String, newContent: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val edited = mnemosyneUltraEngine.editMemory(id = id, newContent = newContent)
            refreshMemoryHub(
                if (edited != null) "Updated memory cleanly and refreshed FTS/INT8 indexes."
                else "Edit rejected (blank or secret-filtered)."
            )
        }
    }

    fun softForgetMemoryRecord(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mnemosyneUltraEngine.softForgetMemory(id)
            refreshMemoryHub(if (ok) "Memory soft-forgotten (hidden from active prompts)." else "Memory not found.")
        }
    }

    fun searchMemories(query: String) {
        _memoryHub.value = _memoryHub.value.copy(searchQuery = query)
        viewModelScope.launch(Dispatchers.IO) {
            if (query.isBlank()) {
                refreshMemoryHub()
            } else {
                val res = mnemosyneUltraEngine.queryHybrid(queryText = query, maxResults = 30, allowLocalOnlyMemories = true)
                _memoryHub.value = _memoryHub.value.copy(
                    recentMemories = res.items.map { it.entity },
                    statusNote = "Search returned ${res.items.size} match(es) in ${res.latencyMs}ms${if (res.cacheHit) " (cached)" else ""}."
                )
            }
        }
    }

    fun runOriginModelSuiteBenchmark() {
        if (_isBenchmarkingOrigin.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isBenchmarkingOrigin.value = true
            try {
                _originBenchmarks.value = originLocalEngine.benchmarkInstalledCandidates(
                    File(appContext.filesDir, "origin_learn")
                )
                refreshSystemTelemetry()
            } finally {
                _isBenchmarkingOrigin.value = false
            }
        }
    }

    fun scanReflexCommitments() {
        viewModelScope.launch(Dispatchers.IO) {
            val added = hypermindCoordinator.reflexUltra.scanUnfinishedAndOverdue(synapseAndChronosEngine)
            hypermindCoordinator.reflexUltra.drainDispatchableEvents()
            refreshMemoryHub("REFLEX II scanned overdue commitments & unfinished projects (${added.size} new queued).")
        }
    }

    private fun refreshSystemTelemetry() {
        val micGranted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        val ramMb = if (am != null) {
            am.getMemoryInfo(mi)
            mi.availMem / (1024L * 1024L)
        } else {
            0L
        }
        _systemTelemetry.value = SynchronySystemTelemetry(
            micPermissionGranted = micGranted,
            availableRamMb = ramMb,
            thermalStatusCode = originLocalEngine.currentThermalStatus()
        )
    }

    fun wipeAllMemories() {
        viewModelScope.launch(Dispatchers.IO) {
            mnemosyneUltraEngine.wipeAllMemories()
            refreshMemoryHub("Cleared all durable MNEMOSYNE ULTRA memories and indexes.")
        }
    }

    fun exportMemoriesJson() {
        viewModelScope.launch(Dispatchers.IO) {
            val payload = mnemosyneUltraEngine.exportAllJson()
            _memoryHub.value = _memoryHub.value.copy(
                statusNote = "Exported JSON snapshot (${payload.length} chars).",
                lastExportJson = payload
            )
        }
    }

    fun runDreamConsolidation() {
        viewModelScope.launch(Dispatchers.IO) {
            val report = dreamConsolidator.runMaintenanceIfAllowed(
                audioState = audioSessionCoordinator.state.value,
                thermalStatus = originLocalEngine.currentThermalStatus(),
                batteryPercent = 100,
                lowMemory = false
            )
            refreshMemoryHub(
                if (report.executed) {
                    "DREAM complete (${report.elapsedMs}ms): dedup=${report.duplicatesConsolidated}, summaries=${report.projectSummariesUpdated}"
                } else {
                    report.blockedReason
                }
            )
        }
    }

    fun toggleReflexQuietHours() {
        val current = hypermindCoordinator.reflexUltra.preferences.value
        hypermindCoordinator.reflexUltra.updatePreferences(
            current.copy(quietHoursEnabled = !current.quietHoursEnabled)
        )
    }

    fun exportEncryptedBackup(passphrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            evolutionEngine.exportEncryptedEvolutionBackup(passphrase).fold(
                onSuccess = { cipherJson ->
                    _memoryHub.value = _memoryHub.value.copy(
                        statusNote = "AES-256-GCM encrypted backup ready (${cipherJson.length} chars).",
                        lastExportJson = cipherJson
                    )
                },
                onFailure = { err ->
                    _memoryHub.value = _memoryHub.value.copy(
                        statusNote = "Backup export blocked: ${err.localizedMessage}"
                    )
                }
            )
        }
    }

    fun restoreEncryptedBackup(envelopeJson: String, passphrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            evolutionEngine.restoreEncryptedEvolutionBackup(envelopeJson, passphrase).fold(
                onSuccess = { rep ->
                    refreshMemoryHub(
                        "Restored encrypted backup: memories=${rep.restoredMemories}, skills=${rep.restoredSkills}, gaps=${rep.restoredGaps}."
                    )
                    refreshEvolutionState()
                },
                onFailure = { err ->
                    _memoryHub.value = _memoryHub.value.copy(
                        statusNote = "Restore rejected: ${err.localizedMessage}"
                    )
                }
            )
        }
    }

    fun runTraceSkillDiscovery() {
        viewModelScope.launch(Dispatchers.IO) {
            val found = evolutionEngine.runOpenJarvisTraceSkillDiscovery()
            refreshEvolutionState()
            refreshMemoryHub("OpenJarvis trace discovery found ${found.size} unauthorized skill candidate(s).")
        }
    }

    fun authorizeDiscoveredSkill(skillId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            evolutionEngine.authorizeDiscoveredSkill(skillId)
            refreshEvolutionState()
            refreshMemoryHub("Authorized discovered CODEX skill $skillId.")
        }
    }

    fun resolveCuriosityGap(gapId: String, summary: String) {
        viewModelScope.launch(Dispatchers.IO) {
            evolutionEngine.resolveCuriosityGap(gapId, GapStatus.RESOLVED_BY_MENTOR, summary)
            refreshEvolutionState()
        }
    }

    fun archiveOldEvolutionRecords() {
        viewModelScope.launch(Dispatchers.IO) {
            val rep = evolutionEngine.applyRetentionPolicy()
            refreshEvolutionState()
            refreshMemoryHub("Archived ${rep.archivedGaps} resolved gap(s) and ${rep.archivedTraces} old trace(s).")
        }
    }

    private suspend fun refreshEvolutionState() {
        _evolutionGaps.value = evolutionEngine.listCuriosityGaps()
        _codexSkills.value = evolutionEngine.listCodexSkills()
        _mentorSessions.value = evolutionEngine.listMentorSessions()
    }

    private suspend fun refreshMemoryHub(statusNote: String? = null) {
        val total = mnemosyneDao.countAll()
        val valid = mnemosyneDao.countValid()
        val all = mnemosyneDao.getAll().take(40)
        _memoryHub.value = _memoryHub.value.copy(
            totalMemories = total,
            validMemories = valid,
            recentMemories = all,
            statusNote = statusNote ?: _memoryHub.value.statusNote
        )
        refreshEvolutionState()
    }

    private fun refreshOriginStudio(statusMessage: String? = null) {
        val items = learnManager.datasetStore.listItems()
        val adapters = learnManager.adapterRegistry.listAdapters()
        _originStudio.value = OriginStudioUiState(
            datasetCount = items.size,
            datasetItems = items,
            adapters = adapters,
            isTraining = false,
            statusMessage = statusMessage ?: _originStudio.value.statusMessage
        )
    }
}
