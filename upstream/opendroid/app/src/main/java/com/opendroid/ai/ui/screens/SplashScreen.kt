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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.opendroid.ai.R
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.ui.components.AmePresenceIndicator
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.rememberReducedMotionEnabled
import kotlinx.coroutines.delay

/** Minimal calm splash presenting Ame's signature presence without blocking startup unnecessarily. */
@Composable
fun SplashScreen(onNavigateNext: () -> Unit) {
    val colors = AppTheme.colors
    val reducedMotion = rememberReducedMotionEnabled()
    val alpha = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(reducedMotion) {
        if (!reducedMotion && alpha.value < 1f) {
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)
            )
        }
        onNavigateNext()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.alpha(alpha.value)
        ) {
            Box(contentAlignment = Alignment.Center) {
                AmePresenceIndicator(
                    state = AudioSessionState.STANDBY,
                    isMicActive = false,
                    micRmsLevel = 0f,
                    size = 128.dp
                )
                Image(
                    painter = painterResource(
                        id = if (colors.isDark) R.drawable.ic_ame_butterfly_dark else R.drawable.ic_ame_butterfly_light
                    ),
                    contentDescription = "AME butterfly brand mark",
                    modifier = Modifier.size(60.dp)
                )
            }
            Spacer(modifier = Modifier.height(AmeSpacing.lg))
            Text(
                text = "AME",
                style = MaterialTheme.typography.displayMedium,
                color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(AmeSpacing.xs))
            Text(
                text = "Ameila · Personal intelligence · Zarro first",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
            )
        }
    }
}
