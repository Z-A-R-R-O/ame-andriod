package com.opendroid.ai.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AoraStatusSnapshot
import com.opendroid.ai.core.personality.AmePersonality
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.ui.theme.AmeRadius
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme

/**
 * Calm, transparent Voice Interaction modal sheet connected directly to [AudioSessionSnapshot],
 * real captured audio RMS, real transcripts, provider selection, wake toggle, and permission recovery.
 */
@Composable
fun VoiceInteractionSheet(
    snapshot: AudioSessionSnapshot,
    micRmsLevel: Float,
    transcript: String,
    voiceError: String?,
    selectedProviderMode: SpeechProviderMode,
    selectedModelId: SpeechModelId,
    allowCloudFallback: Boolean,
    wakeEnabled: Boolean,
    modelAvailability: Map<SpeechModelId, SpeechModelAvailability>,
    onDismiss: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onInterruptSpeaking: () -> Unit,
    onEmergencyStop: () -> Unit,
    onSelectProviderMode: (SpeechProviderMode) -> Unit,
    onToggleWakeMode: (Boolean) -> Unit,
    onMicPermissionUpdated: () -> Unit,
    onSendTranscriptToChat: ((String) -> Unit)? = null,
    continuousMode: Boolean = false,
    onToggleContinuousMode: ((Boolean) -> Unit)? = null,
    aoraSnapshot: AoraStatusSnapshot? = null
) {
    val context = LocalContext.current
    val colors = AppTheme.colors
    val localInstalled = modelAvailability[selectedModelId] is SpeechModelAvailability.Installed
    val providerSummary = AmePersonality.describeSpeechProvider(
        mode = selectedProviderMode,
        activeBackend = snapshot.activeSpeechBackend,
        localModelInstalled = localInstalled,
        allowCloudFallback = allowCloudFallback
    )
    val isCapturing = snapshot.state == AudioSessionState.LISTENING ||
        snapshot.state == AudioSessionState.TRANSCRIBING ||
        snapshot.state == AudioSessionState.WAKE_DETECTED

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onMicPermissionUpdated()
        if (granted) {
            onStartListening()
        }
    }

    fun triggerVoiceAction() {
        if (isCapturing) {
            onStopListening()
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            onMicPermissionUpdated()
            if (granted) {
                onStartListening()
            } else {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    AmeBottomSheet(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Voice",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
            AmeStatusPill(
                label = providerSummary.badgeLabel,
                dotColor = if (providerSummary.isStrictlyOffline) colors.accentSuccess else colors.accentPrimary,
                contentDescriptionText = "Speech provider: ${providerSummary.badgeLabel}. ${providerSummary.detailLine}"
            )
        }

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AmePresenceIndicator(
                state = snapshot.state,
                isMicActive = snapshot.isMicActive,
                micRmsLevel = micRmsLevel,
                size = 132.dp,
                onClick = ::triggerVoiceAction
            )

            Spacer(modifier = Modifier.height(AmeSpacing.md))

            Text(
                text = AmePersonality.statusHeadline(snapshot),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(AmeSpacing.xs))

            Text(
                text = providerSummary.detailLine,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(AmeSpacing.md))

            // Voice stage indicators matching real AudioSessionState.
            Row(
                horizontalArrangement = Arrangement.spacedBy(AmeSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StageChip("Listen", active = snapshot.state == AudioSessionState.LISTENING || snapshot.state == AudioSessionState.WAKE_DETECTED)
                StageChip("Transcribe", active = snapshot.state == AudioSessionState.TRANSCRIBING)
                StageChip("Think", active = snapshot.state == AudioSessionState.THINKING)
                StageChip("Speak", active = snapshot.state == AudioSessionState.SPEAKING)
            }
        }

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        // Live transcript readout or permission/error guidance.
        if (!snapshot.hasMicPermission) {
            AmeErrorBanner(
                message = "Microphone access is required for voice input and wake standby.",
                actionLabel = "Allow Mic",
                onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onDismiss = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                    context.startActivity(intent)
                }
            )
            Spacer(modifier = Modifier.height(AmeSpacing.md))
        } else if (!voiceError.isNullOrBlank()) {
            AmeErrorBanner(
                message = voiceError,
                actionLabel = "Try again",
                onAction = ::triggerVoiceAction
            )
            Spacer(modifier = Modifier.height(AmeSpacing.md))
        }

        val visibleTranscript = when {
            transcript.isNotBlank() -> transcript
            snapshot.partialTranscript.isNotBlank() -> snapshot.partialTranscript
            else -> ""
        }

        AmeCard(
            containerColor = colors.cardBackground,
            contentPadding = PaddingValues(AmeSpacing.lg)
        ) {
            Text(
                text = if (visibleTranscript.isNotBlank()) visibleTranscript else "Your words appear here as you speak.",
                style = MaterialTheme.typography.bodyLarge,
                color = if (visibleTranscript.isNotBlank()) colors.textPrimary else colors.textSecondary
            )
            if (visibleTranscript.isNotBlank() && !isCapturing && onSendTranscriptToChat != null) {
                Spacer(modifier = Modifier.height(AmeSpacing.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    AmePrimaryButton(
                        text = "Send to Ameila",
                        onClick = { onSendTranscriptToChat(visibleTranscript) },
                        leadingIcon = Icons.Default.Send
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        // Primary voice transport controls + immediate Emergency Stop.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AmeSpacing.sm)
        ) {
            AmePrimaryButton(
                text = if (isCapturing) "Stop Listening" else "Tap to Speak",
                onClick = ::triggerVoiceAction,
                leadingIcon = if (isCapturing) Icons.Default.Stop else Icons.Default.Mic,
                containerColor = if (isCapturing) colors.accentRed else colors.accentPrimary,
                modifier = Modifier.weight(1f)
            )
            if (snapshot.state == AudioSessionState.SPEAKING) {
                AmeSecondaryButton(
                    text = "Silence",
                    onClick = onInterruptSpeaking,
                    leadingIcon = Icons.Default.VolumeOff
                )
            } else if (snapshot.isMicActive || snapshot.state != AudioSessionState.DISABLED) {
                AmeSecondaryButton(
                    text = "Stop All",
                    onClick = onEmergencyStop,
                    accentColor = colors.accentRed
                )
            }
        }

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        Text(
            text = "Recognition Mode",
            style = MaterialTheme.typography.labelLarge,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(AmeSpacing.xs))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(AmeSpacing.xs)
        ) {
            SpeechProviderMode.entries.forEach { mode ->
                val label = when (mode) {
                    SpeechProviderMode.AUTO -> "Auto"
                    SpeechProviderMode.LOCAL -> "Local Offline"
                    SpeechProviderMode.SYSTEM -> "System"
                    SpeechProviderMode.CLOUD -> "Cloud"
                }
                FilterChip(
                    selected = selectedProviderMode == mode,
                    onClick = { onSelectProviderMode(mode) },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accentPrimary
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(AmeSpacing.md))

        AmeSwitchRow(
            title = "Offline Wake Standby (\"Hey Ameila / Hey AME\")",
            subtitle = "Runs locally via Sherpa-ONNX when enabled; microphone pauses while Ameila speaks.",
            checked = wakeEnabled,
            onCheckedChange = onToggleWakeMode
        )

        if (aoraSnapshot != null && wakeEnabled) {
            Spacer(modifier = Modifier.height(AmeSpacing.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AmeSpacing.xs)
            ) {
                AmeStatusPill(
                    label = "AORA · ${aoraSnapshot.state.label}",
                    dotColor = colors.textPrimary
                )
                if (aoraSnapshot.metrics.totalFramesCaptured > 0L) {
                    AmeStatusPill(
                        label = "VAD Skip ${aoraSnapshot.metrics.vadSilenceSkipPercent}%",
                        dotColor = colors.textSecondary
                    )
                }
            }
        }

        if (onToggleContinuousMode != null) {
            Spacer(modifier = Modifier.height(AmeSpacing.xs))
            AmeSwitchRow(
                title = "Continuous Voice Conversation",
                subtitle = "Automatically listens for your next turn after Ameila finishes speaking.",
                checked = continuousMode,
                onCheckedChange = onToggleContinuousMode
            )
        }

        if (snapshot.isMicActive) {
            Spacer(modifier = Modifier.height(AmeSpacing.xs))
            TextButton(
                onClick = onEmergencyStop,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(
                    text = "Emergency Audio Stop",
                    color = colors.accentRed,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun StageChip(label: String, active: Boolean) {
    val colors = AppTheme.colors
    Surface(
        shape = RoundedCornerShape(AmeRadius.pill),
        color = if (active) colors.accentSoft else colors.elevatedSurface,
        border = BorderStroke(0.75.dp, if (active) colors.accentPrimary.copy(alpha = 0.5f) else colors.borderColor)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) colors.accentPrimary else colors.textSecondary,
            modifier = Modifier.padding(horizontal = AmeSpacing.md, vertical = AmeSpacing.xxs)
        )
    }
}
