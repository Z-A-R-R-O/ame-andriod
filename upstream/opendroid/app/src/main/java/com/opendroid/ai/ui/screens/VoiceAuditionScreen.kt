package com.opendroid.ai.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.SpeechLanguage
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.VoiceAuditionCatalog
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.theme.AccentCyan
import com.opendroid.ai.ui.theme.AccentRed
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.DarkBackground
import com.opendroid.ai.ui.theme.TextPrimary
import com.opendroid.ai.ui.theme.TextSecondary
import com.opendroid.ai.ui.viewmodel.VoiceAuditionViewModel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceAuditionScreen(
    viewModel: VoiceAuditionViewModel,
    onNavigateBack: () -> Unit
) {
    val config by viewModel.config.collectAsState()
    val selectedPrompt by viewModel.selectedPrompt.collectAsState()
    val customPromptText by viewModel.customPromptText.collectAsState()
    val blindDeck by viewModel.blindDeck.collectAsState()
    val revealIdentities by viewModel.revealIdentities.collectAsState()
    val ratings by viewModel.ratings.collectAsState()
    val activeAuditionCode by viewModel.activeAuditionCode.collectAsState()
    val preferredWinnerCode by viewModel.preferredWinnerCode.collectAsState()
    val appliedStatusMessage by viewModel.appliedStatusMessage.collectAsState()

    val isRecording by viewModel.isRecordingLiveMic.collectAsState()
    val livePartial by viewModel.liveMicPartial.collectAsState()
    val liveTrials by viewModel.liveMicTrials.collectAsState()
    val liveError by viewModel.liveMicError.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var seedCounter by remember { mutableIntStateOf(42) }

    Scaffold(
        containerColor = AppTheme.colors.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Voice Audition Studio (Dev)", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("WHITE IV × HEAR II Evaluation", fontSize = 11.sp, color = TextSecondary)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        viewModel.stopAudition()
                        onNavigateBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (selectedTab == 0) {
                        IconButton(onClick = {
                            seedCounter += 1
                            viewModel.refreshDeck(shuffleSeed = seedCounter)
                        }) {
                            Icon(Icons.Default.Shuffle, contentDescription = "Reshuffle Blind Labels")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppTheme.colors.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = AmeSpacing.md),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(AmeSpacing.md)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text("Blind Voice Audition") }
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text("HEAR II Live Mic A/B") }
                    )
                }
            }

            if (selectedTab == 0) {
                item {
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text("1. Choose Audition Phrase", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            VoiceAuditionCatalog.PROMPTS.forEach { p ->
                                FilterChip(
                                    selected = selectedPrompt.id == p.id && customPromptText.isBlank(),
                                    onClick = {
                                        viewModel.updateCustomPromptText("")
                                        viewModel.selectPrompt(p)
                                    },
                                    label = { Text(p.category, fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "\"${customPromptText.trim().ifEmpty { selectedPrompt.text }}\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customPromptText,
                            onValueChange = { viewModel.updateCustomPromptText(it) },
                            label = { Text("Or enter custom phrase (optional)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (revealIdentities) "Labels revealed" else "Blind mode (rate before revealing)",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Reveal", fontSize = 12.sp, color = TextPrimary)
                                Switch(
                                    checked = revealIdentities,
                                    onCheckedChange = { viewModel.toggleRevealIdentities(it) }
                                )
                            }
                        }
                        val activeProfile = KokoroVoiceProfile.fromId(config.voiceProfileId)
                        Text(
                            text = "Current Active Default: ${activeProfile.displayName} (${activeProfile.speakerKey})",
                            fontSize = 11.sp,
                            color = AccentCyan
                        )
                        if (!appliedStatusMessage.isNullOrBlank()) {
                            Text(
                                text = appliedStatusMessage.orEmpty(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AppTheme.colors.accentSuccess
                            )
                        }
                    }
                }

                items(blindDeck, key = { it.blindCode }) { slot ->
                    val rating = ratings[slot.blindCode]
                    val isPlaying = activeAuditionCode == slot.blindCode
                    val isWinner = preferredWinnerCode == slot.blindCode
                    AmeCard(
                        contentPadding = PaddingValues(AmeSpacing.md),
                        modifier = if (isWinner) {
                            Modifier.border(1.5.dp, AccentCyan, RoundedCornerShape(14.dp))
                        } else {
                            Modifier
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (revealIdentities) "${slot.blindCode} · ${slot.profile.displayName}" else slot.blindCode,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = if (revealIdentities) slot.engineSummary else "Hidden identity · Tap Play to audition",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                                val latMs = rating?.lastLatencyMs
                                if (latMs != null) {
                                    Text(
                                        text = "Last audition total time: ${latMs} ms",
                                        fontSize = 10.sp,
                                        color = TextSecondary
                                    )
                                }
                            }
                            Button(
                                onClick = { viewModel.auditionSlot(slot) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isPlaying) AccentRed else AccentCyan,
                                    contentColor = DarkBackground
                                )
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = if (isPlaying) "Stop" else "Play",
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(if (isPlaying) " Stop" else " Play", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                for (s in 1..5) {
                                    val filled = (rating?.stars ?: 0) >= s
                                    IconButton(
                                        onClick = { viewModel.setRating(slot.blindCode, s) },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Star,
                                            contentDescription = "Rate $s",
                                            tint = if (filled) AccentCyan else TextSecondary.copy(alpha = 0.35f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { viewModel.selectPreferredWinner(slot.blindCode) }) {
                                    if (isWinner) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                                    }
                                    Text(if (isWinner) "Winner" else "Pick Winner", fontSize = 11.sp)
                                }
                                if (revealIdentities) {
                                    TextButton(onClick = { viewModel.applyChosenVoiceAsDefault(slot) }) {
                                        Text("Use Voice", fontSize = 11.sp, color = AccentCyan)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text("HEAR II Live Microphone A/B Tester", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            text = "Compare real owner speech across Omnilingual 300M, Whisper Small/Base, Zipformer, and GTCRN ON vs OFF.",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                SpeechModelId.OMNILINGUAL_300M_INT8 to "Omnilingual",
                                SpeechModelId.WHISPER_SMALL_INT8 to "Whisper Small",
                                SpeechModelId.WHISPER_BASE_INT8 to "Whisper Base",
                                SpeechModelId.ZIPFORMER_STREAMING_EN to "Zipformer EN"
                            ).forEach { (id, label) ->
                                FilterChip(
                                    selected = config.speechModelId == id,
                                    onClick = { viewModel.updateSpeechModel(id) },
                                    label = { Text(label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                SpeechLanguage.AUTO to "Auto",
                                SpeechLanguage.ENGLISH to "EN",
                                SpeechLanguage.TAMIL to "TA",
                                SpeechLanguage.HINDI to "HI",
                                SpeechLanguage.TAGALOG to "TL"
                            ).forEach { (lang, short) ->
                                FilterChip(
                                    selected = config.speechLanguageCode.equals(lang.code, ignoreCase = true),
                                    onClick = { viewModel.updateSpeechLanguage(lang.code) },
                                    label = { Text(short, fontSize = 11.sp) }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("GTCRN Neural Denoiser", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = config.enableNeuralNoiseSuppression,
                                onCheckedChange = { viewModel.updateGtcrn(it) }
                            )
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            VoiceInputSourceMode.entries.forEach { src ->
                                FilterChip(
                                    selected = config.voiceInputSourceMode == src,
                                    onClick = { viewModel.updateAudioSourceMode(src) },
                                    label = { Text(src.label, fontSize = 10.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { viewModel.startOrStopLiveMicTrial() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRecording) AccentRed else AccentCyan,
                                contentColor = DarkBackground
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(if (isRecording) " Stop Capture" else " Speak Live Test", fontWeight = FontWeight.SemiBold)
                        }
                        if (livePartial.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text("Live: $livePartial", fontSize = 12.sp, color = AccentCyan)
                        }
                        if (!liveError.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Error: ${liveError.orEmpty()}", fontSize = 11.sp, color = AccentRed)
                        }
                    }
                }

                if (liveTrials.isNotEmpty()) {
                    item {
                        val correctCount = liveTrials.count { it.markedAccurate == true }
                        val ratedCount = liveTrials.count { it.markedAccurate != null }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Session Trials (${liveTrials.size}) · Verified accurate: $correctCount/$ratedCount",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                            TextButton(onClick = { viewModel.clearLiveMicTrials() }) {
                                Text("Clear", fontSize = 11.sp, color = AccentRed)
                            }
                        }
                    }
                }

                items(liveTrials, key = { it.id }) { trial ->
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text(
                            text = "${trial.modelLabel} · GTCRN=${if (trial.gtcrnEnabled) "ON" else "OFF"} · ${trial.audioSourceLabel}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AccentCyan
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Raw: ${trial.rawTranscript}", fontSize = 12.sp, color = TextPrimary)
                        if (trial.normalizedTranscript != trial.rawTranscript) {
                            Text("Understood: ${trial.normalizedTranscript}", fontSize = 12.sp, color = AppTheme.colors.accentSuccess)
                        }
                        val rmsText = if (trial.rmsDb.isFinite()) String.format(Locale.US, "%.1f dB", trial.rmsDb) else "n/a"
                        Text(
                            text = "lang=${trial.detectedLanguage.ifBlank { "auto" }} · inf=${trial.inferenceMs}ms · dur=${trial.audioDurationMs}ms · RMS=$rmsText · SNR=${String.format(Locale.US, "%.1f", trial.snrDb)}dB · VAD=${trial.vadSegments} · sec=${trial.usedSecondary} · conf=${trial.confidenceLevel.name}",
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = trial.markedAccurate == true,
                                onClick = { viewModel.markTrialAccuracy(trial.id, true) },
                                label = { Text("Accurate", fontSize = 10.sp) }
                            )
                            FilterChip(
                                selected = trial.markedAccurate == false,
                                onClick = { viewModel.markTrialAccuracy(trial.id, false) },
                                label = { Text("Has Error", fontSize = 10.sp) }
                            )
                        }
                    }
                }
            }
        }
    }
}
