# AME — Frontend/Backend Contract v1

**Version:** `1.0.0` (drafted against `refactor/ame-daily-use-m1` commit `8b4a8d6a795307f4c33b6425426d95cc660affeb`)  
**Rule:** Distinguishes **Existing (verified in repo)** interfaces from **Proposed (adapter/target)** interfaces. Do not claim a proposed interface is implemented until verified in code and tests.

## 1. Existing Verified Backend Interfaces

| Interface / Class | Exact Path | Current Status |
|---|---|---|
| `AudioSessionSnapshot` | `core/voice/AudioSessionModels.kt` | **Existing** (includes `state`, `logicalOwner`, `micOwner`, `listeningMode`, `activeSessionId`, `activeTurnId`, `sessionEpoch`, `partialTranscript`, `lastError`, `wakeOptInEnabled`, `hasMicPermission`, `hasAudioFocus`, `audioFocusStatus`, `audioRoute`, `emergencyStopped`, `speechProviderMode`, `activeSpeechBackend`, `continuousMode`) |
| `AudioSessionState` | `core/voice/AudioSessionModels.kt` | **Existing** (`DISABLED`, `STANDBY`, `WAKE_DETECTED`, `LISTENING`, `TRANSCRIBING`, `THINKING`, `SPEAKING`, `INTERRUPTED`, `ERROR`) |
| `LogicalAudioOwner` / `MicOwner` | `core/voice/AudioSessionModels.kt` | **Existing** (logical workflow vs actual hardware capture ownership) |
| `AudioSessionCoordinator` | `core/voice/AudioSessionCoordinator.kt` | **Existing** (M1 hardened: `turnId`, `sessionEpoch`, deadlines, stale callback rejection) |
| `AlwaysAliveHealthStore` | `core/aora/AlwaysAliveHealthStore.kt` | **Existing** (M1 hardened: durable `MicSafetyState` / `isMicOff()` / `setMicOff()`) |
| `FlowUnderstandingAndLinguaEngine` | `core/voice/FlowUnderstandingAndLinguaEngine.kt` | **Existing** (M1 hardened: `isFinal`, `rawTranscript`, `alternativeCandidates`, `needsClarification`) |
| `SpeechUnderstandingEngine` | `core/voice/SpeechUnderstandingEngine.kt` | **Existing** (M1 hardened: verbatim `rawTranscript` separated from `normalizedTranscript`) |
| `ReflexFastActionRouter` | `core/agent/ReflexFastActionRouter.kt` | **Existing** (M1 hardened: blocks non-final/ambiguous/empty-app-list launches) |
| `AoraExperienceState` | `core/aora/AoraModelsAndState.kt` | **Existing** (overlay config & panel state) |
| `AoraOverlayNavigationBridge` | `core/aora/AoraOverlayNavigationBridge.kt` | **Existing** (deep-link target queue) |

## 2. Proposed Typed User Actions (`AmeUserAction` — Target Contract)

> [!NOTE]
> These sealed actions are **Proposed** as a single adapter contract in `ui/contract/`. Today they map directly onto existing ViewModel methods (`HomeViewModel`, `ChatViewModel`, `SettingsViewModel`, `PlanViewModel`, `ModelHubViewModel`).

```kotlin
sealed interface AmeUserAction {
    // Voice & turn lifecycle
    data class StartVoiceInput(val mode: VoiceEntryMode = VoiceEntryMode.VOICE_QUERY) : AmeUserAction
    data class SubmitText(val text: String) : AmeUserAction
    data object StartDictation : AmeUserAction
    data object FinishDictation : AmeUserAction
    data object StopSpeaking : AmeUserAction
    data class CancelTurn(val turnId: String?, val sessionEpoch: Long) : AmeUserAction
    data class RetryRequest(val turnId: String) : AmeUserAction

    // Mic & wake privacy controls
    data class SetMicrophoneEnabled(val enabled: Boolean) : AmeUserAction
    data class SetWakeEnabled(val enabled: Boolean) : AmeUserAction

    // Approvals & clarifications (exact-action bound)
    data class ApproveAction(val approvalId: String, val exactActionDigest: String) : AmeUserAction
    data class DenyAction(val approvalId: String) : AmeUserAction
    data class SelectClarification(val turnId: String, val optionId: String) : AmeUserAction

    // Playback & configuration
    data class PlayResponse(val messageId: String) : AmeUserAction
    data class ReplayResponse(val messageId: String) : AmeUserAction
    data class SelectSpeechProvider(val mode: String, val modelId: String?) : AmeUserAction
    data class SelectLlmProvider(val providerId: String, val modelId: String?) : AmeUserAction
    data class SelectTtsVoice(val engineId: String, val voiceId: String) : AmeUserAction
}
```

