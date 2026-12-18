package com.opendroid.ai.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.R
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.rememberReducedMotionEnabled

/**
 * MONO 08 Cinematic Butterfly Launch screen.
 * Preserves non-blocking fast navigation while displaying the pure monochrome butterfly
 * emblem fade-in (`scale 0.94 -> 1.0`, `alpha 0 -> 1`) honoring reduced motion.
 */
@Composable
fun SplashScreen(onNavigateNext: () -> Unit) {
    val colors = AppTheme.colors
    val reducedMotion = rememberReducedMotionEnabled()
    val alpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val scale = remember { Animatable(if (reducedMotion) 1f else 0.94f) }

    LaunchedEffect(reducedMotion) {
        if (!reducedMotion) {
            scale.animateTo(1f, animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing))
            alpha.animateTo(1f, animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing))
        }
        onNavigateNext()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (colors.isDark) Color(0xFF080808) else colors.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .alpha(alpha.value)
                .scale(scale.value)
        ) {
            Image(
                painter = painterResource(
                    id = if (colors.isDark) R.drawable.ic_ame_butterfly_dark else R.drawable.ic_ame_butterfly_light
                ),
                contentDescription = "AME butterfly brand mark",
                modifier = Modifier.size(100.dp)
            )
            Spacer(modifier = Modifier.height(AmeSpacing.md))
            Text(
                text = "AME · AMEILA",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 2.4.sp,
                color = colors.textSecondary
            )
        }
    }
}
