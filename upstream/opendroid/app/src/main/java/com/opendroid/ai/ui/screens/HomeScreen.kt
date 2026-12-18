package com.opendroid.ai.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.opendroid.ai.R
import com.opendroid.ai.core.personality.AmePersonality
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.components.AmeErrorBanner
import com.opendroid.ai.ui.components.VoiceInteractionSheet
import com.opendroid.ai.ui.lovq.LovqFaceCanvas
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.rememberReducedMotionEnabled
import com.opendroid.ai.ui.viewmodel.HomeViewModel
import java.util.Calendar
import java.util.Locale

/**
 * MONO 08 Hero Home Screen:
 * Minimal monochrome typography paired with the live SOUL MOTION [LovqFaceCanvas], audio-reactive
 * 16-bar readout, rotating-ring mic orb, AORA readiness strip, and Chat/Tasks/Settings shortcuts.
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
    val reducedMotion = rememberReducedMotionEnabled()

    val snapshot by viewModel.audioSnapshot.collectAsState()
    val expState by viewModel.experienceState.collectAsState()
    val config by viewModel.llmConfig.collectAsState()
    val userName by viewModel.userName.collectAsState()
    val modelAvailability by viewModel.speechModelAvailability.collectAsState()
    val voiceError by viewModel.voiceError.collectAsState()
    val micRms by viewModel.micRmsLevel.collectAsState()
    val playbackRms by viewModel.playbackRmsLevel.collectAsState()

    var showVoiceSheet by remember { mutableStateOf(false) }
    var lastTranscript by remember { mutableStateOf("") }

    val isCapturing = snapshot.state == AudioSessionState.LISTENING ||
        snapshot.state == AudioSessionState.TRANSCRIBING ||
        snapshot.state == AudioSessionState.WAKE_DETECTED
    val isSpeaking = snapshot.state == AudioSessionState.SPEAKING
    val isActiveAudio = isCapturing || isSpeaking

    val localInstalled = modelAvailability[config.speechModelId] is SpeechModelAvailability.Installed
    val providerSummary = AmePersonality.describeSpeechProvider(
        mode = config.speechProviderMode,
        activeBackend = snapshot.activeSpeechBackend,
        localModelInstalled = localInstalled,
        allowCloudFallback = config.allowCloudSpeechFallback
    )

    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val timeGreetingPrefix = when {
        hour < 12 -> "GOOD MORNING,"
        hour < 18 -> "GOOD AFTERNOON,"
        else -> "GOOD EVENING,"
    }
    val ownerUpper = (userName?.takeIf { it.isNotBlank() } ?: "ZARRO").uppercase(Locale.US)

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
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(
                            id = if (colors.isDark) R.drawable.ic_ame_butterfly_dark else R.drawable.ic_ame_butterfly_light
                        ),
                        contentDescription = "AME butterfly brand mark",
                        modifier = Modifier.size(26.dp)
                    )
                    Text(
                        text = "AME",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.8).sp,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { heading() }
                    )
                }

                if (isActiveAudio) {
                    Surface(
                        onClick = { viewModel.emergencyStopAudio() },
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, Color(0xFF777777))
                    ) {
                        Text(
                            text = "STOP AUDIO ■",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 0.8.sp,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .border(1.dp, colors.borderColor, RoundedCornerShape(4.dp))
                            .clickable { showVoiceSheet = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text(
                            text = "LOCAL / ${expState.aora.state.label.uppercase(Locale.US)}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            letterSpacing = 1.sp,
                            color = colors.textSecondary
                        )
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(colors.textPrimary)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(312.dp)
                    .clip(RoundedCornerShape(4.dp))
            ) {
                LovqFaceCanvas(
                    controller = viewModel.lovqController,
                    assetStore = viewModel.lovqAssetStore,
                    interactive = true,
                    monochromeStrength = if (colors.isDark) 0.59f else 0.72f,
                    modifier = Modifier
                        .size(335.dp)
                        .align(Alignment.BottomEnd)
                        .offset(x = 58.dp, y = 12.dp)
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to colors.background,
                                0.25f to colors.background,
                                0.36f to colors.background.copy(alpha = 0.72f),
                                0.54f to Color.Transparent
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Transparent,
                                0.85f to colors.background
                            )
                        )
                )

                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(start = 4.dp, top = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "01 / PRESENCE",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        letterSpacing = 2.1.sp,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Ame.",
                        fontSize = 74.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 68.sp,
                        letterSpacing = (-5.5).sp,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = timeGreetingPrefix,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        letterSpacing = 2.2.sp,
                        color = colors.textSecondary
                    )
                    Text(
                        text = "$ownerUpper.",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.5.sp,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .width(17.dp)
                            .height(1.dp)
                            .background(colors.textSecondary)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .border(0.75.dp, colors.borderColor)
                            .background(colors.background.copy(alpha = 0.65f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val sysLabel = when {
                            isCapturing -> "LISTENING"
                            isSpeaking -> "SPEAKING"
                            else -> expState.activity.label
                        }
                        MonoSysRow("SYS", sysLabel, colors.textSecondary, colors.textPrimary)
                        MonoSysRow("VOICE", "ANGELIC II", colors.textSecondary, colors.textPrimary)
                        MonoSysRow(
                            "WAKE",
                            if (!config.showFloatingButton && !config.aoraTempSuspended) "ON" else "OFF",
                            colors.textSecondary,
                            colors.textPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val liveAmp = if (isSpeaking) playbackRms else if (isCapturing) micRms else 0f
            MonoAudioWaveReadout(
                active = isActiveAudio,
                amplitude = liveAmp,
                reducedMotion = reducedMotion,
                barColor = colors.textPrimary,
                ruleColor = colors.borderColor
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    isCapturing -> "LISTENING · TAP TO STOP"
                    isSpeaking -> "SPEAKING · TAP TO STOP"
                    !config.showFloatingButton && !config.aoraTempSuspended -> "AORA ZERO STANDBY · READY FOR AMEILA"
                    else -> "READY · TAP TO SPEAK WITH AMEILA"
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                letterSpacing = 1.6.sp,
                color = colors.textSecondary
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onOpenChat,
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, colors.borderColor),
                    modifier = Modifier.size(width = 48.dp, height = 44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Chat,
                            contentDescription = "Open Chat",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                MonoOrbMicButton(
                    isCapturing = isCapturing,
                    isSpeaking = isSpeaking,
                    reducedMotion = reducedMotion,
                    ringColor = colors.textPrimary,
                    surfaceColor = colors.surface,
                    onClick = {
                        if (isCapturing) {
                            lastTranscript = viewModel.stopOrCancelVoiceSession()
                        } else if (isSpeaking) {
                            viewModel.interruptSpeechPlayback()
                        } else {
                            startPrimaryVoice()
                        }
                    }
                )

                Surface(
                    onClick = { showVoiceSheet = true },
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, colors.borderColor),
                    modifier = Modifier.size(width = 48.dp, height = 44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Voice Settings",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (!voiceError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(AmeSpacing.md))
                AmeErrorBanner(
                    message = voiceError.orEmpty(),
                    actionLabel = "Retry",
                    onAction = ::startPrimaryVoice,
                    onDismiss = { viewModel.clearVoiceError() }
                )
            }

            if (lastTranscript.isNotBlank()) {
                Spacer(modifier = Modifier.height(AmeSpacing.md))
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
                        color = colors.textPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, colors.borderColor, RoundedCornerShape(12.dp))
                    .background(colors.surface)
                    .clickable { showVoiceSheet = true }
                    .padding(horizontal = 13.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = providerSummary.badgeLabel.uppercase(Locale.US),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        color = colors.textPrimary
                    )
                    Text(
                        text = providerSummary.detailLine,
                        fontSize = 10.sp,
                        color = colors.textSecondary,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(colors.borderColor)
                )
                Text(
                    text = if (!config.showFloatingButton && !config.aoraTempSuspended) "WAKE ON" else "WAKE OFF",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MonoShortcutColumn(
                    title = "CHAT",
                    onClick = onOpenChat,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(colors.borderColor)
                )
                MonoShortcutColumn(
                    title = "TASKS",
                    onClick = onOpenPlans,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(colors.borderColor)
                )
                MonoShortcutColumn(
                    title = "SPACE",
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (showVoiceSheet) {
        VoiceInteractionSheet(
            snapshot = snapshot,
            micRmsLevel = if (isSpeaking) playbackRms else micRms,
            transcript = if (snapshot.partialTranscript.isNotBlank()) snapshot.partialTranscript else lastTranscript,
            voiceError = voiceError,
            selectedProviderMode = config.speechProviderMode,
            selectedModelId = config.speechModelId,
            allowCloudFallback = config.allowCloudSpeechFallback,
            wakeEnabled = !config.showFloatingButton,
            modelAvailability = modelAvailability,
            onDismiss = { showVoiceSheet = false },
            onStartListening = { startPrimaryVoice() },
            onStopListening = { lastTranscript = viewModel.stopOrCancelVoiceSession() },
            onInterruptSpeaking = { viewModel.interruptSpeechPlayback() },
            onEmergencyStop = {
                lastTranscript = ""
                viewModel.emergencyStopAudio()
            },
            onSelectProviderMode = { mode -> viewModel.updateSpeechProviderMode(mode) },
            onToggleWakeMode = { enabled -> viewModel.toggleWakeOptIn(enabled, context) },
            onMicPermissionUpdated = { viewModel.onMicPermissionChanged() },
            onSendTranscriptToChat = { prompt ->
                viewModel.sendVoicePromptToAgent(prompt, context)
                lastTranscript = ""
                showVoiceSheet = false
                onOpenChat()
            },
            continuousMode = config.continuousConversationEnabled,
            onToggleContinuousMode = { enabled -> viewModel.toggleContinuousConversation(enabled) },
            aoraSnapshot = expState.aora
        )
    }
}

@Composable
private fun MonoSysRow(key: String, value: String, labelColor: Color, valueColor: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = key,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            color = labelColor,
            modifier = Modifier.width(34.dp)
        )
        Text(text = "/", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = labelColor)
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = valueColor
        )
    }
}

@Composable
private fun MonoAudioWaveReadout(
    active: Boolean,
    amplitude: Float,
    reducedMotion: Boolean,
    barColor: Color,
    ruleColor: Color
) {
    val heights = remember { floatArrayOf(5f, 7f, 10f, 14f, 18f, 22f, 20f, 26f, 23f, 27f, 21f, 19f, 14f, 10f, 7f, 5f) }
    val scale = if (active && !reducedMotion) (0.35f + amplitude * 1.15f).coerceIn(0.25f, 1.55f) else 0.72f
    Row(
        modifier = Modifier.fillMaxWidth(0.86f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f), color = ruleColor)
        Canvas(modifier = Modifier.width(108.dp).height(28.dp)) {
            val barW = 2.4.dp.toPx()
            val gap = (size.width - heights.size * barW) / (heights.size - 1).coerceAtLeast(1)
            val cy = size.height / 2f
            for (i in heights.indices) {
                val h = (heights[i] * scale * 0.9f).dp.toPx().coerceIn(3f, size.height)
                val x = i * (barW + gap)
                drawRoundRect(
                    color = barColor.copy(alpha = if (active) 0.95f else 0.65f),
                    topLeft = Offset(x, cy - h / 2f),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW, barW)
                )
            }
        }
        HorizontalDivider(modifier = Modifier.weight(1f), color = ruleColor)
    }
}

@Composable
private fun MonoOrbMicButton(
    isCapturing: Boolean,
    isSpeaking: Boolean,
    reducedMotion: Boolean,
    ringColor: Color,
    surfaceColor: Color,
    onClick: () -> Unit
) {
    val active = isCapturing || isSpeaking
    val inf = rememberInfiniteTransition(label = "monoRing")
    val angle by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringSpin"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(116.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(color = surfaceColor, radius = size.minDimension * 0.43f)
            drawCircle(
                color = ringColor.copy(alpha = 0.35f),
                radius = size.minDimension * 0.43f,
                style = Stroke(width = 1.dp.toPx())
            )
            val arcRadius = size.minDimension * 0.46f
            rotate(degrees = if (active && !reducedMotion) angle else 0f) {
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = ringColor.copy(alpha = 0.78f),
                    startAngle = 90f,
                    sweepAngle = 75f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Icon(
            imageVector = if (active) Icons.Default.Stop else Icons.Default.Mic,
            contentDescription = if (isCapturing) "Stop Listening" else if (isSpeaking) "Stop Speaking" else "Talk to Ameila",
            tint = ringColor,
            modifier = Modifier.size(34.dp)
        )
    }
}

@Composable
private fun MonoShortcutColumn(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AppTheme.colors
    Row(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.6).sp,
            color = colors.textPrimary
        )
        Text(
            text = "↘",
            fontSize = 13.sp,
            color = colors.textSecondary
        )
    }
}
