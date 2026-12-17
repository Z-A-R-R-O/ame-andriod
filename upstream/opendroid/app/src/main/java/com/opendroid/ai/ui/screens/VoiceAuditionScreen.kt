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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.voice.IdentityApprovalStatus
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.SpeechLanguage
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.VoiceAuditionCatalog
import com.opendroid.ai.core.voice.VoiceCapabilityRegistry
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.core.voice.VoiceModelAvailability
import com.opendroid.ai.core.voice.WhiteExpressionMode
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
    val useExpressiveRendering by viewModel.useExpressiveRendering.collectAsState()
    val auditionIntensity by viewModel.auditionIntensity.collectAsState()
    val auditionMode by viewModel.auditionMode.collectAsState()
    val blindDeck by viewModel.blindDeck.collectAsState()
    val revealIdentities by viewModel.revealIdentities.collectAsState()
    val ratings by viewModel.ratings.collectAsState()
    val activeAuditionCode by viewModel.activeAuditionCode.collectAsState()
    val preferredWinnerCode by viewModel.preferredWinnerCode.collectAsState()
    val appliedStatusMessage by viewModel.appliedStatusMessage.collectAsState()
    val selectedMicPromptIndex by viewModel.selectedMicPromptIndex.collectAsState()
    val selectedCategoryId by viewModel.selectedCategoryId.collectAsState()
    val isRecording by viewModel.isRecordingLiveMic.collectAsState()
    val livePartial by viewModel.liveMicPartial.collectAsState()
    val liveTrials by viewModel.liveMicTrials.collectAsState()
    val liveError by viewModel.liveMicError.collectAsState()
    val voiceIdentities by viewModel.voiceIdentities.collectAsState()
    val selectedIdentityId by viewModel.selectedIdentityId.collectAsState()
    val selectedGenMode by viewModel.selectedGenerationMode.collectAsState()
    val omniVoiceAvailability by viewModel.omniVoiceAvailability.collectAsState()
    val useSection27Bank by viewModel.useSection27Bank.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Personality & Expression Studio", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        Text(
                            "Project ALIVE · White V · ${viewModel.assetCount} Curated Clips & 50-Mic Lab",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        viewModel.stopAudition()
                        onNavigateBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        viewModel.refreshDeck((System.currentTimeMillis() % 10_000L).toInt())
                    }) {
                        Icon(Icons.Default.Shuffle, contentDescription = "Reshuffle Blind Order", tint = AccentCyan)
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
                        label = { Text("Expression Studio (${VoiceAuditionCatalog.PROMPTS.size})") }
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text("HEAR II 50-Mic Acceptance") }
                    )
                }
            }

            if (selectedTab == 0) {
                item {
                    val activeIdentity = voiceIdentities.firstOrNull { it.identityId == selectedIdentityId }
                        ?: voiceIdentities.firstOrNull()
                    val ovReady = omniVoiceAvailability is VoiceModelAvailability.Installed
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text(
                            text = "RESONANCE Identity · ${activeIdentity?.shortLabel ?: "Sweet Spark"}",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                        Text(
                            text = if (ovReady) {
                                "OmniVoice Adaptive ready (${activeIdentity?.approvalStatus?.label ?: "Provisional"}) · ${viewModel.omniVoiceDiagnostics}"
                            } else {
                                "OmniVoice GGUF models not installed yet — install in Voice Settings; White GPU previews remain active."
                            },
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            voiceIdentities.forEach { idProf ->
                                val approvedSuffix = if (idProf.approvalStatus == IdentityApprovalStatus.APPROVED) " ★" else ""
                                FilterChip(
                                    selected = idProf.identityId == selectedIdentityId,
                                    onClick = { viewModel.selectIdentityCandidate(idProf.identityId) },
                                    label = { Text("${idProf.shortLabel}$approvedSuffix", fontSize = 11.sp) }
                                )
                            }
                        }
                        if (activeIdentity != null) {
                            Text(
                                text = activeIdentity.subtitle,
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                OmniVoiceGenerationMode.INSTANT,
                                OmniVoiceGenerationMode.NATURAL,
                                OmniVoiceGenerationMode.EXPRESSIVE,
                                OmniVoiceGenerationMode.ULTRA
                            ).forEach { gm ->
                                FilterChip(
                                    selected = selectedGenMode == gm,
                                    onClick = { viewModel.selectGenerationMode(gm) },
                                    label = { Text("${gm.label} (${gm.defaultSteps})", fontSize = 10.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.auditionActiveIdentityWithOmniVoice() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Preview Identity", fontSize = 11.sp)
                            }
                            Button(
                                onClick = { viewModel.confirmAndActivateSelectedIdentity() },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Confirm & Activate", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                item {
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text("1. Tap Any Emotional Expression to Hear It Live", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            "Plays Ame White ALIVE Hybrid on 1 continuous 24 kHz GPU AudioTrack (${viewModel.assetCount} approved offline clips).",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            VoiceAuditionCatalog.CATEGORY_PREVIEWS.forEach { cat ->
                                FilterChip(
                                    selected = selectedCategoryId == cat.id || activeAuditionCode == cat.id,
                                    onClick = { viewModel.auditionCategoryPreview(cat) },
                                    label = { Text(cat.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        if (activeAuditionCode != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { viewModel.stopAudition() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop Playback", tint = AccentRed, modifier = Modifier.size(16.dp))
                                Text(" Emergency Stop Audio", color = AccentRed, fontSize = 12.sp)
                            }
                        }
                    }
                }

                item {
                    val activeBank = if (useSection27Bank) {
                        VoiceAuditionCatalog.SECTION_27_COMPARISON_PROMPTS
                    } else {
                        VoiceAuditionCatalog.PROMPTS
                    }
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("2. Comparison Phrase (${activeBank.size} samples)", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                            FilterChip(
                                selected = useSection27Bank,
                                onClick = { viewModel.toggleSection27Bank(!useSection27Bank) },
                                label = { Text("Section 27 (10)", fontSize = 10.sp) }
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            activeBank.forEach { p ->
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text("ExpressiveSpeechRenderer V2", fontSize = 12.sp, color = TextPrimary)
                                Text(
                                    if (useExpressiveRendering) "Phoneme/pause-aware delivery enabled" else "Original unnormalized text",
                                    fontSize = 10.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = useExpressiveRendering,
                                onCheckedChange = { viewModel.toggleExpressiveRendering(it) }
                            )
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                AmePersonalityMode.EVERYDAY,
                                AmePersonalityMode.PLAYFUL,
                                AmePersonalityMode.CARING,
                                AmePersonalityMode.CELEBRATION,
                                AmePersonalityMode.CALM,
                                AmePersonalityMode.STORYTELLING
                            ).forEach { m ->
                                FilterChip(
                                    selected = auditionMode == m,
                                    onClick = { viewModel.updateAuditionMode(m) },
                                    label = { Text(m.label, fontSize = 10.sp) }
                                )
                            }
                        }
                        Text(
                            text = "Expression Intensity (${(auditionIntensity * 100).toInt()}%) · Pace (${String.format(Locale.US, "%.2fx", config.ttsSpeechRate)})",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Slider(
                            value = auditionIntensity,
                            onValueChange = { viewModel.updateAuditionIntensity(it) },
                            valueRange = 0f..1f
                        )
                        Slider(
                            value = config.ttsSpeechRate,
                            onValueChange = { viewModel.updateSpeakingPace(it) },
                            valueRange = 0.78f..1.25f
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (revealIdentities) "Labels & capability truth revealed" else "Blind mode (rate before revealing)",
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
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("3. Persistent Personality & Expression Controls", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        val pCfg = config.personalityProfile
                        val studioSliders = listOf(
                            Triple("Warmth", pCfg.warmth) { v: Float -> viewModel.updatePersonalityProfile { it.copy(warmth = v) } },
                            Triple("Charm", pCfg.charm) { v: Float -> viewModel.updatePersonalityProfile { it.copy(charm = v) } },
                            Triple("Playfulness", pCfg.playfulness) { v: Float -> viewModel.updatePersonalityProfile { it.copy(playfulness = v) } },
                            Triple("Emotional Intensity", pCfg.expressionIntensity) { v: Float -> viewModel.updatePersonalityProfile { it.copy(expressionIntensity = v) } },
                            Triple("Vocal Expressiveness", pCfg.vocalExpressiveness) { v: Float -> viewModel.updatePersonalityProfile { it.copy(vocalExpressiveness = v) } },
                            Triple("Laughter Frequency", pCfg.laughterFrequency) { v: Float -> viewModel.updatePersonalityProfile { it.copy(laughterFrequency = v) } }
                        )
                        studioSliders.forEach { (title, currentVal, onChange) ->
                            Text(
                                text = "$title · ${(currentVal * 100).toInt()}%",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                            Slider(value = currentVal, onValueChange = onChange, valueRange = 0f..1f)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Hybrid Expression Assets", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = pCfg.hybridExpressionsEnabled,
                                onCheckedChange = { enabled -> viewModel.updatePersonalityProfile { it.copy(hybridExpressionsEnabled = enabled) } }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Natural Pauses & Breathing Gaps", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = pCfg.naturalPausesEnabled,
                                onCheckedChange = { enabled -> viewModel.updatePersonalityProfile { it.copy(naturalPausesEnabled = enabled) } }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("CADENCE Dynamic Vocal Pacing", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = pCfg.cadenceEnabled,
                                onCheckedChange = { enabled -> viewModel.updatePersonalityProfile { it.copy(cadenceEnabled = enabled) } }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Expressive Spelling in Chat", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = pCfg.allowExpressiveSpelling,
                                onCheckedChange = { enabled -> viewModel.updatePersonalityProfile { it.copy(allowExpressiveSpelling = enabled) } }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Contextual Adaptation", fontSize = 12.sp, color = TextPrimary)
                            Switch(
                                checked = pCfg.autoContextualAdaptation,
                                onCheckedChange = { enabled -> viewModel.updatePersonalityProfile { it.copy(autoContextualAdaptation = enabled) } }
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        val cap = VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID
                        Text(
                            text = "Honest Capability Tier: ${cap.honestyNote}",
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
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
                                    text = if (revealIdentities) "${slot.blindCode} · ${slot.expressionMode.label}" else slot.blindCode,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = if (revealIdentities) slot.engineSummary else "Hidden mode (Original / Prosody / ALIVE) · Tap Play",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                                if (revealIdentities) {
                                    Text(
                                        text = slot.capabilityHonestyNote,
                                        fontSize = 10.sp,
                                        color = TextSecondary
                                    )
                                }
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
                    val activeMicPrompt = VoiceAuditionCatalog.REAL_MIC_TEST_PROMPTS[selectedMicPromptIndex]
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.md)) {
                        Text("HEAR II 50-Utterance Real Microphone Acceptance", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            text = "Speak live into the Galaxy S24 mic (audio stays transient in RAM; WER/SNR logged per turn).",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Script ${selectedMicPromptIndex + 1}/50 · ${activeMicPrompt.scenarioCategory}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AccentCyan
                            )
                            Row {
                                TextButton(onClick = { viewModel.selectMicPromptIndex(selectedMicPromptIndex - 1) }) {
                                    Text("Prev", fontSize = 11.sp)
                                }
                                TextButton(onClick = { viewModel.selectMicPromptIndex(selectedMicPromptIndex + 1) }) {
                                    Text("Next", fontSize = 11.sp)
                                }
                            }
                        }
                        Text(
                            text = "Read aloud: \"${activeMicPrompt.expectedPhrase}\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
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
                        val avgWer = liveTrials.mapNotNull { it.estimatedWerPct }.average().takeIf { !it.isNaN() }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Trials (${liveTrials.size}) · Verified: $correctCount/$ratedCount" +
                                    (avgWer?.let { " · Avg WER ${String.format(Locale.US, "%.1f%%", it)}" } ?: ""),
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
                            text = "${trial.modelLabel} · GTCRN=${if (trial.gtcrnEnabled) "ON" else "OFF"} · ${trial.audioSourceLabel}" +
                                (trial.estimatedWerPct?.let { " · WER ${String.format(Locale.US, "%.0f%%", it)}" } ?: ""),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AccentCyan
                        )
                        if (!trial.expectedPhrase.isNullOrBlank()) {
                            Text("Target (${trial.expectedPromptId}): ${trial.expectedPhrase}", fontSize = 10.sp, color = TextSecondary)
                        }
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
