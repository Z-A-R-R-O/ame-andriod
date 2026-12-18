package com.opendroid.ai.ui.lovq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.systemGestureExclusion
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.opendroid.ai.core.aora.AoraEdgeConfig
import com.opendroid.ai.core.aora.AoraExperienceState
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.aora.EdgeActivityLighting
import com.opendroid.ai.core.aora.EdgeSide
import com.opendroid.ai.core.aora.LumenDisplayCorners
import com.opendroid.ai.core.aora.LumenRenderer
import com.opendroid.ai.core.aora.LumenSignalSmoother
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.ui.components.AmeSwitchRow
import com.opendroid.ai.ui.theme.AppTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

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
    modifier: Modifier = Modifier,
    onOpenLivePanel: () -> Unit = {},
    initialExpanded: Boolean = false
) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    val density = LocalDensity.current

    var expanded by remember(initialExpanded) { mutableStateOf(initialExpanded) }
    var positionEditMode by remember { mutableStateOf(false) }
    var simScene by remember { mutableStateOf(StudioScene.HOME) }
    var simMode by remember { mutableStateOf(EdgeActivityLighting.IDLE) }
    var simStartMs by remember { mutableLongStateOf(0L) }
    var simTickMs by remember { mutableLongStateOf(0L) }
    var simPanelOpen by remember { mutableStateOf(false) }
    var simTasks by remember { mutableIntStateOf(0) }
    var simFeedback by remember { mutableStateOf("SIMULATION · STANDBY (INVISIBLE)") }
    val latestNorm by rememberUpdatedState(config.normalized())
    val latestOnChange by rememberUpdatedState(onConfigChange)

    // Transient auto-settle strictly inside isolated sandbox preview
    LaunchedEffect(simMode, simTasks, simStartMs) {
        val settleMs = when (simMode) {
            EdgeActivityLighting.WAKE_VERIFIED -> LumenRenderer.WAKE_FLASH_DURATION_MS + 100L
            EdgeActivityLighting.COMPLETE -> LumenRenderer.COMPLETE_FLASH_DURATION_MS + 180L
            EdgeActivityLighting.ERROR -> LumenRenderer.ERROR_PULSE_DURATION_MS + 180L
            EdgeActivityLighting.INTERRUPTED -> LumenRenderer.INTERRUPTED_DECAY_DURATION_MS + 120L
            else -> null
        }
        if (settleMs != null) {
            delay(settleMs)
            simMode = when {
                simMode == EdgeActivityLighting.WAKE_VERIFIED -> EdgeActivityLighting.LISTENING
                simTasks > 0 -> EdgeActivityLighting.WORKING
                else -> EdgeActivityLighting.IDLE
            }
            simStartMs = android.os.SystemClock.uptimeMillis()
            simFeedback = "SIMULATION · ${simMode.label}" + if (simTasks > 0) " · $simTasks TASKS" else ""
        }
    }

    fun applySim(
        next: EdgeActivityLighting,
        open: Boolean = next in setOf(
            EdgeActivityLighting.READY,
            EdgeActivityLighting.WAKE_VERIFIED,
            EdgeActivityLighting.LISTENING,
            EdgeActivityLighting.SPEAKING,
            EdgeActivityLighting.APPROVAL_REQUIRED
        )
    ) {
        simMode = next
        simStartMs = android.os.SystemClock.uptimeMillis()
        simTickMs = simStartMs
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
            val norm = config.normalized()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Permission Banner + Quick Live Open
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
                if (norm.enabled) {
                    OutlinedButton(
                        onClick = onOpenLivePanel,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, colors.borderColor)
                    ) {
                        Text(
                            text = if (overlayPermitted) {
                                "Open Live Global EDGE Panel"
                            } else {
                                "Open Live In-App EDGE Panel"
                            },
                            fontSize = 12.sp,
                            color = colors.textPrimary
                        )
                    }
                }

                // Dummy Phone Live LUMEN Preview (230 x 390 dp, strictly isolated sandbox)
                val previewDrawer = remember { LumenRenderer.CanvasDrawer() }
                val previewSmoother = remember { LumenSignalSmoother() }
                val previewAnimActive = expanded && norm.isLightingAllowedFor(simMode) && !norm.reducedMotion
                LaunchedEffect(previewAnimActive, simMode, simStartMs) {
                    if (!previewAnimActive) {
                        previewSmoother.reset()
                        return@LaunchedEffect
                    }
                    while (true) {
                        withFrameMillis { now ->
                            simTickMs = now
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(width = 230.dp, height = 390.dp)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF282A30), Color(0xFF101114), Color(0xFF070709))
                            )
                        )
                        .border(0.75.dp, Color(0xFF33363E), RoundedCornerShape(28.dp))
                ) {
                    // Shared LUMEN Canvas inside sandbox phone preview
                    if (norm.isLightingAllowedFor(simMode)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val elapsedMs = if (simStartMs > 0L) (simTickMs - simStartMs).coerceAtLeast(0L) else 0L
                            val syntheticAmp = when (simMode) {
                                EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING ->
                                    (0.32f + 0.56f * abs(sin((elapsedMs / 1000f) * 3.4f))).coerceIn(0f, 1f)
                                else -> 0f
                            }
                            val smoothedAmp = previewSmoother.updateAudio(
                                rawAmplitude = syntheticAmp,
                                sensitivity = norm.audioSensitivity,
                                vadActive = simMode == EdgeActivityLighting.LISTENING
                            )
                            val frame = LumenRenderer.computeFrame(
                                activity = simMode,
                                elapsedMs = elapsedMs,
                                smoothedAudioAmp = smoothedAmp,
                                vadActive = simMode == EdgeActivityLighting.LISTENING,
                                config = norm,
                                reducedMotion = norm.reducedMotion,
                                smoother = previewSmoother
                            )
                            val r = 28.dp.toPx()
                            drawIntoCanvas { c ->
                                previewDrawer.draw(
                                    canvas = c.nativeCanvas,
                                    width = size.width,
                                    height = size.height,
                                    corners = LumenDisplayCorners(r, r, r, r),
                                    density = density.density,
                                    config = norm,
                                    frame = frame,
                                    scaleFactor = 0.85f
                                )
                            }
                        }
                    }

                    // Simulated punch-hole camera cutout dot + phone content
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("14:46", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFFCCCCCC))
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0xFF020203))
                                    .border(0.5.dp, Color(0xFF2B2D33), RoundedCornerShape(50))
                            )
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

                    // Simulated 3 x handleSizeDp Edge Handle (supports direct Position Edit drag)
                    if (norm.enabled) {
                        val previewH = 390f
                        val previewHandleLen = (norm.handleSizeDp * 0.72f).coerceIn(18f, 72f)
                        val handleTouchH = maxOf(34f, previewHandleLen + 12f)
                        val maxHandleTop = (previewH - handleTouchH - 12f).coerceAtLeast(16f)
                        val handleTopDp = ((previewH * (norm.verticalBiasPct / 100f)) - handleTouchH / 2f).coerceIn(16f, maxHandleTop)
                        val handleInsetPreviewDp = (norm.handleHorizontalInsetDp * 0.75f).coerceIn(0f, 18f)
                        val handleAlign = if (norm.side == EdgeSide.LEFT) Alignment.TopStart else Alignment.TopEnd
                        Box(
                            modifier = Modifier
                                .align(handleAlign)
                                .padding(
                                    top = handleTopDp.dp,
                                    start = if (norm.side == EdgeSide.LEFT) handleInsetPreviewDp.dp else 0.dp,
                                    end = if (norm.side == EdgeSide.RIGHT) handleInsetPreviewDp.dp else 0.dp
                                )
                                .width(26.dp)
                                .height(handleTouchH.dp)
                                .then(
                                    if (positionEditMode) {
                                        Modifier
                                            .border(1.dp, Color(0x88FFFFFF), RoundedCornerShape(8.dp))
                                            .pointerInput(norm.side, positionEditMode) {
                                                var accY = 0f
                                                var accX = 0f
                                                var baseY = 0
                                                var baseX = 0
                                                detectDragGestures(
                                                    onDragStart = {
                                                        accY = 0f
                                                        accX = 0f
                                                        baseY = latestNorm.verticalBiasPct
                                                        baseX = latestNorm.handleHorizontalInsetDp
                                                    },
                                                    onDrag = { _, drag ->
                                                        accY += drag.y
                                                        accX += drag.x
                                                        val dyDp = with(density) { accY.toDp().value }
                                                        val dxDp = with(density) { accX.toDp().value }
                                                        val inwardDx = if (latestNorm.side == EdgeSide.RIGHT) -dxDp else dxDp
                                                        val nextY = (baseY + (dyDp / previewH) * 100f).roundToInt().coerceIn(10, 85)
                                                        val nextX = (baseX + inwardDx / 0.75f).roundToInt().coerceIn(0, 24)
                                                        latestOnChange(latestNorm.copy(verticalBiasPct = nextY, handleHorizontalInsetDp = nextX))
                                                    }
                                                )
                                            }
                                    } else {
                                        Modifier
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
                                            }
                                    }
                                ),
                            contentAlignment = if (norm.side == EdgeSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(previewHandleLen.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color.White.copy(alpha = (norm.visibilityPct / 100f).coerceIn(0.1f, 1f)))
                            )
                        }
                    }

                    // Simulated Compact Expanded Panel (shared LovqFaceCanvas ONLY when open; supports 2D Position Edit drag)
                    if (norm.enabled && simPanelOpen) {
                        val previewH = 390f
                        val panelTopDp = ((previewH * (norm.verticalBiasPct / 100f)) - 86f + (norm.panelVerticalOffsetDp * 0.5f))
                            .coerceIn(18f, previewH - 185f)
                        val panelEdgePadDp = (norm.panelHorizontalOffsetDp * 0.55f).coerceIn(2f, 96f)
                        val cardAlign = if (norm.side == EdgeSide.LEFT) Alignment.TopStart else Alignment.TopEnd
                        Column(
                            modifier = Modifier
                                .align(cardAlign)
                                .padding(
                                    top = panelTopDp.dp,
                                    start = if (norm.side == EdgeSide.LEFT) panelEdgePadDp.dp else 0.dp,
                                    end = if (norm.side == EdgeSide.RIGHT) panelEdgePadDp.dp else 0.dp
                                )
                                .width(114.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xF5101010))
                                .border(
                                    width = if (positionEditMode) 1.5.dp else 1.dp,
                                    color = if (positionEditMode) Color.White else Color(0xFF555555),
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .then(
                                    if (positionEditMode) {
                                        Modifier.pointerInput(norm.side, positionEditMode) {
                                            var accX = 0f
                                            var accY = 0f
                                            var baseX = 0
                                            var baseY = 0
                                            detectDragGestures(
                                                onDragStart = {
                                                    accX = 0f
                                                    accY = 0f
                                                    baseX = latestNorm.panelHorizontalOffsetDp
                                                    baseY = latestNorm.panelVerticalOffsetDp
                                                },
                                                onDrag = { _, drag ->
                                                    accX += drag.x
                                                    accY += drag.y
                                                    val dxDp = with(density) { accX.toDp().value }
                                                    val dyDp = with(density) { accY.toDp().value }
                                                    val inwardDx = if (latestNorm.side == EdgeSide.RIGHT) -dxDp else dxDp
                                                    val nextX = (baseX + inwardDx / 0.55f).roundToInt().coerceIn(0, 140)
                                                    val nextY = (baseY + dyDp / 0.5f).roundToInt().coerceIn(-160, 160)
                                                    latestOnChange(latestNorm.copy(panelHorizontalOffsetDp = nextX, panelVerticalOffsetDp = nextY))
                                                }
                                            )
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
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
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(22.dp)
                                            .align(Alignment.BottomCenter)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(Color.Transparent, Color(0xF5101010))
                                                )
                                            )
                                    )
                                }
                            }
                            Text(
                                text = simMode.label,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.sp,
                                color = Color(0xFFAAAAAA)
                            )
                            EdgePanelWaveform(
                                activity = simMode,
                                amplitude = if (simMode == EdgeActivityLighting.LISTENING || simMode == EdgeActivityLighting.SPEAKING) 0.72f else 0.35f,
                                reducedMotion = norm.reducedMotion,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(20.dp)
                            )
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

                Text("Simulated LUMEN State (Sandbox Only)", fontSize = 11.sp, color = colors.textSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        EdgeActivityLighting.IDLE,
                        EdgeActivityLighting.WAKE_VERIFIED,
                        EdgeActivityLighting.LISTENING,
                        EdgeActivityLighting.TRANSCRIBING,
                        EdgeActivityLighting.THINKING,
                        EdgeActivityLighting.SPEAKING,
                        EdgeActivityLighting.WORKING,
                        EdgeActivityLighting.LEARNING,
                        EdgeActivityLighting.APPROVAL_REQUIRED,
                        EdgeActivityLighting.COMPLETE,
                        EdgeActivityLighting.ERROR,
                        EdgeActivityLighting.INTERRUPTED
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

                // Advanced Position Editing (Vertical + Horizontal + Panel Offset + Drag Preview)
                AmeSwitchRow(
                    title = "Position Edit Mode (Drag Preview)",
                    subtitle = "Drag the handle or open panel directly inside the phone preview above.",
                    checked = positionEditMode,
                    onCheckedChange = { enableEdit ->
                        positionEditMode = enableEdit
                        if (enableEdit) {
                            simPanelOpen = true
                            simFeedback = "DRAG HANDLE OR PANEL IN PREVIEW TO POSITION"
                        } else {
                            simFeedback = "SIMULATION · ${simMode.label}"
                        }
                    }
                )

                Text(
                    text = "EDGE ${norm.side.label} · Y ${norm.verticalBiasPct}% · Handle X ${norm.handleHorizontalInsetDp}dp · Panel X ${norm.panelHorizontalOffsetDp}dp · ΔY ${if (norm.panelVerticalOffsetDp >= 0) "+" else ""}${norm.panelVerticalOffsetDp}dp",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = colors.textSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Upper" to 22, "Center" to 45, "Lower" to 68).forEach { (lbl, pct) ->
                        FilterChip(
                            selected = abs(norm.verticalBiasPct - pct) <= 3,
                            onClick = { onConfigChange(norm.copy(verticalBiasPct = pct)) },
                            label = { Text(lbl, fontSize = 10.sp) }
                        )
                    }
                    OutlinedButton(
                        onClick = { onConfigChange(norm.withResetPosition()) },
                        border = BorderStroke(1.dp, colors.borderColor)
                    ) {
                        Text("Reset Pos", fontSize = 10.sp, color = colors.textPrimary)
                    }
                }

                SliderRow(
                    label = "Vertical Position",
                    valueText = "${norm.verticalBiasPct}%",
                    value = norm.verticalBiasPct.toFloat(),
                    range = 10f..85f,
                    onValueChange = { onConfigChange(norm.copy(verticalBiasPct = it.roundToInt())) }
                )
                SliderRow(
                    label = "Handle Horizontal Inset",
                    valueText = "${norm.handleHorizontalInsetDp} dp",
                    value = norm.handleHorizontalInsetDp.toFloat(),
                    range = 0f..24f,
                    onValueChange = { onConfigChange(norm.copy(handleHorizontalInsetDp = it.roundToInt())) }
                )
                SliderRow(
                    label = "Panel Horizontal Offset",
                    valueText = "${norm.panelHorizontalOffsetDp} dp",
                    value = norm.panelHorizontalOffsetDp.toFloat(),
                    range = 0f..140f,
                    onValueChange = { onConfigChange(norm.copy(panelHorizontalOffsetDp = it.roundToInt())) }
                )
                SliderRow(
                    label = "Panel Vertical Offset",
                    valueText = "${if (norm.panelVerticalOffsetDp >= 0) "+" else ""}${norm.panelVerticalOffsetDp} dp",
                    value = norm.panelVerticalOffsetDp.toFloat(),
                    range = -160f..160f,
                    onValueChange = { onConfigChange(norm.copy(panelVerticalOffsetDp = it.roundToInt())) }
                )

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
                AmeSwitchRow(
                    title = "Enable LUMEN Perimeter Lighting",
                    subtitle = "Ultra-thin inward glow active only on verified events (invisible at rest).",
                    checked = norm.edgeLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeLightingEnabled = it)) }
                )
                SliderRow(
                    label = "Light Intensity",
                    valueText = "${norm.lightingPct}%",
                    value = norm.lightingPct.toFloat(),
                    range = 10f..100f,
                    onValueChange = { onConfigChange(norm.copy(lightingPct = it.roundToInt())) }
                )
                SliderRow(
                    label = "Stroke Thickness",
                    valueText = "${"%.2f".format(java.util.Locale.US, norm.strokeThicknessDp)} dp",
                    value = norm.strokeThicknessDp,
                    range = 0.6f..2.4f,
                    onValueChange = { onConfigChange(norm.copy(strokeThicknessDp = it)) }
                )
                SliderRow(
                    label = "Glow Softness",
                    valueText = "${norm.glowSoftnessPct}%",
                    value = norm.glowSoftnessPct.toFloat(),
                    range = 10f..100f,
                    onValueChange = { onConfigChange(norm.copy(glowSoftnessPct = it.roundToInt())) }
                )
                SliderRow(
                    label = "Wake Flash Intensity",
                    valueText = "${norm.wakeFlashIntensityPct}%",
                    value = norm.wakeFlashIntensityPct.toFloat(),
                    range = 20f..100f,
                    onValueChange = { onConfigChange(norm.copy(wakeFlashIntensityPct = it.roundToInt())) }
                )
                SliderRow(
                    label = "Audio Sensitivity",
                    valueText = "${"%.2f".format(java.util.Locale.US, norm.audioSensitivity)}×",
                    value = norm.audioSensitivity,
                    range = 0.5f..2.5f,
                    onValueChange = { onConfigChange(norm.copy(audioSensitivity = it)) }
                )

                AmeSwitchRow(
                    title = "Wake Verified Flash",
                    subtitle = "Brief white edge flash only on verified wake phrase detection.",
                    checked = norm.edgeWakeFlashEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeWakeFlashEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Voice Perimeter Illumination",
                    subtitle = "Audio-reactive glow while listening, transcribing, or speaking.",
                    checked = norm.edgeVoiceLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeVoiceLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Thinking Perimeter Segment",
                    subtitle = "Slow traveling light around display corners while reasoning.",
                    checked = norm.edgeThinkingLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeThinkingLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Background Job Segment",
                    subtitle = "Subtle low-intensity light segment while background tasks run.",
                    checked = norm.edgeBackgroundWorkingLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeBackgroundWorkingLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Learning Breath (MENTOR)",
                    subtitle = "Gentle breathing aura during supervised MENTOR learning sessions.",
                    checked = norm.edgeLearningLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeLearningLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Approval Attention Pulse",
                    subtitle = "Soft pulse whenever an action awaits owner confirmation.",
                    checked = norm.edgeApprovalLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeApprovalLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Completion & Error Pulses",
                    subtitle = "Short confirmation flash on finish and dual gentle pulse on error.",
                    checked = norm.edgeCompletionLightingEnabled,
                    onCheckedChange = { onConfigChange(norm.copy(edgeCompletionLightingEnabled = it)) }
                )
                AmeSwitchRow(
                    title = "Live Mascot in Panel",
                    subtitle = "Mirrors shared SOUL MOTION frame only while panel is open.",
                    checked = norm.liveMascot,
                    onCheckedChange = { onConfigChange(norm.copy(liveMascot = it)) }
                )
                AmeSwitchRow(
                    title = "Reduced Motion / Battery Saver",
                    subtitle = "Disables traveling loops and lowers motion transitions.",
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

private val EDGE_WAVE_WEIGHTS = floatArrayOf(0.28f, 0.55f, 0.85f, 0.42f, 0.72f, 1f, 0.48f, 0.78f, 0.92f, 0.52f)

/**
 * 10-bar MONO 08 waveform shared by the live In-App Edge Panel and Settings -> Edge Studio.
 * Zero continuous animation loops when idle, hidden, or in reduced-motion mode.
 */
@Composable
fun EdgePanelWaveform(
    activity: EdgeActivityLighting,
    amplitude: Float,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val animateBars = !reducedMotion && (
        activity == EdgeActivityLighting.LISTENING ||
            activity == EdgeActivityLighting.SPEAKING ||
            activity == EdgeActivityLighting.THINKING ||
            activity == EdgeActivityLighting.WORKING
        )
    val phase = if (animateBars) {
        val infinite = rememberInfiniteTransition(label = "edgeWave")
        val p by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (Math.PI * 2.0).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200),
                repeatMode = RepeatMode.Restart
            ),
            label = "edgeWavePhase"
        )
        p
    } else {
        0f
    }
    val amp = if (reducedMotion) {
        0.3f
    } else {
        when (activity) {
            EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING -> maxOf(0.24f, amplitude)
            EdgeActivityLighting.THINKING, EdgeActivityLighting.WORKING -> 0.36f
            else -> 0.14f
        }
    }
    Canvas(modifier = modifier) {
        val count = EDGE_WAVE_WEIGHTS.size
        val barW = 2.dp.toPx()
        val gap = 3.5.dp.toPx()
        val totalW = count * barW + (count - 1) * gap
        val startX = (size.width - totalW) / 2f
        val midY = size.height / 2f
        val maxHalfH = size.height * 0.42f
        for (i in 0 until count) {
            val mod = if (animateBars) 0.65f + 0.35f * abs(sin(phase * 2f + i * 0.68f)) else 1f
            val halfH = (EDGE_WAVE_WEIGHTS[i] * amp * mod * maxHalfH).coerceAtLeast(1.5.dp.toPx())
            val x = startX + i * (barW + gap)
            drawRoundRect(
                color = Color(0xFFDDDDDD),
                topLeft = Offset(x, midY - halfH),
                size = Size(barW, halfH * 2f),
                cornerRadius = CornerRadius(barW, barW)
            )
        }
    }
}

