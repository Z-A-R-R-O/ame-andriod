# AME — Frontend/Backend Contract v2 (Intelligence-First)

**Version:** `2.0.0` (replaces microphone-centric `v1` for the text-first pivot)  
**Backend branch:** `refactor/ame-intelligence-core`  
**Owner frontend branch:** `design/ame-frontend-v2` (untouched by backend)

## 1. Modes & Core State

```kotlin
enum class IntelligenceMode { CHAT, AGENT, SKYDIVE }

enum class TaskPhase {
    IDLE,
    PLANNING,
    AWAITING_APPROVAL,
    EXECUTING_STEP,
    VERIFYING_STEP,
    PAUSED_RECOVERABLE,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class AmeIntelligenceUiState(
    val contractVersion: String = "2.0.0",
    val mode: IntelligenceMode = IntelligenceMode.CHAT,
    val activeConversationId: String? = null,
    val activeTaskId: String? = null,
    val phase: TaskPhase = TaskPhase.IDLE,
    // Models (actual active provider, never guessed)
    val activeModelId: String = "NONE",
    val activeProviderType: String = "LOCAL", // LOCAL | CLOUD
    val voiceSubsystemsEnabled: Boolean = false, // Strictly false in text-only builds
    // Timeline & execution truth
    val timelineSteps: List<TaskTimelineItem> = emptyList(),
    val pendingApproval: ExactApprovalRequest? = null,
    val artifacts: List<WorkspaceArtifactRef> = emptyList(),
    val memorySummaryCount: Int = 0,
    // Recovery & diagnostics
    val errorReason: String? = null,
    val canRetry: Boolean = false,
    val canResumeFromCheckpoint: Boolean = false
)
```

## 2. User Actions

```kotlin
sealed interface AmeIntelligenceAction {
    data class SetMode(val mode: IntelligenceMode) : AmeIntelligenceAction
    data class SubmitPrompt(val text: String, val attachments: List<String> = emptyList()) : AmeIntelligenceAction
    data class CancelTask(val taskId: String) : AmeIntelligenceAction
    data class RetryTask(val taskId: String) : AmeIntelligenceAction
    data class ResumeTask(val taskId: String) : AmeIntelligenceAction
    data class ApproveStep(val approvalId: String, val exactActionDigest: String) : AmeIntelligenceAction
    data class DenyStep(val approvalId: String) : AmeIntelligenceAction
    data class SelectModel(val providerId: String, val modelId: String) : AmeIntelligenceAction
    data class ToggleMemoryItem(val memoryId: String, val enabled: Boolean) : AmeIntelligenceAction
    data class DeleteMemoryItem(val memoryId: String) : AmeIntelligenceAction
}
```

## 3. UI Truthfulness Rules

- Hide or disable microphone/wake/TTS controls whenever `voiceSubsystemsEnabled == false`.
- Never show simulated progress bars or fake step checkmarks — render only `timelineSteps` emitted by backend with real `VERIFIED` / `FAILED` receipts.
- Approval cards must display the exact resolved tool, target, parameters, and risk level tied to `exactActionDigest`.
