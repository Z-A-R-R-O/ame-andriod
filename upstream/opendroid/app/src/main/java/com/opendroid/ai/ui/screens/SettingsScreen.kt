package com.opendroid.ai.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OllamaTimeout
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.resolvedAutoMode
import com.opendroid.ai.data.models.resolvedOllamaTimeoutSeconds
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.aora.AoraState
import com.opendroid.ai.ui.lovq.EdgeStudioSection
import com.opendroid.ai.core.voice.KokoroBackendMode
import com.opendroid.ai.core.voice.KokoroModelSpec
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.LiteRtKokoroModelSpec
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.OmniVoiceModelSpec
import com.opendroid.ai.core.voice.ResonanceIdentityCatalog
import com.opendroid.ai.core.voice.TtsModelArchitecture
import com.opendroid.ai.core.voice.LocalVoiceCatalog
import com.opendroid.ai.core.voice.SpeechLanguage
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.core.voice.SpeechRecognitionQualityProfile
import com.opendroid.ai.core.voice.VoiceModelAvailability
import com.opendroid.ai.core.voice.VoiceOutputProvider
import com.opendroid.ai.core.voice.AliasNormalizationScope
import com.opendroid.ai.core.voice.PersonalDictionaryCategory
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.VoiceInputSourceMode
import com.opendroid.ai.core.personality.ConversationalPacing
import com.opendroid.ai.core.personality.EmojiPreference
import com.opendroid.ai.core.personality.ExpressionPresetProfile
import com.opendroid.ai.core.personality.ResponseLengthPreference
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.OnDeviceBackend
import com.opendroid.ai.core.llm.ConnectionTestState
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.service.McpConfigRecoveryState
import com.opendroid.ai.data.repository.ProviderCredentialPersistenceState
import com.google.mlkit.genai.prompt.*
import com.google.mlkit.genai.common.FeatureStatus
import com.opendroid.ai.BuildConfig
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.components.AmeStatusPill
import com.opendroid.ai.ui.components.AmeSwitchRow
import com.opendroid.ai.ui.components.SpeechModelManagerPanel
import com.opendroid.ai.ui.theme.*
import com.opendroid.ai.ui.viewmodel.SettingsViewModel
import com.opendroid.ai.data.db.entities.ModelEntity
import com.opendroid.ai.data.db.entities.ModelStatus
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import kotlinx.coroutines.launch
import java.util.Locale

