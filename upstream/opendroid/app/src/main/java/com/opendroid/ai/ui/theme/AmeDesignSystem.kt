package com.opendroid.ai.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Spacing scale used across Ame screens for calm visual rhythm. */
object AmeSpacing {
    val xxs = 4.dp
    val xs = 6.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val screenHorizontal = 20.dp
}

/** Corner radii hierarchy balancing soft Apple-inspired surfaces with crisp hierarchy. */
object AmeRadius {
    val sm = 12.dp
    val md = 18.dp
    val lg = 24.dp
    val xl = 30.dp
    val pill = 999.dp
}

/** Subtle depth tokens (flat neutral surfaces separated by restrained contrast and hairlines). */
object AmeElevation {
    val flat = 0.dp
    val card = 1.dp
    val floating = 6.dp
}

/** Motion durations and easing helpers that honor Android reduced-motion settings. */
object AmeMotion {
    const val FAST_MS = 160
    const val MEDIUM_MS = 260
    const val CALM_MS = 480

    fun <T> calmTween(
        reducedMotion: Boolean,
        durationMs: Int = MEDIUM_MS,
        easing: Easing = FastOutSlowInEasing
    ): TweenSpec<T> = tween(
        durationMillis = if (reducedMotion) 0 else durationMs,
        easing = easing
    )
}

/**
 * Reads Android's system `ANIMATOR_DURATION_SCALE` so motion-heavy animations collapse
 * gracefully when the user prefers reduced motion. Safe in Robolectric & previews.
 */
@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale <= 0f
        }.getOrDefault(false)
    }
}
