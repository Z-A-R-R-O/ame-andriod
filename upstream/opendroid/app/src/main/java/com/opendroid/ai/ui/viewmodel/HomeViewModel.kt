package com.opendroid.ai.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.aora.AoraExperienceController
import com.opendroid.ai.core.aora.AoraExperienceState
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.core.security.ProfileStoreResult
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.ui.lovq.LovqAssetStore
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechModelManager
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Coordinates Ame's calm Home experience and live Voice Interaction surface against
 * [AudioSessionCoordinator], encrypted user profile name, and speech model availability.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val audioSessionCoordinator: AudioSessionCoordinator,
    private val settingsRepository: SettingsRepository,
    private val userProfileStore: UserProfileStore,
    private val speechModelManager: SpeechModelManager,
    private val agentLoop: AgentLoop,
    private val conversationRepository: ConversationRepository,
    val lovqController: LovqSharedController,
    val lovqAssetStore: LovqAssetStore,
    private val aoraExperienceController: AoraExperienceController
) : ViewModel() {

    val audioSnapshot: StateFlow<AudioSessionSnapshot> = audioSessionCoordinator.snapshot
    val experienceState: StateFlow<AoraExperienceState> = aoraExperienceController.experience
    val micRmsLevel: StateFlow<Float> = audioSessionCoordinator.micRmsLevel
    val playbackRmsLevel: StateFlow<Float> = audioSessionCoordinator.playbackRmsLevel
    val agentState: StateFlow<AgentState> = agentLoop.agentState
    val speechModelAvailability: StateFlow<Map<SpeechModelId, SpeechModelAvailability>> =
        speechModelManager.availability

    val llmConfig: StateFlow<LLMConfig> = settingsRepository.llmConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LLMConfig())

    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName.asStateFlow()

    private val _voiceError = MutableStateFlow<String?>(null)
    val voiceError: StateFlow<String?> = _voiceError.asStateFlow()

    private var ownedVoiceSessionId: Long? = null

    init {
        viewModelScope.launch {
            val loadedName = withContext(Dispatchers.IO) {
                runCatching {
                    (userProfileStore.read() as? ProfileStoreResult.Success)?.value?.name
                }.getOrNull()
            }
            _userName.value = loadedName
            withContext(Dispatchers.IO) {
                speechModelManager.refreshAvailability()
            }
        }
    }

    fun startVoiceSession(onTranscript: (String) -> Unit) {
        _voiceError.value = null
        audioSessionCoordinator.refreshMicPermission()
        var latestPartial = ""
        // Home primary voice button uses NATURAL (adaptive end-of-turn with 0.95-1.80s pause tolerance)
        // so quick commands/questions finish automatically when the user stops speaking.
        ownedVoiceSessionId = audioSessionCoordinator.startVoiceQuery(
            onPartialResult = { partial -> latestPartial = partial },
            onResult = { text ->
                ownedVoiceSessionId = null
                _voiceError.value = null
                onTranscript(text)
            },
            onError = { err ->
                ownedVoiceSessionId = null
                if (latestPartial.isNotBlank()) {
                    onTranscript(latestPartial)
                }
                _voiceError.value = err
            }
        )
    }

    fun finishVoiceSession(): Boolean {
        val sessionId = ownedVoiceSessionId ?: audioSessionCoordinator.snapshot.value.activeSessionId
        return audioSessionCoordinator.finishDictation(sessionId)
    }

    fun stopOrCancelVoiceSession(): String {
        val sessionId = ownedVoiceSessionId ?: audioSessionCoordinator.snapshot.value.activeSessionId
        ownedVoiceSessionId = null
        return audioSessionCoordinator.cancelDictation(sessionId).orEmpty()
    }

    fun interruptSpeechPlayback() {
        audioSessionCoordinator.stopSpeaking()
    }

    fun emergencyStopAudio() {
        ownedVoiceSessionId = null
        _voiceError.value = null
        audioSessionCoordinator.emergencyStop()
    }

    fun toggleWakeOptIn(enableWake: Boolean, context: Context) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(showFloatingButton = !enableWake) }
            audioSessionCoordinator.refreshMicPermission()
            if (enableWake) {
                runCatching { OpenDroidService.start(context) }
            }
            audioSessionCoordinator.setWakeWordEnabled(enableWake)
        }
    }

    fun toggleContinuousConversation(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(continuousConversationEnabled = enabled) }
            audioSessionCoordinator.setContinuousConversationEnabled(enabled)
        }
    }

    fun updateSpeechProviderMode(mode: SpeechProviderMode) {
        viewModelScope.launch {
            settingsRepository.updateConfig { it.copy(speechProviderMode = mode) }
        }
    }

    fun onMicPermissionChanged() {
        audioSessionCoordinator.refreshMicPermission()
        _voiceError.value = null
    }

    fun clearVoiceError() {
        _voiceError.value = null
    }

    fun sendVoicePromptToAgent(query: String, context: Context) {
        if (query.isBlank()) return
        viewModelScope.launch {
            val sessionList = runCatching {
                conversationRepository.sessions.firstOrNull()
            }.getOrNull().orEmpty()
            val sessionId = sessionList.firstOrNull { it.isCurrent }?.id
            agentLoop.processQuery(query.trim(), context, sessionId)
        }
    }

    fun isListeningActive(): Boolean {
        val snap = audioSnapshot.value
        return snap.state == AudioSessionState.LISTENING ||
            snap.state == AudioSessionState.TRANSCRIBING ||
            snap.state == AudioSessionState.WAKE_DETECTED
    }

    fun refreshOverlayPermission() {
        aoraExperienceController.refreshOverlayPermission()
    }

    fun onEdgeHandleTap() = aoraExperienceController.onEdgeHandleTap()

    fun onEdgeHandleSwipeInward() = aoraExperienceController.onEdgeHandleSwipeInward()

    fun onEdgePanelMinimize() = aoraExperienceController.onEdgePanelMinimize()

    fun onEdgeHoldStart() = aoraExperienceController.onEdgeHoldStart()

    fun onEdgeHoldRelease() = aoraExperienceController.onEdgeHoldRelease()

    fun onEdgeHoldCancel() = aoraExperienceController.onEdgeHoldCancel()

    fun onEdgeStop() = aoraExperienceController.onEdgeStop()

    fun startEdgeVoiceQuery() {
        aoraExperienceController.startAuthorizedVoiceQuery(openPanel = true)
    }

    fun openEdgePanel() = aoraExperienceController.setPanelOpen(true)
}
