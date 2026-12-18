package com.opendroid.ai.core.aora

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.Build
import android.view.RoundedCorner
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.graphics.withClip
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Exact rounded-corner radii of the active display surface in pixels.
 * Populated from Android API 31+ [WindowInsets.getRoundedCorner] when available.
 */
data class LumenDisplayCorners(
    val topLeftPx: Float,
    val topRightPx: Float,
    val bottomRightPx: Float,
    val bottomLeftPx: Float
) {
    fun toRadiiArray(insetPx: Float = 0f): FloatArray {
        val tl = (topLeftPx - insetPx).coerceAtLeast(2f)
        val tr = (topRightPx - insetPx).coerceAtLeast(2f)
        val br = (bottomRightPx - insetPx).coerceAtLeast(2f)
        val bl = (bottomLeftPx - insetPx).coerceAtLeast(2f)
        return floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
    }

    companion object {
        fun fallbackForSize(widthPx: Float, heightPx: Float, density: Float): LumenDisplayCorners {
            val minSide = minOf(widthPx, heightPx).coerceAtLeast(1f)
            // Modern flagship OLED proportional corner curvature (~8.5% of shorter dimension, bounded reasonably)
            val r = (minSide * 0.095f).coerceIn(20f * density, 54f * density)
            return LumenDisplayCorners(r, r, r, r)
        }

        fun resolveFromWindow(
            context: Context,
            windowInsets: WindowInsets?,
            widthPx: Float,
            heightPx: Float,
            density: Float
        ): LumenDisplayCorners {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val insets = windowInsets ?: runCatching {
                    val wm = context.getSystemService(WindowManager::class.java)
                    wm?.currentWindowMetrics?.windowInsets
                }.getOrNull()
                if (insets != null) {
                    val tl = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
                    val tr = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius?.toFloat()
                    val br = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius?.toFloat()
                    val bl = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius?.toFloat()
                    val hasAny = listOfNotNull(tl, tr, br, bl).any { it > 0f }
                    if (hasAny) {
                        val def = fallbackForSize(widthPx, heightPx, density).topLeftPx
                        return LumenDisplayCorners(
                            topLeftPx = tl?.takeIf { it > 0f } ?: def,
                            topRightPx = tr?.takeIf { it > 0f } ?: def,
                            bottomRightPx = br?.takeIf { it > 0f } ?: def,
                            bottomLeftPx = bl?.takeIf { it > 0f } ?: def
                        )
                    }
                }
            }
            return fallbackForSize(widthPx, heightPx, density)
        }
    }
}

/**
 * Pure per-frame reactive intensity & traveling-segment state computed by [LumenRenderer].
 */
data class LumenFrameOutput(
    val activity: EdgeActivityLighting,
    val coreAlpha: Float,
    val glowAlpha: Float,
    val travelHeadFraction: Float? = null,
    val travelSpanFraction: Float = 0f,
    val travelAlpha: Float = 0f,
    val wakeSweepProgress: Float? = null,
    val needsContinuousFrames: Boolean = false
) {
    val isInvisible: Boolean
        get() = coreAlpha <= 0.004f && glowAlpha <= 0.004f && travelAlpha <= 0.004f
}

/**
 * Stateful audio & opacity smoother so real mic/playback bursts rise smoothly and decay naturally
 * without jagged jitter or harsh strobing.
 */
class LumenSignalSmoother {
    private var smoothedAudio = 0f
    private var smoothedOverall = 0f

    fun updateAudio(rawAmplitude: Float, sensitivity: Float, vadActive: Boolean): Float {
        val scaled = (rawAmplitude * sensitivity).coerceIn(0f, 1f)
        val curved = scaled.pow(0.72f)
        val boosted = if (vadActive) maxOf(curved, 0.28f) else curved
        val coeff = if (boosted > smoothedAudio) 0.36f else 0.14f
        smoothedAudio += (boosted - smoothedAudio) * coeff
        return smoothedAudio.coerceIn(0f, 1f)
    }