## 3. Proposed Observable Immutable State (`AmeUiState` — Target Contract)

```kotlin
data class AmeUiState(
    val contractVersion: String = "1.0.0",
    // Turn identity
    val activeTurnId: String? = null,
    val sessionEpoch: Long = 0L,
    val phase: InteractionPhase = InteractionPhase.IDLE,
    // Microphone & wake truth
    val micPermissionGranted: Boolean = false,
    val micEnabledByUser: Boolean = false,
    val wakeArmed: Boolean = false,
    val actualMicOwner: String = "NONE", // NONE | WAKE_WORD | SPEECH_RECOGNITION
    // Transcripts (raw NEVER overwritten by interpretation)
    val rawTranscript: String = "",
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val interpretedIntent: String? = null,
    // Answer & playback
    val answerText: String = "",
    val isStreamingAnswer: Boolean = false,
    val playbackState: PlaybackState = PlaybackState.IDLE,
    // Active backends (actual, never guessed)
    val activeAsrProvider: String = "NONE",
    val activeLlmProvider: String = "NONE",
    val activeTtsProvider: String = "NONE",
    // Models
    val models: List<ModelStatusItem> = emptyList(),
    // Approvals, clarifications & truthful receipts
    val pendingApproval: PendingApprovalCard? = null,
    val pendingClarification: ClarificationCard? = null,
    val lastReceipt: ExecutionReceipt? = null,
    // Recovery & device constraints
    val recoveryReason: String? = null,
    val availableNextActions: List<String> = emptyList(),
    val batteryPercent: Int? = null,
    val thermalStatus: String = "NOMINAL"
)

enum class InteractionPhase {
    IDLE, DISABLED, STANDBY, WAKE_DETECTED, LISTENING, TRANSCRIBING,
    THINKING, SPEAKING, AWAITING_APPROVAL, AWAITING_CLARIFICATION, INTERRUPTED, ERROR
}

enum class PlaybackState { IDLE, BUFFERING, PLAYING, STOPPED, FAILED }
```

## 4. Preview-Only Sample States (`AmePreviewData` — Never Used in Production)

```kotlin
object AmePreviewData {
    val idleReady = AmeUiState(
        phase = InteractionPhase.STANDBY,
        micPermissionGranted = true,
        micEnabledByUser = true,
        wakeArmed = true,
        activeAsrProvider = "WHISPER_SMALL_Q5",
        activeLlmProvider = "GEMMA_4_E2B_LOCAL",
        activeTtsProvider = "KOKORO_82M"
    )

    val listeningPartial = idleReady.copy(
        activeTurnId = "preview-turn-001",
        sessionEpoch = 4L,
        phase = InteractionPhase.LISTENING,
        actualMicOwner = "SPEECH_RECOGNITION",
        partialTranscript = "WhatsApp open pan..."
    )

    val awaitingApproval = idleReady.copy(
        activeTurnId = "preview-turn-002",
        sessionEpoch = 5L,
        phase = InteractionPhase.AWAITING_APPROVAL,
        rawTranscript = "Send message to Amma saying I'll be home at 8",
        finalTranscript = "Send message to Amma saying I'll be home at 8",
        interpretedIntent = "SEND_MESSAGE"
    )
}
```
