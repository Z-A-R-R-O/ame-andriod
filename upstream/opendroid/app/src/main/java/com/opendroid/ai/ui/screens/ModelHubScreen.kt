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
import com.opendroid.ai.core.cognition.OriginTrainingClass
import com.opendroid.ai.core.cognition.ProviderRole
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
    val lastOrch by viewModel.lastOrchestration.collectAsState()
    val events by viewModel.recentEvents.collectAsState()

    var selectedTab by remember { mutableStateOf(ModelHubTab.MODES) }
    var newInput by remember { mutableStateOf("") }
    var newHint by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PRISM & ORIGIN Hub", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Mode: ${cfg.modelExecutionMode.label} · Active: ${cfg.activeProvider}",
                            color = TextSecondary,
                            fontSize = 11.sp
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
                                    Text("ORIGIN Offline Runtime", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Model: ${originSnap.displayName} (${originSnap.activeModelId})", color = TextSecondary, fontSize = 12.sp)
                                    Text(
                                        text = "Integrity: ${if (originSnap.checksumVerified) "SHA-256 Verified" else "Not staged"} · Thermal Code: ${originSnap.thermalStatusCode}",
                                        color = if (originSnap.checksumVerified) AccentCyan else TextSecondary,
                                        fontSize = 12.sp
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
                                        text = "Active Adapter: ${originSnap.activeAdapterId ?: "Base Frozen Weights"}",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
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
                                    Text("MNEMOSYNE ULTRA Privacy & Control", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Durable SQLite + FTS4 + INT8 Vectors: ${memoryHub.validMemories} active / ${memoryHub.totalMemories} total",
                                        color = TextSecondary,
                                        fontSize = 12.sp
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
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { viewModel.runDreamConsolidation() }) {
                                            Text("Run DREAM", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.exportMemoriesJson() }) {
                                            Text("Export JSON", fontSize = 11.sp, color = TextPrimary)
                                        }
                                        OutlinedButton(onClick = { viewModel.wipeAllMemories() }) {
                                            Text("Wipe All", fontSize = 11.sp, color = AccentRed)
                                        }
                                    }
                                    memoryHub.statusNote?.let { note ->
                                        Text(note, color = AccentCyan, fontSize = 11.sp)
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
                                            "${mem.category} · ${mem.provenance}${if (!mem.isCurrentValid) " [SUPERSEDED]" else ""}",
                                            color = TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(mem.content, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("Scope: ${mem.accessScope}", color = TextSecondary, fontSize = 10.sp)
                                    }
                                    IconButton(onClick = { viewModel.deleteMemoryRecord(mem.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete memory", tint = AccentRed, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    ModelHubTab.BUDGET -> {
                        item {
                            AmeCard {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Budgets & PRISM Telemetry", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Max parallel calls per turn: ${cfg.budgetGuardConfig.maxCallsPerTurn} · Daily Cap: \$${"%.2f".format(cfg.budgetGuardConfig.maxDailyEstimatedCostUsd)}",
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