    fun smoothMaster(target: Float, instantRise: Boolean = false): Float {
        val coeff = if (instantRise && target > smoothedOverall) 0.65f else if (target > smoothedOverall) 0.28f else 0.16f
        smoothedOverall += (target.coerceIn(0f, 1f) - smoothedOverall) * coeff
        if (smoothedOverall < 0.003f && target <= 0.003f) smoothedOverall = 0f
        return smoothedOverall.coerceIn(0f, 1f)
    }

    fun reset() {
        smoothedAudio = 0f
        smoothedOverall = 0f
    }
}

/**
 * Shared LOVQ OPERATION LUMEN renderer consumed by system [AoraEdgeOverlayService], in-app
 * fallback overlay, and Settings -> Edge Studio preview.
 *
 * Design guarantees:
 * - Zero double outlines or thick static gray borders.
 * - Single ultra-thin luminous perimeter core + smooth inward diffused glow clipped cleanly to display corners.
 * - Fully invisible (zero continuous GPU frames) during standby/idle/ready/echo.
 */
object LumenRenderer {

    const val WAKE_FLASH_DURATION_MS = 650L
    const val COMPLETE_FLASH_DURATION_MS = 780L
    const val ERROR_PULSE_DURATION_MS = 920L
    const val INTERRUPTED_DECAY_DURATION_MS = 280L

