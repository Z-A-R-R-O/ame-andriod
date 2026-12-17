package com.opendroid.ai.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.personality.AmePersonality
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.components.AmeErrorBanner
import com.opendroid.ai.ui.components.AmePresenceOrb
import com.opendroid.ai.ui.components.AmePrimaryButton
import com.opendroid.ai.ui.components.AmeSecondaryButton
import com.opendroid.ai.ui.components.AmeStatusPill
import com.opendroid.ai.ui.components.VoiceInteractionSheet
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.viewmodel.HomeViewModel
import java.util.Calendar

/**
 * Calm, Apple-inspired Home canvas presenting Ame's signature presence indicator, honest active
 * voice provider status, primary microphone control, and quick navigation without dashboard clutter.
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenChat: () -> Unit,
    onOpenPlans: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = AppTheme.colors
    val snapshot by viewModel.audioSnapshot.collectAsState()
    val config by viewModel.llmConfig.collectAsState()
    val userName by viewModel.userName.collectAsState()
    val modelAvailability by viewModel.speechModelAvailability.collectAsState()
    val voiceError by viewModel.voiceError.collectAsState()

    var showVoiceSheet by remember { mutableStateOf(false) }
    var lastTranscript by remember { mutableStateOf("") }

    val isCapturing = snapshot.state == AudioSessionState.LISTENING ||
        snapshot.state == AudioSessionState.TRANSCRIBING ||
        snapshot.state == AudioSessionState.WAKE_DETECTED

    val localInstalled = modelAvailability[config.speechModelId] is SpeechModelAvailability.Installed
    val providerSummary = AmePersonality.describeSpeechProvider(
        mode = config.speechProviderMode,
        activeBackend = snapshot.activeSpeechBackend,
        localModelInstalled = localInstalled,
        allowCloudFallback = config.allowCloudSpeechFallback
    )

    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val greetingText = AmePersonality.greeting(userName, hour)

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onMicPermissionChanged()
        if (granted) {
            showVoiceSheet = true
            viewModel.startVoiceSession { spoken ->
                lastTranscript = spoken
            }
        }
    }

    fun startPrimaryVoice() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onMicPermissionChanged()
        if (granted) {
            showVoiceSheet = true
            viewModel.startVoiceSession { spoken ->
                lastTranscript = spoken
            }
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        containerColor = colors.background,
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AmeSpacing.screenHorizontal, vertical = AmeSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: Minimal AME butterfly & wordmark + honest active provider pill.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AmeSpacing.xs)
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(
                            id = if (colors.isDark) com.opendroid.ai.R.drawable.ic_ame_butterfly_dark else com.opendroid.ai.R.drawable.ic_ame_butterfly_light
                        ),
                        contentDescription = "AME brand mark",
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "AME",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                AmeStatusPill(
                    label = providerSummary.badgeLabel,
                    dotColor = if (snapshot.isMicActive) {
                        colors.accentRed
                    } else if (providerSummary.isStrictlyOffline) {
                        colors.accentSuccess
                    } else {
                        colors.accentPrimary
                    },
                    onClick = { showVoiceSheet = true },
                    contentDescriptionText = "Voice status: ${providerSummary.badgeLabel}. Tap for voice controls."
                )
            }

            Spacer(modifier = Modifier.height(AmeSpacing.lg))

            // Personalized greeting using actual stored user name (never fabricated).
            Text(
                text = greetingText,
                style = MaterialTheme.typography.displayMedium,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(AmeSpacing.sm))

            Text(
                text = AmePersonality.statusHeadline(snapshot),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(AmeSpacing.xl))

            // Signature Ame Presence tied to live AudioSessionCoordinator & volatile mic RMS.
            AmePresenceOrb(
                state = snapshot.state,
                isMicActive = snapshot.isMicActive,
                micRmsFlow = viewModel.micRmsLevel,
                size = 168.dp,
                onClick = {
                    if (isCapturing) {
                        lastTranscript = viewModel.stopOrCancelVoiceSession()
                    } else {
                        startPrimaryVoice()
                    }
                }
            )

            Spacer(modifier = Modifier.height(AmeSpacing.xl))

            // Primary Microphone Control + Voice Controls Trigger.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AmeSpacing.sm, Alignment.CenterHorizontally)
            ) {
                AmePrimaryButton(
                    text = if (isCapturing) "Stop Listening" else "Talk to Ameila",
                    onClick = {
                        if (isCapturing) {
                            lastTranscript = viewModel.stopOrCancelVoiceSession()
                        } else {
                            startPrimaryVoice()
                        }
                    },
                    leadingIcon = if (isCapturing) Icons.Default.Stop else Icons.Default.Mic,
                    containerColor = if (isCapturing) colors.accentRed else colors.accentPrimary
                )
                AmeSecondaryButton(
                    text = "Voice",
                    onClick = { showVoiceSheet = true },
                    leadingIcon = Icons.Default.Tune
                )
            }

            if (snapshot.isMicActive || snapshot.state == AudioSessionState.SPEAKING) {
                Spacer(modifier = Modifier.height(AmeSpacing.sm))
                AmeSecondaryButton(
                    text = "Emergency Audio Stop",
                    onClick = { viewModel.emergencyStopAudio() },
                    accentColor = colors.accentRed,
                    leadingIcon = Icons.Default.Stop
                )
            }

            if (!voiceError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(AmeSpacing.lg))
                AmeErrorBanner(
                    message = voiceError.orEmpty(),
                    actionLabel = "Retry",
                    onAction = ::startPrimaryVoice,
                    onDismiss = { viewModel.clearVoiceError() }
                )
            }

            if (lastTranscript.isNotBlank()) {
                Spacer(modifier = Modifier.height(AmeSpacing.lg))
                AmeCard(
                    onClick = {
                        viewModel.sendVoicePromptToAgent(lastTranscript, context)
                        lastTranscript = ""
                        onOpenChat()
                    }
                ) {
                    Text(
                        text = "Last voice note",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(AmeSpacing.xs))
                    Text(
                        text = lastTranscript,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(AmeSpacing.sm))
                    Text(
                        text = "Tap to ask Ameila in Chat",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accentPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(AmeSpacing.xl))

            // Honest active voice & privacy summary card.
            AmeCard(
                containerColor = colors.surface,
                contentPadding = PaddingValues(AmeSpacing.lg),
                onClick = { showVoiceSheet = true }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = providerSummary.badgeLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = if (!config.showFloatingButton) "Wake On" else "Wake Off",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (!config.showFloatingButton) colors.accentSuccess else colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.height(AmeSpacing.xs))
                Text(
                    text = providerSummary.detailLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(AmeSpacing.lg))

            // Contextual Quick Actions (real destinations only).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AmeSpacing.sm)
            ) {
                QuickActionTile(
                    title = "Chat",
                    subtitle = "Ask or review",
                    icon = Icons.AutoMirrored.Filled.Chat,
                    onClick = onOpenChat,
                    modifier = Modifier.weight(1f)
                )
                QuickActionTile(
                    title = "Tasks",
                    subtitle = "Plans & steps",
                    icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                    onClick = onOpenPlans,
                    modifier = Modifier.weight(1f)
                )
                QuickActionTile(
                    title = "Settings",
                    subtitle = "Voice & AI",
                    icon = Icons.Default.Settings,
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(AmeSpacing.xl))
        }
    }

    if (showVoiceSheet) {
        val sheetMicRms by viewModel.micRmsLevel.collectAsState()
        VoiceInteractionSheet(
            snapshot = snapshot,
            micRmsLevel = sheetMicRms,
            transcript = lastTranscript,
            voiceError = voiceError,
            selectedProviderMode = config.speechProviderMode,
            selectedModelId = config.speechModelId,
            allowCloudFallback = config.allowCloudSpeechFallback,
            wakeEnabled = !config.showFloatingButton,
            modelAvailability = modelAvailability,
            onDismiss = { showVoiceSheet = false },
            onStartListening = {
                viewModel.startVoiceSession { spoken ->
                    lastTranscript = spoken
                }
            },
            onStopListening = {
                lastTranscript = viewModel.stopOrCancelVoiceSession()
            },
            onInterruptSpeaking = { viewModel.interruptSpeechPlayback() },
            onEmergencyStop = { viewModel.emergencyStopAudio() },
            onSelectProviderMode = { viewModel.updateSpeechProviderMode(it) },
            onToggleWakeMode = { enabled -> viewModel.toggleWakeOptIn(enabled, context) },
            onMicPermissionUpdated = { viewModel.onMicPermissionChanged() },
            onSendTranscriptToChat = { text ->
                viewModel.sendVoicePromptToAgent(text, context)
                lastTranscript = ""
                showVoiceSheet = false
                onOpenChat()
            },
            continuousMode = config.continuousConversationEnabled,
            onToggleContinuousMode = { enabled -> viewModel.toggleContinuousConversation(enabled) }
        )
    }
}

@Composable
private fun QuickActionTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AppTheme.colors
    AmeCard(
        modifier = modifier,
        contentPadding = PaddingValues(AmeSpacing.md),
        onClick = onClick
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accentPrimary
        )
        Spacer(modifier = Modifier.height(AmeSpacing.sm))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
    }
}
