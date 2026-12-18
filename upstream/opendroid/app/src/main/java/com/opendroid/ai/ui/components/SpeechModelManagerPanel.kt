package com.opendroid.ai.ui.components

import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opendroid.ai.core.voice.ModelDownloadProgress
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme

/**
 * Dedicated offline speech model manager UI connected to [SpeechModelManager] via ViewModel callbacks.
 * Enforces explicit download consent, surfaces real device storage availability, SHA-256 integrity
 * verification status, and honest multilingual limitations.
 */
@Composable
fun SpeechModelManagerPanel(
    selectedModelId: SpeechModelId,
    availability: Map<SpeechModelId, SpeechModelAvailability>,
    downloadProgress: ModelDownloadProgress?,
    errorMessage: String?,
    onSelectModel: (SpeechModelId) -> Unit,
    onRequestDownloadWithConsent: (SpeechModelId) -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModel: (SpeechModelId) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = AppTheme.colors
    var pendingConsentModel by remember { mutableStateOf<SpeechModelId?>(null) }
    var pendingRemoveModel by remember { mutableStateOf<SpeechModelId?>(null) }

    val availableStorageMb = remember(context) {
        runCatching {
            val bytes = StatFs(context.filesDir.absolutePath).availableBytes
            bytes / (1024L * 1024L)
        }.getOrNull()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AmeSpacing.md)
    ) {
        AmeSectionHeader(
            title = "Offline Speech Recognition Models",
            subtitle = "Downloaded models run entirely offline via whisper.cpp (GGML Q5) & Sherpa-ONNX (INT8) with Silero VAD."
        )

        if (availableStorageMb != null) {
            Text(
                text = "Available internal storage: $availableStorageMb MB",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }

        if (!errorMessage.isNullOrBlank()) {
            AmeErrorBanner(message = errorMessage)
        }

        SpeechModelId.entries.forEach { modelId ->
            val status = availability[modelId] ?: SpeechModelAvailability.NotInstalled
            val activeDownload = downloadProgress?.takeIf { it.modelId == modelId }
            val isRecommended = modelId == SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5 ||
                modelId == SpeechModelId.WHISPER_BASE_INT8
            val sizeMb = modelId.totalBytes / (1024L * 1024L)
            val isSelected = selectedModelId == modelId

            AmeCard(
                containerColor = colors.cardBackground,
                borderColor = if (isSelected) colors.accentPrimary.copy(alpha = 0.55f) else colors.borderColor,
                contentPadding = PaddingValues(AmeSpacing.lg)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = AmeSpacing.sm)) {
                        Text(
                            text = modelId.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = when {
                                isRecommended -> "Recommended default · $sizeMb MB · ${modelId.licenseSpdx} License"
                                modelId.isStreamingCompanion -> "Live streaming companion · $sizeMb MB · ${modelId.licenseSpdx} License"
                                else -> "$sizeMb MB · ${modelId.licenseSpdx} License"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    AmeStatusPill(
                        label = when {
                            activeDownload != null -> "${(activeDownload.fraction * 100).toInt()}%"
                            status is SpeechModelAvailability.Installed && isSelected -> "Active"
                            status is SpeechModelAvailability.Installed -> "Verified"
                            status is SpeechModelAvailability.Corrupted -> "Corrupted"
                            else -> "Not Installed"
                        },
                        dotColor = when {
                            status is SpeechModelAvailability.Installed -> colors.accentSuccess
                            status is SpeechModelAvailability.Corrupted -> colors.accentRed
                            activeDownload != null -> colors.accentPrimary
                            else -> colors.textSecondary
                        }
                    )
                }

                Spacer(modifier = Modifier.height(AmeSpacing.sm))

                Text(
                    text = modelId.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                Text(
                    text = if (modelId == SpeechModelId.OMNILINGUAL_300M_INT8) {
                        "Note: Mixed-language code-switching (e.g. EN+HI) works best on Whisper Small."
                    } else if (modelId.isStreamingCompanion) {
                        "English live-word streaming; runs alongside multilingual models or as fast EN finalizer."
                    } else {
                        "Limitation: Non-English and rapid code-switching accuracy vary with background noise."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary.copy(alpha = 0.85f),
                    modifier = Modifier.padding(top = AmeSpacing.xxs)
                )

                if (status is SpeechModelAvailability.Corrupted) {
                    Spacer(modifier = Modifier.height(AmeSpacing.xs))
                    Text(
                        text = "Integrity issue: ${status.reason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.accentRed
                    )
                }

                if (activeDownload != null) {
                    Spacer(modifier = Modifier.height(AmeSpacing.md))
                    LinearProgressIndicator(
                        progress = { activeDownload.fraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accentPrimary,
                        trackColor = colors.elevatedSurface
                    )
                    Spacer(modifier = Modifier.height(AmeSpacing.xs))
                    Text(
                        text = if (activeDownload.isVerifying) {
                            "Verifying SHA-256 checksum…"
                        } else {
                            "Downloading ${activeDownload.currentFile} (${activeDownload.bytesDownloaded / (1024 * 1024)} / $sizeMb MB)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                }

                Spacer(modifier = Modifier.height(AmeSpacing.md))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activeDownload != null) {
                        AmeSecondaryButton(
                            text = "Cancel Download",
                            onClick = onCancelDownload,
                            accentColor = colors.accentRed
                        )
                    } else if (status is SpeechModelAvailability.Installed) {
                        if (!isSelected) {
                            TextButton(onClick = { onSelectModel(modelId) }) {
                                Text("Use Model", color = colors.accentPrimary)
                            }
                        }
                        TextButton(onClick = { pendingRemoveModel = modelId }) {
                            Text("Remove", color = colors.accentRed)
                        }
                    } else {
                        AmePrimaryButton(
                            text = if (status is SpeechModelAvailability.Corrupted) "Repair & Download" else "Download ($sizeMb MB)",
                            onClick = { pendingConsentModel = modelId }
                        )
                    }
                }
            }
        }
    }

    pendingConsentModel?.let { modelId ->
        val sizeMb = modelId.totalBytes / (1024L * 1024L)
        AmeConfirmDialog(
            title = "Download ${modelId.displayName}?",
            message = "This downloads approximately $sizeMb MB of quantized weights (${modelId.licenseSpdx} license) and verifies SHA-256 checksums before enabling offline transcription.\n\n${modelId.description}",
            confirmLabel = "Download ($sizeMb MB)",
            onConfirm = {
                onSelectModel(modelId)
                onRequestDownloadWithConsent(modelId)
                pendingConsentModel = null
            },
            onDismiss = { pendingConsentModel = null }
        )
    }

    pendingRemoveModel?.let { modelId ->
        AmeConfirmDialog(
            title = "Remove ${modelId.displayName}?",
            message = "Deleting local model weights frees ${modelId.totalBytes / (1024L * 1024L)} MB of storage. Local Offline mode will require re-downloading before working offline again.",
            confirmLabel = "Remove",
            confirmColor = colors.accentRed,
            onConfirm = {
                onDeleteModel(modelId)
                pendingRemoveModel = null
            },
            onDismiss = { pendingRemoveModel = null }
        )
    }
}
