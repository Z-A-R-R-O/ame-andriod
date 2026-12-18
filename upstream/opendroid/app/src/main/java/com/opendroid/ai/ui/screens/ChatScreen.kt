package com.opendroid.ai.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.AutoApprovalPolicy
import com.opendroid.ai.core.agent.ChatErrorPrimaryAction
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.agent.PlanApprovalSummary
import com.opendroid.ai.core.agent.guidance
import com.opendroid.ai.core.agent.primaryAction
import com.opendroid.ai.core.agent.title
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.personality.AmePersonality
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.LogicalAudioOwner
import com.opendroid.ai.core.voice.ResponseModalityPolicy
import com.opendroid.ai.core.voice.VoicePlaybackStage
import com.opendroid.ai.core.voice.VoicePlaybackStatus
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.resolvedAutoMode
import com.opendroid.ai.data.repository.ChatSession
import com.opendroid.ai.ui.components.AmeEmptyState
import com.opendroid.ai.ui.components.AmeMarkdown
import com.opendroid.ai.ui.components.AmePresenceOrb
import com.opendroid.ai.ui.components.ContactPickerCard
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.theme.*
import com.opendroid.ai.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val chatContactJson = Json { ignoreUnknownKeys = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by viewModel.conversationHistory.collectAsState()
    // Scoped to whichever chat is on screen right now - a task that's actually running
    // in a DIFFERENT chat (safe since the pinned-session fix: it keeps writing there,
    // not wherever the user has navigated to) must never be displayed as if it were
    // happening here. See ChatViewModel.visibleAgentState.
    val visibleAgentState by viewModel.visibleAgentState.collectAsState()
    val voicePlaybackStatus by viewModel.voicePlaybackStatus.collectAsState()
    val chatError by viewModel.chatError.collectAsState()
    // Id of whichever chat (if any) has a task actively running, regardless of which
    // chat is currently displayed - drives the chat-picker's "still running" indicator.
    val runningSessionId by viewModel.runningSessionId.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    val llmConfig by viewModel.llmConfig.collectAsState()
    val audioSnapshot by viewModel.audioSessionSnapshot.collectAsState()
    val currentSessionId = sessions.firstOrNull { it.isCurrent }?.id
    val runningElsewhere = runningSessionId != null && runningSessionId != currentSessionId

    val listState = rememberLazyListState()
    var inputQuery by remember { mutableStateOf("") }
    var voiceError by remember { mutableStateOf<String?>(null) }
    val isListening = (audioSnapshot.logicalOwner == LogicalAudioOwner.USER_DICTATION ||
        audioSnapshot.logicalOwner == LogicalAudioOwner.VOICE_QUERY) &&
        (audioSnapshot.state == AudioSessionState.LISTENING ||
            audioSnapshot.state == AudioSessionState.TRANSCRIBING)
    val transcriptionText = if (isListening) audioSnapshot.partialTranscript else ""
    var showChatMenu by remember { mutableStateOf(false) }
    var sessionPendingDelete by remember { mutableStateOf<ChatSession?>(null) }
    var sessionPendingRename by remember { mutableStateOf<ChatSession?>(null) }
    var renameText by remember { mutableStateOf("") }
    var editingMessageId by remember { mutableStateOf<String?>(null) }
    var textBeforeEdit by remember { mutableStateOf("") }

    // Merges a piece of dictated text into whatever the user already typed, so review/edit
    // never clobbers text entered before dictation started.
    fun mergeDictatedText(newText: String) {
        if (newText.isBlank()) return
        inputQuery = if (inputQuery.isBlank()) {
            newText
        } else {
            inputQuery.trimEnd() + " " + newText.trimStart()
        }
    }

    // Loads a previously sent user message into the input field for editing, remembering
    // whatever was already typed so cancelling the edit can restore it untouched.
    fun startEditingMessage(message: ChatMessage) {
        if (editingMessageId == null) {
            textBeforeEdit = inputQuery
        }
        editingMessageId = message.id
        inputQuery = message.text
    }

    // Restores the input to whatever it held before the edit started; the conversation
    // itself is never touched until a resend is actually submitted.
    fun cancelEditingMessage() {
        editingMessageId = null
        inputQuery = textBeforeEdit
        textBeforeEdit = ""
    }

    // Single submit path for both a normal send and an edit-resend, wired to both the
    // keyboard "Send" action and the send button below.
    fun submitInput() {
        val text = inputQuery
        if (text.isBlank()) return
        val editing = editingMessageId
        if (editing != null) {
            viewModel.editAndResend(editing, text, context)
            editingMessageId = null
            textBeforeEdit = ""
        } else {
            viewModel.sendMessage(text, context)
        }
        inputQuery = ""
    }

    // Scroll to bottom on history change. Keyed on currentSessionId too: keying on
    // history.size alone left the scroll position from the PREVIOUS chat in place
    // whenever the newly switched-to chat happened to have the same message count -
    // including currentSessionId forces a re-anchor to the bottom on every chat switch.
    LaunchedEffect(currentSessionId, history.size, visibleAgentState, chatError) {
        val totalItems = history.size +
            (if (visibleAgentState is AgentState.Thinking) 1 else 0) +
            (if (chatError != null) 1 else 0)
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    fun beginCoordinatorDictation() {
        voiceError = null
        if (llmConfig.continuousConversationEnabled) {
            viewModel.startLiveVoiceConversation(
                context = context,
                onError = { err -> voiceError = err }
            )
        } else {
            viewModel.startVoiceDictation(
                onResult = { text ->
                    mergeDictatedText(text)
                },
                onError = { err, recoveredPartial ->
                    mergeDictatedText(recoveredPartial)
                    voiceError = err
                }
            )
        }
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.onMicPermissionChanged()
        if (isGranted) {
            beginCoordinatorDictation()
        } else {
            voiceError = "Microphone permission required"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.cancelVoiceDictationIfOwned()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = com.opendroid.ai.R.drawable.ic_ame_butterfly),
                                contentDescription = "AME mark",
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "AME",
                                style = MaterialTheme.typography.titleLarge,
                                color = TextPrimary
                            )
                        }
                        AgentStatusSubtitle(visibleAgentState, runningElsewhere)
                    }
                },
                actions = {
                    val voiceMuted = llmConfig.voiceOutputMuted ||
                        llmConfig.responseModalityPolicy == ResponseModalityPolicy.TEXT_ONLY
                    IconButton(
                        onClick = { viewModel.toggleVoiceMute() },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = if (voiceMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                            contentDescription = if (voiceMuted) "Unmute voice replies" else "Mute voice replies",
                            tint = if (voiceMuted) TextSecondary else TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.toggleContinuousConversation(!llmConfig.continuousConversationEnabled) },
                        border = BorderStroke(
                            1.dp,
                            (if (llmConfig.continuousConversationEnabled) AccentCyan else TextSecondary).copy(alpha = 0.55f)
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (llmConfig.continuousConversationEnabled) AccentCyan else TextSecondary
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(26.dp)
                            .padding(end = 3.dp)
                    ) {
                        Text(
                            text = if (llmConfig.continuousConversationEnabled) "LIVE" else "PTT",
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.cycleResponseModality() },
                        border = BorderStroke(
                            1.dp,
                            (if (voiceMuted) TextSecondary else AccentCyan).copy(alpha = 0.55f)
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (voiceMuted) TextSecondary else TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(26.dp)
                            .padding(end = 3.dp)
                    ) {
                        Text(
                            text = when {
                                llmConfig.voiceOutputMuted -> "MUTED"
                                llmConfig.responseModalityPolicy == ResponseModalityPolicy.ALWAYS_SPEAK -> "VOICE"
                                llmConfig.responseModalityPolicy == ResponseModalityPolicy.ADAPTIVE -> "ADAPT"
                                else -> "TEXT"
                            },
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    val autoMode = llmConfig.resolvedAutoMode()
                    val chipColor = when (autoMode) {
                        AutoMode.OFF -> TextSecondary
                        AutoMode.AUTO -> TextPrimary
                        AutoMode.YOLO -> AccentRed
                    }
                    OutlinedButton(
                        onClick = { viewModel.cycleAutoMode() },
                        border = BorderStroke(1.dp, chipColor.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = chipColor),
                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text(
                            text = when (autoMode) {
                                AutoMode.OFF -> "MANUAL"
                                AutoMode.AUTO -> "AUTO"
                                AutoMode.YOLO -> "YOLO"
                            },
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    IconButton(onClick = { viewModel.newChat() }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "New chat",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Box {
                        IconButton(onClick = { showChatMenu = true }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Default.Forum,
                                contentDescription = "Chats",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showChatMenu,
                            onDismissRequest = { showChatMenu = false },
                            modifier = Modifier.background(DarkSurface)
                        ) {
                            if (sessions.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("No chats yet", color = TextSecondary, fontSize = 13.sp) },
                                    onClick = {},
                                    enabled = false
                                )
                            }
                            sessions.forEach { session ->
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = session.title,
                                                color = if (session.isCurrent) TextPrimary else TextSecondary,
                                                fontWeight = if (session.isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                fontSize = 13.sp,
                                                maxLines = 1
                                            )
                                            // Small "still running" dot: a task can now keep
                                            // executing in a chat the user has switched away
                                            // from, so this is the only place that fact is
                                            // visible once its row scrolls out of the top bar.
                                            if (runningSessionId == session.id) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .clip(CircleShape)
                                                        .background(AccentCyan)
                                                )
                                            }
                                        }
                                    },
                                    leadingIcon = if (session.isCurrent) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = TextPrimary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    trailingIcon = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = {
                                                    renameText = session.title
                                                    sessionPendingRename = session
                                                    showChatMenu = false
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Edit,
                                                    contentDescription = "Rename chat",
                                                    tint = TextSecondary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    sessionPendingDelete = session
                                                    showChatMenu = false
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Delete chat",
                                                    tint = AccentRed,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        showChatMenu = false
                                        viewModel.switchToSession(session.id)
                                    }
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = { viewModel.clearChat() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Clear", color = TextSecondary, fontSize = 11.sp, maxLines = 1, softWrap = false)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = if (AppTheme.colors.isDark) Color(0xFF000000) else DarkBackground,
        modifier = modifier
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 84.dp)
            ) {
                val showVoiceStatus = voicePlaybackStatus.stage == VoicePlaybackStage.PREPARING ||
                    voicePlaybackStatus.stage == VoicePlaybackStage.SPEAKING ||
                    (voicePlaybackStatus.stage == VoicePlaybackStage.FAILED && !voicePlaybackStatus.failureReason.isNullOrBlank())
                AnimatedVisibility(visible = showVoiceStatus) {
                    val isError = voicePlaybackStatus.stage == VoicePlaybackStage.FAILED
                    val statusLabel = when (voicePlaybackStatus.stage) {
                        VoicePlaybackStage.PREPARING -> "Preparing Ameila's voice..."
                        VoicePlaybackStage.SPEAKING -> {
                            val backend = voicePlaybackStatus.backendLabel.ifBlank { "Voice" }
                            "Speaking · $backend"
                        }
                        VoicePlaybackStage.FAILED -> "Voice error · ${voicePlaybackStatus.failureReason.orEmpty()}"
                        VoicePlaybackStage.IDLE -> ""
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardBackground)
                            .border(
                                1.dp,
                                (if (isError) AccentRed else TextSecondary).copy(alpha = 0.25f),
                                RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = statusLabel,
                            fontSize = 11.sp,
                            color = if (isError) AccentRed else TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                if (isError) viewModel.clearVoiceError() else viewModel.stopSpeaking()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(24.dp)
                        ) {
                            Text(
                                text = if (isError) "Dismiss" else "Stop",
                                fontSize = 11.sp,
                                color = if (isError) AccentRed else TextPrimary
                            )
                        }
                    }
                }
                // Messages List
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp)
                ) {
                    if (history.isEmpty() && visibleAgentState is AgentState.Idle && chatError == null) {
                        item(key = "chat-empty-state") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                AmeEmptyState(
                                    icon = Icons.Default.Forum,
                                    title = "Start a calm conversation",
                                    description = "Ask Ameila anything inside AME, or draft a step-by-step device plan to review before running."
                                )
                                AmePersonality.starterSuggestions.forEach { (title, prompt) ->
                                    AmeCard(
                                        modifier = Modifier.padding(bottom = 8.dp),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                        onClick = { inputQuery = prompt }
                                    ) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = prompt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    items(history, key = { it.id }) { msg ->
                        ChatBubble(
                            message = msg,
                            viewModel = viewModel,
                            context = context,
                            onEditRequested = { startEditingMessage(it) }
                        )
                    }
                    
                    // Show a typing/thinking bubble if thinking - scoped to this chat, see
                    // visibleAgentState.
                    if (visibleAgentState is AgentState.Thinking) {
                        item {
                            ThinkingBubble()
                        }
                    }

                    chatError?.let { error ->
                        item(key = "chat-error-${error.requestId}-${error.runId}") {
                            ChatErrorRecoveryCard(
                                error = error,
                                onPrimary = {
                                    when (error.primaryAction()) {
                                        ChatErrorPrimaryAction.RETRY ->
                                            viewModel.retryAfterChatError(context)
                                        ChatErrorPrimaryAction.EDIT_MESSAGE -> {
                                            // Edit the exact message the error is about;
                                            // fall back to the last user message only if
                                            // the requestId no longer resolves to one.
                                            val target = history.firstOrNull {
                                                it.id == error.requestId &&
                                                    it.sender == ChatMessage.Sender.USER
                                            } ?: history.lastOrNull {
                                                it.sender == ChatMessage.Sender.USER
                                            }
                                            target?.let { startEditingMessage(it) }
                                            viewModel.dismissChatError()
                                        }
                                        ChatErrorPrimaryAction.OPEN_SETTINGS -> {
                                            viewModel.dismissChatError()
                                            onOpenSettings()
                                        }
                                        else -> viewModel.dismissChatError()
                                    }
                                },
                                onDismiss = { viewModel.dismissChatError() }
                            )
                        }
                    }
                }

                // If agent proposed a plan for THIS chat, show a modal prompt to approve or
                // reject. A plan proposed for a different chat must never surface here - the
                // user could approve/reject the wrong chat's plan without realizing it.
                if (visibleAgentState is AgentState.PlanProposed) {
                    val proposedPlan = (visibleAgentState as AgentState.PlanProposed).plan
                    val blocked = if (llmConfig.resolvedAutoMode() == AutoMode.AUTO) {
                        AutoApprovalPolicy.blockedActions(
                            llmConfig.effectiveGrantedActions().keys, proposedPlan.steps
                        )
                    } else emptyList()
                    ProposedPlanPrompt(
                        planId = proposedPlan.planId,
                        goal = proposedPlan.goal,
                        stepCount = PlanApprovalSummary.stepCount(proposedPlan),
                        stepLines = PlanApprovalSummary.stepLines(proposedPlan),
                        blockedActions = blocked,
                        grantableActions = blocked.filter { AutoApprovalPolicy.isGrantable(it) }.toSet(),
                        onApprove = { grants -> viewModel.approvePlan(context, proposedPlan.planId, grants) },
                        onReject = { viewModel.rejectPlan() }
                    )
                }
            }

            // Bottom Input Section with serene AURA Orb
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, DarkBackground.copy(alpha = 0.96f), DarkBackground),
                            startY = 0f,
                            endY = 42f
                        )
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (editingMessageId != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = AccentCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Editing message",
                                fontSize = 11.sp,
                                color = AccentCyan,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel edit",
                                tint = TextSecondary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { cancelEditingMessage() }
                            )
                        }
                    }
                    if (audioSnapshot.isMicActive || audioSnapshot.state == AudioSessionState.SPEAKING) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (audioSnapshot.isMicActive) AccentRed else AccentCyan)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val backendTag = when (audioSnapshot.activeSpeechBackend) {
                                com.opendroid.ai.core.voice.ActiveSpeechBackend.LOCAL_WHISPER -> " (Local Offline)"
                                com.opendroid.ai.core.voice.ActiveSpeechBackend.CLOUD_WHISPER -> " (Cloud)"
                                com.opendroid.ai.core.voice.ActiveSpeechBackend.ANDROID_SYSTEM -> " (System)"
                                com.opendroid.ai.core.voice.ActiveSpeechBackend.NONE -> ""
                            }
                            val audioStatusLabel = when {
                                audioSnapshot.state == AudioSessionState.SPEAKING -> "Ameila speaking"
                                audioSnapshot.logicalOwner == LogicalAudioOwner.WAKE_STANDBY -> "Wake standby active (Local)"
                                audioSnapshot.state == AudioSessionState.TRANSCRIBING -> "Transcribing audio$backendTag"
                                else -> "Microphone active$backendTag"
                            }
                            Text(
                                text = audioStatusLabel,
                                fontSize = 11.sp,
                                color = if (audioSnapshot.isMicActive) AccentRed else AccentCyan,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Stop audio",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextPrimary,
                                modifier = Modifier.clickable { viewModel.emergencyStopAudio() }
                            )
                        }
                    }
                    if (voiceError != null) {
                        Text(
                            text = voiceError.orEmpty(),
                            fontSize = 11.sp,
                            color = AccentRed,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Calm Signature Presence Orb for Voice (recomposition-isolated RMS collector)
                        AmePresenceOrb(
                            state = audioSnapshot.state,
                            isMicActive = audioSnapshot.isMicActive,
                            micRmsFlow = viewModel.micRmsLevel,
                            size = 44.dp,
                            onClick = {
                                if (isListening) {
                                    if (audioSnapshot.logicalOwner == LogicalAudioOwner.VOICE_QUERY) {
                                        viewModel.emergencyStopAudio()
                                    } else {
                                        // True cancel: no final result will be delivered for this
                                        // session, so whatever partial transcript we already have is
                                        // handed back to the input field instead of being lost.
                                        mergeDictatedText(viewModel.cancelVoiceDictation())
                                    }
                                } else {
                                    val audioPerm = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    )
                                    if (audioPerm == PackageManager.PERMISSION_GRANTED) {
                                        viewModel.onMicPermissionChanged()
                                        beginCoordinatorDictation()
                                    } else {
                                        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            }
                        )

                        Spacer(modifier = Modifier.width(10.dp))

                        // Text Input Field / Live Transcript Area
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp, max = 104.dp)
                                .border(0.75.dp, Color.Transparent)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (isListening) {
                                val waveformRms by viewModel.micRmsLevel.collectAsState()
                                VoiceWaveform(
                                    text = transcriptionText,
                                    micRmsLevel = waveformRms,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 12.dp)
                                )
                            } else {
                                TextField(
                                    value = inputQuery,
                                    onValueChange = {
                                        inputQuery = it
                                        voiceError = null
                                        viewModel.clearVoiceError()
                                    },
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                    placeholder = {
                                        Text(
                                            text = "Ask Ame anything...",
                                            color = TextSecondary,
                                            fontSize = 14.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    },
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        disabledContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    singleLine = false,
                                    maxLines = 4,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = { submitInput() }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = !isListening && inputQuery.isNotBlank(),
                            enter = fadeIn(animationSpec = tween(150)) + scaleIn(initialScale = 0.8f),
                            exit = fadeOut(animationSpec = tween(150)) + scaleOut(targetScale = 0.8f)
                        ) {
                            Row {
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = { submitInput() },
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(TextPrimary)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Send,
                                        contentDescription = "Send",
                                        tint = DarkBackground
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    sessionPendingDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionPendingDelete = null },
            containerColor = DarkSurface,
            title = { Text("Delete chat?", color = TextPrimary) },
            text = {
                Text(
                    "\"${session.title}\" and its messages will be permanently deleted.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteChat(session.id)
                    sessionPendingDelete = null
                }) {
                    Text("Delete", color = AccentRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingDelete = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    sessionPendingRename?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionPendingRename = null },
            containerColor = DarkSurface,
            title = { Text("Rename chat", color = TextPrimary) },
            text = {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = AccentCyan,
                        unfocusedIndicatorColor = BorderColor,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSession(session.id, renameText)
                    sessionPendingRename = null
                }) {
                    Text("Save", color = TextPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingRename = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
fun AgentStatusSubtitle(state: AgentState, runningElsewhere: Boolean = false) {
    // runningElsewhere means [state] has already been forced to Idle because the real
    // activity belongs to a different chat (see ChatViewModel.visibleAgentState) - say
    // so explicitly instead of showing a plain "Online & Ready" that would hide the
    // fact that a task is still going in the background.
    val text = if (runningElsewhere) {
        "Online & Ready · Task running in another chat"
    } else {
        when (state) {
            is AgentState.Idle -> "Online & Ready"
            is AgentState.Listening -> "Listening to voice input..."
            is AgentState.Thinking -> "Analyzing intent & planning..."
            is AgentState.PlanProposed -> "Requires Plan Approval"
            is AgentState.ExecutingPlan -> "Executing: ${state.currentStepDesc}"
            is AgentState.Speaking -> "Speaking aloud"
            is AgentState.Error -> "Execution Error"
        }
    }

    val color = if (runningElsewhere) {
        AccentPurple
    } else {
        when (state) {
            is AgentState.Idle -> TextSecondary
            is AgentState.Listening -> AccentRed
            is AgentState.Thinking -> AccentPurple
            is AgentState.PlanProposed -> AccentCyan
            is AgentState.ExecutingPlan -> AccentCyan
            is AgentState.Speaking -> AccentCyan
            is AgentState.Error -> AccentRed
        }
    }

    Text(
        text = text,
        fontSize = 11.sp,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontFamily = FontFamily.SansSerif
    )
}

@Composable
fun ChatBubble(
    message: ChatMessage,
    viewModel: ChatViewModel? = null,
    context: android.content.Context? = null,
    onEditRequested: ((ChatMessage) -> Unit)? = null
) {
    val isAgent = message.sender == ChatMessage.Sender.AGENT
    val alignment = if (isAgent) Alignment.Start else Alignment.End
    val textColor = TextPrimary
    val timeFormat = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }

    // If this is a contact picker message, render the ContactPickerCard instead
    if (isAgent && message.contactPickerData != null) {
        val matches: List<Map<String, String>> = try {
            chatContactJson.decodeFromString<List<Map<String, String>>>(message.contactPickerData)
        } catch (_: Exception) {
            emptyList()
        }

        if (matches.isNotEmpty()) {
            // Extract query from text ("Which 'dad' do you mean?" ? "dad")
            val query = Regex("Which '(.*?)'").find(message.text)?.groupValues?.getOrNull(1) ?: "contact"

            // Only the picker the agent is waiting on takes taps; older cards stay visible
            // but inert, so they cannot answer a newer picker or start a new query.
            val pendingPickerId = viewModel?.pendingContactPickerMessageId?.collectAsState()?.value
            ContactPickerCard(
                query = query,
                matches = matches,
                enabled = pendingPickerId == message.id,
                onContactSelected = { selected ->
                    if (viewModel != null && context != null) {
                        viewModel.selectContact(message.id, selected, context)
                    }
                }
            )
            return
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isAgent) Arrangement.Start else Arrangement.End
        ) {
            val secondaryProviderLabel = if (isAgent) {
                AmeIdentityCore.formatSecondaryModelLabel(message.modelBadge)
            } else {
                ""
            }
            Column(
                modifier = Modifier
                    .widthIn(max = 312.dp)
                    .padding(horizontal = 4.dp, vertical = 6.dp)
            ) {
                val timeStr = timeFormat.format(Date(message.timestamp))
                Text(
                    text = if (isAgent) "AME >" else "$timeStr · ZARRO >",
                    fontFamily = FontFamily.Monospace,
                    fontSize = if (isAgent) 12.sp else 10.sp,
                    color = if (isAgent) TextPrimary else TextSecondary,
                    modifier = Modifier
                        .align(if (isAgent) Alignment.Start else Alignment.End)
                        .padding(bottom = 4.dp)
                )
                val clipboardManager = LocalClipboardManager.current
                val renderedText = if (isAgent) {
                    AmeMarkdown.parse(
                        raw = message.text,
                        codeBg = AppTheme.colors.elevatedSurface,
                        accentColor = AppTheme.colors.accentPrimary
                    )
                } else {
                    AnnotatedString(message.text)
                }
                Text(
                    text = renderedText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = textColor,
                    lineHeight = 21.sp
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (secondaryProviderLabel.isNotEmpty()) {
                        Text(
                            text = secondaryProviderLabel,
                            fontSize = 10.sp,
                            color = TextSecondary.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(end = 8.dp)
                        )
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isAgent && message.text.isNotBlank() && viewModel != null) {
                            val playbackStatus by viewModel.voicePlaybackStatus.collectAsState()
                            val isActiveForMessage = playbackStatus.isBusy &&
                                playbackStatus.activeMessageId == message.id
                            val canReplay = playbackStatus.lastSpokenMessageId == message.id &&
                                !isActiveForMessage
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        when {
                                            isActiveForMessage -> viewModel.stopSpeaking()
                                            canReplay -> viewModel.replayMessage(message)
                                            else -> viewModel.speakMessage(message)
                                        }
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = if (isActiveForMessage) {
                                        Icons.Default.Stop
                                    } else if (canReplay) {
                                        Icons.Default.Refresh
                                    } else {
                                        Icons.Default.PlayArrow
                                    },
                                    contentDescription = if (isActiveForMessage) {
                                        "Stop speaking"
                                    } else if (canReplay) {
                                        "Replay message"
                                    } else {
                                        "Speak message"
                                    },
                                    tint = if (isActiveForMessage) AccentCyan else TextSecondary.copy(alpha = 0.85f),
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (isActiveForMessage) {
                                        "Stop"
                                    } else if (canReplay) {
                                        "Replay"
                                    } else {
                                        "Speak"
                                    },
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = if (isActiveForMessage) AccentCyan else TextSecondary.copy(alpha = 0.85f)
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy message",
                            tint = TextSecondary.copy(alpha = 0.8f),
                            modifier = Modifier
                                .size(14.dp)
                                .clickable {
                                    clipboardManager.setText(AnnotatedString(message.text))
                                }
                        )
                        // Edit / Retry affordance on user messages
                        if (!isAgent && onEditRequested != null) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit message",
                                tint = TextSecondary.copy(alpha = 0.8f),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onEditRequested(message) }
                            )
                            if (viewModel != null && context != null) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Retry message",
                                    tint = TextSecondary.copy(alpha = 0.8f),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable {
                                            viewModel.editAndResend(message.id, message.text, context)
                                        }
                                )
                            }
                        }
                        Text(
                            text = timeFormat.format(Date(message.timestamp)),
                            fontSize = 10.sp,
                            color = TextSecondary.copy(alpha = 0.72f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "thinking")
    val dot1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot1"
    )
    val dot2 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, delayMillis = 200, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot2"
    )
    val dot3 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600, delayMillis = 400, easing = EaseInOutSine), RepeatMode.Reverse),
        label = "dot3"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
            Text(
                text = "AME >",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = TextPrimary,
                modifier = Modifier.padding(bottom = 5.dp)
            )
            Box(
                modifier = Modifier
                    .width(7.dp)
                    .height(13.dp)
                    .background(TextPrimary.copy(alpha = dot1))
            )
        }
    }
}

