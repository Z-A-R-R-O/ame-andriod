package com.opendroid.ai.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.cognition.HypermindCoordinator
import com.opendroid.ai.core.cognition.ModelExecutionMode
import com.opendroid.ai.core.cognition.OriginAdapterRecord
import com.opendroid.ai.core.cognition.OriginDatasetItem
import com.opendroid.ai.core.cognition.OriginLearnManager
import com.opendroid.ai.core.cognition.OriginLocalEngine
import com.opendroid.ai.core.cognition.OriginRuntimeSnapshot
import com.opendroid.ai.core.cognition.OriginTrainingClass
import com.opendroid.ai.core.cognition.PrismModelHub
import com.opendroid.ai.core.cognition.PrismOrchestrationEngine
import com.opendroid.ai.core.cognition.PrismOrchestrationResult
import com.opendroid.ai.core.cognition.ProviderConnectionSpec
import com.opendroid.ai.core.cognition.ProviderRole
import com.opendroid.ai.core.cognition.ReflexEvent
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.voice.AudioSessionCoordinator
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

@HiltViewModel
class ModelHubViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val originLocalEngine: OriginLocalEngine,
    private val prismOrchestrationEngine: PrismOrchestrationEngine,
    private val hypermindCoordinator: HypermindCoordinator,
    private val audioSessionCoordinator: AudioSessionCoordinator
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
