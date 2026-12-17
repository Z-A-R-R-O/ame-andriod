package com.opendroid.ai.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicNone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.opendroid.ai.core.personality.AmePersonality
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.ui.theme.AmeMotion
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.rememberReducedMotionEnabled
import kotlinx.coroutines.flow.StateFlow

/**
 * Recomposition-isolated wrapper collecting [micRmsFlow] locally so parent screens (Home/Chat)
 * do not recompose on real-time audio amplitude ticks.
 */
@Composable
fun AmePresenceOrb(
    state: AudioSessionState,
    isMicActive: Boolean,
    micRmsFlow: StateFlow<Float>,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
    onClick: (() -> Unit)? = null
) {
    val micRms by micRmsFlow.collectAsState()
    AmePresenceIndicator(
        state = state,
        isMicActive = isMicActive,
        micRmsLevel = if (isMicActive) micRms else 0f,
        modifier = modifier,
        size = size,
        onClick = onClick
    )
}

/**
 * Signature calm presence orb connected directly to [AudioSessionState] and volatile live mic RMS.
 *
 * Animations run only while the UI lifecycle is at least STARTED, the state represents active
 * standby/processing/speech, and reduced-motion is disabled. Audio amplitude displacement is
 * driven exclusively by real captured audio (`micRmsLevel > 0f` while mic ownership is held).
 */
@Composable
fun AmePresenceIndicator(
    state: AudioSessionState,
    isMicActive: Boolean,
    micRmsLevel: Float,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
    onClick: (() -> Unit)? = null
) {
    val colors = AppTheme.colors
    val reducedMotion = rememberReducedMotionEnabled()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isUiVisible by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isUiVisible = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val coreColor by animateColorAsState(
        targetValue = when (state) {
            AudioSessionState.DISABLED -> colors.textSecondary.copy(alpha = 0.35f)
            AudioSessionState.STANDBY -> colors.accentPrimary.copy(alpha = 0.68f)
            AudioSessionState.WAKE_DETECTED -> colors.accentSuccess
            AudioSessionState.LISTENING -> colors.accentPrimary
            AudioSessionState.TRANSCRIBING -> colors.accentPurple
            AudioSessionState.THINKING -> colors.accentPurple.copy(alpha = 0.88f)
            AudioSessionState.SPEAKING -> colors.accentSuccess.copy(alpha = 0.9f)
            AudioSessionState.INTERRUPTED -> colors.accentOrange
            AudioSessionState.ERROR -> colors.accentRed
        },
        animationSpec = AmeMotion.calmTween(reducedMotion, durationMs = AmeMotion.CALM_MS),
        label = "presenceColor"
    )

    val shouldAnimate = isUiVisible && !reducedMotion && state in setOf(
        AudioSessionState.STANDBY,
        AudioSessionState.WAKE_DETECTED,
        AudioSessionState.LISTENING,
        AudioSessionState.TRANSCRIBING,
        AudioSessionState.THINKING,
        AudioSessionState.SPEAKING
    )

    val breathPhase = if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "presenceBreath")
        val cycleMs = when (state) {
            AudioSessionState.STANDBY -> 2800
            AudioSessionState.THINKING, AudioSessionState.TRANSCRIBING -> 1150
            AudioSessionState.SPEAKING -> 900
            else -> 1400
        }
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleMs, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "breathValue"
        )
        anim
    } else {
        0.25f
    }

    // Clamp real microphone RMS strictly to active mic sessions; zero otherwise (never fake audio).
    val realAudioDisplacement = if (isMicActive) micRmsLevel.coerceIn(0f, 1f) else 0f
    val smoothedRms by animateFloatAsState(
        targetValue = realAudioDisplacement,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 90),
        label = "rmsLevel"
    )

    val centerIcon = when (state) {
        AudioSessionState.DISABLED -> Icons.Default.MicNone
        AudioSessionState.STANDBY -> Icons.Default.MicNone
        AudioSessionState.WAKE_DETECTED -> Icons.Default.GraphicEq
        AudioSessionState.LISTENING -> if (isMicActive) Icons.Default.Stop else Icons.Default.Mic
        AudioSessionState.TRANSCRIBING -> Icons.Default.GraphicEq
        AudioSessionState.THINKING -> Icons.Default.Psychology
        AudioSessionState.SPEAKING -> Icons.Default.VolumeUp
        AudioSessionState.INTERRUPTED -> Icons.Default.Pause
        AudioSessionState.ERROR -> Icons.Default.WarningAmber
    }

    val stateLabel = AmePersonality.stateDisplayName(state)
    val surfaceBg = colors.surface
    val hairline = colors.borderColor

    val clickableModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = onClick
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .size(size)
            .then(clickableModifier)
            .semantics(mergeDescendants = true) {
                contentDescription = "Ameila voice presence: $stateLabel"
                stateDescription = stateLabel
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val radiusMax = this.size.minDimension / 2f
            val center = Offset(this.size.width / 2f, this.size.height / 2f)

            // Outer calm halo driven by real state pulse + actual microphone RMS displacement.
            val haloFraction = 0.68f + (breathPhase * 0.08f) + (smoothedRms * 0.22f)
            drawCircle(
                color = coreColor.copy(alpha = 0.08f + (smoothedRms * 0.14f)),
                radius = radiusMax * haloFraction.coerceAtMost(0.98f),
                center = center
            )

            // Secondary subtle hairline ring showing real audio contour when listening.
            val ringRadius = radiusMax * (0.58f + (breathPhase * 0.04f) + (smoothedRms * 0.16f))
            drawCircle(
                color = coreColor.copy(alpha = if (state == AudioSessionState.DISABLED) 0.22f else 0.42f),
                radius = ringRadius.coerceAtMost(0.92f * radiusMax),
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )

            // Crisp inner core disc.
            val coreRadius = radiusMax * (0.44f + (smoothedRms * 0.06f))
            drawCircle(
                color = surfaceBg,
                radius = coreRadius,
                center = center
            )
            drawCircle(
                color = coreColor.copy(alpha = if (state == AudioSessionState.DISABLED) 0.14f else 0.22f),
                radius = coreRadius,
                center = center
            )
            drawCircle(
                color = if (state == AudioSessionState.DISABLED) hairline else coreColor.copy(alpha = 0.7f),
                radius = coreRadius,
                center = center,
                style = Stroke(width = 1.25.dp.toPx())
            )
        }

        Icon(
            imageVector = centerIcon,
            contentDescription = null,
            tint = if (state == AudioSessionState.DISABLED) colors.textSecondary else coreColor,
            modifier = Modifier.size(size * 0.24f)
        )
    }
}
