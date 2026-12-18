package com.opendroid.ai.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.cognition.ModelExecutionMode
import com.opendroid.ai.core.cognition.OriginNeuralAuditSpec
import com.opendroid.ai.core.cognition.OriginTrainingClass
import com.opendroid.ai.core.cognition.ProviderRole
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.theme.*
import com.opendroid.ai.ui.viewmodel.ModelHubViewModel

private enum class ModelHubTab(val title: String) {
    MODES("Modes"),
    PROVIDERS("Providers"),
    ORIGIN("ORIGIN"),
    TRAINING("Learn"),
    MEMORY("Memory"),
    BUDGET("Budgets")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelHubScreen(
    viewModel: ModelHubViewModel,
    onNavigateBack: () -> Unit
) {
    val cfg by viewModel.llmConfig.collectAsState()
    val connections by viewModel.connections.collectAsState()
    val originSnap by viewModel.originSnapshot.collectAsState()
    val studio by viewModel.originStudio.collectAsState()
    val memoryHub by viewModel.memoryHub.collectAsState()
    val reflexPrefs by viewModel.reflexPreferences.collectAsState()
    val reflexQueue by viewModel.reflexQueue.collectAsState()
    val unifiedState by viewModel.unifiedState.collectAsState()
    val latencyHistory by viewModel.latencyHistory.collectAsState()
    val originBenchmarks by viewModel.originBenchmarks.collectAsState()
    val isBenchmarking by viewModel.isBenchmarkingOrigin.collectAsState()
    val sysTelemetry by viewModel.systemTelemetry.collectAsState()
    val providerSpend by viewModel.providerSpendUsd.collectAsState()
    val lastOrch by viewModel.lastOrchestration.collectAsState()
    val events by viewModel.recentEvents.collectAsState()
    val evoSnap by viewModel.evolutionSnapshot.collectAsState()
    val evoGaps by viewModel.evolutionGaps.collectAsState()
    val codexSkills by viewModel.codexSkills.collectAsState()
    var backupPassphrase by remember { mutableStateOf("") }

    var selectedTab by remember { mutableStateOf(ModelHubTab.MODES) }
    var newInput by remember { mutableStateOf("") }
    var newHint by remember { mutableStateOf("") }
    var editingMemory by remember { mutableStateOf<MnemosyneMemoryEntity?>(null) }
    var editDraftText by remember { mutableStateOf("") }

    editingMemory?.let { memTarget ->
        AlertDialog(
            onDismissRequest = { editingMemory = null },
            title = { Text("Edit MNEMOSYNE Memory", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = editDraftText,
                    onValueChange = { editDraftText = it },
                    label = { Text("${memTarget.category} content", fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.editMemoryRecord(memTarget.id, editDraftText)
                    editingMemory = null
                }) {
                    Text("Save", color = AccentCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMemory = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Intelligence Studio", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${cfg.modelExecutionMode.label} · ${cfg.activeProvider} · Voice=${unifiedState.voiceSpeaker} (${unifiedState.phase.name})",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            ScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = DarkBackground,
                contentColor = TextPrimary,
                edgePadding = 0.dp
            ) {
                ModelHubTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        text = {
                            Text(
                                tab.title,
                                fontSize = 12.sp,
                                fontWeight = if (selectedTab == tab) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selectedTab == tab) TextPrimary else TextSecondary
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                when (selectedTab) {
                    ModelHubTab.MODES -> {
                        items(ModelExecutionMode.entries) { mode ->
                            val selected = cfg.modelExecutionMode == mode
                            AmeCard(
                                onClick = { viewModel.selectExecutionMode(mode) }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(mode.label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(mode.description, color = TextSecondary, fontSize = 12.sp)
                                    }
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.selectExecutionMode(mode) }
                                    )
                                }
                            }
                        }
                    }

                    ModelHubTab.PROVIDERS -> {
                        items(connections, key = { it.id }) { spec ->
                            AmeCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(spec.displayName, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            text = "${spec.defaultModelId} · ${spec.privacyTier.name} · ${if (spec.healthy) "Ready" else "Needs Key/Model"}",
                                            color = if (spec.healthy) TextSecondary else AccentRed,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Roles: ${spec.preferredRoles.joinToString { it.label }}",
                                            color = TextSecondary,
                                            fontSize = 10.sp
                                        )
                                    }
                                    Switch(
                                        checked = spec.enabled,
                                        onCheckedChange = { viewModel.toggleConnectionEnabled(spec) }
                                    )
                                }
                            }
                        }
                    }

                    ModelHubTab.ORIGIN -> {
                        item {
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("ORIGIN II Local Intelligence", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Active Baseline: ${originSnap.displayName} (${originSnap.activeModelId})", color = TextSecondary, fontSize = 12.sp)
                                    Text(
                                        text = "Integrity: ${if (originSnap.checksumVerified) "SHA-256 Verified" else "Not staged"} · Thermal Code: ${originSnap.thermalStatusCode} · Free RAM: ${sysTelemetry.availableRamMb} MB",
                                        color = if (originSnap.checksumVerified) AccentCyan else TextSecondary,
                                        fontSize = 11.sp
                                    )
                                    if (originSnap.lastTotalMs > 0L) {
                                        Text(
                                            text = "TTFT: ${originSnap.lastTtftMs}ms · Total: ${originSnap.lastTotalMs}ms · Decode: ${"%.1f".format(originSnap.lastDecodeTokensPerSec)} tok/s · PSS: ${"%.1f".format(originSnap.lastPeakPssMb)} MB",
                                            color = TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Text(
                                        text = "Neural Audit: ${OriginNeuralAuditSpec.TRAINABLE_FP32_PARAMS} FP32 LoRA style-head params | External Transformer LoRA inference supported: ${OriginNeuralAuditSpec.EXTERNAL_TRANSFORMER_LORA_INFERENCE_SUPPORTED}",
                                        color = TextSecondary,
                                        fontSize = 10.sp
                                    )
                                    Text(
                                        text = "Active Adapter: ${originSnap.activeAdapterId ?: "Base Frozen Weights"}",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                    Button(
                                        onClick = { viewModel.runOriginModelSuiteBenchmark() },
                                        enabled = !isBenchmarking
                                    ) {
                                        Text(if (isBenchmarking) "Benchmarking..." else "Benchmark Installed Models", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        items(originBenchmarks, key = { it.modelId }) { row ->
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("${row.displayName} (${row.sizeLabel}, ctx=${row.contextWindow})", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    if (row.skippedReason != null) {
                                        Text("Skipped: ${row.skippedReason}", color = TextSecondary, fontSize = 11.sp)
                                    } else {
                                        Text(
                                            "Reason=${row.reasoningPass} · Multi=${row.multilingualPass} · Instr=${row.instructionPass} · Persona=${row.personalityPass} · JSON=${row.toolJsonPass}",
                                            color = AccentCyan,
                                            fontSize = 11.sp
                                        )
                                        Text(
                                            "Mean TTFT=${row.meanTtftMs}ms · Mean Total=${row.meanTotalMs}ms · ${"%.1f".format(row.meanDecodeTokPerSec)} tok/s · PSS=${"%.1f".format(row.peakPssMb)} MB",
                                            color = TextSecondary,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    ModelHubTab.TRAINING -> {
                        item {
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("ORIGIN LEARN Training Studio", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                            Text("Private opt-in dataset & native ARM64 LoRA preference adapter", color = TextSecondary, fontSize = 11.sp)
                                        }
                                        Switch(
                                            checked = cfg.originDatasetOptIn,
                                            onCheckedChange = { viewModel.setOriginDatasetOptIn(it) }
                                        )
                                    }
                                    OutlinedTextField(
                                        value = newInput,
                                        onValueChange = { newInput = it },
                                        label = { Text("Example owner prompt", fontSize = 12.sp) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = newHint,
                                        onValueChange = { newHint = it },
                                        label = { Text("Preferred Ameila response cue", fontSize = 12.sp) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.addTrainingSample(newInput, newHint, OriginTrainingClass.WARM_AFFECTIONATE)
                                                newInput = ""
                                                newHint = ""
                                            },
                                            border = BorderStroke(1.dp, TextSecondary.copy(alpha = 0.5f))
                                        ) {
                                            Text("Add Sample", fontSize = 12.sp, color = TextPrimary)
                                        }
                                        Button(
                                            onClick = { viewModel.runOriginAdapterTraining() },
                                            enabled = !studio.isTraining && cfg.originDatasetOptIn
                                        ) {
                                            Text(if (studio.isTraining) "Training..." else "Train LoRA", fontSize = 12.sp)
                                        }
                                        OutlinedButton(onClick = { viewModel.rollbackAdapter() }) {
                                            Text("Rollback", fontSize = 12.sp, color = TextPrimary)
                                        }
                                    }
                                    studio.statusMessage?.let { msg ->
                                        Text(msg, color = AccentCyan, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                        items(studio.adapters, key = { it.adapterId }) { ad ->
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        "${ad.adapterId} (v${ad.version}) ${if (ad.active) "· ACTIVE" else ""}",
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        "Loss ${"%.4f".format(ad.initialLoss)} -> ${"%.4f".format(ad.finalLoss)} · ValAcc ${"%.2f".format(ad.finalValAcc)} · JNI=${ad.usedNativeJni}",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                    Text(
                                        "SHA-256: ${ad.adapterSha256.take(24)}...",
                                        color = TextSecondary,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                        items(studio.datasetItems, key = { it.id }) { item ->
                            AmeCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.inputText, color = TextPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${item.targetClass.label}: ${item.preferredResponseHint}", color = TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(onClick = { viewModel.deleteTrainingSample(item.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete sample", tint = AccentRed, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    ModelHubTab.MEMORY -> {
                        item {
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("MNEMOSYNE II & REFLEX II Control", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "SQLite + FTS4 + INT8 Vectors: ${memoryHub.validMemories} active / ${memoryHub.totalMemories} total · Queued REFLEX=${reflexQueue.size}",
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    )
                                    OutlinedTextField(
                                        value = memoryHub.searchQuery,
                                        onValueChange = { viewModel.searchMemories(it) },
                                        label = { Text("Search memories (hybrid FTS4 + semantic)", fontSize = 11.sp) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("REFLEX Quiet Hours (23:00–07:00)", color = TextSecondary, fontSize = 12.sp)
                                        Switch(
                                            checked = reflexPrefs.quietHoursEnabled,
                                            onCheckedChange = { viewModel.toggleReflexQuietHours() }
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(onClick = { viewModel.scanReflexCommitments() }) {
                                            Text("Scan Due", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.runDreamConsolidation() }) {
                                            Text("DREAM", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.exportMemoriesJson() }) {
                                            Text("Export", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.wipeAllMemories() }) {
                                            Text("Wipe", fontSize = 11.sp, color = AccentRed)
                                        }
                                    }
                                    memoryHub.statusNote?.let { note ->
                                        Text(note, color = AccentCyan, fontSize = 11.sp)
                                    }
                                    HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 4.dp))
                                    Text(
                                        "EVOLUTION II: Gaps=${evoSnap.openCuriosityGaps} · Skills=${evoSnap.codexSkillCount} (Cand=${evoSnap.candidateDiscoveredSkills}) · Traces=${evoSnap.traceCount} · Scholar=${evoSnap.scholarNoteCount}",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                    OutlinedTextField(
                                        value = backupPassphrase,
                                        onValueChange = { backupPassphrase = it },
                                        label = { Text("Encrypted backup passphrase (6+ chars)", fontSize = 11.sp) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(onClick = { viewModel.exportEncryptedBackup(backupPassphrase) }) {
                                            Text("Encrypt Export", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = {
                                            val payload = memoryHub.lastExportJson
                                            if (!payload.isNullOrBlank()) {
                                                viewModel.restoreEncryptedBackup(payload, backupPassphrase)
                                            }
                                        }) {
                                            Text("Verify Restore", fontSize = 11.sp, color = TextPrimary)
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(onClick = { viewModel.runTraceSkillDiscovery() }) {
                                            Text("Mine Skills", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.archiveOldEvolutionRecords() }) {
                                            Text("Archive Old", fontSize = 11.sp, color = TextPrimary)
                                        }
                                    }
                                    codexSkills.filter { !it.authorized }.take(3).forEach { cand ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Candidate: ${cand.name}", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                            TextButton(onClick = { viewModel.authorizeDiscoveredSkill(cand.id) }) {
                                                Text("Authorize", fontSize = 11.sp, color = AccentCyan)
                                            }
                                        }
                                    }
                                    evoGaps.filter { it.status == com.opendroid.ai.core.cognition.GapStatus.OPEN }.take(2).forEach { gap ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("${gap.gapCategory}: ${gap.topic}", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                            TextButton(onClick = { viewModel.resolveCuriosityGap(gap.id, "Resolved by owner in hub") }) {
                                                Text("Resolve", fontSize = 11.sp, color = AccentCyan)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        items(memoryHub.recentMemories, key = { it.id }) { mem ->
                            AmeCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "${mem.category} · ${mem.provenance} · conf=${"%.2f".format(mem.confidence)}${if (!mem.isCurrentValid) " [ARCHIVED]" else ""}",
                                            color = TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(mem.content, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("Scope: ${mem.accessScope}${mem.projectTag?.let { " · Project: $it" }.orEmpty()}", color = TextSecondary, fontSize = 10.sp)
                                    }
                                    Row {
                                        IconButton(onClick = {
                                            editDraftText = mem.content
                                            editingMemory = mem
                                        }) {
                                            Icon(Icons.Default.Edit, contentDescription = "Edit memory", tint = AccentCyan, modifier = Modifier.size(16.dp))
                                        }
                                        TextButton(onClick = { viewModel.softForgetMemoryRecord(mem.id) }) {
                                            Text("Forget", fontSize = 10.sp, color = TextSecondary)
                                        }
                                        IconButton(onClick = { viewModel.deleteMemoryRecord(mem.id) }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete memory", tint = AccentRed, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ModelHubTab.BUDGET -> {
                        item {
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Telemetry, Privacy & Budgets", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Mic Permission: ${if (sysTelemetry.micPermissionGranted) "Granted" else "Not granted"} · Free RAM: ${sysTelemetry.availableRamMb} MB · Thermal: ${sysTelemetry.thermalStatusCode}",
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    )
                                    val lastTrace = unifiedState.lastLatencyTrace ?: latencyHistory.lastOrNull()
                                    Text(
                                        text = if (lastTrace != null) {
                                            "Measured Turn: mem=${lastTrace.memoryRetrievalMs ?: "—"}ms · ttft=${lastTrace.firstTokenMs ?: "—"}ms · onset=${lastTrace.audibleOnsetMs ?: "—"}ms · total=${lastTrace.totalEndToEndMs ?: "—"}ms · stop=${lastTrace.emergencyStopMs ?: "—"}ms"
                                        } else {
                                            "Measured Turn: No live turn recorded yet (run a voice/chat turn)."
                                        },
                                        color = AccentCyan,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                    Text(
                                        "Max parallel calls/turn: ${cfg.budgetGuardConfig.maxCallsPerTurn} · Daily Cap: \$${"%.2f".format(cfg.budgetGuardConfig.maxDailyEstimatedCostUsd)}",
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(1, 2, 3, 4).forEach { cap ->
                                            OutlinedButton(onClick = { viewModel.setMaxCallsPerTurn(cap) }) {
                                                Text("${cap}x", color = TextPrimary, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                    if (providerSpend.isNotEmpty()) {
                                        Text(
                                            "Session Est. Spend: ${providerSpend.entries.joinToString { "${it.key}=\$${"%.4f".format(it.value)}" }}",
                                            color = TextSecondary,
                                            fontSize = 11.sp
                                        )
                                    }
                                    lastOrch?.let { orch ->
                                        Text("Last Attribution: ${orch.attributionSummary}", color = AccentCyan, fontSize = 11.sp)
                                    }
                                    if (events.isNotEmpty()) {
                                        Text("HYPERMIND Event Feed (${events.size}):", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        events.take(5).forEach { ev ->
                                            Text("• $ev", color = TextSecondary, fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