/**
 * Workable in-app Universal EDGE v08 overlay mirroring [AoraEdgeOverlayService] 1:1 when global
 * `SYSTEM_ALERT_WINDOW` is not yet granted. Yields completely when system overlay is active.
 */
@Composable
fun InAppEdgeOverlay(
    experience: AoraExperienceState,
    lovqController: LovqSharedController,
    assetStore: LovqAssetStore,
    onHandleTap: () -> Unit,
    onSwipeInward: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldRelease: () -> Unit,
    onHoldCancel: () -> Unit,
    onMinimize: () -> Unit,
    onMicClick: () -> Unit,
    onStopClick: () -> Unit,
    onOpenHome: () -> Unit = {}
) {
    val norm = experience.edgeConfig.normalized()
    if (!norm.enabled || experience.overlayPermitted) return

    val activity = experience.activity
    val quietSuppress = experience.dndQuietActive ||
        experience.powerSaveActive ||
        (experience.aora.tempSuspended && experience.aora.suspendReason == "battery_saver_active")
    val isBackgroundOnly = activity == EdgeActivityLighting.WORKING ||
        activity == EdgeActivityLighting.LEARNING
    val lightingOn = activity.animatesPerimeter &&
        norm.isLightingAllowedFor(activity) &&
        (!isBackgroundOnly || !quietSuppress)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(50f)
    ) {
        val containerH = maxHeight
        if (lightingOn) {
            val context = LocalContext.current
            val view = LocalView.current
            val density = LocalDensity.current
            val inAppDrawer = remember { LumenRenderer.CanvasDrawer() }
            val inAppSmoother = remember { LumenSignalSmoother() }
            var animStartMs by remember { mutableLongStateOf(0L) }
            var animTickMs by remember { mutableLongStateOf(0L) }
            LaunchedEffect(activity, experience.transitionNonce, norm.reducedMotion) {
                animStartMs = android.os.SystemClock.uptimeMillis()
                animTickMs = animStartMs
                if (!norm.reducedMotion) {
                    while (true) {
                        withFrameMillis { now -> animTickMs = now }
                    }
                }
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val elapsedMs = if (norm.reducedMotion) 0L else (animTickMs - animStartMs).coerceAtLeast(0L)
                val smoothedAmp = inAppSmoother.updateAudio(
                    rawAmplitude = experience.audioAmplitude,
                    sensitivity = norm.audioSensitivity,
                    vadActive = experience.vadSpeechActive
                )
                val frame = LumenRenderer.computeFrame(
                    activity = activity,
                    elapsedMs = elapsedMs,
                    smoothedAudioAmp = smoothedAmp,
                    vadActive = experience.vadSpeechActive,
                    config = norm,
                    reducedMotion = norm.reducedMotion,
                    smoother = inAppSmoother
                )
                if (!frame.isInvisible) {
                    val corners = LumenDisplayCorners.resolveFromWindow(
                        context = context,
                        windowInsets = view.rootWindowInsets,
                        widthPx = size.width,
                        heightPx = size.height,
                        density = density.density
                    )
                    drawIntoCanvas { c ->
                        inAppDrawer.draw(
                            canvas = c.nativeCanvas,
                            width = size.width,
                            height = size.height,
                            corners = corners,
                            density = density.density,
                            config = norm,
                            frame = frame
                        )
                    }
                }
            }
        }

        val edgeAlign = if (norm.side == EdgeSide.LEFT) Alignment.TopStart else Alignment.TopEnd
        val handleAlpha = when (activity) {
            EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING -> 0.92f
            EdgeActivityLighting.ECHO -> maxOf(0.68f, (norm.visibilityPct / 100f))
            else -> (norm.visibilityPct / 100f).coerceIn(0.10f, 1f)
        }
        val handleTouchH = maxOf(56, norm.handleSizeDp + 16).dp
        val maxHandleTop = (containerH - handleTouchH - 24.dp).coerceAtLeast(48.dp)
        val handleTop = ((containerH * (norm.verticalBiasPct / 100f)) - handleTouchH / 2f).coerceIn(24.dp, maxHandleTop)
        val maxPanelTop = (containerH - 260.dp).coerceAtLeast(48.dp)
        val panelTop = ((containerH * (norm.verticalBiasPct / 100f)) - 105.dp + norm.panelVerticalOffsetDp.dp)
            .coerceIn(36.dp, maxPanelTop)

        // Expandable 132 dp MONO 08 smoked-black Edge Panel
        AnimatedVisibility(
            visible = experience.panelOpen,
            enter = if (norm.reducedMotion) {
                fadeIn(tween(0))
            } else {
                fadeIn(tween(280, easing = FastOutSlowInEasing)) + slideInHorizontally(
                    initialOffsetX = { if (norm.side == EdgeSide.LEFT) -it else it },
                    animationSpec = tween(280, easing = FastOutSlowInEasing)
                )
            },
            exit = if (norm.reducedMotion) {
                fadeOut(tween(0))
            } else {
                fadeOut(tween(220)) + slideOutHorizontally(
                    targetOffsetX = { if (norm.side == EdgeSide.LEFT) -it else it },
                    animationSpec = tween(220)
                )
            },
            modifier = Modifier
                .align(edgeAlign)
                .padding(
                    top = panelTop,
                    start = if (norm.side == EdgeSide.LEFT) norm.panelHorizontalOffsetDp.dp else 0.dp,
                    end = if (norm.side == EdgeSide.RIGHT) norm.panelHorizontalOffsetDp.dp else 0.dp
                )
        ) {
            Column(
                modifier = Modifier
                    .width(132.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xF5101012))
                    .border(1.dp, Color(0xFF444444), RoundedCornerShape(18.dp))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Ame.",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFEEEEEE),
                        modifier = Modifier.clickable { onOpenHome() }
                    )
                    Text(
                        text = "×",
                        fontSize = 18.sp,
                        color = Color(0xFFEEEEEE),
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .clickable { onMinimize() }
                    )
                }
                if (norm.liveMascot) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp)
                            .clip(RoundedCornerShape(10.dp))
                    ) {
                        LovqFaceCanvas(
                            controller = lovqController,
                            assetStore = assetStore,
                            interactive = false,
                            monochromeStrength = 0.14f,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(24.dp)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color(0xF5101012))
                                    )
                                )
                        )
                    }
                }
                Text(
                    text = experience.activeLearningLabel.ifBlank { activity.label },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    letterSpacing = 0.8.sp,
                    color = Color(0xFFBDBDBD)
                )
                val edgeSubtext = experience.activeLearningDetail.takeIf { it.isNotBlank() }?.take(34)
                    ?: if (experience.tasks.isNotEmpty()) {
                        if (experience.tasks.size == 1) "1 ACTIVE TASK" else "${experience.tasks.size} ACTIVE TASKS"
                    } else null
                if (edgeSubtext != null) {
                    Text(
                        text = edgeSubtext,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.5.sp,
                        color = Color(0xFF909090)
                    )
                }
                EdgePanelWaveform(
                    activity = activity,
                    amplitude = experience.audioAmplitude,
                    reducedMotion = norm.reducedMotion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 44.dp, height = 38.dp)
                            .clickable { onMicClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("◉", fontSize = 16.sp, color = Color(0xFFEEEEEE))
                    }
                    Box(
                        modifier = Modifier
                            .size(width = 44.dp, height = 38.dp)
                            .clickable { onStopClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("□", fontSize = 15.sp, color = Color(0xFFEEEEEE))
                    }
                }
            }
        }

        // Narrow 3 x handleSizeDp touchable side handle (tap, swipe inward, 350ms hold)
        var holdTriggered by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .align(edgeAlign)
                .padding(
                    top = handleTop,
                    start = if (norm.side == EdgeSide.LEFT) norm.handleHorizontalInsetDp.dp else 0.dp,
                    end = if (norm.side == EdgeSide.RIGHT) norm.handleHorizontalInsetDp.dp else 0.dp
                )
                .width(28.dp)
                .height(handleTouchH)
                .systemGestureExclusion()
                .pointerInput(norm.side, experience.panelOpen) {
                    detectTapGestures(
                        onTap = { onHandleTap() },
                        onLongPress = {
                            holdTriggered = true
                            onHoldStart()
                        },
                        onPress = {
                            holdTriggered = false
                            val released = tryAwaitRelease()
                            if (holdTriggered) {
                                holdTriggered = false
                                if (released) onHoldRelease() else onHoldCancel()
                            }
                        }
                    )
                }
                .pointerInput(norm.side) {
                    var totalDx = 0f
                    var swiped = false
                    detectDragGestures(
                        onDragStart = {
                            totalDx = 0f
                            swiped = false
                        },
                        onDrag = { _, dragAmount ->
                            totalDx += dragAmount.x
                            val inward = if (norm.side == EdgeSide.RIGHT) -totalDx else totalDx
                            if (!swiped && inward > 14f) {
                                swiped = true
                                onSwipeInward()
                            }
                        }
                    )
                },
            contentAlignment = if (norm.side == EdgeSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(norm.handleSizeDp.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFFE0E0E0).copy(alpha = handleAlpha))
            )
        }
    }
}