@Composable
fun ProposedPlanPrompt(
    planId: String,
    goal: String,
    stepCount: String,
    stepLines: List<String>,
    blockedActions: List<String> = emptyList(),
    grantableActions: Set<String> = emptySet(),
    onApprove: (Set<String>) -> Unit,
    onReject: () -> Unit
) {
    // Keyed on both: `planId` because a new plan must not inherit the previous
    // plan's ticked grants even when the two happen to block the same actions,
    // and `blockedActions` because the checkboxes are drawn from that list, so a
    // change to it would otherwise leave ticks referring to rows that are gone.
    var checkedGrants by remember(planId, blockedActions) { mutableStateOf(setOf<String>()) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .border(1.dp, AccentCyan, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = "Plan Proposed",
                    tint = AccentCyan,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "AUTONOMOUS PLAN PROPOSED",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentCyan
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Goal: \"$goal\"",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            // The goal above is the model's own words; this list is what will actually run.
            Text(
                text = "Approving runs these $stepCount:",
                fontSize = 12.sp,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            // Bounded and scrollable: the card sits outside the messages list, so an
            // unbounded list of a long plan would push Reject/Approve off screen.
            Column(
                modifier = Modifier
                    .heightIn(max = 160.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                stepLines.forEachIndexed { i, line ->
                    Text(
                        text = "${i + 1}. $line",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextPrimary
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Review the steps in the PLAN tab or approve below to execute.",
                fontSize = 12.sp,
                color = TextSecondary
            )
            if (blockedActions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "BLOCKED AUTO-RUN — these steps aren't in your allowlist:",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AccentRed
                )
                Spacer(modifier = Modifier.height(4.dp))
                blockedActions.forEach { action ->
                    if (action in grantableActions) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = action in checkedGrants,
                                onCheckedChange = { checked ->
                                    checkedGrants = if (checked) checkedGrants + action else checkedGrants - action
                                },
                                colors = CheckboxDefaults.colors(checkedColor = AccentCyan)
                            )
                            Text(
                                text = "Always allow $action",
                                fontSize = 13.sp,
                                color = TextPrimary
                            )
                        }
                    } else {
                        Text(
                            text = "• $action (always asks)",
                            fontSize = 13.sp,
                            color = TextSecondary,
                            modifier = Modifier.padding(start = 12.dp, top = 4.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onReject,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentRed),
                    border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Reject", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = { onApprove(checkedGrants) },
                    colors = ButtonDefaults.buttonColors(containerColor = TextPrimary, contentColor = DarkBackground),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Approve & Run", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun FloatingOrb(
    isListening: Boolean,
    agentState: AgentState,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val colorPulse by animateColorAsState(
        targetValue = when {
            isListening -> AccentRed
            agentState is AgentState.Thinking -> AccentPurple
            agentState is AgentState.ExecutingPlan -> AccentCyan
            agentState is AgentState.Speaking -> AccentCyan
            else -> TextPrimary.copy(alpha = 0.25f)
        },
        animationSpec = tween(500),
        label = "color"
    )

    val shadowSize = if (isListening || agentState !is AgentState.Idle) pulseScale else 1f

    Box(
        modifier = Modifier
            .size(56.dp)
            .scale(shadowSize)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(colorPulse, Color.Transparent),
                    radius = 120f
                )
            )
            .clickable { onClick() }
            .padding(6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(colorPulse, colorPulse.copy(alpha = 0.6f))
                    )
                )
                .border(2.dp, TextPrimary.copy(alpha = 0.2f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(DarkBackground)
            )
        }
    }
}

@Composable
fun VoiceWaveform(
    text: String,
    modifier: Modifier = Modifier,
    micRmsLevel: Float = 0f
) {
    val level = micRmsLevel.coerceIn(0f, 1f)
    val smoothLevel by animateFloatAsState(
        targetValue = level,
        animationSpec = tween(durationMillis = 80),
        label = "realMicRms"
    )
    // Heights scale strictly from actual audio RMS (baseline 6.dp when quiet/no RMS).
    val outerBar = (6f + smoothLevel * 12f).dp
    val midBar = (6f + smoothLevel * 18f).dp
    val centerBar = (8f + smoothLevel * 24f).dp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.width(44.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.width(3.dp).height(outerBar).clip(CircleShape).background(AccentCyan))
            Box(modifier = Modifier.width(3.dp).height(midBar).clip(CircleShape).background(AccentCyan))
            Box(modifier = Modifier.width(3.dp).height(centerBar).clip(CircleShape).background(AccentCyan))
            Box(modifier = Modifier.width(3.dp).height(midBar).clip(CircleShape).background(AccentCyan))
            Box(modifier = Modifier.width(3.dp).height(outerBar).clip(CircleShape).background(AccentCyan))
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text.ifBlank { "Listening…" },
            fontSize = 13.sp,
            color = TextPrimary,
            fontFamily = FontFamily.SansSerif,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ChatErrorRecoveryCard(
    error: ChatErrorUiState,
    onPrimary: () -> Unit,
    onDismiss: () -> Unit
) {
    var detailsExpanded by remember { mutableStateOf(false) }
    // Countdown for rate-limited errors: while the provider's retry-after window is
    // open, the Retry button is disabled and the remaining seconds tick down here.
    val phase = error.phase
    var waitSecondsLeft by remember(phase) {
        mutableLongStateOf(
            if (phase is ChatErrorUiState.Phase.WaitingUntil) {
                ((phase.epochMillis - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
        )
    }
    if (phase is ChatErrorUiState.Phase.WaitingUntil) {
        LaunchedEffect(phase) {
            while (true) {
                val remainingMillis = phase.epochMillis - System.currentTimeMillis()
                waitSecondsLeft = (remainingMillis / 1000L).coerceAtLeast(0L)
                if (remainingMillis <= 0L) break
                delay(1000L)
            }
        }
    }
    val retryHeld = phase is ChatErrorUiState.Phase.Retrying ||
        (phase is ChatErrorUiState.Phase.WaitingUntil && waitSecondsLeft > 0L)
    val actionLabel = when (error.primaryAction()) {
        ChatErrorPrimaryAction.OPEN_SETTINGS -> "Open Settings"
        ChatErrorPrimaryAction.CHOOSE_PROVIDER -> "Choose provider"
        ChatErrorPrimaryAction.CHOOSE_MODEL -> "Choose model"
        ChatErrorPrimaryAction.EDIT_MESSAGE -> "Edit message"
        ChatErrorPrimaryAction.RETRY -> "Retry"
        ChatErrorPrimaryAction.NONE -> null
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AccentRed.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = AccentRed)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = error.title(),
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            if (error.partialMessageId != null) {
                Text(
                    text = "Incomplete response",
                    color = AccentCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(text = error.guidance(), color = TextSecondary, fontSize = 13.sp)
            if (phase is ChatErrorUiState.Phase.WaitingUntil && waitSecondsLeft > 0L) {
                Text(
                    text = "Retry available in ${waitSecondsLeft}s",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (actionLabel != null) {
                    Button(
                        onClick = onPrimary,
                        enabled = !(retryHeld && error.primaryAction() == ChatErrorPrimaryAction.RETRY),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TextPrimary,
                            contentColor = DarkBackground
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(actionLabel)
                    }
                }
                TextButton(onClick = { detailsExpanded = !detailsExpanded }) {
                    Text(if (detailsExpanded) "Hide details" else "Technical details")
                }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
            if (detailsExpanded) {
                val detail = buildString {
                    append(error.category.code)
                    append(" · ")
                    append(error.provider)
                    error.httpStatus?.let { append(" · HTTP "); append(it) }
                    error.model.takeIf { it.isNotBlank() }?.let { append(" · "); append(it) }
                    error.redactedDetail?.toString()?.takeIf { it.isNotBlank() }?.let {
                        append(" · ")
                        append(it)
                    }
                }
                Text(
                    text = detail,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