enum class SettingsCategory(
    val title: String,
    val subtitle: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    IDENTITY("Ameila & Personality", "Zarro-first behavior & warm voice greeting", Icons.Default.AutoAwesome),
    ALWAYS_ALIVE("Always Alive", "Background wake health, permissions, test & recovery", Icons.Default.Mic),
    VOICE("Voice & Wake Detection", "Offline \"Hey Ameila\" / \"Amy\" / \"Ame\", speech & TTS", Icons.Default.GraphicEq),
    EDGE("EDGE", "Edge handle, vertical/horizontal position & panel", Icons.Default.Tune),
    AI_PROVIDERS("AI Providers", "Cloud models, Ollama, Copilot & encrypted keys", Icons.Default.Psychology),
    LOCAL_MODELS("Local Models", "Offline Whisper speech models & on-device LLMs", Icons.Default.Download),
    PRIVACY("Privacy & Security", "Approvals, safety boundaries & policies", Icons.Default.Lock),
    PERMISSIONS("Permissions & Integrations", "Microphone, Accessibility, Auto-Reply & Routines", Icons.Default.Security),
    APPEARANCE("Appearance", "Light & dark surface theme & motion", Icons.Default.Palette),
    DIAGNOSTICS("Diagnostics", "Speed benchmarks, wake status & crash logs", Icons.Default.Speed),
    ABOUT("About & Licensing", "AME v${BuildConfig.VERSION_NAME}, Help & Open-Source Licenses", Icons.Default.Info)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToBenchmark: () -> Unit,
    onNavigateToVoiceAudition: () -> Unit = {},
    onNavigateToModelHub: () -> Unit = {},
    onNavigateToPrivacyPolicy: () -> Unit = {},
    onNavigateToTermsOfUse: () -> Unit = {},
    onNavigateToHelpCenter: () -> Unit = {},
    onNavigateToLicense: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    onNavigateToAutoReply: () -> Unit = {},
    onNavigateToNotificationHistory: () -> Unit = {},
    onNavigateToPermissions: () -> Unit = {},
    onNavigateToCrashLog: () -> Unit = {},
    onNavigateToRoutines: () -> Unit = {},
    requestedCategoryName: String? = null,
    onRequestedCategoryConsumed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val config by viewModel.llmConfig.collectAsState()
    val connectionResults by viewModel.connectionResults.collectAsState()
    val dbModels by viewModel.allModels.collectAsState()
    val storageInfo by viewModel.storageInfo.collectAsState()
    val hfToken by viewModel.huggingFaceToken.collectAsState()
    val providerCredentialRecoveryState by viewModel.providerCredentialRecoveryState.collectAsState()
    val providerCredentialPersistenceState by viewModel.providerCredentialPersistenceState.collectAsState()
    val mcpConfigRecoveryState by viewModel.mcpConfigRecoveryState.collectAsState()
    val mcpResetFailed by viewModel.mcpResetFailed.collectAsState()
    val speechModelAvailability by viewModel.speechModelAvailability.collectAsState()
    val speechDownloadProgress by viewModel.speechDownloadProgress.collectAsState()
    val speechModelError by viewModel.speechModelError.collectAsState()
    val voiceModelAvailability by viewModel.voiceModelAvailability.collectAsState()
    val voiceDownloadProgress by viewModel.voiceDownloadProgress.collectAsState()
    val liteRtGpuAvailability by viewModel.liteRtGpuAvailability.collectAsState()
    val liteRtDownloadProgress by viewModel.liteRtDownloadProgress.collectAsState()
    val omniVoiceAvailability by viewModel.omniVoiceAvailability.collectAsState()
    val omniVoiceDownloadProgress by viewModel.omniVoiceDownloadProgress.collectAsState()
    val voiceIdentities by viewModel.voiceIdentities.collectAsState()
    val voiceModelError by viewModel.voiceModelError.collectAsState()
    val availableLocalVoices by viewModel.availableLocalVoices.collectAsState()
    val previewingVoiceKey by viewModel.previewingVoiceKey.collectAsState()

    var selectedCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedCategoryName) {
        val target = requestedCategoryName?.trim()
        if (!target.isNullOrEmpty()) {
            selectedCategoryName = if (SettingsCategory.entries.any { it.name == target }) target else null
            onRequestedCategoryConsumed()
        }
    }
    val selectedCategory = selectedCategoryName?.let { name ->
        SettingsCategory.entries.firstOrNull { it.name == name }
    }
    LaunchedEffect(selectedCategory) {
        if (selectedCategory == SettingsCategory.VOICE || selectedCategory == SettingsCategory.LOCAL_MODELS) {
            viewModel.refreshVoiceState()
        }
    }
    BackHandler(enabled = selectedCategory != null) {
        selectedCategoryName = null
    }

    val providers = listOf(
        "Google Gemini",
        "OpenAI",
        "Anthropic Claude",
        "Groq",
        "Mistral AI",
        "OpenRouter",
        "Together AI",
        "Cohere",
        "DeepSeek",
        "Copilot API",
        "Opencode-Go",
        "Custom OpenAI Compatible",
        "Ollama",
        "On-Device AI"
    )

    var providerDropdownExpanded by remember { mutableStateOf(false) }
    var keysSectionExpanded by remember { mutableStateOf(false) }
    var voiceSectionExpanded by remember { mutableStateOf(false) }
    var planningSectionExpanded by remember { mutableStateOf(true) }

    var showAuthRequiredDialog by remember { mutableStateOf<String?>(null) }
    var licenseUrlForDialog by remember { mutableStateOf("") }
    var showCellularWarningDialog by remember { mutableStateOf<String?>(null) }
    var pendingCellularResumeModelId by remember { mutableStateOf<String?>(null) }
    var activeImportModelId by remember { mutableStateOf<String?>(null) }
    var importAsCustomModel by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            when {
                importAsCustomModel -> viewModel.importCustomLocalModel(uri)
                activeImportModelId != null -> viewModel.importLocalModel(activeImportModelId!!, uri)
            }
        }
        activeImportModelId = null
        importAsCustomModel = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = selectedCategory?.title ?: "Settings",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary
                        )
                        if (selectedCategory == null) {
                            Text(
                                text = "AME v${BuildConfig.VERSION_NAME} · Privacy, voice & models",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (selectedCategory != null) {
                        IconButton(onClick = { selectedCategoryName = null }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings",
                                tint = TextPrimary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground,
        modifier = modifier
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            if (providerCredentialRecoveryState == ProviderCredentialRecoveryState.CredentialsMustBeReentered) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFFFF9800), RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "CREDENTIALS MUST BE RE-ENTERED",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Saved provider credentials cannot be read on this device, so " +
                                    "new API keys will not be saved. Other settings still save. " +
                                    "Clear unavailable records, then enter your API keys again.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = viewModel::resetProviderCredentialsForReentry,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                            ) {
                                Text("Clear unavailable credentials", color = DarkBackground)
                            }
                        }
                    }
                }
            }

            if (mcpConfigRecoveryState == McpConfigRecoveryState.SecretsMustBeReentered) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFFFF9800), RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "MCP SETUP MUST BE REDONE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "The MCP access token and saved MCP servers cannot be read on " +
                                    "this device, so MCP requests are refused. Resetting discards them; " +
                                    "pair your MCP client and add your servers again afterwards.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                            if (mcpResetFailed) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Reset failed. Try again.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFFF9800)
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = viewModel::resetMcpConfigForReentry,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                            ) {
                                Text("Reset MCP setup", color = DarkBackground)
                            }
                        }
                    }
                }
            }

            if (providerCredentialPersistenceState ==
                ProviderCredentialPersistenceState.StorageUnavailable
            ) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFFFF9800), RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "SETTINGS WERE NOT SAVED",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "App storage is unavailable. Existing settings and credentials " +
                                    "were preserved; check device storage and try again.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            if (selectedCategory == null) {
                items(SettingsCategory.entries) { category ->
                    val badge = when (category) {
                        SettingsCategory.IDENTITY -> "Zarro First"
                        SettingsCategory.ALWAYS_ALIVE -> if (!config.showFloatingButton && !config.aoraTempSuspended) "Active" else "Standby Off"
                        SettingsCategory.VOICE -> if (!config.showFloatingButton) "Wake On" else "Wake Off"
                        SettingsCategory.EDGE -> if (config.aoraEdgeConfig.enabled) "${config.aoraEdgeConfig.side.label} · ${config.aoraEdgeConfig.verticalBiasPct}%" else "Off"
                        SettingsCategory.AI_PROVIDERS -> config.activeProvider
                        SettingsCategory.LOCAL_MODELS -> {
                            val installed = speechModelAvailability[config.speechModelId] is SpeechModelAvailability.Installed
                            if (installed) "Whisper Ready" else "Downloadable"
                        }
                        SettingsCategory.PRIVACY -> when (config.resolvedAutoMode()) {
                            AutoMode.OFF -> "Manual"
                            AutoMode.AUTO -> "Auto"
                            AutoMode.YOLO -> "YOLO"
                        }
                        SettingsCategory.PERMISSIONS -> "System"
                        SettingsCategory.APPEARANCE -> if (config.isDarkMode) "Dark" else "Light"
                        SettingsCategory.DIAGNOSTICS -> "Telemetry"
                        SettingsCategory.ABOUT -> "v${BuildConfig.VERSION_NAME}"
                    }
                    AmeCard(
                        onClick = { selectedCategoryName = category.name },
                        contentPadding = PaddingValues(AmeSpacing.lg)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AmeSpacing.md)
                        ) {
                            Icon(
                                imageVector = category.icon,
                                contentDescription = null,
                                tint = AppTheme.colors.accentPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = category.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = TextPrimary
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = category.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            AmeStatusPill(
                                label = badge,
                                dotColor = null
                            )
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowRight,
                                contentDescription = "Open ${category.title}",
                                tint = TextSecondary
                            )
                        }
                    }
                }
            }

            if (selectedCategory == SettingsCategory.ALWAYS_ALIVE) {
                item {
                    val ctx = LocalContext.current
                    val aoraSnap by viewModel.aoraSnapshot.collectAsState()
                    val aoraHw by viewModel.aoraHardwareReport.collectAsState()
                    val aoraExp by viewModel.aoraExperience.collectAsState()
                    val aaHealth by viewModel.alwaysAliveHealth.collectAsState()
                    val wakeTestStatus by viewModel.wakeTestStatus.collectAsState()
                    val isTestingWake by viewModel.isRunningWakeTest.collectAsState()
                    val liveDiagEnabled by viewModel.liveDiagnosticEnabled.collectAsState()
                    val liveTestMetrics by viewModel.liveTestMetrics.collectAsState()
                    val liveMetrics = liveTestMetrics ?: aoraSnap.metrics
                    val alwaysOn = !config.showFloatingButton

                    LaunchedEffect(selectedCategory) {
                        viewModel.refreshAoraHardwareReport()
                    }
                    DisposableEffect(selectedCategory) {
                        onDispose {
                            viewModel.setLiveDiagnosticMode(false)
                        }
                    }

                    AmeCard(contentPadding = PaddingValues(AmeSpacing.lg)) {
                        Text(
                            text = "Always Alive Background Presence",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Isolated `:aora` offline Sherpa-ONNX 3M sentinel listening for Ameila, Hey Ameila, Ame, Hey Ame, Amy, and Hey Amy without holding Whisper, Gemma, or OmniVoice in standby RAM.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        AmeSwitchRow(
                            title = "Always Alive Standby (All 6 Phrases)",
                            subtitle = "Keeps `:aora` microphone sentinel active in background & after closing main UI.",
                            checked = alwaysOn,
                            onCheckedChange = { viewModel.setAlwaysAliveEnabled(it) }
                        )
                        AmeSwitchRow(
                            title = "Screen-Off Wake Listening",
                            subtitle = "Continues compliant microphone foreground wake when screen locks (lockscreen still blocks private actions).",
                            checked = config.aoraAllowScreenOffStandby,
                            onCheckedChange = { viewModel.updateAoraAllowScreenOffStandby(it) }
                        )
                        AmeSwitchRow(
                            title = "Temporarily Pause Standby",
                            subtitle = "Mutes background wake capture cleanly until unpaused.",
                            checked = config.aoraTempSuspended,
                            onCheckedChange = { viewModel.updateAoraTempSuspended(it) }
                        )

                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Active Wake Phrases", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(
                                WakePhraseMode.BOTH to "All 6 Phrases",
                                WakePhraseMode.HEY_AME to "Hey Only",
                                WakePhraseMode.AME_ONLY to "Short Only"
                            ).forEach { (mode, title) ->
                                val selected = config.wakePhraseMode == mode
                                OutlinedButton(
                                    onClick = { viewModel.updateWakePhraseMode(mode) },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, if (selected) AccentCyan else BorderColor)
                                ) {
                                    Text(title, fontSize = 10.sp, color = if (selected) AccentCyan else TextSecondary)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Wake Sensitivity", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            WakeSensitivity.entries.forEach { sens ->
                                val selected = config.wakeSensitivity == sens
                                OutlinedButton(
                                    onClick = { viewModel.updateWakeSensitivity(sens) },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, if (selected) AccentCyan else BorderColor)
                                ) {
                                    Text(sens.label, fontSize = 10.sp, color = if (selected) AccentCyan else TextSecondary)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = BorderColor)
                        Spacer(modifier = Modifier.height(10.dp))

                        Text("Service & Microphone Health", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentCyan)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Sentinel State: ${aoraSnap.state.label} · Isolated Process Active: ${aaHealth.sentinelStandbyActive || aoraSnap.isolatedSentinelRunning}" +
                                (aoraSnap.metrics.sentinelProcessPssMb?.let { String.format(Locale.US, " (%.1f MB PSS)", it) } ?: " (not running)"),
                            fontSize = 11.sp, color = TextPrimary
                        )
                        Text(
                            text = "Mic Permission: ${if (aoraHw.micPermissionGranted) "Granted" else "MISSING"} · Notifications: ${if (aoraHw.notificationPermissionGranted) "Granted" else "Missing"} · VAD Skip: ${liveMetrics.vadSilenceSkipPercent}%",
                            fontSize = 11.sp, color = TextSecondary
                        )
                        Text(
                            text = "Battery: ${aoraHw.batteryPct ?: -1}%${if (aoraHw.charging) " (Charging)" else ""} · Battery Saver: ${if (aoraHw.powerSaveActive) "ON" else "Off"} · Unrestricted Battery: ${if (aoraHw.ignoringBatteryOptimizations) "YES" else "NO"}",
                            fontSize = 11.sp, color = TextSecondary
                        )
                        Text(
                            text = "Display Over Apps (EDGE): ${if (aoraExp.overlayPermitted) "Granted" else "Missing"} · Default Assistant: ${if (aoraHw.isDefaultAssistant) "Active" else "Not set"}",
                            fontSize = 11.sp, color = TextSecondary
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = BorderColor)
                        Spacer(modifier = Modifier.height(8.dp))
                        AmeSwitchRow(
                            title = "Real-Time Wake Diagnostic Mode",
                            subtitle = "Streams live PCM waveform, RMS/SNR, VAD state, KWS scores, and rejection reasons directly from `:aora` / test capture.",
                            checked = liveDiagEnabled,
                            onCheckedChange = { viewModel.setLiveDiagnosticMode(it) }
                        )
                        if (liveDiagEnabled || isTestingWake) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF101216), RoundedCornerShape(10.dp))
                                    .border(1.dp, if (liveMetrics.vadActive) AccentCyan else BorderColor, RoundedCornerShape(10.dp))
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = "LIVE MIC TELEMETRY · Stage: ${liveMetrics.pipelineStage} · ${if (liveMetrics.vadActive) "SPEECH ACTIVE (KWS ON)" else "VAD QUIET (SKIP)"}",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (liveMetrics.vadActive) AccentCyan else TextPrimary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                val bars = if (liveMetrics.waveformBins.isEmpty()) List(16) { 0f } else liveMetrics.waveformBins
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(34.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    bars.take(16).forEach { bin ->
                                        val frac = bin.coerceIn(0.06f, 1f)
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(frac)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(if (liveMetrics.vadActive) AccentCyan else Color(0xFF4C5564))
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                val rmsDb = (20.0 * kotlin.math.log10(liveMetrics.lastFrameRms.coerceAtLeast(1e-5f).toDouble())).toFloat()
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "RMS: %.4f (%.1f dBFS) · Peak: %.4f · Floor: %.4f · Gate: %.4f",
                                        liveMetrics.lastFrameRms, rmsDb, liveMetrics.peakAmplitude,
                                        liveMetrics.adaptiveNoiseFloorRms, liveMetrics.vadGateThresholdRms
                                    ),
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondary
                                )
                                Text(
                                    text = "Frames: ${liveMetrics.totalFramesCaptured} · KWS Fed: ${liveMetrics.kwsFramesExecuted} · Detections: ${liveMetrics.detectionsCount} · Latency: ${String.format(Locale.US, "%.2f", liveMetrics.lastFrameLatencyMs)} ms",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondary
                                )
                                Text(
                                    text = "Last Match: ${liveMetrics.lastDetectedPhrase ?: "None"} · Rejection: ${liveMetrics.lastRejectionReason ?: "None"}",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (liveMetrics.lastRejectionReason != null) Color(0xFFFF8A65) else TextPrimary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.runLiveWakeWordTest() },
                                enabled = !isTestingWake,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, BorderColor)
                            ) {
                                Text(if (isTestingWake) "Listening (8s)..." else "Test Wake Word", fontSize = 11.sp, color = AccentCyan)
                            }
                            OutlinedButton(
                                onClick = { viewModel.refreshAoraHardwareReport() },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, BorderColor)
                            ) {
                                Text("Refresh Health", fontSize = 11.sp, color = TextPrimary)
                            }
                        }
                        wakeTestStatus?.let { status ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(status, fontSize = 11.sp, color = AccentCyan)
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    runCatching { ctx.startActivity(AoraHardwareCapabilityAudit.buildBatteryOptimizationSettingsIntent()) }
                                },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, BorderColor)
                            ) {
                                Text("Battery Exempt", fontSize = 11.sp, color = TextPrimary)
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching { ctx.startActivity(AoraHardwareCapabilityAudit.buildRequestAssistantRoleIntent(ctx)) }
                                },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, BorderColor)
                            ) {
                                Text("Assistant Role", fontSize = 11.sp, color = TextPrimary)
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching { ctx.startActivity(AoraHardwareCapabilityAudit.buildOverlayPermissionIntent(ctx)) }
                                },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, BorderColor)
                            ) {
                                Text("Overlay Perm", fontSize = 11.sp, color = TextPrimary)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = BorderColor)
                        Spacer(modifier = Modifier.height(8.dp))
                        val lastWakeStr = if (aaHealth.lastWakeEpochMs > 0L) {
                            "${aaHealth.lastWakePhrase} (total=${aaHealth.totalActivations}, rms=${"%.4f".format(aaHealth.lastWakeRms)}, snr=${"%.2f".format(aaHealth.lastWakeSnrRatio)})"
                        } else {
                            "No recorded activations yet"
                        }
                        Text("Last Activation: $lastWakeStr", fontSize = 11.sp, color = TextPrimary)
                        Text("Recoveries: ${aaHealth.recoveryCount}${aaHealth.lastMicError?.let { " · Last mic err: $it" } ?: ""}", fontSize = 11.sp, color = TextSecondary)
                        aaHealth.lastBootRecoveryNote?.let { bootNote ->
                            Text("Boot Note: $bootNote", fontSize = 10.sp, color = TextSecondary)
                        }
                        if (aaHealth.recoveryHistory.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Recent Recovery & Wake Log:", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = TextSecondary)
                            aaHealth.recoveryHistory.takeLast(6).reversed().forEach { entry ->
                                Text("• $entry", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = TextSecondary)
                            }
                        }
                    }
                }
            }

            if (selectedCategory == SettingsCategory.IDENTITY) {
                item {
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.lg)) {
                        Text(
                            text = "Ameila Personality & Priorities",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.xs))
                        Text(
                            text = "Ameila (your companion inside AME) is calm, caring, warm, and constructively honest — prioritizing Zarro's privacy, time, autonomy, and well-being over blind agreement.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.lg))
                        AmeSwitchRow(
                            title = "Spoken Wake Greeting",
                            subtitle = "Speak a short confirmation prompt when triggered by wake phrase (off captures commands immediately).",
                            checked = config.playWakeGreeting,
                            onCheckedChange = { enabled ->
                                viewModel.updatePlayWakeGreeting(enabled)
                            }
                        )
                    }
                }
                item {
                    val personality = config.personalityProfile
                    var newPrefText by remember { mutableStateOf("") }
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.lg)) {
                        Text(
                            text = "Personality & Expression Studio (SOUL)",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.xs))
                        Text(
                            text = "Tune Ameila's warmth, charm, playfulness, conversational pacing, and vocal delivery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "Expression Profile Preset",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ExpressionPresetProfile.entries.forEach { preset ->
                                FilterChip(
                                    selected = personality.expressionPreset == preset,
                                    onClick = { viewModel.applyExpressionPreset(preset) },
                                    label = { Text(preset.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Text(
                            text = personality.expressionPreset.description,
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.md))
                        AmeSwitchRow(
                            title = "Automatic Contextual Adaptation",
                            subtitle = "Fluidly transition across Everyday, Playful, Caring, Celebration, Curious, Thoughtful, Storytelling, Calm, and Focused modes.",
                            checked = personality.autoContextualAdaptation,
                            onCheckedChange = { enabled ->
                                viewModel.updatePersonalityProfile { it.copy(autoContextualAdaptation = enabled) }
                            }
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        AmeSwitchRow(
                            title = "Professional Mode",
                            subtitle = "Keep replies strictly focused, concise, and formal for work sessions.",
                            checked = personality.professionalMode,
                            onCheckedChange = { enabled ->
                                viewModel.updatePersonalityProfile { it.copy(professionalMode = enabled) }
                            }
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        AmeSwitchRow(
                            title = "Natural Expressive Spelling",
                            subtitle = "Allow expressive cues like Awwwwww, Hahahaha, Thank youuuu, and So cuteeee in relaxed chats.",
                            checked = personality.allowExpressiveSpelling,
                            onCheckedChange = { enabled ->
                                viewModel.updatePersonalityProfile { it.copy(allowExpressiveSpelling = enabled) }
                            }
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.md))
                        Text(
                            text = "Warmth (${(personality.warmth * 100).toInt()}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = personality.warmth,
                            onValueChange = { v -> viewModel.updatePersonalityProfile { it.copy(warmth = v) } },
                            valueRange = 0f..1f
                        )
                        Text(
                            text = "Charm (${(personality.charm * 100).toInt()}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = personality.charm,
                            onValueChange = { v -> viewModel.updatePersonalityProfile { it.copy(charm = v) } },
                            valueRange = 0f..1f
                        )
                        Text(
                            text = "Playfulness (${(personality.playfulness * 100).toInt()}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = personality.playfulness,
                            onValueChange = { v -> viewModel.updatePersonalityProfile { it.copy(playfulness = v) } },
                            valueRange = 0f..1f
                        )
                        Text(
                            text = "Emotional Expressiveness (${(personality.expressionIntensity * 100).toInt()}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = personality.expressionIntensity,
                            onValueChange = { v -> viewModel.updatePersonalityProfile { it.copy(expressionIntensity = v) } },
                            valueRange = 0f..1f
                        )
                        Text(
                            text = "Vocal Expressiveness (${(personality.vocalExpressiveness * 100).toInt()}%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = personality.vocalExpressiveness,
                            onValueChange = { v -> viewModel.updatePersonalityProfile { it.copy(vocalExpressiveness = v) } },
                            valueRange = 0f..1f
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "Conversational Pacing",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ConversationalPacing.entries.forEach { pacing ->
                                FilterChip(
                                    selected = personality.conversationalPacing == pacing,
                                    onClick = { viewModel.updatePersonalityProfile { it.copy(conversationalPacing = pacing) } },
                                    label = { Text(pacing.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "Response Length",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ResponseLengthPreference.entries.forEach { pref ->
                                FilterChip(
                                    selected = personality.responseLengthPreference == pref,
                                    onClick = { viewModel.updatePersonalityProfile { it.copy(responseLengthPreference = pref) } },
                                    label = { Text(pref.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "Emoji Preference",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            EmojiPreference.entries.forEach { pref ->
                                FilterChip(
                                    selected = personality.emojiPreference == pref,
                                    onClick = { viewModel.updatePersonalityProfile { it.copy(emojiPreference = pref) } },
                                    label = { Text(pref.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(AmeSpacing.md))
                        AmeSwitchRow(
                            title = "Personal Expression Learning (Local)",
                            subtitle = "Apply only explicitly confirmed conversational style preferences (editable & clearable below).",
                            checked = personality.personalExpressionLearningEnabled,
                            onCheckedChange = { enabled ->
                                viewModel.updatePersonalityProfile { it.copy(personalExpressionLearningEnabled = enabled) }
                            }
                        )
                        if (personality.personalExpressionLearningEnabled) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = newPrefText,
                                    onValueChange = { newPrefText = it },
                                    label = { Text("Add confirmed style rule (e.g. 'Short warm late-night replies')", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    if (newPrefText.isNotBlank()) {
                                        viewModel.addConfirmedExpressionPreference("Style", newPrefText)
                                        newPrefText = ""
                                    }
                                }) {
                                    Text("Save", color = AccentCyan, fontSize = 12.sp)
                                }
                            }
                            if (personality.confirmedPreferences.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Confirmed Rules (${personality.confirmedPreferences.size})", fontSize = 11.sp, color = TextSecondary)
                                    TextButton(onClick = { viewModel.clearConfirmedExpressionPreferences() }) {
                                        Text("Clear All", fontSize = 11.sp, color = AccentRed)
                                    }
                                }
                                personality.confirmedPreferences.forEach { pref ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = pref.summary,
                                            fontSize = 11.sp,
                                            color = if (pref.enabled) TextPrimary else TextSecondary,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { viewModel.toggleConfirmedExpressionPreference(pref.id) }
                                        )
                                        TextButton(onClick = { viewModel.deleteConfirmedExpressionPreference(pref.id) }) {
                                            Text("Remove", fontSize = 10.sp, color = AccentRed)
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(AmeSpacing.md))
                        Button(
                            onClick = { viewModel.previewExpressiveSpeech() },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Preview Expressive Voice (AME White)", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        }
                    }
                }
            }

            if (selectedCategory == SettingsCategory.LOCAL_MODELS) {
                item {
                    SpeechModelManagerPanel(
                        selectedModelId = config.speechModelId,
                        availability = speechModelAvailability,
                        downloadProgress = speechDownloadProgress,
                        errorMessage = speechModelError,
                        onSelectModel = { viewModel.updateSpeechModelId(it) },
                        onRequestDownloadWithConsent = { modelId ->
                            viewModel.downloadSpeechModel(modelId, consentConfirmed = true)
                        },
                        onCancelDownload = { viewModel.cancelSpeechModelDownload() },
                        onDeleteModel = { viewModel.deleteSpeechModel(it) }
                    )
                }
            }

            if (selectedCategory == SettingsCategory.EDGE) {
                item {
                    val aoraExp by viewModel.aoraExperience.collectAsState()
                    LaunchedEffect(Unit) {
                        viewModel.refreshAoraHardwareReport()
                    }
                    EdgeStudioSection(
                        config = config.aoraEdgeConfig,
                        overlayPermitted = aoraExp.overlayPermitted,
                        lovqController = viewModel.lovqController,
                        assetStore = viewModel.lovqAssetStore,
                        onConfigChange = { viewModel.updateAoraEdgeConfig(it) },
                        onResetDefaults = { viewModel.resetAoraEdgeConfig() },
                        onOpenLivePanel = { viewModel.openEdgePanel() },
                        initialExpanded = true
                    )
                }
            }

            if (selectedCategory == SettingsCategory.APPEARANCE) {
                item {
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.lg)) {
                        AmeSwitchRow(
                            title = if (config.isDarkMode) "Dark Appearance" else "Light Appearance",
                            subtitle = "MONO 08 neutral surfaces calibrated for comfortable day and night readability.",
                            checked = config.isDarkMode,
                            onCheckedChange = { viewModel.updateDarkMode(it) }
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "AME also respects Android system font scaling, TalkBack semantics, and reduced-motion preferences.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }

            if (selectedCategory == SettingsCategory.DIAGNOSTICS) {
                item {
                    val whisperStatus = speechModelAvailability[config.speechModelId]
                    AmeCard(contentPadding = PaddingValues(AmeSpacing.lg)) {
                        Text(
                            text = "Voice & Model Health",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(AmeSpacing.sm))
                        Text(
                            text = "Speech mode: ${config.speechProviderMode.name} · Active model: ${config.speechModelId.displayName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "Integrity: " + when (whisperStatus) {
                                is SpeechModelAvailability.Installed -> "Installed & SHA-256 verified"
                                is SpeechModelAvailability.Corrupted -> "Corrupted (${whisperStatus.reason})"
                                else -> "Not downloaded (cloud/system fallback only if enabled)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "Wake standby: ${if (!config.showFloatingButton) "Enabled (${config.wakePhraseMode.summary})" else "Disabled"} · No raw conversation audio stored.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }

            // Active LLM Provider Selection Card
            if (selectedCategory == SettingsCategory.AI_PROVIDERS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToModelHub() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PRISM & ORIGIN Model Hub",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary
                            )
                            Text(
                                text = "Execution modes (${config.modelExecutionMode.label}), ORIGIN offline runtime, LoRA Training Studio & budgets",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Open PRISM & ORIGIN Model Hub",
                            tint = TextSecondary
                        )
                    }
                }
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "ACTIVE BRAIN PROVIDER",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        
                        // Dropdown menu trigger
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(DarkBackground)
                                .border(1.dp, BorderColor, RoundedCornerShape(8.dp))
                                .clickable { providerDropdownExpanded = true }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (config.activeProvider == "On-Device AI" || config.activeProvider == "Gemma 4 (On-device)") "On-Device AI" else config.activeProvider,
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = "Dropdown",
                                    tint = TextPrimary
                                )
                            }

                            DropdownMenu(
                                expanded = providerDropdownExpanded,
                                onDismissRequest = { providerDropdownExpanded = false },
                                modifier = Modifier
                                    .fillMaxWidth(0.85f)
                                    .background(CardBackground)
                                    .border(1.dp, BorderColor)
                            ) {
                                DropdownMenuItem(
                                    text = { 
                                        Text(
                                            text = "OFFLINE AI", 
                                            color = AccentCyan, 
                                            fontWeight = FontWeight.Bold, 
                                            fontSize = 11.sp, 
                                            fontFamily = FontFamily.Monospace
                                        ) 
                                    },
                                    enabled = false,
                                    onClick = {}
                                )
                                DropdownMenuItem(
                                    text = { Text("On-Device AI", color = TextPrimary, modifier = Modifier.padding(start = 8.dp)) },
                                    onClick = {
                                        viewModel.updateActiveProvider("On-Device AI")
                                        providerDropdownExpanded = false
                                    }
                                )
                                
                                Divider(color = BorderColor, thickness = 1.dp)

                                DropdownMenuItem(
                                    text = { 
                                        Text(
                                            text = "CLOUD AI", 
                                            color = AccentCyan, 
                                            fontWeight = FontWeight.Bold, 
                                            fontSize = 11.sp, 
                                            fontFamily = FontFamily.Monospace
                                        ) 
                                    },
                                    enabled = false,
                                    onClick = {}
                                )
                                val cloudProvidersList = providers.filter { it != "On-Device AI" }
                                cloudProvidersList.forEach { name ->
                                    val displayName = when (name) {
                                        "Google Gemini" -> "Gemini"
                                        "Anthropic Claude" -> "Claude"
                                        else -> name
                                    }
                                    DropdownMenuItem(
                                        text = { Text(displayName, color = TextPrimary, modifier = Modifier.padding(start = 8.dp)) },
                                        onClick = {
                                            viewModel.updateActiveProvider(name)
                                            providerDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        val modelsLoading by viewModel.modelsLoading.collectAsState()
                        val modelFetchNotice by viewModel.modelFetchNotice.collectAsState()
                        val fetchedModels = config.modelCache[config.activeProvider] ?: emptyList()
                        var modelDropdownExpanded by remember { mutableStateOf(false) }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "ACTIVE MODEL",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = TextPrimary
                            )
                            if (modelsLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    color = TextPrimary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                IconButton(
                                    onClick = { viewModel.refreshModels(force = true) },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Refresh models",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = config.activeModel,
                                onValueChange = { viewModel.updateActiveModel(it) },
                                label = { Text("Active LLM Model", fontSize = 12.sp) },
                                singleLine = true,
                                trailingIcon = {
                                    IconButton(onClick = { modelDropdownExpanded = !modelDropdownExpanded }) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowDropDown,
                                            contentDescription = "Show models dropdown",
                                            tint = TextPrimary
                                        )
                                    }
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AccentCyan,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )

                        if (fetchedModels.isNotEmpty()) {
                                DropdownMenu(
                                    expanded = modelDropdownExpanded,
                                    onDismissRequest = { modelDropdownExpanded = false },
                                    modifier = Modifier
                                        .fillMaxWidth(0.85f)
                                        .background(CardBackground)
                                        .border(1.dp, BorderColor)
                                ) {
                                    fetchedModels.forEach { model ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = model.displayName,
                                                        color = TextPrimary,
                                                        fontSize = 14.sp
                                                    )
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        if (model.isRecommended) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .background(
                                                                        AccentCyan.copy(alpha = 0.15f),
                                                                        RoundedCornerShape(4.dp)
                                                                    )
                                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                                            ) {
                                                                Text(
                                                                    text = "REC",
                                                                    color = AccentCyan,
                                                                    fontSize = 9.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                            }
                                                        }
                                                        if (model.isFree) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .background(
                                                                        AccentCyan.copy(alpha = 0.15f),
                                                                        RoundedCornerShape(4.dp)
                                                                    )
                                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                                            ) {
                                                                Text(
                                                                    text = "FREE",
                                                                    color = AccentCyan,
                                                                    fontSize = 9.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                            }
                                                        }
                                                        if (model.isPremium) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .background(
                                                                        Color(0xFFFFD700).copy(alpha = 0.15f),
                                                                        RoundedCornerShape(4.dp)
                                                                    )
                                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                                            ) {
                                                                Text(
                                                                    text = "PRO",
                                                                    color = Color(0xFFFFD700),
                                                                    fontSize = 9.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                            onClick = {
                                                viewModel.updateActiveModel(model.id)
                                                modelDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "EXPLICIT PLANNING FALLBACKS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan
                        )
                        Text(
                            text = "Only selected providers may receive a retry after an unusable low-impact local plan. High-impact plans never switch automatically.",
                            fontSize = 10.sp,
                            color = TextSecondary,
                            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                        )
                        providers
                            .filter { it != config.activeProvider && it != "On-Device AI" }
                            .forEach { fallbackProvider ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = config.fallbackProviders.contains(fallbackProvider),
                                        onCheckedChange = { enabled ->
                                            viewModel.updateFallbackProvider(fallbackProvider, enabled)
                                        },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = AccentCyan,
                                            uncheckedColor = BorderColor,
                                            checkmarkColor = DarkBackground
                                        )
                                    )
                                    Text(
                                        text = fallbackProvider,
                                        color = TextPrimary,
                                        fontSize = 12.sp
                                    )
                                }
                            }

                        // Model names are never bundled with the app, so when the
                        // live list is unavailable the reason is shown rather than
                        // a list that quietly went out of date.
                        modelFetchNotice?.let { notice ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = notice,
                                fontSize = 11.sp,
                                color = AccentRed,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
            }

            // Benchmark latency report card link
            if (selectedCategory == SettingsCategory.DIAGNOSTICS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AccentCyan.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .clickable { onNavigateToBenchmark() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Benchmark",
                            tint = AccentCyan,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "LLM RESPONSIVENESS REPORT",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "View live charts comparing speeds & latency.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
            }

            // Ollama Endpoint Config Card (Visible only when Ollama is selected)
            if (selectedCategory == SettingsCategory.AI_PROVIDERS && config.activeProvider == "Ollama") {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "OLLAMA LOCAL ENDPOINT",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = config.ollamaUrl,
                                onValueChange = { viewModel.updateOllamaUrl(it) },
                                label = { Text("Ollama Server URL", fontSize = 12.sp) },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AccentCyan,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Use local LAN IP (e.g. http://192.168.1.50:11434) if testing from a physical Android device.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            // Local text so the field can be empty or half-typed; the
                            // view model clamps what it saves.
                            val savedOllamaTimeout = config.resolvedOllamaTimeoutSeconds()
                            var ollamaTimeoutText by remember {
                                mutableStateOf(savedOllamaTimeout.toString())
                            }
                            // Re-sync only when the saved value is not what the text means,
                            // e.g. the stored setting loaded after first composition.
                            LaunchedEffect(savedOllamaTimeout) {
                                val typed = ollamaTimeoutText.toIntOrNull()?.let(OllamaTimeout::clamp)
                                if (typed != savedOllamaTimeout) {
                                    ollamaTimeoutText = savedOllamaTimeout.toString()
                                }
                            }
                            OutlinedTextField(
                                value = ollamaTimeoutText,
                                onValueChange = { input ->
                                    val digits = input.filter(Char::isDigit).take(3)
                                    ollamaTimeoutText = digits
                                    digits.toIntOrNull()?.let(viewModel::updateOllamaTimeout)
                                },
                                label = { Text("Response Timeout (seconds)", fontSize = 12.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AccentCyan,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                // Once editing ends, show what was saved: an entry of 999
                                // or 5 is stored clamped, and an empty field keeps the old value.
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { focus ->
                                        if (!focus.isFocused) {
                                            ollamaTimeoutText = savedOllamaTimeout.toString()
                                        }
                                    }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "How long to wait for a reply (${OllamaTimeout.MIN_SECONDS}–${OllamaTimeout.MAX_SECONDS}s). Raise it if the first message after loading a model times out.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // On-Device AI Status Card
            if (selectedCategory == SettingsCategory.LOCAL_MODELS || (selectedCategory == SettingsCategory.AI_PROVIDERS && (config.activeProvider == "On-Device AI" || config.activeProvider == "Gemma 4 (On-device)"))) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "ON-DEVICE AI STATUS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            
                            // Show which model is active
                            val activeSpec = OnDeviceModelRegistry.findById(config.activeModel)
                            Text(
                                text = "Active: ${activeSpec?.displayName ?: config.activeModel}",
                                fontSize = 12.sp,
                                color = AccentCyan,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (activeSpec != null) {
                                Text(
                                    text = "Backend: ${if (activeSpec.backend == OnDeviceBackend.AI_CORE) "Android AI Core" else "LiteRT-LM"}",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            
                            Spacer(modifier = Modifier.height(16.dp))
                            
                            // ─── AI Core Backend Section ───
                            Text(
                                text = "ANDROID AI CORE",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            
                            var gemma4Status by remember { mutableStateOf("Checking...") }
                            var showGemma4Download by remember { mutableStateOf(false) }
                            var gemma3nStatus by remember { mutableStateOf("Checking...") }
                            var showGemma3nDownload by remember { mutableStateOf(false) }
                            
                            LaunchedEffect(Unit) {
                                // Check Gemma 4 (default/stable)
                                try {
                                    val client = Generation.getClient()
                                    val status = client.checkStatus()
                                    gemma4Status = when (status) {
                                        FeatureStatus.AVAILABLE -> "Available and ready"
                                        FeatureStatus.DOWNLOADABLE -> {
                                            showGemma4Download = true
                                            "Download needed"
                                        }
                                        FeatureStatus.DOWNLOADING -> "Downloading..."
                                        FeatureStatus.UNAVAILABLE -> "Not supported on this device"
                                        else -> "Unknown"
                                    }
                                } catch (e: Exception) {
                                    gemma4Status = "Not supported on this device"
                                }
                                
                                // Check Gemma 3n (preview/fast)
                                try {
                                    val previewConfig = generationConfig {
                                        modelConfig = modelConfig {
                                            releaseStage = ModelReleaseStage.PREVIEW
                                            preference = ModelPreference.FAST
                                        }
                                    }
                                    val client3n = Generation.getClient(previewConfig)
                                    val status3n = client3n.checkStatus()
                                    gemma3nStatus = when (status3n) {
                                        FeatureStatus.AVAILABLE -> "Available and ready"
                                        FeatureStatus.DOWNLOADABLE -> {
                                            showGemma3nDownload = true
                                            "Download needed"
                                        }
                                        FeatureStatus.DOWNLOADING -> "Downloading..."
                                        FeatureStatus.UNAVAILABLE -> "Not supported on this device"
                                        else -> "Unknown"
                                    }
                                } catch (e: Exception) {
                                    gemma3nStatus = "Not supported on this device"
                                }
                            }
                            
                            // Gemma 4 AI Core row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Gemma 4", fontSize = 13.sp, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = gemma4Status,
                                    fontSize = 11.sp,
                                    color = if (gemma4Status.contains("ready")) AccentCyan else TextSecondary
                                )
                            }
                            if (showGemma4Download) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Button(
                                    onClick = {
                                        coroutineScope.launch {
                                            try {
                                                val client = Generation.getClient()
                                                gemma4Status = "Downloading..."
                                                showGemma4Download = false
                                                client.download().collect { }
                                                gemma4Status = "Download complete"
                                            } catch (e: Exception) {
                                                gemma4Status = "Download failed: ${e.localizedMessage}"
                                                showGemma4Download = true
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = TextPrimary),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Download Gemma 4 (AI Core)", color = DarkBackground)
                                }
                            }
                            
                            Spacer(modifier = Modifier.height(8.dp))
                            
                            // Gemma 3n AI Core row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Gemma 3n Multimodal", fontSize = 13.sp, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = gemma3nStatus,
                                    fontSize = 11.sp,
                                    color = if (gemma3nStatus.contains("ready")) AccentCyan else TextSecondary
                                )
                            }
                            if (showGemma3nDownload) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Button(
                                    onClick = {
                                        coroutineScope.launch {
                                            try {
                                                val previewConfig = generationConfig {
                                                    modelConfig = modelConfig {
                                                        releaseStage = ModelReleaseStage.PREVIEW
                                                        preference = ModelPreference.FAST
                                                    }
                                                }
                                                val client3n = Generation.getClient(previewConfig)
                                                gemma3nStatus = "Downloading..."
                                                showGemma3nDownload = false
                                                client3n.download().collect { }
                                                gemma3nStatus = "Download complete"
                                            } catch (e: Exception) {
                                                gemma3nStatus = "Download failed: ${e.localizedMessage}"
                                                showGemma3nDownload = true
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Download Gemma 3n (AI Core)", color = DarkBackground)
                                }
                            }
                            
                            Spacer(modifier = Modifier.height(16.dp))
                            Divider(color = BorderColor, thickness = 1.dp)
                            Spacer(modifier = Modifier.height(12.dp))

                            // ─── Hugging Face Section ───
                            Text(
                                text = "HUGGING FACE TOKEN (GATED MODELS ONLY)",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Needed only for gated Hugging Face downloads (the Google-hosted Gemma 3n LiteRT builds). Public models such as Qwen 2.5 and the Gemma 4 community mirrors download without a token. Not used for cloud API providers.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, BorderColor, RoundedCornerShape(10.dp)),
                                colors = CardDefaults.cardColors(containerColor = CardBackground.copy(alpha = 0.3f))
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    val validationStatus by viewModel.huggingFaceValidationStatus.collectAsState()
                                    val lastVerified by viewModel.huggingFaceLastVerified.collectAsState()
                                    var showToken by remember { mutableStateOf(false) }

                                    OutlinedTextField(
                                        value = hfToken,
                                        onValueChange = { viewModel.updateHuggingFaceToken(it) },
                                        label = { Text("Hugging Face Access Token", fontSize = 12.sp) },
                                        singleLine = true,
                                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                                        placeholder = { Text("hf_...", fontSize = 12.sp, color = TextSecondary) },
                                        trailingIcon = {
                                            IconButton(onClick = { showToken = !showToken }) {
                                                Icon(
                                                    imageVector = if (showToken) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                                    contentDescription = "Toggle Token Visibility",
                                                    tint = TextSecondary
                                                )
                                            }
                                        },
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Color(0xFFFF9800),
                                            unfocusedBorderColor = BorderColor,
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val context = LocalContext.current
                                        val clipboardManager = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }

                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(
                                                onClick = {
                                                    val clip = clipboardManager.primaryClip
                                                    if (clip != null && clip.itemCount > 0) {
                                                        val pasted = clip.getItemAt(0).text?.toString() ?: ""
                                                        viewModel.updateHuggingFaceToken(pasted)
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text("📋 Paste", fontSize = 11.sp, color = Color(0xFFFF9800))
                                            }

                                            TextButton(
                                                onClick = { viewModel.updateHuggingFaceToken("") },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text("❌ Clear", fontSize = 11.sp, color = Color.Red)
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // Status display
                                    val statusDisplay = when (validationStatus) {
                                        "Valid" -> "✓ Token Valid"
                                        "Invalid" -> "✗ Invalid Token"
                                        "Verifying..." -> "Checking token..."
                                        "Unable to verify" -> "Unable to verify token."
                                        else -> "⚠ Token Required"
                                    }

                                    val statusColor = when (validationStatus) {
                                        "Valid" -> AccentCyan
                                        "Invalid" -> Color.Red
                                        "Verifying..." -> AccentCyan
                                        "Unable to verify" -> Color.Yellow
                                        else -> TextSecondary
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text("Status: $statusDisplay", fontSize = 11.sp, color = statusColor, fontWeight = FontWeight.Bold)
                                            Text("Last Verified: $lastVerified", fontSize = 9.sp, color = TextSecondary)
                                            Text("Storage: Encrypted", fontSize = 9.sp, color = TextSecondary)
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = { viewModel.validateHuggingFaceToken() },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800)),
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Text("Validate Token", fontSize = 10.sp, color = DarkBackground, fontWeight = FontWeight.Bold)
                                            }

                                            if (hfToken.isNotBlank()) {
                                                Button(
                                                    onClick = { viewModel.removeHuggingFaceToken() },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.2f)),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(28.dp)
                                                ) {
                                                    Text("Remove Token", fontSize = 10.sp, color = Color.Red, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            Divider(color = BorderColor, thickness = 1.dp)
                            Spacer(modifier = Modifier.height(12.dp))
                            
                            // ─── LiteRT-LM Backend Section ───
                            Text(
                                text = "LITERT-LM (FALLBACK)",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Runs without Google AI Core. Models tagged PUBLIC (Qwen, the Gemma 4 community mirrors) need no HF token; models tagged GATED (the Google-hosted Gemma 3n builds) do. Or import your own .task / .litertlm file.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            // Dynamically list all LiteRT-LM models from database
                            val liteRTModels = OnDeviceModelRegistry.liteRTOnly
                            liteRTModels.forEach { spec ->
                                val modelEntity = dbModels.find { it.id == spec.id }
                                val status = modelEntity?.status ?: ModelStatus.NOT_DOWNLOADED
                                val progress = modelEntity?.downloadProgress ?: 0
                                val downloadedSize = modelEntity?.downloadedSize ?: 0L
                                val totalSize = modelEntity?.size ?: spec.expectedSize
                                val speed = modelEntity?.downloadSpeed ?: ""
                                val eta = modelEntity?.etaString ?: ""
                                
                                var expanded by remember { mutableStateOf(false) }
                                val isApiCompatible = android.os.Build.VERSION.SDK_INT >= spec.minSdk
                                val managedDownloadAvailable = spec.isManagedDownloadAvailable
                                
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .border(
                                            1.dp,
                                            if (config.activeModel == spec.id) AccentCyan.copy(alpha = 0.5f) else BorderColor,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable { if (isApiCompatible) expanded = !expanded },
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (config.activeModel == spec.id) CardBackground.copy(alpha = 0.8f) else CardBackground.copy(alpha = 0.3f)
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        text = spec.displayName,
                                                        fontSize = 13.sp,
                                                        color = if (isApiCompatible) TextPrimary else TextSecondary,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    if (spec.isRecommended) {
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Box(
                                                            modifier = Modifier
                                                                .background(Color(0xFFFF9800).copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = "REC",
                                                                color = Color(0xFFFF9800),
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Box(
                                                        modifier = Modifier
                                                            .background(
                                                                if (spec.authRequired) Color(0xFFFF9800).copy(alpha = 0.12f)
                                                                else AccentCyan.copy(alpha = 0.12f),
                                                                RoundedCornerShape(4.dp)
                                                            )
                                                            .padding(horizontal = 4.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            text = if (spec.authRequired) "GATED · HF TOKEN" else "PUBLIC · NO TOKEN",
                                                            color = if (spec.authRequired) Color(0xFFFF9800) else AccentCyan,
                                                            fontSize = 8.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = if (managedDownloadAvailable) {
                                                        if (spec.authRequired) {
                                                            "Backend: LiteRT-LM · Gated Hugging Face download"
                                                        } else {
                                                            "Backend: LiteRT-LM · Public download (no token)"
                                                        }
                                                    } else {
                                                        "Backend: LiteRT-LM · In-app download unavailable; local import only"
                                                    },
                                                    fontSize = 10.sp,
                                                    color = TextSecondary
                                                )
                                            }
                                            
                                            val badgeColor = when (status) {
                                                ModelStatus.READY -> AccentCyan
                                                ModelStatus.DOWNLOADING -> Color(0xFFFF9800)
                                                ModelStatus.PAUSED -> Color.Yellow
                                                ModelStatus.LOADING -> AccentCyan
                                                ModelStatus.FAILED -> Color.Red
                                                else -> TextSecondary
                                            }
                                            
                                            val statusText = when {
                                                !isApiCompatible -> "API ${spec.minSdk}+ Req"
                                                status == ModelStatus.READY -> "Downloaded"
                                                !managedDownloadAvailable -> "In-app unavailable"
                                                status == ModelStatus.DOWNLOADING -> "${progress}%"
                                                status == ModelStatus.PAUSED -> "Paused"
                                                status == ModelStatus.LOADING -> "Loading..."
                                                status == ModelStatus.FAILED -> "Failed"
                                                else -> "Not Downloaded"
                                            }
                                            
                                            Text(
                                                text = statusText,
                                                fontSize = 10.sp,
                                                color = badgeColor,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(start = 8.dp)
                                            )
                                        }
                                        
                                        if (isApiCompatible && (status == ModelStatus.DOWNLOADING || status == ModelStatus.PAUSED)) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            LinearProgressIndicator(
                                                progress = { progress.toFloat() / 100f },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(2.dp)),
                                                color = Color(0xFFFF9800),
                                                trackColor = BorderColor
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "${formatBytes(downloadedSize)} / ${formatBytes(totalSize)}" +
                                                           (if (status == ModelStatus.DOWNLOADING && speed.isNotEmpty()) " @ $speed" else ""),
                                                    fontSize = 9.sp,
                                                    color = TextSecondary
                                                )
                                                if (status == ModelStatus.DOWNLOADING && eta.isNotEmpty()) {
                                                    Text(
                                                        text = "ETA: $eta",
                                                        fontSize = 9.sp,
                                                        color = TextSecondary
                                                    )
                                                }
                                            }
                                            
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {
                                                if (status == ModelStatus.DOWNLOADING) {
                                                    Button(
                                                        onClick = { viewModel.pauseDownload(spec.id) },
                                                        colors = ButtonDefaults.buttonColors(containerColor = BorderColor),
                                                        modifier = Modifier.height(28.dp).padding(horizontal = 4.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                    ) {
                                                        Icon(Icons.Default.Pause, contentDescription = "Pause", modifier = Modifier.size(12.dp), tint = TextPrimary)
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text("Pause", fontSize = 10.sp, color = TextPrimary)
                                                    }
                                                } else if (status == ModelStatus.PAUSED) {
                                                    Button(
                                                        onClick = {
                                                            if (viewModel.isCellularNetwork()) {
                                                                pendingCellularResumeModelId = spec.id
                                                            } else {
                                                                viewModel.resumeDownload(spec.id)
                                                            }
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800)),
                                                        modifier = Modifier.height(28.dp).padding(horizontal = 4.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                    ) {
                                                        Icon(Icons.Default.PlayArrow, contentDescription = "Resume", modifier = Modifier.size(12.dp), tint = DarkBackground)
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text("Resume", fontSize = 10.sp, color = DarkBackground)
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Button(
                                                    onClick = { viewModel.cancelDownload(spec.id) },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.6f)),
                                                    modifier = Modifier.height(28.dp).padding(horizontal = 4.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Text("Cancel", fontSize = 10.sp, color = Color.White)
                                                }
                                            }
                                        }

                                        if (isApiCompatible && status == ModelStatus.FAILED) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            val errorText = modelEntity?.etaString ?: "Download failed"
                                            Text(
                                                text = errorText,
                                                fontSize = 10.sp,
                                                color = Color.Red,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            if (spec.licenseUrl.isNotEmpty() && (errorText.contains("permission", ignoreCase = true) || errorText.contains("license", ignoreCase = true))) {
                                                Spacer(modifier = Modifier.height(6.dp))
                                                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                                                Button(
                                                    onClick = { uriHandler.openUri(spec.licenseUrl) },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800).copy(alpha = 0.2f)),
                                                    modifier = Modifier.fillMaxWidth().height(28.dp),
                                                    contentPadding = PaddingValues(vertical = 2.dp)
                                                ) {
                                                    Text("Open Model Page", color = Color(0xFFFF9800), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        
                                        AnimatedVisibility(visible = expanded) {
                                            Column {
                                                Spacer(modifier = Modifier.height(10.dp))
                                                Divider(color = BorderColor, thickness = 0.5.dp)
                                                Spacer(modifier = Modifier.height(8.dp))
                                                
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    if (status == ModelStatus.NOT_DOWNLOADED || status == ModelStatus.FAILED) {
                                                        if (managedDownloadAvailable) {
                                                            Button(
                                                                onClick = {
                                                                    val hfTokenVal = hfToken
                                                                    if (spec.authRequired && hfTokenVal.isBlank()) {
                                                                        showAuthRequiredDialog = spec.displayName
                                                                        licenseUrlForDialog = spec.licenseUrl
                                                                    } else if (viewModel.isCellularNetwork()) {
                                                                        showCellularWarningDialog = spec.id
                                                                    } else {
                                                                        viewModel.downloadModel(spec.id)
                                                                    }
                                                                },
                                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800)),
                                                                modifier = Modifier.weight(1f).height(32.dp),
                                                                contentPadding = PaddingValues(horizontal = 4.dp)
                                                            ) {
                                                                Text("Download", fontSize = 11.sp, color = DarkBackground)
                                                            }
                                                        }

                                                        Button(
                                                            onClick = {
                                                                importAsCustomModel = false
                                                                activeImportModelId = spec.id
                                                                importLauncher.launch("*/*")
                                                            },
                                                            colors = ButtonDefaults.buttonColors(containerColor = BorderColor),
                                                            modifier = Modifier.weight(1f).height(32.dp),
                                                            contentPadding = PaddingValues(horizontal = 4.dp)
                                                        ) {
                                                            Text("Import", fontSize = 11.sp, color = TextPrimary)
                                                        }
                                                    }
                                                    
                                                    if (status == ModelStatus.READY) {
                                                         Button(
                                                             onClick = { viewModel.loadModel(spec.id) },
                                                             colors = ButtonDefaults.buttonColors(
                                                                 containerColor = if (config.activeModel == spec.id) TextPrimary else AccentCyan
                                                             ),
                                                             modifier = Modifier.weight(1f).height(32.dp),
                                                             contentPadding = PaddingValues(horizontal = 4.dp)
                                                         ) {
                                                             Icon(
                                                                 if (config.activeModel == spec.id) Icons.Default.Check else Icons.Default.ArrowForward,
                                                                 contentDescription = null,
                                                                 modifier = Modifier.size(12.dp),
                                                                 tint = DarkBackground
                                                             )
                                                             Spacer(modifier = Modifier.width(4.dp))
                                                             Text(if (config.activeModel == spec.id) "Active" else "Load Model", fontSize = 11.sp, color = DarkBackground)
                                                         }
                                                         
                                                         Button(
                                                             onClick = { viewModel.deleteModel(spec.id) },
                                                             colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.2f)),
                                                             modifier = Modifier.height(32.dp),
                                                             contentPadding = PaddingValues(horizontal = 8.dp)
                                                         ) {
                                                             Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(14.dp), tint = Color.Red)
                                                         }
                                                    }
                                                    
                                                    Button(
                                                        onClick = {
                                                            // Info clicked (No-op or log details)
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = BorderColor),
                                                        modifier = Modifier.height(32.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                                    ) {
                                                        Icon(Icons.Default.Info, contentDescription = "Info", modifier = Modifier.size(14.dp), tint = TextSecondary)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // ─── Custom LiteRT imports ───
                            Spacer(modifier = Modifier.height(12.dp))
                            Divider(color = BorderColor, thickness = 1.dp)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "CUSTOM LITERT MODELS",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Import any .task or .litertlm file as its own model (not tied to a catalog slot). GGUF is not supported yet.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    importAsCustomModel = true
                                    activeImportModelId = null
                                    importLauncher.launch("*/*")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                modifier = Modifier.fillMaxWidth().height(36.dp)
                            ) {
                                Text("Import custom LiteRT model", fontSize = 12.sp, color = DarkBackground)
                            }

                            val customModels = dbModels.filter {
                                OnDeviceModelRegistry.isCustomId(it.id) &&
                                    it.status == ModelStatus.READY
                            }
                            customModels.forEach { entity ->
                                var expanded by remember(entity.id) { mutableStateOf(false) }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .border(
                                            1.dp,
                                            if (config.activeModel == entity.id) AccentCyan.copy(alpha = 0.5f) else BorderColor,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable { expanded = !expanded },
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (config.activeModel == entity.id) {
                                            CardBackground.copy(alpha = 0.8f)
                                        } else {
                                            CardBackground.copy(alpha = 0.3f)
                                        }
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = entity.name,
                                                    fontSize = 13.sp,
                                                    color = TextPrimary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = "Custom LiteRT · ${formatBytes(entity.size)} · no token",
                                                    fontSize = 10.sp,
                                                    color = TextSecondary
                                                )
                                            }
                                            Text(
                                                text = if (config.activeModel == entity.id) "Active" else "Ready",
                                                fontSize = 10.sp,
                                                color = AccentCyan,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        AnimatedVisibility(visible = expanded) {
                                            Column {
                                                Spacer(modifier = Modifier.height(10.dp))
                                                Divider(color = BorderColor, thickness = 0.5.dp)
                                                Spacer(modifier = Modifier.height(8.dp))
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Button(
                                                        onClick = { viewModel.loadModel(entity.id) },
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = if (config.activeModel == entity.id) {
                                                                TextPrimary
                                                            } else {
                                                                AccentCyan
                                                            }
                                                        ),
                                                        modifier = Modifier.weight(1f).height(32.dp),
                                                        contentPadding = PaddingValues(horizontal = 4.dp)
                                                    ) {
                                                        Text(
                                                            if (config.activeModel == entity.id) "Active" else "Load Model",
                                                            fontSize = 11.sp,
                                                            color = DarkBackground
                                                        )
                                                    }
                                                    Button(
                                                        onClick = { viewModel.deleteModel(entity.id) },
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = Color.Red.copy(alpha = 0.2f)
                                                        ),
                                                        modifier = Modifier.height(32.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Delete,
                                                            contentDescription = "Delete",
                                                            modifier = Modifier.size(14.dp),
                                                            tint = Color.Red
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            
                            Spacer(modifier = Modifier.height(12.dp))
                            Divider(color = BorderColor, thickness = 1.dp)
                            Spacer(modifier = Modifier.height(12.dp))

                            // ─── Storage Cleanup Section ───
                            Text(
                                text = "STORAGE CLEANUP",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFFF9800)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            
                            val totalSpace = storageInfo.totalBytes
                            val freeSpace = storageInfo.freeBytes
                            val usedByApp = storageInfo.usedByAppBytes
                            val usedPercentage = if (totalSpace > 0) ((totalSpace - freeSpace).toFloat() / totalSpace.toFloat()) else 0f
                            
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Used: ${formatBytes(totalSpace - freeSpace)} / ${formatBytes(totalSpace)}",
                                    fontSize = 11.sp,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "${((totalSpace - freeSpace) * 100 / (totalSpace.coerceAtLeast(1L)))}% Used",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                             }
                             Spacer(modifier = Modifier.height(4.dp))
                             LinearProgressIndicator(
                                 progress = { usedPercentage },
                                 modifier = Modifier
                                     .fillMaxWidth()
                                     .height(6.dp)
                                     .clip(RoundedCornerShape(3.dp)),
                                 color = Color(0xFFFF9800),
                                 trackColor = BorderColor
                             )
                             Spacer(modifier = Modifier.height(6.dp))
                             Text(
                                 text = "AME on-device models occupy ${formatBytes(usedByApp)} of local storage.",
                                 fontSize = 10.sp,
                                 color = TextSecondary
                             )
                             Spacer(modifier = Modifier.height(8.dp))
                             Button(
                                 onClick = { viewModel.deleteUnusedModels() },
                                 colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.8f)),
                                 modifier = Modifier.fillMaxWidth(),
                                 shape = RoundedCornerShape(8.dp)
                             ) {
                                 Text("Delete Unused Models", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                             }
                        }
                    }
                }
            }

            // Copilot Endpoint Config Card (Visible only when Copilot API is selected)
            if (selectedCategory == SettingsCategory.AI_PROVIDERS && config.activeProvider == "Copilot API") {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "COPILOT LOCAL ENDPOINT",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = config.copilotUrl,
                                onValueChange = { viewModel.updateCopilotUrl(it) },
                                label = { Text("Copilot Server URL", fontSize = 12.sp) },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AccentCyan,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Use local LAN IP (e.g. http://192.168.1.50:4141) if testing from a physical Android device.",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // Custom OpenAI Compatible Endpoint Config Card (Visible only when Custom OpenAI Compatible is selected)
            if (selectedCategory == SettingsCategory.AI_PROVIDERS && config.activeProvider == "Custom OpenAI Compatible") {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                        colors = CardDefaults.cardColors(containerColor = CardBackground)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "CUSTOM OPENAI ENDPOINT",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = config.customEndpoints["Custom OpenAI Compatible"] ?: "",
                                onValueChange = { viewModel.updateCustomEndpoint("Custom OpenAI Compatible", it) },
                                label = { Text("Base URL (e.g. https://api.openai.com/v1)", fontSize = 12.sp) },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AccentCyan,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Provide the custom OpenAI-compatible API base URL (e.g. from Pollination, Aqua Dev, Portkey, etc.)",
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // Provider API Keys Card
            if (selectedCategory == SettingsCategory.AI_PROVIDERS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { keysSectionExpanded = !keysSectionExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "PROVIDER API KEYS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Icon(
                                imageVector = if (keysSectionExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle Keys Section",
                                tint = AccentCyan
                            )
                        }

                        AnimatedVisibility(visible = keysSectionExpanded) {
                            Column(
                                modifier = Modifier.padding(top = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                val inputProviders = providers.filter { it != "Ollama" && it != "On-Device AI" }
                                inputProviders.forEach { providerName ->
                                    val keyVal = config.apiKeys[providerName] ?: ""
                                    val connectionState = connectionResults[providerName]
                                    SecureApiKeyField(
                                        value = keyVal,
                                        onValueChange = { viewModel.updateApiKey(providerName, it) },
                                        label = "$providerName API Key"
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = connectionStatusLabel(connectionState),
                                            fontSize = 10.sp,
                                            color = TextSecondary,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = { viewModel.testConnection(providerName) }
                                        ) {
                                            Text("Test connection", fontSize = 11.sp)
                                        }
                                    }
                                    Text(
                                        text = "Sends one minimal request to $providerName; provider charges may apply.",
                                        fontSize = 10.sp,
                                        color = TextSecondary
                                    )
                                    if (providerName == "Opencode-Go") {
                                        Text(
                                            text = "AME adds the required User-Agent and x-opencode-session headers automatically. Only an API key is needed.",
                                            fontSize = 10.sp,
                                            color = AccentCyan
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            // Signature Voice (Operation White: Kokoro-82M INT8 + Verified Device Fallback Previews)
            if (selectedCategory == SettingsCategory.VOICE) {
            if (BuildConfig.DEBUG) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, AccentCyan.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .clickable { onNavigateToVoiceAudition() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Personality & Expression Studio (Dev)",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AccentCyan
                            )
                            Text(
                                text = "White vs Prosody vs ALIVE Hybrid expression previews, sliders & HEAR II mic lab",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Open Voice Audition Studio",
                            tint = AccentCyan
                        )
                    }
                }
            }
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, BorderColor, RoundedCornerShape(14.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        var showAdvancedVoice by remember { mutableStateOf(false) }
                        var cleanupStatusMessage by remember { mutableStateOf<String?>(null) }
                        val isKokoroReady = voiceModelAvailability is VoiceModelAvailability.Installed
                        val isLiteRtGpuReady = liteRtGpuAvailability is VoiceModelAvailability.Installed
                        val isOmniVoiceReady = omniVoiceAvailability is VoiceModelAvailability.Installed
                        val activeIdentity = voiceIdentities.firstOrNull { it.identityId == config.omniVoiceIdentityId }
                            ?: ResonanceIdentityCatalog.findById(config.omniVoiceIdentityId)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isOmniVoiceReady) {
                                        "Voice · ${activeIdentity.shortLabel}"
                                    } else {
                                        "Voice · AME White"
                                    },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = when {
                                        isOmniVoiceReady -> "Engine: OmniVoice Adaptive · Fallback: White GPU"
                                        isLiteRtGpuReady -> "Engine: AME White GPU FP16 · ALIVE Hybrid"
                                        else -> "Engine: CPU Fallback (${KokoroModelSpec.DISPLAY_NAME})"
                                    },
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            val previewingActive = previewingVoiceKey == config.omniVoiceIdentityId ||
                                previewingVoiceKey == KokoroVoiceProfile.AME_WHITE.id
                            if (isOmniVoiceReady || isKokoroReady || isLiteRtGpuReady) {
                                TextButton(
                                    onClick = {
                                        if (previewingActive) viewModel.stopVoicePreview()
                                        else viewModel.previewActiveVoiceIdentity()
                                    }
                                ) {
                                    Text(
                                        text = if (previewingActive) "Stop" else "Preview",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AccentCyan
                                    )
                                }
                            }
                        }

                        if (isOmniVoiceReady) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                voiceIdentities.forEach { prof ->
                                    FilterChip(
                                        selected = config.omniVoiceIdentityId == prof.identityId,
                                        onClick = { viewModel.updateOmniVoiceIdentity(prof.identityId) },
                                        label = { Text(prof.shortLabel, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Text(
                                text = "Performance Mode",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    OmniVoiceGenerationMode.AUTO to "Adaptive",
                                    OmniVoiceGenerationMode.INSTANT to "Instant",
                                    OmniVoiceGenerationMode.NATURAL to "Natural",
                                    OmniVoiceGenerationMode.EXPRESSIVE to "Expressive"
                                ).forEach { (gm, label) ->
                                    FilterChip(
                                        selected = config.omniVoiceGenerationMode == gm,
                                        onClick = { viewModel.updateOmniVoiceGenerationMode(gm) },
                                        label = { Text(label, fontSize = 11.sp) }
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = { onNavigateToVoiceAudition() },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Text("Open Audition Studio & Compare Identities ->", fontSize = 11.sp, color = AccentCyan)
                        }

                        // Simple Everyday Expression Preset + Hybrid Toggle
                        Text(
                            text = "Expression Style",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ExpressionPresetProfile.entries.forEach { preset ->
                                FilterChip(
                                    selected = config.personalityProfile.expressionPreset == preset,
                                    onClick = { viewModel.applyExpressionPreset(preset) },
                                    label = { Text(preset.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "White ALIVE Expressions",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Blends offline White laughs, giggles, sighs & pauses seamlessly on 1 stream",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = config.personalityProfile.hybridExpressionsEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updatePersonalityProfile {
                                        it.copy(hybridExpressionsEnabled = enabled)
                                    }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "CADENCE Dynamic Vocal Pacing",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Slows gently when comforting and lifts warmly when excited without pitch shift",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = config.personalityProfile.cadenceEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updatePersonalityProfile {
                                        it.copy(cadenceEnabled = enabled)
                                    }
                                }
                            )
                        }

                        // Speech Pace at top level
                        Text(
                            text = "Speech Pace · ${String.format(Locale.US, "%.2fx", config.ttsSpeechRate)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        Slider(
                            value = config.ttsSpeechRate,
                            onValueChange = { viewModel.updateTtsSpeechRate(it) },
                            valueRange = 0.75f..1.30f
                        )

                        // Collapsible Advanced Controls (Downloads, CPU Fallback, Cleanup, Device Fallback)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedVoice = !showAdvancedVoice }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (showAdvancedVoice) "Hide Advanced Voice & Storage" else "Advanced Voice & Storage",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = AccentCyan
                            )
                            Icon(
                                imageVector = if (showAdvancedVoice) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle Advanced Voice",
                                tint = AccentCyan
                            )
                        }
                        if (showAdvancedVoice) {
                            // OmniVoice Adaptive GGUF Download, Integrity & Thermal Governance
                            Text(
                                text = "OmniVoice Adaptive (Vulkan GPU): " + when (omniVoiceAvailability) {
                                    is VoiceModelAvailability.Installed -> "Verified · ${viewModel.omniVoiceDiagnostics}"
                                    is VoiceModelAvailability.Corrupted -> "Needs Repair"
                                    VoiceModelAvailability.NotInstalled -> "Not Installed"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isOmniVoiceReady) AppTheme.colors.accentSuccess else TextSecondary
                            )
                            if (omniVoiceDownloadProgress != null) {
                                val prog = omniVoiceDownloadProgress!!
                                Text(
                                    text = "${prog.stageLabel} ${(prog.fraction * 100).toInt()}%",
                                    fontSize = 11.sp,
                                    color = AccentCyan
                                )
                                LinearProgressIndicator(
                                    progress = { prog.fraction },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                TextButton(onClick = { viewModel.cancelKokoroVoiceDownload() }) {
                                    Text("Cancel Download", color = AccentRed, fontSize = 12.sp)
                                }
                            } else if (!isOmniVoiceReady) {
                                Text(
                                    text = "On-device expressive voice GGUF (${OmniVoiceModelSpec.QUANT_Q8_MB + OmniVoiceModelSpec.TOKENIZER_MB} MB Q8_0 or ${OmniVoiceModelSpec.QUANT_Q4_MB + OmniVoiceModelSpec.TOKENIZER_MB} MB Q4_K_M, SHA-256 verified, outside APK).",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { viewModel.downloadOmniVoiceVoiceModels(consentConfirmed = true, useLowMemoryQ4 = false) },
                                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Get Q8_0 (${OmniVoiceModelSpec.QUANT_Q8_MB + OmniVoiceModelSpec.TOKENIZER_MB} MB)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.downloadOmniVoiceVoiceModels(consentConfirmed = true, useLowMemoryQ4 = true) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Get Q4_K_M (${OmniVoiceModelSpec.QUANT_Q4_MB + OmniVoiceModelSpec.TOKENIZER_MB} MB)", fontSize = 11.sp)
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "SHA-256 verified · ${OmniVoiceModelSpec.LICENSE}",
                                        fontSize = 10.sp,
                                        color = TextSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { viewModel.deleteOmniVoiceVoiceModels() }) {
                                        Text("Remove", color = AccentRed, fontSize = 11.sp, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Thermal & Battery Auto-Adapt", fontSize = 12.sp, color = TextPrimary)
                                    Text("Reduces steps or falls back to White GPU cleanly between turns", fontSize = 10.sp, color = TextSecondary)
                                }
                                Switch(
                                    checked = config.omniVoiceThermalAutoAdapt,
                                    onCheckedChange = { viewModel.updateOmniVoiceThermalAutoAdapt(it) }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Predictive Vulkan Prewarm", fontSize = 12.sp, color = TextPrimary)
                                    Text("Warms OmniVoice during speech capture/thinking when RAM permits", fontSize = 10.sp, color = TextSecondary)
                                }
                                Switch(
                                    checked = config.omniVoicePredictivePrewarm,
                                    onCheckedChange = { viewModel.updateOmniVoicePredictivePrewarm(it) }
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Expression Asset Library · 19 Offline Clips",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = cleanupStatusMessage ?: "Free unused pre-ALIVE experimental model weights if present",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        viewModel.cleanupObsoleteVoiceModels { bytesFreed ->
                                            val mb = bytesFreed / (1024.0 * 1024.0)
                                            cleanupStatusMessage = if (bytesFreed > 0L) {
                                                String.format(Locale.US, "Freed %.1f MB unused models", mb)
                                            } else {
                                                "Storage already clean"
                                            }
                                        }
                                    }
                                ) {
                                    Text("Clean Storage", color = AccentCyan, fontSize = 11.sp)
                                }
                            }
                            Text(
                                text = "CPU Fallback: " + when (voiceModelAvailability) {
                                    is VoiceModelAvailability.Installed -> "Offline Ready"
                                    is VoiceModelAvailability.Corrupted -> "Needs Repair"
                                    VoiceModelAvailability.NotInstalled -> "Not Installed"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isKokoroReady) AppTheme.colors.accentSuccess else TextSecondary
                            )

                        if (voiceDownloadProgress != null) {
                            val prog = voiceDownloadProgress!!
                            Text(
                                text = "${prog.stageLabel} ${(prog.fraction * 100).toInt()}%",
                                fontSize = 11.sp,
                                color = AccentCyan
                            )
                            LinearProgressIndicator(
                                progress = { prog.fraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                            TextButton(onClick = { viewModel.cancelKokoroVoiceDownload() }) {
                                Text("Cancel", color = AccentRed, fontSize = 12.sp)
                            }
                        } else if (!isKokoroReady) {
                            Text(
                                text = "Optional offline neural voice (~126 MB archive / ~210 MB unpacked, SHA-256 verified). Until downloaded, Ameila speaks with your best verified device offline voice.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                            Button(
                                onClick = { viewModel.downloadKokoroVoiceModel(consentConfirmed = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Download AME White (126 MB)", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "SHA-256 verified · Runs offline via Sherpa-ONNX",
                                    fontSize = 11.sp,
                                    color = TextSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.deleteKokoroVoiceModel() }) {
                                    Text(
                                        text = "Remove",
                                        color = AccentRed,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        if (!voiceModelError.isNullOrBlank()) {
                            Text(
                                text = voiceModelError.orEmpty(),
                                fontSize = 11.sp,
                                color = AccentRed
                            )
                        }

                        // GPU-Accelerated Signature Voice (LiteRT-LM Kokoro-82M FP16 OpenCL)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(DarkSurface)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = LiteRtKokoroModelSpec.DISPLAY_NAME,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "${LiteRtKokoroModelSpec.LICENSE} · ${LiteRtKokoroModelSpec.GPU_MB} MB · OpenCL GPU FP16 (~0.35–0.48x RTF)",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            if (liteRtDownloadProgress != null) {
                                val lp = liteRtDownloadProgress!!
                                Text(
                                    text = "${(lp.fraction * 100).toInt()}%",
                                    fontSize = 11.sp,
                                    color = AccentCyan
                                )
                                TextButton(onClick = { viewModel.cancelKokoroVoiceDownload() }) {
                                    Text("Cancel", color = AccentRed, fontSize = 11.sp)
                                }
                            } else if (!isLiteRtGpuReady) {
                                TextButton(onClick = { viewModel.downloadLiteRtGpuVoiceModel(consentConfirmed = true) }) {
                                    Text("Download GPU", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                Text(
                                    text = "GPU Ready",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = AppTheme.colors.accentSuccess
                                )
                                TextButton(onClick = { viewModel.deleteLiteRtGpuVoiceModel() }) {
                                    Text("Remove", color = AccentRed, fontSize = 11.sp)
                                }
                            }
                        }

                        // Ame White Signature Voice Profile
                        Text(
                            text = "Signature Voice Profile",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextSecondary
                        )
                        KokoroVoiceProfile.entries.forEach { profile ->
                            val selected = config.voiceProfileId == profile.id
                            val previewing = previewingVoiceKey == profile.id
                            val profileReady = isKokoroReady || isLiteRtGpuReady
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) AccentCyan.copy(alpha = 0.08f) else Color.Transparent)
                                    .clickable { viewModel.updateVoiceProfileId(profile.id) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (selected) "${profile.displayName} · Selected" else profile.displayName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) AccentCyan else TextPrimary
                                    )
                                    Text(
                                        text = profile.subtitle,
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                if (profileReady) {
                                    TextButton(
                                        onClick = {
                                            if (previewing) viewModel.stopVoicePreview()
                                            else viewModel.previewVoiceOption(profile.id)
                                        }
                                    ) {
                                        Text(
                                            text = if (previewing) "Stop" else "Preview",
                                            fontSize = 12.sp,
                                            color = AccentCyan
                                        )
                                    }
                                }
                            }
                        }

                        // Device Offline Fallback Voices (Enumerated directly from OS TTS with Previews)
                        val fallbackCandidates = remember(availableLocalVoices) {
                            availableLocalVoices.take(6)
                        }
                        if (fallbackCandidates.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Device Offline Fallback Voices (${fallbackCandidates.size} shown)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Text(
                                text = LocalVoiceCatalog.METADATA_HONESTY_NOTE,
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                            fallbackCandidates.forEach { v ->
                                val isSelectedFallback = config.ttsPreferredVoiceName == v.name ||
                                    (config.ttsPreferredVoiceName.isBlank() && v.isProposedDefault)
                                val previewing = previewingVoiceKey == v.name
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isSelectedFallback) BorderColor.copy(alpha = 0.35f) else Color.Transparent)
                                        .clickable { viewModel.updatePreferredTtsVoice(v.name) }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = buildString {
                                                append(v.displayLabel)
                                                if (v.isProposedDefault && config.ttsPreferredVoiceName.isBlank()) append(" · Proposed Fallback")
                                                else if (isSelectedFallback) append(" · Selected")
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "${v.name} · Q${v.quality} · Offline",
                                            fontSize = 10.sp,
                                            color = TextSecondary
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            if (previewing) viewModel.stopVoicePreview()
                                            else viewModel.previewVoiceOption(v.name)
                                        }
                                    ) {
                                        Text(
                                            text = if (previewing) "Stop" else "Preview",
                                            fontSize = 11.sp,
                                            color = AccentCyan
                                        )
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
            }

            // ElevenLabs Voice Synthesis Card
            if (selectedCategory == SettingsCategory.VOICE) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { voiceSectionExpanded = !voiceSectionExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "ELEVENLABS VOICE SYNTHESIS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Icon(
                                imageVector = if (voiceSectionExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle Voice Section",
                                tint = AccentCyan
                            )
                        }

                        AnimatedVisibility(visible = voiceSectionExpanded) {
                            Column(
                                modifier = Modifier.padding(top = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                SecureApiKeyField(
                                    value = config.elevenLabsApiKey,
                                    onValueChange = { viewModel.updateElevenLabsApiKey(it) },
                                    label = "ElevenLabs API Key"
                                )
                                OutlinedTextField(
                                    value = config.elevenLabsVoiceId,
                                    onValueChange = { viewModel.updateElevenLabsVoiceId(it) },
                                    label = { Text("ElevenLabs Voice ID", fontSize = 12.sp) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = AccentCyan,
                                        unfocusedBorderColor = BorderColor,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "If ElevenLabs key is not set, AME automatically falls back to native offline Android Text-to-Speech.",
                                    fontSize = 10.sp,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }
            }

            // Planning & Automation Preferences Card (Shared across Privacy approvals and Voice settings)
            if (selectedCategory == SettingsCategory.PRIVACY || selectedCategory == SettingsCategory.VOICE) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { planningSectionExpanded = !planningSectionExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "PLANNING & AUTOMATION",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Icon(
                                imageVector = if (planningSectionExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle Planning Section",
                                tint = AccentCyan
                            )
                        }

                        AnimatedVisibility(visible = planningSectionExpanded) {
                        Column(modifier = Modifier.padding(top = 16.dp)) {

                        var showYoloWarning by remember { mutableStateOf(false) }
                        val autoMode = config.resolvedAutoMode()

                        Text(
                            text = "Auto Mode",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )
                        Text(
                            text = "Auto runs plans whose every step you've allowed. YOLO runs everything without asking.",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoMode.entries.forEach { mode ->
                                val selected = autoMode == mode
                                val accent = if (mode == AutoMode.YOLO) AccentRed else AccentCyan
                                OutlinedButton(
                                    onClick = {
                                        if (mode == AutoMode.YOLO && !selected) showYoloWarning = true
                                        else viewModel.setAutoMode(mode)
                                    },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = if (selected) accent else TextSecondary
                                    ),
                                    border = BorderStroke(1.dp, if (selected) accent else BorderColor),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = when (mode) {
                                            AutoMode.OFF -> "Off"
                                            AutoMode.AUTO -> "Auto"
                                            AutoMode.YOLO -> "YOLO"
                                        },
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }

                        if (showYoloWarning) {
                            AlertDialog(
                                onDismissRequest = { showYoloWarning = false },
                                containerColor = DarkSurface,
                                title = { Text("Enable YOLO mode?", color = AccentRed, fontWeight = FontWeight.Bold) },
                                text = {
                                    Text(
                                        "YOLO runs EVERY plan without asking — including actions that " +
                                        "spend money (UPI payments, food and cab orders) and irreversible " +
                                        "ones (installing apps, deleting files, restarting the device). " +
                                        "No approval gate remains.",
                                        color = TextPrimary
                                    )
                                },
                                confirmButton = {
                                    TextButton(onClick = {
                                        showYoloWarning = false
                                        viewModel.setAutoMode(AutoMode.YOLO)
                                    }) { Text("I understand, enable", color = AccentRed) }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showYoloWarning = false }) {
                                        Text("Cancel", color = TextSecondary)
                                    }
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        val grantedActions = config.effectiveGrantedActions()
                        Text(
                            text = "ALLOWED ACTIONS (${grantedActions.size})",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val dateFormat = remember { java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()) }
                        grantedActions.entries
                            .sortedBy { it.key }
                            .forEach { (action, grantedAt) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = action, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextPrimary)
                                        Text(
                                            text = if (grantedAt == 0L) "Default" else "Granted ${dateFormat.format(java.util.Date(grantedAt))}",
                                            fontSize = 11.sp,
                                            color = TextSecondary
                                        )
                                    }
                                    TextButton(onClick = { viewModel.revokeGrant(action) }) {
                                        Text("Revoke", color = AccentRed, fontSize = 12.sp)
                                    }
                                }
                            }

                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(BorderColor)
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Multi-Agent Planning Mode",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Use critic and plan merger agents for safer, more robust plan generation.",
                                    fontSize = 12.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = config.multiAgentModeEnabled,
                                onCheckedChange = { viewModel.updateMultiAgentMode(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = TextPrimary,
                                    checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(BorderColor)
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Show Floating Button",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Show a tiny floating bubble to launch the app or record commands directly.",
                                    fontSize = 12.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = config.showFloatingButton,
                                onCheckedChange = { viewModel.updateShowFloatingButton(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = TextPrimary,
                                    checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(BorderColor)
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        val aoraSnap by viewModel.aoraSnapshot.collectAsState()
                        val aoraHw by viewModel.aoraHardwareReport.collectAsState()
                        val context = LocalContext.current
                        LaunchedEffect(Unit) {
                            viewModel.refreshAoraHardwareReport()
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "AORA Always-On Wake (Ameila / AME)",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Ultra-low-power VAD-gated Sherpa-ONNX sentinel (zero standby recording or cloud polling).",
                                    fontSize = 12.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = !config.showFloatingButton,
                                onCheckedChange = { enableWake ->
                                    viewModel.updateShowFloatingButton(!enableWake)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = TextPrimary,
                                    checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
                                )
                            )
                        }

                        // PHANTOM Minimal Live Telemetry Pill
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val pillColor = when (aoraSnap.state) {
                                AoraState.ZERO, AoraState.ECHO, AoraState.LISTENING -> TextPrimary
                                AoraState.SUSPENDED, AoraState.RECOVERING -> TextSecondary
                                AoraState.DISABLED -> TextSecondary.copy(alpha = 0.55f)
                                else -> TextPrimary
                            }
                            AmeStatusPill(
                                label = "AORA · ${aoraSnap.state.label}",
                                dotColor = pillColor
                            )
                            if (aoraSnap.metrics.totalFramesCaptured > 0L) {
                                AmeStatusPill(
                                    label = "VAD Skip ${aoraSnap.metrics.vadSilenceSkipPercent}%",
                                    dotColor = TextSecondary
                                )
                            }
                            aoraSnap.metrics.sentinelProcessPssMb?.let { pss ->
                                AmeStatusPill(
                                    label = String.format(Locale.US, ":aora %.1f MB", pss),
                                    dotColor = TextSecondary
                                )
                            }
                            if (!aoraSnap.lastDetectedPhrase.isNullOrBlank()) {
                                AmeStatusPill(
                                    label = "Last: ${aoraSnap.lastDetectedPhrase}",
                                    dotColor = TextSecondary
                                )
                            }
                        }

                        AnimatedVisibility(visible = !config.showFloatingButton) {
                            Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                                Text(
                                    text = "Wake Phrases (6 Simultaneous)",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WakePhraseMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = config.wakePhraseMode == mode,
                                            onClick = { viewModel.updateWakePhraseMode(mode) },
                                            label = {
                                                val shortName = when (mode) {
                                                    WakePhraseMode.HEY_AME -> "Hey Ameila / AME"
                                                    WakePhraseMode.AME_ONLY -> "Ameila / AME"
                                                    WakePhraseMode.BOTH -> "All 6 Phrases"
                                                }
                                                Text(shortName, fontSize = 11.sp)
                                            }
                                        )
                                    }
                                }
                                Text(
                                    text = "Supports: Ameila, Hey Ameila, Ame, Hey Ame, Amy, and Hey Amy (strict acoustic check on standalone Ame/Amy).",
                                    fontSize = 11.sp,
                                    color = TextSecondary,
                                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
                                )

                                Text(
                                    text = "Pronunciation (Ah-meh · Ameila /əˈmeɪlə/)",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        WakePronunciation.AH_MEH to "Ah-meh",
                                        WakePronunciation.AH_MAY to "Ah-may",
                                        WakePronunciation.AY_MEE to "Ay-mee"
                                    ).forEach { (pron, title) ->
                                        FilterChip(
                                            selected = config.wakePronunciation == pron,
                                            onClick = { viewModel.updateWakePronunciation(pron) },
                                            label = { Text(title, fontSize = 11.sp) }
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Sensitivity",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WakeSensitivity.entries.forEach { sens ->
                                        FilterChip(
                                            selected = config.wakeSensitivity == sens,
                                            onClick = { viewModel.updateWakeSensitivity(sens) },
                                            label = { Text(sens.label, fontSize = 11.sp) }
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                AmeSwitchRow(
                                    title = "Temporarily Suspend Listening",
                                    subtitle = "Pauses wake detection without changing your preferences.",
                                    checked = config.aoraTempSuspended,
                                    onCheckedChange = { viewModel.updateAoraTempSuspended(it) }
                                )
                                AmeSwitchRow(
                                    title = "Isolated :aora Sentinel Process",
                                    subtitle = "Keeps standby wake isolated from LLM, TTS, DB, and UI memory.",
                                    checked = config.aoraIsolatedSentinel,
                                    onCheckedChange = { viewModel.updateAoraIsolatedSentinel(it) }
                                )
                                AmeSwitchRow(
                                    title = "Screen-Off Standby Ready",
                                    subtitle = "Continues compliant foreground wake while screen is locked (lockscreen blocks sensitive actions).",
                                    checked = config.aoraAllowScreenOffStandby,
                                    onCheckedChange = { viewModel.updateAoraAllowScreenOffStandby(it) }
                                )
                                AmeSwitchRow(
                                    title = "Adaptive ECHO Warm Follow-up",
                                    subtitle = "Retains fast warm state dynamically after replies, scaling down under battery/thermal pressure.",
                                    checked = config.aoraAdaptiveEchoEnabled,
                                    onCheckedChange = { viewModel.updateAoraAdaptiveEchoEnabled(it) }
                                )

                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    AoraHardwareCapabilityAudit.buildRequestAssistantRoleIntent(context)
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        border = BorderStroke(1.dp, BorderColor)
                                    ) {
                                        Text(
                                            text = if (aoraHw.isDefaultAssistant) "Default Assistant: Active" else "Set Default Assistant",
                                            fontSize = 11.sp,
                                            color = TextPrimary
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    AoraHardwareCapabilityAudit.buildBatteryOptimizationSettingsIntent()
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        border = BorderStroke(1.dp, BorderColor)
                                    ) {
                                        Text(
                                            text = if (aoraHw.ignoringBatteryOptimizations) "Battery: Unrestricted" else "Battery Settings",
                                            fontSize = 11.sp,
                                            color = TextPrimary
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { viewModel.triggerImmediateAoraMicShutdown() },
                                    modifier = Modifier.fillMaxWidth(),
                                    border = BorderStroke(1.dp, Color(0x66FF4D4D))
                                ) {
                                    Text(
                                        text = "Immediate Mic Off (Disable Wake)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFFFF6B6B)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(BorderColor)
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        // Multilingual Speech Recognition & Offline Whisper Model Manager
                        val modelAvailability by viewModel.speechModelAvailability.collectAsState()
                        val downloadProgress by viewModel.speechDownloadProgress.collectAsState()
                        val speechModelError by viewModel.speechModelError.collectAsState()
                        var vocabText by remember(config.speechCustomVocabulary) {
                            mutableStateOf(config.speechCustomVocabulary.joinToString(", "))
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Multilingual Speech Recognition",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary
                            )
                            Text(
                                text = config.speechProviderMode.summary,
                                fontSize = 12.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SpeechProviderMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = config.speechProviderMode == mode,
                                        onClick = { viewModel.updateSpeechProviderMode(mode) },
                                        label = {
                                            val short = when (mode) {
                                                SpeechProviderMode.AUTO -> "Auto"
                                                SpeechProviderMode.LOCAL -> "Local"
                                                SpeechProviderMode.SYSTEM -> "System"
                                                SpeechProviderMode.CLOUD -> "Cloud"
                                            }
                                            Text(short, fontSize = 11.sp)
                                        }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Speech Language",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    SpeechLanguage.AUTO to "Auto",
                                    SpeechLanguage.ENGLISH to "EN",
                                    SpeechLanguage.TAMIL to "TA",
                                    SpeechLanguage.TANGLISH to "Tanglish",
                                    SpeechLanguage.HINDI to "HI",
                                    SpeechLanguage.TAGALOG to "TL"
                                ).forEach { (lang, short) ->
                                    FilterChip(
                                        selected = config.speechLanguageCode.equals(lang.code, ignoreCase = true),
                                        onClick = { viewModel.updateSpeechLanguageCode(lang.code) },
                                        label = { Text(short, fontSize = 11.sp) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Recognition Quality Profile",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Text(
                                text = config.speechQualityProfile.summary,
                                fontSize = 11.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SpeechRecognitionQualityProfile.entries.forEach { profile ->
                                    FilterChip(
                                        selected = config.speechQualityProfile == profile,
                                        onClick = { viewModel.updateSpeechQualityProfile(profile) },
                                        label = { Text(profile.label, fontSize = 11.sp) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Neural Noise Suppression (GTCRN)",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Bundled offline speech enhancement; reduces fan/street noise before ASR.",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = config.enableNeuralNoiseSuppression,
                                    onCheckedChange = { viewModel.updateEnableNeuralNoiseSuppression(it) }
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Intelligent Speech Model Routing",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Auto-selects Zipformer streaming (EN), Omnilingual 300M (TA/HI/TL), or Whisper Small.",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = config.enableIntelligentSpeechRouting,
                                    onCheckedChange = { viewModel.updateEnableIntelligentSpeechRouting(it) }
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Continuous Voice Conversation",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Half-duplex follow-up turns after Ameila finishes speaking (echo-guarded).",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = config.continuousConversationEnabled,
                                    onCheckedChange = { viewModel.updateContinuousConversationEnabled(it) }
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "AI Conversation Latency Profile",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Text(
                                text = config.aiResponseProfile.summary,
                                fontSize = 11.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                com.opendroid.ai.data.models.AiResponseProfile.entries.forEach { profile ->
                                    FilterChip(
                                        selected = config.aiResponseProfile == profile,
                                        onClick = { viewModel.updateAiResponseProfile(profile) },
                                        label = { Text(profile.label, fontSize = 11.sp) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Allow Cloud Fallback",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Disabled keeps Local mode strictly on-device.",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = config.allowCloudSpeechFallback,
                                    onCheckedChange = { viewModel.updateAllowCloudSpeechFallback(it) }
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Offline Speech Models (SHA-256 Verified)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            if (speechModelError != null) {
                                Text(
                                    text = speechModelError.orEmpty(),
                                    fontSize = 11.sp,
                                    color = AccentRed,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            SpeechModelId.entries.forEach { mId ->
                                val status = modelAvailability[mId] ?: SpeechModelAvailability.NotInstalled
                                val activeDownload = downloadProgress?.takeIf { it.modelId == mId }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${mId.displayName} (${mId.totalBytes / (1024 * 1024)} MB)",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (config.speechModelId == mId) AccentCyan else TextPrimary,
                                            modifier = Modifier.clickable { viewModel.updateSpeechModelId(mId) }
                                        )
                                        val statusLabel = when {
                                            activeDownload != null ->
                                                "Downloading ${(activeDownload.fraction * 100).toInt()}%"
                                            status is SpeechModelAvailability.Installed -> "Installed & SHA-256 verified"
                                            status is SpeechModelAvailability.Corrupted -> "Corrupted: ${status.reason}"
                                            else -> "Not downloaded"
                                        }
                                        Text(statusLabel, fontSize = 11.sp, color = TextSecondary)
                                    }
                                    if (activeDownload != null) {
                                        TextButton(onClick = { viewModel.cancelSpeechModelDownload() }) {
                                            Text("Cancel", fontSize = 11.sp, color = AccentRed)
                                        }
                                    } else if (status is SpeechModelAvailability.Installed) {
                                        Row {
                                            if (config.speechModelId != mId) {
                                                TextButton(onClick = { viewModel.updateSpeechModelId(mId) }) {
                                                    Text("Select", fontSize = 11.sp, color = AccentCyan)
                                                }
                                            }
                                            TextButton(onClick = { viewModel.deleteSpeechModel(mId) }) {
                                                Text("Remove", fontSize = 11.sp, color = AccentRed)
                                            }
                                        }
                                    } else {
                                        TextButton(onClick = {
                                            viewModel.updateSpeechModelId(mId)
                                            viewModel.downloadSpeechModel(mId, consentConfirmed = true)
                                        }) {
                                            Text("Download", fontSize = 11.sp, color = AccentCyan)
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Microphone Audio Source (${config.voiceInputSourceMode.label})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Text(
                                text = config.voiceInputSourceMode.summary,
                                fontSize = 11.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                VoiceInputSourceMode.entries.forEach { srcMode ->
                                    FilterChip(
                                        selected = config.voiceInputSourceMode == srcMode,
                                        onClick = { viewModel.updateVoiceInputSourceMode(srcMode) },
                                        label = { Text(srcMode.label, fontSize = 11.sp) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedTextField(
                                value = vocabText,
                                onValueChange = {
                                    vocabText = it
                                    viewModel.updateSpeechCustomVocabulary(it)
                                },
                                label = { Text("Custom Vocabulary (comma-separated)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Spacer(modifier = Modifier.height(10.dp))
                            val dictionaryEntries = PersonalDictionaryDefaults.resolveEntries(config.personalDictionary)
                            var newDictTerm by remember { mutableStateOf("") }
                            var newDictAliases by remember { mutableStateOf("") }
                            var newDictCategory by remember { mutableStateOf(PersonalDictionaryCategory.CUSTOM) }
                            var newDictAssistOnly by remember { mutableStateOf(false) }

                            Text(
                                text = "Personal Dictionary & Speech Learning",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary
                            )
                            Text(
                                text = "Disambiguates names/aliases like Zarro, Zenro, and Amelia->Ameila (assistant context only). No raw audio is stored.",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            dictionaryEntries.forEach { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 3.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${entry.canonicalTerm} (${entry.category.label})",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = TextPrimary
                                        )
                                        val aliasLine = if (entry.aliases.isNotEmpty()) {
                                            "Aliases: ${entry.aliases.joinToString(", ")}"
                                        } else {
                                            "Exact canonical term"
                                        }
                                        val scopeTag = if (entry.scope == AliasNormalizationScope.ASSISTANT_CONTEXT_ONLY) {
                                            " · assistant-context only"
                                        } else ""
                                        Text(
                                            text = "$aliasLine$scopeTag",
                                            fontSize = 10.sp,
                                            color = TextSecondary
                                        )
                                    }
                                    TextButton(onClick = { viewModel.deletePersonalDictionaryEntry(entry.id) }) {
                                        Text("Remove", fontSize = 10.sp, color = AccentRed)
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedTextField(
                                value = newDictTerm,
                                onValueChange = { newDictTerm = it },
                                label = { Text("Add term (e.g. Zarro, Zenro)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedTextField(
                                value = newDictAliases,
                                onValueChange = { newDictAliases = it },
                                label = { Text("Misheard aliases (comma-separated, e.g. zara, zaro)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    PersonalDictionaryCategory.NAME,
                                    PersonalDictionaryCategory.CONTACT,
                                    PersonalDictionaryCategory.APP,
                                    PersonalDictionaryCategory.PROJECT,
                                    PersonalDictionaryCategory.CUSTOM
                                ).forEach { cat ->
                                    FilterChip(
                                        selected = newDictCategory == cat,
                                        onClick = { newDictCategory = cat },
                                        label = { Text(cat.label, fontSize = 10.sp) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(onClick = { newDictAssistOnly = !newDictAssistOnly }) {
                                    Text(
                                        text = if (newDictAssistOnly) "Scope: Assistant-context only" else "Scope: Always match",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Button(
                                    onClick = {
                                        if (newDictTerm.trim().length >= 2) {
                                            viewModel.upsertPersonalDictionaryEntry(
                                                canonicalTerm = newDictTerm,
                                                rawAliases = newDictAliases,
                                                category = newDictCategory,
                                                scope = if (newDictAssistOnly) AliasNormalizationScope.ASSISTANT_CONTEXT_ONLY else AliasNormalizationScope.ALWAYS
                                            )
                                            newDictTerm = ""
                                            newDictAliases = ""
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = DarkBackground)
                                ) {
                                    Text("Add Term", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Learn from Spoken Corrections",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Remembers text pairs like \"No Ameila, I said X\" (${config.learnedSpeechCorrections.size} learned). No audio saved.",
                                        fontSize = 10.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = config.speechCorrectionLearningEnabled,
                                    onCheckedChange = { viewModel.updateSpeechCorrectionLearningEnabled(it) }
                                )
                            }
                            if (config.learnedSpeechCorrections.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = config.learnedSpeechCorrections.take(3).joinToString(" · ") {
                                            "${it.misheardPhrase} -> ${it.correctedTerm}"
                                        },
                                        fontSize = 10.sp,
                                        color = TextSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { viewModel.clearLearnedSpeechCorrections() }) {
                                        Text("Clear Learned", fontSize = 10.sp, color = AccentRed)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Voice Output Provider & Personality (Rate ${"%.2f".format(config.ttsSpeechRate)}x, Pitch ${"%.2f".format(config.ttsSpeechPitch)})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    VoiceOutputProvider.AUTO to "Auto (Adaptive)",
                                    VoiceOutputProvider.OMNIVOICE_ADAPTIVE to "OmniVoice",
                                    VoiceOutputProvider.KOKORO_NEURAL to "AME White",
                                    VoiceOutputProvider.LOCAL_ANDROID to "Device",
                                    VoiceOutputProvider.ELEVENLABS to "Cloud"
                                ).forEach { (vp, short) ->
                                    FilterChip(
                                        selected = config.voiceOutputProvider == vp,
                                        onClick = { viewModel.updateVoiceOutputProvider(vp) },
                                        label = { Text(short, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Slider(
                                value = config.ttsSpeechRate,
                                onValueChange = { viewModel.updateTtsSpeechRate(it) },
                                valueRange = 0.7f..1.4f
                            )
                            Slider(
                                value = config.ttsSpeechPitch,
                                onValueChange = { viewModel.updateTtsSpeechPitch(it) },
                                valueRange = 0.8f..1.3f
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "AME White Engine: ${config.kokoroBackendMode.label}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    KokoroBackendMode.AUTO to "Auto (GPU)",
                                    KokoroBackendMode.LITERT_GPU to "GPU FP16",
                                    KokoroBackendMode.LITERT_CPU to "LiteRT CPU",
                                    KokoroBackendMode.SHERPA_CPU to "Sherpa CPU"
                                ).forEach { (bm, short) ->
                                    FilterChip(
                                        selected = config.kokoroBackendMode == bm,
                                        onClick = { viewModel.updateKokoroBackendMode(bm) },
                                        label = { Text(short, fontSize = 11.sp) }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(BorderColor)
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (config.isDarkMode) "Dark Mode" else "Light Mode",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Switch between dark and light appearance.",
                                    fontSize = 12.sp,
                                    color = TextSecondary
                                )
                            }
                            Switch(
                                checked = config.isDarkMode,
                                onCheckedChange = { viewModel.updateDarkMode(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = TextPrimary,
                                    checkedTrackColor = TextPrimary.copy(alpha = 0.5f)
                                )
                            )
                        }
                        }
                        }
                    }
                }
            }
            }

            // Auto-Reply Settings Card
            if (selectedCategory == SettingsCategory.PERMISSIONS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AccentPurple.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .clickable { onNavigateToAutoReply() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🤖", fontSize = 22.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "AUTO-REPLY SETTINGS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentPurple
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Configure AI auto-reply for WhatsApp, SMS & Email.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Notification History Card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AccentCyan.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .clickable { onNavigateToNotificationHistory() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🔔", fontSize = 22.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "NOTIFICATION HISTORY",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "View captured notifications and auto-reply log.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Permissions link card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToPermissions() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = "Permissions",
                            tint = AccentCyan,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PERMISSIONS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Review and grant microphone, storage, accessibility & other permissions.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Habits & Routines link card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToRoutines() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("⚡", fontSize = 22.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "HABITS & ROUTINES",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Detect repeated daily patterns & automate morning routines.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }
            }

            // Crash Log link card
            if (selectedCategory == SettingsCategory.DIAGNOSTICS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AccentRed.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .clickable { onNavigateToCrashLog() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("💥", fontSize = 22.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "CRASH LOG",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentRed
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "View and share crashes recorded on this device.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }
            }

            // Privacy Policy link card
            if (selectedCategory == SettingsCategory.PRIVACY) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SCOPED ACTION PERMISSIONS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            if (config.rememberedLaunchActions.isNotEmpty()) {
                                TextButton(onClick = { viewModel.clearRememberedLaunchActions() }) {
                                    Text("Clear all", fontSize = 11.sp, color = TextSecondary)
                                }
                            }
                        }
                        Text(
                            text = "Apps authorized via \"Remember\" in the EDGE quick card launch directly when called by voice. Sensitive SMS, call, payment, and delete actions always require explicit confirmation.",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        if (config.rememberedLaunchActions.isEmpty()) {
                            Text(
                                text = "No remembered app launches yet.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        } else {
                            config.rememberedLaunchActions.keys.sorted().forEach { scopedKey ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = scopedKey,
                                        fontSize = 12.sp,
                                        color = TextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { viewModel.revokeRememberedLaunchAction(scopedKey) }) {
                                        Text("Revoke", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToPrivacyPolicy() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Privacy Policy",
                            tint = AccentCyan,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PRIVACY POLICY",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "How AME handles your data and privacy.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Terms of Use link card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToTermsOfUse() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Terms of Use",
                            tint = AccentCyan,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "TERMS OF USE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Usage terms and conditions for AME.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Help Center link card
            }
            if (selectedCategory == SettingsCategory.ABOUT) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToHelpCenter() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Help Center",
                            tint = AccentCyan,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "HELP CENTER",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Guides, FAQs, and troubleshooting.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // License link card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToLicense() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "License",
                            tint = AccentPurple,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "LICENSE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = AccentPurple
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Open-source license and third-party credits.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // About link card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp))
                        .clickable { onNavigateToAbout() },
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "About",
                            tint = AccentPurple,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "About AME & Ameila",
                                style = MaterialTheme.typography.titleSmall,
                                color = AppTheme.colors.accentPurple
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Version info, features, and technology stack.",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Go",
                            tint = TextSecondary
                        )
                    }
                }
            }

            // System integration info card
            }
            if (selectedCategory == SettingsCategory.PERMISSIONS) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BorderColor, RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "SYSTEM INTEGRATION PERMISSIONS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "To allow AME to operate other applications autonomously (e.g. WhatsApp, Calendar), verify that the accessibility service 'AME' is active in Settings -> Accessibility -> Installed Services.",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
            }
            }
        }
    }

    val localImportStatus by viewModel.localImportStatus.collectAsState()

    if (showAuthRequiredDialog != null) {
        AlertDialog(
            onDismissRequest = { showAuthRequiredDialog = null },
            title = { Text("Authentication Required", color = TextPrimary) },
            text = {
                Text(
                    text = "This model is gated on Hugging Face and needs an Access Token to download.\n\n" +
                        "Models tagged PUBLIC (for example Qwen 2.5 and the Gemma 4 community mirrors) do not need a token — only the ones tagged GATED do. " +
                        "Add a read-only token in the Hugging Face section above, or pick a PUBLIC model.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = { showAuthRequiredDialog = null },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                ) {
                    Text("OK", color = DarkBackground)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAuthRequiredDialog = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            },
            containerColor = CardBackground,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary
        )
    }

    if (showCellularWarningDialog != null) {
        val modelIdToDownload = showCellularWarningDialog!!
        AlertDialog(
            onDismissRequest = { showCellularWarningDialog = null },
            title = { Text("Cellular Network Warning", color = TextPrimary) },
            text = {
                Text(
                    text = "You are downloading model on cellular network, data charges may apply.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCellularWarningDialog = null
                        viewModel.downloadModel(modelIdToDownload)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                ) {
                    Text("Download", color = DarkBackground)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCellularWarningDialog = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            },
            containerColor = CardBackground,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary
        )
    }

    if (pendingCellularResumeModelId != null) {
        val modelIdToResume = pendingCellularResumeModelId!!
        AlertDialog(
            onDismissRequest = { pendingCellularResumeModelId = null },
            title = { Text("Cellular Network Warning", color = TextPrimary) },
            text = {
                Text(
                    text = "You are downloading model on cellular network, data charges may apply.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCellularResumeModelId = null
                        viewModel.resumeDownload(modelIdToResume)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                ) {
                    Text("Resume", color = DarkBackground)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCellularResumeModelId = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            },
            containerColor = CardBackground,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary
        )
    }

    if (localImportStatus != null) {
        val isImporting = localImportStatus == "Importing..."
        val isSuccess = localImportStatus == "Success"
        AlertDialog(
            onDismissRequest = {
                if (!isImporting) {
                    viewModel.clearImportStatus()
                }
            },
            title = {
                Text(
                    text = when {
                        isImporting -> "Importing Model"
                        isSuccess -> "Import Successful"
                        else -> "Import Failed"
                    },
                    color = TextPrimary
                )
            },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    when {
                        isImporting -> {
                            CircularProgressIndicator(color = Color(0xFFFF9800))
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("Copying and verifying the model file. This may take a minute...", color = TextSecondary)
                        }
                        isSuccess -> {
                            Text("The model was imported and verified successfully. You can now load it.", color = TextSecondary)
                        }
                        else -> {
                            Text(
                                text = localImportStatus
                                    ?: "Failed to import model. Please make sure it is a valid LiteRT model file (.task or .litertlm) and is not corrupted.",
                                color = Color.Red
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (!isImporting) {
                    Button(
                        onClick = { viewModel.clearImportStatus() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
                    ) {
                        Text("OK", color = DarkBackground)
                    }
                }
            },
            containerColor = CardBackground,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary
        )
    }
}

private fun connectionStatusLabel(state: ConnectionTestState?): String = when (state) {
    is ConnectionTestState.Testing -> "Testing…"
    is ConnectionTestState.Connected ->
        "Connected with ${state.model} · ${state.latencyMs} ms"
    is ConnectionTestState.Failed -> when (state.error) {
        LLMError.AuthInvalid -> "Key rejected"
        LLMError.AuthMissing -> "Key required"
        LLMError.QuotaExhausted -> "Quota exhausted"
        LLMError.RateLimited -> "Rate limited"
        LLMError.Network -> "Network error"
        else -> "Connection failed"
    }
    is ConnectionTestState.ConfigMissing -> when (state.reason) {
        LLMError.AuthMissing -> "Key required"
        else -> "Configuration required"
    }
    else -> "Not tested"
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
    return String.format(
        Locale.getDefault(),
        "%.1f %s",
        bytes / Math.pow(1024.0, digitGroups.toDouble()),
        units[digitGroups]
    )
}

@Composable
private fun SecureApiKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Hide API key" else "Show API key",
                    tint = TextSecondary
                )
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AccentCyan,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
        ),
        modifier = modifier.fillMaxWidth()
    )
}
