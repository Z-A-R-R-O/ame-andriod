package com.opendroid.ai.ui.lovq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.aora.EdgeActivityLighting
import com.opendroid.ai.core.aora.EdgeSide
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.ui.components.AmeSwitchRow
import com.opendroid.ai.ui.theme.AppTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class StudioScene(val label: String, val headline: String, val subline: String) {
    HOME("Home", "14:46", "FRIDAY, 18 DECEMBER"),
    OTHER_APP("Other app", "Notes", "YOUR WORKSPACE"),
    LOCK_SCREEN("Lock screen", "14:46", "LOCKED · SIMULATED")
}

/**
 * Native MONO-08 Edge Studio embedded cleanly inside Settings.
 *
 * Strictly isolated simulation sandbox: buttons/gestures inside the dummy phone manipulate only
 * local preview state (never triggering live microphone capture or real agent actions), while
 * customization sliders/toggles persist the exact [AoraEdgeConfig] consumed by [AoraEdgeOverlayService].
 */
@Composable
fun EdgeStudioSection(
    config: AoraEdgeConfig,
    overlayPermitted: Boolean,
    lovqController: LovqSharedController?,
    assetStore: LovqAssetStore?,
    onConfigChange: (AoraEdgeConfig) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AppTheme.colors
    val context = LocalContext.current

    var expanded by remember { mutableStateOf(false) }
    var simScene by remember { mutableStateOf(StudioScene.HOME) }
    var simMode by remember { mutableStateOf(EdgeActivityLighting.IDLE) }
    var simPanelOpen by remember { mutableStateOf(false) }
    var simTasks by remember { mutableIntStateOf(0) }
    var simFeedback by remember { mutableStateOf("SIMULATION · IDLE") }

    // Transient auto-settle for simulated COMPLETE / ERROR states
    LaunchedEffect(simMode, simTasks) {
        if (simMode == EdgeActivityLighting.COMPLETE || simMode == EdgeActivityLighting.ERROR) {
            delay(1800L)
            simMode = if (simTasks > 0) EdgeActivityLighting.WORKING else EdgeActivityLighting.IDLE
            simFeedback = "SIMULATION · ${simMode.label}" + if (simTasks > 0) " · $simTasks TASKS" else ""
        }
    }

    fun applySim(next: EdgeActivityLighting, open: Boolean = next in setOf(EdgeActivityLighting.READY, EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING)) {
        simMode = next
        simPanelOpen = config.enabled && open
        simFeedback = "SIMULATION · ${next.label}" + if (simTasks > 0) " · $simTasks TASKS" else ""
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, colors.borderColor, RoundedCornerShape(12.dp))
            .background(colors.cardBackground, RoundedCornerShape(12.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "EDGE Studio · Universal Presence",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Preview & customize 3×44dp handle, panel & silver perimeter lighting",
                    fontSize = 11.sp,
                    color = colors.textSecondary
                )
            }
            Text(
                text = if (expanded) "▾" else "↗",
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                color = colors.textPrimary
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Permission Banner for Real System Overlay
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(AoraHardwareCapabilityAudit.buildOverlayPermissionIntent(context))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, colors.borderColor)
                ) {
                    Text(
                        text = if (overlayPermitted) {
                            "System Overlay Permission: Granted"
                        } else {
                            "Authorize System Overlay (Required for Global EDGE)"
                        },
                        fontSize = 12.sp,
                        color = colors.textPrimary
                    )
                }

                // Dummy Phone Live Preview (230 x 390 dp)
                val norm = config.normalized()
                val infinite = rememberInfiniteTransition(label = "edgeStudioRim")
                val breatheAlpha by infinite.animateFloat(
                    initialValue = 0.2f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(
                            durationMillis = when (simMode) {
                                EdgeActivityLighting.ERROR -> 260
                                EdgeActivityLighting.WORKING -> 1500
                                EdgeActivityLighting.THINKING -> 1000
                                else -> 700
                            }
                        ),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "rimAlpha"
                )
                val activeLightingAlpha = if (!norm.enabled || simMode == EdgeActivityLighting.IDLE || simMode == EdgeActivityLighting.READY) {
                    0f
                } else {
                    val mult = if (norm.reducedMotion) 0.7f else breatheAlpha
                    (mult * (norm.lightingPct / 100f)).coerceIn(0f, 1f)
                }

                Box(
                    modifier = Modifier
                        .size(width = 230.dp, height = 390.dp)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF444444), Color(0xFF111111), Color(0xFF080808))
                            )
                        )
                        .border(1.dp, Color(0xFF555555), RoundedCornerShape(28.dp))
                ) {
                    // Perimeter Illumination Simulation
                    if (activeLightingAlpha > 0.02f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(1.5.dp)
                                .border(
                                    width = 2.dp,
                                    color = Color(0xFFEEEEEE).copy(alpha = activeLightingAlpha),
                                    shape = RoundedCornerShape(26.dp)
                                )
                        )
                    }

                    // Simulated phone content
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("14:46", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFFCCCCCC))
                            Text("▮▮ ▰", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = Color(0xFFCCCCCC))
                        }
                        Spacer(modifier = Modifier.height(26.dp))
                        Text(
                            text = simScene.headline,
                            fontSize = 42.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-2).sp,
                            color = Color(0xFFEEEEEE)
                        )
                        Text(
                            text = simScene.subline,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.5.sp,
                            letterSpacing = 1.sp,
                            color = Color(0xFFAAAAAA)
                        )
                    }

                    // Simulated 3 x handleSizeDp Edge Handle (Right or Left)
                    if (norm.enabled) {
                        val handleAlign = if (norm.side == EdgeSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd
                        Box(
                            modifier = Modifier
                                .align(handleAlign)
                                .width(26.dp)
                                .height((norm.handleSizeDp + 16).dp)
                                .pointerInput(norm.side, simPanelOpen) {
                                    detectTapGestures(
                                        onTap = {
                                            if (simPanelOpen) {
                                                applySim(if (simTasks > 0) EdgeActivityLighting.WORKING else EdgeActivityLighting.IDLE, open = false)
                                            } else {
                                                applySim(EdgeActivityLighting.LISTENING, open = true)
                                            }
                                        },
                                        onLongPress = {
                                            applySim(EdgeActivityLighting.LISTENING, open = true)
                                        }
                                    )
                                }
                                .pointerInput(norm.side) {
                                    var totalDrag = 0f
                                    detectDragGestures(
                                        onDragStart = { totalDrag = 0f },
                                        onDrag = { _, dragAmount ->
                                            totalDrag += dragAmount.x
                                            val inward = if (norm.side == EdgeSide.RIGHT) -totalDrag else totalDrag
                                            if (inward > 18f) {
                                                applySim(if (simMode == EdgeActivityLighting.IDLE) EdgeActivityLighting.READY else simMode, open = true)
                                            }
                                        }
                                    )
                                },
                            contentAlignment = handleAlign
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(norm.handleSizeDp.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color.White.copy(alpha = (norm.visibilityPct / 100f).coerceIn(0.1f, 1f)))
                            )
                        }
                    }

                    // Simulated Compact Expanded Panel (shared LovqFaceCanvas ONLY when open)
                    if (norm.enabled && simPanelOpen) {
                        val cardAlign = if (norm.side == EdgeSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd
                        Column(
                            modifier = Modifier
                                .align(cardAlign)
                                .padding(horizontal = 10.dp)
                                .width(114.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xF5101010))
                                .border(1.dp, Color(0xFF555555), RoundedCornerShape(16.dp))
                                .padding(9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Ame.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEEEEEE))
                                Text(
                                    text = "×",
                                    fontSize = 15.sp,
                                    color = Color(0xFFEEEEEE),
                                    modifier = Modifier.clickable { simPanelOpen = false }
                                )
                            }
                            if (norm.liveMascot && lovqController != null && assetStore != null) {
                                Box(
                                    modifier = Modifier
                                        .size(82.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                ) {
                                    LovqFaceCanvas(
                                        controller = lovqController,
                                        assetStore = assetStore,
                                        interactive = false,
                                        monochromeStrength = 0.14f,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Text(
                                text = simMode.label,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.sp,
                                color = Color(0xFFAAAAAA)
                            )
                            Text("▂▅▃▇▅▂", fontSize = 11.sp, color = Color(0xFFDDDDDD))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Text(
                                    text = "◉",
                                    fontSize = 14.sp,
                                    color = Color(0xFFEEEEEE),
                                    modifier = Modifier.clickable { applySim(EdgeActivityLighting.LISTENING, open = true) }
                                )
                                Text(
                                    text = "□",
                                    fontSize = 14.sp,
                                    color = Color(0xFFEEEEEE),
                                    modifier = Modifier.clickable {
                                        applySim(if (simTasks > 0) EdgeActivityLighting.WORKING else EdgeActivityLighting.IDLE, open = false)
                                    }
                                )
                            }
                        }
                    }

                    // Bottom Pill Bar inside Dummy Phone
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                            .width(68.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFFAAAAAA))
                    )
                }

                Text(
                    text = simFeedback,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = colors.textSecondary,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )

                // Scene & Activity Selectors
                Text("Screen Scene (Simulated)", fontSize = 11.sp, color = colors.textSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StudioScene.entries.forEach { sc ->
                        FilterChip(
                            selected = simScene == sc,
                            onClick = { simScene = sc },
                            label = { Text(sc.label, fontSize = 11.sp) }
                        )
                    }
                }

                Text("Simulated Activity State", fontSize = 11.sp, color = colors.textSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        EdgeActivityLighting.IDLE,
                        EdgeActivityLighting.READY,
                        EdgeActivityLighting.LISTENING,
                        EdgeActivityLighting.THINKING,
                        EdgeActivityLighting.SPEAKING,
                        EdgeActivityLighting.WORKING,
                        EdgeActivityLighting.COMPLETE,
                        EdgeActivityLighting.ERROR
                    ).forEach { act ->
                        FilterChip(
                            selected = simMode == act,
                            onClick = { applySim(act) },
                            label = { Text(act.label, fontSize = 10.sp) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { applySim(EdgeActivityLighting.LISTENING, open = true) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Hey Ameila", fontSize = 10.sp, maxLines = 1) }
                    OutlinedButton(
                        onClick = {
                            simTasks += 1
                            applySim(EdgeActivityLighting.WORKING, open = simPanelOpen)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Add task", fontSize = 10.sp, maxLines = 1) }
                    OutlinedButton(
                        onClick = {
                            if (simTasks > 0) simTasks -= 1
                            applySim(EdgeActivityLighting.COMPLETE, open = simPanelOpen)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Finish task", fontSize = 10.sp, maxLines = 1) }
                }

                HorizontalDivider(color = colors.borderColor)

                // Persistent AoraEdgeConfig Controls (shared identically by System Overlay + Studio)
                AmeSwitchRow(
                    title = "Enable Universal EDGE",
                    subtitle = "Shows narrow 3dp side handle across apps when overlay permission is granted.",
                    checked = norm.enabled,
                    onCheckedChange = { onConfigChange(norm.copy(enabled = it)) }
                )

                Text("Handle Side", fontSize = 11.sp, color = colors.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EdgeSide.entries.forEach { s ->
                        FilterChip(
                            selected = norm.side == s,
                            onClick = { onConfigChange(norm.copy(side = s)) },
                            label = { Text(s.label, fontSize = 11.sp) }
                        )
                    }
                }

                SliderRow(
                    label = "Handle Size",
                    valueText = "${norm.handleSizeDp} dp",
                    value = norm.handleSizeDp.toFloat(),
                    range = 24f..100f,
                    onValueChange = { onConfigChange(norm.copy(handleSizeDp = it.roundToInt())) }
                )
                SliderRow(
                    label = "Handle Visibility",
                    valueText = "${norm.visibilityPct}%",
                    value = norm.visibilityPct.toFloat(),
                    range = 10f..100f,
                    onValueChange = { onConfigChange(norm.copy(visibilityPct = it.roundToInt())) }
                )
                SliderRow(
                    label = "Edge Lighting",
                    valueText = "${norm.lightingPct}%",
                    value = norm.lightingPct.toFloat(),
                    range = 10f..100f,
                    onValueChange = { onConfigChange(norm.copy(lightingPct = it.roundToInt())) }
                )

                AmeSwitchRow(
                    title = "Voice Perimeter Illumination",
                    subtitle = "Audio-reactive glow while listening or speaking.",
                    checked = norm.edgeVoiceLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeVoiceLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Background Job Pulse",
                    subtitle = "Slow low-frequency perimeter glow while agent tasks run.",
                    checked = norm.edgeBackgroundWorkingLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeBackgroundWorkingLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Live Mascot in Panel",
                    subtitle = "Mirrors shared SOUL MOTION frame only while panel is open.",
                    checked = norm.liveMascot,
                    onCheckedChange = { onConfigChange(norm.copy(liveMascot = it)) }
                )
                AmeSwitchRow(
                    title = "Reduced Motion / Battery Saver",
                    subtitle = "Disables animated perimeter redraws.",
                    checked = norm.reducedMotion,
                    onCheckedChange = { onConfigChange(norm.copy(reducedMotion = it)) }
                )

                OutlinedButton(
                    onClick = {
                        simTasks = 0
                        simMode = EdgeActivityLighting.IDLE
                        simPanelOpen = false
                        onResetDefaults()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, colors.borderColor)
                ) {
                    Text("Restore EDGE Defaults", fontSize = 12.sp, color = colors.textPrimary)
                }

                Text(
                    text = "Local simulation sandbox only · simulator buttons never trigger real microphone capture.",
                    fontSize = 10.sp,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val colors = AppTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, fontSize = 12.sp, color = colors.textPrimary)
            Text(valueText, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.textSecondary)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = colors.textPrimary,
                activeTrackColor = colors.textPrimary,
                inactiveTrackColor = colors.borderColor
            )
        )
    }
}