    fun computeFrame(
        activity: EdgeActivityLighting,
        elapsedMs: Long,
        smoothedAudioAmp: Float,
        vadActive: Boolean,
        config: AoraEdgeConfig,
        reducedMotion: Boolean,
        smoother: LumenSignalSmoother? = null
    ): LumenFrameOutput {
        val norm = config.normalized()
        if (!norm.isLightingAllowedFor(activity)) {
            smoother?.smoothMaster(0f)
            return LumenFrameOutput(activity = activity, coreAlpha = 0f, glowAlpha = 0f, needsContinuousFrames = false)
        }

        val masterScale = (norm.lightingPct / 100f).coerceIn(0.10f, 1.0f)
        val wakeScale = (norm.wakeFlashIntensityPct / 100f).coerceIn(0.20f, 1.0f)
        val sec = (elapsedMs.coerceAtLeast(0L)) / 1000f

        if (reducedMotion) {
            val staticLevel = when (activity) {
                EdgeActivityLighting.IDLE,
                EdgeActivityLighting.READY,
                EdgeActivityLighting.ECHO -> 0f
                EdgeActivityLighting.WAKE_VERIFIED ->
                    if (elapsedMs > WAKE_FLASH_DURATION_MS) 0f else 0.72f * wakeScale
                EdgeActivityLighting.COMPLETE ->
                    if (elapsedMs > COMPLETE_FLASH_DURATION_MS) 0f else 0.55f * masterScale
                EdgeActivityLighting.ERROR ->
                    if (elapsedMs > ERROR_PULSE_DURATION_MS) 0f else 0.55f * masterScale
                EdgeActivityLighting.INTERRUPTED -> 0f
                EdgeActivityLighting.LISTENING,
                EdgeActivityLighting.SPEAKING -> (0.28f + 0.42f * smoothedAudioAmp) * masterScale
                EdgeActivityLighting.APPROVAL_REQUIRED -> 0.50f * masterScale
                EdgeActivityLighting.LEARNING -> 0.34f * masterScale
                EdgeActivityLighting.THINKING -> 0.36f * masterScale
                EdgeActivityLighting.TRANSCRIBING -> 0.28f * masterScale
                EdgeActivityLighting.WORKING -> 0.24f * masterScale
            }
            val finalCore = smoother?.smoothMaster(staticLevel) ?: staticLevel
            return LumenFrameOutput(
                activity = activity,
                coreAlpha = finalCore.coerceIn(0f, 1f),
                glowAlpha = (finalCore * 0.85f).coerceIn(0f, 1f),
                needsContinuousFrames = false
            )
        }

        return when (activity) {
            EdgeActivityLighting.IDLE,
            EdgeActivityLighting.READY,
            EdgeActivityLighting.ECHO -> {
                smoother?.reset()
                LumenFrameOutput(activity = activity, coreAlpha = 0f, glowAlpha = 0f, needsContinuousFrames = false)
            }

            EdgeActivityLighting.WAKE_VERIFIED -> {
                if (elapsedMs >= WAKE_FLASH_DURATION_MS) {
                    smoother?.smoothMaster(0f)
                    LumenFrameOutput(activity, 0f, 0f, needsContinuousFrames = false)
                } else {
                    val p = (elapsedMs.toFloat() / WAKE_FLASH_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    // 0..75ms crisp ease-out attack, then silky exponential decay
                    val env = if (p < 0.12f) {
                        (p / 0.12f).pow(0.6f)
                    } else {
                        exp(-3.4f * ((p - 0.12f) / 0.88f))
                    }
                    val peak = (env * wakeScale).coerceIn(0f, 1f)
                    val smoothed = smoother?.smoothMaster(peak, instantRise = true) ?: peak
                    LumenFrameOutput(
                        activity = activity,
                        coreAlpha = smoothed,
                        glowAlpha = (smoothed * 1.05f).coerceIn(0f, 1f),
                        wakeSweepProgress = p,
                        needsContinuousFrames = true
                    )
                }
            }

            EdgeActivityLighting.LISTENING -> {
                val baseBreath = 0.22f + 0.08f * (0.5f + 0.5f * sin(sec * 2.8f))
                val reactive = if (vadActive) 0.26f + 0.72f * smoothedAudioAmp else 0.14f + 0.68f * smoothedAudioAmp
                val raw = maxOf(baseBreath, reactive) * masterScale
                val core = smoother?.smoothMaster(raw) ?: raw
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core.coerceIn(0f, 0.96f),
                    glowAlpha = (core * 0.95f).coerceIn(0f, 0.95f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.TRANSCRIBING -> {
                val calm = (0.24f + 0.10f * (0.5f + 0.5f * sin(sec * 3.1f))) * masterScale
                val core = smoother?.smoothMaster(calm) ?: calm
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core.coerceIn(0f, 0.60f),
                    glowAlpha = (core * 0.75f).coerceIn(0f, 0.55f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.THINKING -> {
                val baseHalo = 0.10f * masterScale
                val core = smoother?.smoothMaster(baseHalo) ?: baseHalo
                val head = (sec * 0.34f) % 1.0f
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core,
                    glowAlpha = core * 0.7f,
                    travelHeadFraction = head,
                    travelSpanFraction = 0.26f,
                    travelAlpha = (0.86f * masterScale).coerceIn(0.18f, 0.95f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.SPEAKING -> {
                val floor = 0.20f + 0.06f * (0.5f + 0.5f * sin(sec * 3.6f))
                val ampDriven = (0.18f + 0.80f * smoothedAudioAmp) * masterScale
                val core = smoother?.smoothMaster(maxOf(floor * masterScale, ampDriven)) ?: ampDriven
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core.coerceIn(0f, 0.98f),
                    glowAlpha = (core * 1.05f).coerceIn(0f, 1.0f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.WORKING -> {
                val baseHalo = 0.08f * masterScale
                val core = smoother?.smoothMaster(baseHalo) ?: baseHalo
                val head = (sec * 0.18f) % 1.0f
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core,
                    glowAlpha = core * 0.6f,
                    travelHeadFraction = head,
                    travelSpanFraction = 0.16f,
                    travelAlpha = (0.54f * masterScale).coerceIn(0.12f, 0.65f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.LEARNING -> {
                // Distinct slow meditative breathing aura (3.2 s cycle)
                val breath = 0.5f - 0.5f * kotlin.math.cos(sec * (2.0 * PI / 3.2).toFloat())
                val raw = (0.14f + 0.36f * breath) * masterScale
                val core = smoother?.smoothMaster(raw) ?: raw
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core.coerceIn(0f, 0.62f),
                    glowAlpha = (core * 0.90f).coerceIn(0f, 0.62f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.APPROVAL_REQUIRED -> {
                // Soft attention swell (no harsh strobe)
                val pulse = 0.5f - 0.5f * kotlin.math.cos(sec * (2.0 * PI / 1.5).toFloat())
                val raw = (0.28f + 0.44f * pulse) * masterScale
                val core = smoother?.smoothMaster(raw) ?: raw
                LumenFrameOutput(
                    activity = activity,
                    coreAlpha = core.coerceIn(0f, 0.82f),
                    glowAlpha = (core * 0.95f).coerceIn(0f, 0.82f),
                    needsContinuousFrames = true
                )
            }

            EdgeActivityLighting.COMPLETE -> {
                if (elapsedMs >= COMPLETE_FLASH_DURATION_MS) {
                    smoother?.smoothMaster(0f)
                    LumenFrameOutput(activity, 0f, 0f, needsContinuousFrames = false)
                } else {
                    val p = (elapsedMs.toFloat() / COMPLETE_FLASH_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    val env = if (p < 0.16f) (p / 0.16f) else exp(-3.6f * ((p - 0.16f) / 0.84f))
                    val raw = env * (0.85f * masterScale).coerceAtLeast(0.55f)
                    val core = smoother?.smoothMaster(raw, instantRise = true) ?: raw
                    LumenFrameOutput(
                        activity = activity,
                        coreAlpha = core,
                        glowAlpha = core,
                        needsContinuousFrames = true
                    )
                }
            }

            EdgeActivityLighting.ERROR -> {
                if (elapsedMs >= ERROR_PULSE_DURATION_MS) {
                    smoother?.smoothMaster(0f)
                    LumenFrameOutput(activity, 0f, 0f, needsContinuousFrames = false)
                } else {
                    val p = (elapsedMs.toFloat() / ERROR_PULSE_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    // Two calm restrained pulses at ~0..0.42 and ~0.48..0.95
                    val env = when {
                        p < 0.42f -> sin((p / 0.42f) * PI.toFloat()).coerceAtLeast(0f)
                        p < 0.48f -> 0.04f
                        else -> sin(((p - 0.48f) / 0.52f) * PI.toFloat()).coerceAtLeast(0f) * 0.78f
                    }
                    val raw = env * 0.76f * masterScale
                    val core = smoother?.smoothMaster(raw, instantRise = true) ?: raw
                    LumenFrameOutput(
                        activity = activity,
                        coreAlpha = core,
                        glowAlpha = core * 0.9f,
                        needsContinuousFrames = true
                    )
                }
            }

            EdgeActivityLighting.INTERRUPTED -> {
                if (elapsedMs >= INTERRUPTED_DECAY_DURATION_MS) {
                    smoother?.reset()
                    LumenFrameOutput(activity, 0f, 0f, needsContinuousFrames = false)
                } else {
                    val p = (elapsedMs.toFloat() / INTERRUPTED_DECAY_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    val raw = (1f - p).pow(2) * 0.45f * masterScale
                    val core = smoother?.smoothMaster(raw) ?: raw
                    LumenFrameOutput(
                        activity = activity,
                        coreAlpha = core,
                        glowAlpha = core * 0.7f,
                        needsContinuousFrames = true
                    )
                }
            }
        }
    }

    /**
     * Reusable Android Canvas painter preserving identical visual design between system overlay,
     * in-app overlay, and Edge Studio preview.
     */
    class CanvasDrawer {
        private val outerClipPath = Path()
        private val corePath = Path()
        private val segmentPath = Path()
        private val rectTmp = RectF()
        private val pathMeasure = PathMeasure()

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val travelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private var cachedGlowRadius = -1f

        fun draw(
            canvas: Canvas,
            width: Float,
            height: Float,
            corners: LumenDisplayCorners,
            density: Float,
            config: AoraEdgeConfig,
            frame: LumenFrameOutput,
            scaleFactor: Float = 1f
        ) {
            if (width <= 4f || height <= 4f || frame.isInvisible) return

            val norm = config.normalized()
            val strokePx = (norm.strokeThicknessDp * density * scaleFactor).coerceIn(0.8f, 6f)
            val softness = (norm.glowSoftnessPct / 100f).coerceIn(0.1f, 1f)
            val glowDepthPx = ((4f + 12f * softness) * density * scaleFactor).coerceIn(3f, 36f)

            outerClipPath.reset()
            rectTmp.set(0f, 0f, width, height)
            outerClipPath.addRoundRect(rectTmp, corners.toRadiiArray(0f), Path.Direction.CW)

            val coreInset = strokePx * 0.55f
            corePath.reset()
            rectTmp.set(coreInset, coreInset, width - coreInset, height - coreInset)
            corePath.addRoundRect(rectTmp, corners.toRadiiArray(coreInset), Path.Direction.CW)

            // Strictly clip to the physical display glass contour so glow diffuses ONLY inward.
            canvas.withClip(outerClipPath) {
                // 1. Subtle inward diffused bloom (no second solid edge or hard gray ring)
                val glowAlphaByte = (frame.glowAlpha * 0.34f * 255f).toInt().coerceIn(0, 115)
                if (glowAlphaByte > 1) {
                    if (abs(cachedGlowRadius - glowDepthPx) > 0.75f) {
                        cachedGlowRadius = glowDepthPx
                        glowPaint.maskFilter = BlurMaskFilter(glowDepthPx, BlurMaskFilter.Blur.NORMAL)
                    }
                    glowPaint.strokeWidth = glowDepthPx * 0.85f
                    glowPaint.color = Color.argb(glowAlphaByte, 248, 250, 255)
                    canvas.drawPath(outerClipPath, glowPaint)
                }

                // 2. Single ultra-thin luminous perimeter hairline
                val coreAlphaByte = (frame.coreAlpha * 245f).toInt().coerceIn(0, 250)
                if (coreAlphaByte > 1) {
                    corePaint.strokeWidth = strokePx
                    corePaint.color = Color.argb(coreAlphaByte, 244, 246, 252)
                    canvas.drawPath(corePath, corePaint)
                }

                // 3. Seamless traveling light arc around display corners (THINKING / WORKING / WAKE sweep)
                val headFrac = frame.travelHeadFraction
                if (headFrac != null && frame.travelSpanFraction > 0.01f && frame.travelAlpha > 0.01f) {
                    pathMeasure.setPath(corePath, false)
                    val totalLen = pathMeasure.length
                    if (totalLen > 10f) {
                        val spanLen = totalLen * frame.travelSpanFraction.coerceIn(0.05f, 0.45f)
                        val headDist = ((headFrac % 1f) + 1f) % 1f * totalLen
                        val steps = 10
                        for (i in 0 until steps) {
                            val t0 = i.toFloat() / steps
                            val t1 = (i + 1).toFloat() / steps
                            val segAlphaFrac = t1.pow(1.6f)
                            val aByte = (frame.travelAlpha * segAlphaFrac * 255f).toInt().coerceIn(0, 255)
                            if (aByte <= 2) continue

                            val sliceStart = headDist - spanLen * (1f - t0)
                            val sliceEnd = headDist - spanLen * (1f - t1)
                            drawWrappedSegment(canvas, totalLen, sliceStart, sliceEnd, aByte, strokePx, glowDepthPx * 0.45f)
                        }
                    }
                }
            }
        }

        private fun drawWrappedSegment(
            canvas: Canvas,
            totalLen: Float,
            rawStart: Float,
            rawEnd: Float,
            alphaByte: Int,
            strokePx: Float,
            bloomPx: Float
        ) {
            val s = ((rawStart % totalLen) + totalLen) % totalLen
            val e = ((rawEnd % totalLen) + totalLen) % totalLen
            segmentPath.reset()
            if (s < e) {
                pathMeasure.getSegment(s, e, segmentPath, true)
            } else {
                pathMeasure.getSegment(s, totalLen, segmentPath, true)
                pathMeasure.getSegment(0f, e, segmentPath, true)
            }
            travelPaint.maskFilter = null
            travelPaint.strokeWidth = strokePx * 1.45f
            travelPaint.color = Color.argb(alphaByte, 255, 255, 255)
            canvas.drawPath(segmentPath, travelPaint)

            if (alphaByte > 40) {
                val bloomPaintAlpha = (alphaByte * 0.28f).toInt().coerceIn(0, 95)
                travelPaint.strokeWidth = strokePx + bloomPx
                travelPaint.color = Color.argb(bloomPaintAlpha, 248, 250, 255)
                canvas.drawPath(segmentPath, travelPaint)
            }
        }
    }
}
