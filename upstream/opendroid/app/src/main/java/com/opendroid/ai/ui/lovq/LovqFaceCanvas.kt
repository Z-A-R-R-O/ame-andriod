package com.opendroid.ai.ui.lovq

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.opendroid.ai.core.lovq.LovqFacePose
import com.opendroid.ai.core.lovq.LovqMath
import com.opendroid.ai.core.lovq.LovqMotionEngine
import com.opendroid.ai.core.lovq.LovqSharedController
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Reusable scratch buffers for zero-allocation native Canvas drawing at 60 FPS on Galaxy S24.
 */
class LovqCanvasPainter(private val monochromeStrength: Float = 0.59f) {

    // Dedicated L/R scratch buffers so Android HWUI RecordingCanvas never reads a bitmap
    // mutated by the opposite eye/brow within the same display-list frame.
    private val eyeBufferL = createBitmap(148, 110)
    private val eyeCanvasL = Canvas(eyeBufferL)
    private val eyeBufferR = createBitmap(148, 110)
    private val eyeCanvasR = Canvas(eyeBufferR)
    private val maskBufferL = createBitmap(148, 110)
    private val maskCanvasL = Canvas(maskBufferL)
    private val maskBufferR = createBitmap(148, 110)
    private val maskCanvasR = Canvas(maskBufferR)
    private val browBufferL = createBitmap(131, 68)
    private val browCanvasL = Canvas(browBufferL)
    private val browBufferR = createBitmap(131, 68)
    private val browCanvasR = Canvas(browBufferR)

    private val portraitFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(monochromeStrength) }
    )
    private val portraitPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = portraitFilter
    }
    private var cachedBundleRef: LovqAssetStore.Bundle? = null
    private var cachedFilteredPortrait: Bitmap? = null
    private var cachedEyeFramesL: Bitmap? = null
    private var cachedEyeFramesR: Bitmap? = null
    private var cachedIrisL: Bitmap? = null
    private var cachedIrisR: Bitmap? = null
    private var cachedLashL: Bitmap? = null
    private var cachedLashR: Bitmap? = null
    private var cachedBrowCleanL: Bitmap? = null
    private var cachedBrowCleanR: Bitmap? = null
    private var cachedBrowArtL: Bitmap? = null
    private var cachedBrowArtR: Bitmap? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val alphaPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val addMaskPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val dstInPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val scleraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 26f, 0f, 93f,
            intArrayOf(0xFFB8A9BF.toInt(), 0xFFDDD0DC.toInt(), 0xFFF1EAF0.toInt(), 0xFFFFF7F5.toInt()),
            floatArrayOf(0f, 0.43f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        colorFilter = portraitFilter
    }
    private val mouthFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mouthStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val teethPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFF7F2.toInt()
        style = Paint.Style.FILL
    }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBF6E68.toInt()
        style = Paint.Style.FILL
    }
    private val tearOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = 0xFF65CCE2.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val tearInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = 0xFFE9FBFF.toInt()
        strokeCap = Paint.Cap.ROUND
    }

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val mouthPath = Path()
    private val teethPath = Path()
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, width: Float, height: Float, assets: LovqAssetStore.Bundle, pose: LovqFacePose) {
        if (width <= 0f || height <= 0f) return
        val scale = min(width / 768f, height / 768f) * 0.955f
        canvas.withTranslation(width / 2f, height / 2f) {
            scale(scale, scale)
            translate(-384f, -384f)

            // Subtle neck-anchored head tilt / pitch / yaw / breathing transform matching LOVQ head space
            val head = pose.head
            val headOffsetX = if (head.enabled) head.yaw * 10f else 0f
            val headOffsetY = (if (head.enabled) head.pitch * 6f else 0f) + (pose.breath * 1.8f)
            val rollDeg = if (head.enabled) head.roll else pose.tilt
            if (abs(rollDeg) > 0.01f || abs(headOffsetX) > 0.01f || abs(headOffsetY) > 0.01f) {
                translate(headOffsetX, headOffsetY)
                rotate(rollDeg * 0.45f, 384f, 555f)
            }

            // Pre-bake unified monochrome saturation onto all eye/brow/portrait layers once per bundle
            // so blinking and gazing never trigger saturation seams while keeping per-frame draw fast.
            ensureSaturationCache(assets)
            val portraitToDraw = cachedFilteredPortrait ?: assets.portrait
            canvas.drawBitmap(portraitToDraw, 0f, 0f, bitmapPaint)

        // Subtle blush highlight on cheek apples when expressing warmth/joy
        if (pose.blush > 0.03f) {
            blushPaint.color = android.graphics.Color.argb((pose.blush * 54f).toInt().coerceIn(0, 80), 240, 108, 128)
            dstRect.set(248f, 412f, 330f, 448f)
            canvas.drawOval(dstRect, blushPaint)
            dstRect.set(458f, 412f, 540f, 448f)
            canvas.drawOval(dstRect, blushPaint)
        }

        // Layer 2: Registered Eye Atlas + Gaze Aperture
        drawEye(canvas, isLeft = true, assets = assets, pose = pose, openness = pose.eye * pose.blink * (1f - pose.winkLeft))
        drawEye(canvas, isLeft = false, assets = assets, pose = pose, openness = pose.eye * pose.blink * (1f - pose.wink))

        // Layer 3: Brow articulation
        drawBrow(canvas, isLeft = true, assets = assets, pose = pose)
        drawBrow(canvas, isLeft = false, assets = assets, pose = pose)

        // Layer 4: Continuous Bezier mouth + teeth + tongue
        drawMouth(canvas, assets, pose)

        // Optional tears
        if (pose.tears > 0.03f) {
            tearOuterPaint.alpha = (pose.tears * 255).toInt().coerceIn(0, 255)
            tearInnerPaint.alpha = (pose.tears * 255).toInt().coerceIn(0, 255)
            for (tx in floatArrayOf(289f, 507f)) {
                mouthPath.reset()
                mouthPath.moveTo(tx, 385f)
                mouthPath.cubicTo(tx - 4f, 407f, tx + 8f, 428f, tx - 3f, 445f)
                canvas.drawPath(mouthPath, tearOuterPaint)
                canvas.drawPath(mouthPath, tearInnerPaint)
            }
        }
        }
    }

    private fun bakeSaturation(src: Bitmap): Bitmap {
        val out = createBitmap(src.width, src.height)
        Canvas(out).drawBitmap(src, 0f, 0f, portraitPaint)
        return out
    }

    private fun ensureSaturationCache(assets: LovqAssetStore.Bundle) {
        if (cachedBundleRef === assets && cachedFilteredPortrait != null) return
        cachedBundleRef = assets
        cachedFilteredPortrait = bakeSaturation(assets.portrait)
        cachedEyeFramesL = bakeSaturation(assets.eyeFramesL)
        cachedEyeFramesR = bakeSaturation(assets.eyeFramesR)
        cachedIrisL = bakeSaturation(assets.irisL)
        cachedIrisR = bakeSaturation(assets.irisR)
        cachedLashL = bakeSaturation(assets.masterLashL)
        cachedLashR = bakeSaturation(assets.masterLashR)
        cachedBrowCleanL = bakeSaturation(assets.browCleanL)
        cachedBrowCleanR = bakeSaturation(assets.browCleanR)
        cachedBrowArtL = bakeSaturation(assets.browArtL)
        cachedBrowArtR = bakeSaturation(assets.browArtR)
    }

    private fun drawEye(
        canvas: Canvas,
        isLeft: Boolean,
        assets: LovqAssetStore.Bundle,
        pose: LovqFacePose,
        openness: Float
    ) {
        val open = LovqMath.clamp(openness)
        val normGx = LovqMath.clamp(pose.gaze, -1f, 1f)
        val normGy = LovqMath.clamp(pose.gazeY, -1f, 1f)
        // Calibrated binocular excursion bounds matching anatomical aperture [262..347] (L) and [447..530] (R)
        // so nasal tear-ducts and upper-diagonal lash corners never notch the iris and both pupils track coherently.
        val gx = if (isLeft) {
            normGx * (if (normGx >= 0f) 5.8f else 6.2f)
        } else {
            normGx * (if (normGx >= 0f) 6.2f else 5.8f)
        }
        val gy = normGy * 4.5f

        val row = if (pose.smile > 0.38f) 1 else 0
        val x = if (isLeft) 220 else 426
        val y = 296
        val w = 148
        val h = 110
        val irisCenter = if (isLeft) 313.5f else 481.5f
        val eyeY = 355.5f

        val frames = if (isLeft) (cachedEyeFramesL ?: assets.eyeFramesL) else (cachedEyeFramesR ?: assets.eyeFramesR)
        if (open < 0.999f) {
            val pos = open * 24f
            val k = pos.toInt().coerceIn(0, 24)
            val frac = pos - k
            srcRect.set(k * w, row * h, (k + 1) * w, (row + 1) * h)
            dstRect.set(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
            canvas.drawBitmap(frames, srcRect, dstRect, bitmapPaint)
            if (frac > 0.01f && k < 24) {
                alphaPaint.alpha = (frac * 255).toInt().coerceIn(0, 255)
                srcRect.set((k + 1) * w, row * h, (k + 2) * w, (row + 1) * h)
                canvas.drawBitmap(frames, srcRect, dstRect, alphaPaint)
            }
        }

        val amount = hypot(gx, gy)
        if (open > 0.16f && amount > 0.10f) {
            val mask = if (isLeft) assets.gazeMaskL else assets.gazeMaskR
            val iris = if (isLeft) (cachedIrisL ?: assets.irisL) else (cachedIrisR ?: assets.irisR)
            val eyeBuf = if (isLeft) eyeBufferL else eyeBufferR
            val eyeCan = if (isLeft) eyeCanvasL else eyeCanvasR
            val maskBuf = if (isLeft) maskBufferL else maskBufferR
            val maskCan = if (isLeft) maskCanvasL else maskCanvasR
            val pos = open * 24f
            val k = pos.toInt().coerceIn(0, 24)
            val frac = pos - k

            eyeCan.drawColor(0, PorterDuff.Mode.CLEAR)
            eyeCan.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scleraPaint)
            dstRect.set(
                irisCenter - x - 30.5f + gx,
                eyeY - y - 33.5f + gy,
                irisCenter - x + 30.5f + gx,
                eyeY - y + 33.5f + gy
            )
            eyeCan.drawBitmap(iris, null, dstRect, bitmapPaint)

            // Exact sub-frame eyelid aperture mask interpolation preventing iris bleed on half-blinks
            maskCan.drawColor(0, PorterDuff.Mode.CLEAR)
            srcRect.set(k * w, row * h, (k + 1) * w, (row + 1) * h)
            dstRect.set(0f, 0f, w.toFloat(), h.toFloat())
            alphaPaint.alpha = ((1f - frac) * 255f).toInt().coerceIn(0, 255)
            maskCan.drawBitmap(mask, srcRect, dstRect, alphaPaint)
            if (frac > 0.01f && k < 24) {
                addMaskPaint.alpha = (frac * 255f).toInt().coerceIn(0, 255)
                srcRect.set((k + 1) * w, row * h, (k + 2) * w, (row + 1) * h)
                maskCan.drawBitmap(mask, srcRect, dstRect, addMaskPaint)
            }
            eyeCan.drawBitmap(maskBuf, 0f, 0f, dstInPaint)

            val gazeAlphaNorm = LovqMath.clamp((amount - 0.10f) / 0.18f) * LovqMath.clamp((open - 0.16f) / 0.23f)
            alphaPaint.alpha = (gazeAlphaNorm * 255f).toInt().coerceIn(0, 255)
            canvas.drawBitmap(eyeBuf, x.toFloat(), y.toFloat(), alphaPaint)

            // Restore eyelashes + overlapping hair tips cleanly over moving iris when eye is open
            if (open > 0.82f) {
                val lash = if (isLeft) (cachedLashL ?: assets.masterLashL) else (cachedLashR ?: assets.masterLashR)
                val lashX = if (isLeft) 226f else 435f
                val lashFade = LovqMath.clamp((open - 0.82f) / 0.18f) * gazeAlphaNorm
                alphaPaint.alpha = (lashFade * 255f).toInt().coerceIn(0, 255)
                canvas.drawBitmap(lash, lashX, 309f, alphaPaint)
            }
        }
    }

    private fun drawBrow(
        canvas: Canvas,
        isLeft: Boolean,
        assets: LovqAssetStore.Bundle,
        pose: LovqFacePose
    ) {
        val bx = if (isLeft) 230 else 433
        val by = 248
        val bw = if (isLeft) 127 else 131
        val bh = 68
        val outer = if (isLeft) 233f else 560f
        val inner = if (isLeft) 353f else 436f
        val s0 = abs(LovqMath.browShift(pose, isLeft, 0f))
        val s1 = abs(LovqMath.browShift(pose, isLeft, 0.5f))
        val s2 = abs(LovqMath.browShift(pose, isLeft, 1f))
        val amount = max(s0, max(s1, s2))
        if (amount < 0.05f) return

        val art = if (isLeft) (cachedBrowArtL ?: assets.browArtL) else (cachedBrowArtR ?: assets.browArtR)
        val vis = if (isLeft) assets.browVisL else assets.browVisR
        val clean = if (isLeft) (cachedBrowCleanL ?: assets.browCleanL) else (cachedBrowCleanR ?: assets.browCleanR)

        val browBuf = if (isLeft) browBufferL else browBufferR
        val browCan = if (isLeft) browCanvasL else browCanvasR
        browCan.drawColor(0, PorterDuff.Mode.CLEAR)
        var sx = 0
        while (sx < bw) {
            val stripW = min(3, bw - sx)
            val u = LovqMath.clamp((sx + bx + stripW * 0.5f - outer) / (inner - outer))
            val dy = LovqMath.browShift(pose, isLeft, u)
            srcRect.set(sx, 0, sx + stripW, bh)
            dstRect.set(sx.toFloat(), dy, (sx + stripW).toFloat(), dy + bh)
            browCan.drawBitmap(art, srcRect, dstRect, bitmapPaint)
            sx += 3
        }
        browCan.drawBitmap(vis, 0f, 0f, dstInPaint)

        alphaPaint.alpha = (LovqMath.clamp(amount / 0.85f) * 255f).toInt().coerceIn(0, 255)
        canvas.drawBitmap(clean, bx.toFloat(), by.toFloat(), alphaPaint)
        srcRect.set(0, 0, bw, bh)
        dstRect.set(bx.toFloat(), by.toFloat(), (bx + bw).toFloat(), (by + bh).toFloat())
        canvas.drawBitmap(browBuf, srcRect, dstRect, alphaPaint)
    }

    private fun drawMouth(canvas: Canvas, assets: LovqAssetStore.Bundle, pose: LovqFacePose) {
        val g = LovqMath.mouthGeometry(pose)
        val amount = max(max(abs(pose.smile), pose.open), max(max(pose.round, abs(pose.mouthWidth)), max(pose.lipPress, abs(pose.mouthSkew))))
        if (amount < 0.006f) return

        val mAlpha = (LovqMath.clamp(amount / 0.065f) * 255f).toInt().coerceIn(0, 255)
        alphaPaint.alpha = mAlpha
        canvas.drawBitmap(assets.mouthSkin, 355f, 466f, alphaPaint)

        val x = 398f
        val y = 475f
        val w = g.width
        val d = g.depth
        val half = w / 2f
        val l = x - half
        val r = x + half
        val negative = max(0f, -pose.smile)
        val corner = y + g.round * d * 0.28f + negative * d * 0.32f
        val upper = y + g.arc * (1f - 0.62f * g.open) * (1f - g.press * 0.7f) - d * (0.08f + 0.43f * g.round + negative * 0.28f)
        val lower = y + g.arc * (1f - g.press * 0.7f) + d * (0.9f - 0.12f * g.round - negative * 0.56f) + 1.1f + g.press * 1.1f
        val yL = corner - g.skew
        val yR = corner + g.skew
        val topCtrl = (4f * upper - (yL + yR) / 2f) / 3f
        val bottomCtrl = (4f * lower - (yL + yR) / 2f) / 3f
        val bend = half * (0.55f + 0.43f * g.round)

        if (d < 1.6f && g.press > 0.4f && g.round > 0.35f) {
            mouthPath.reset()
            mouthPath.moveTo(l, yL)
            mouthPath.quadTo(x - w * 0.2f, y - 3.3f * g.press, x, y + 0.8f)
            mouthPath.quadTo(x + w * 0.2f, y - 3.3f * g.press, r, yR)
            mouthStrokePaint.color = (mAlpha shl 24) or 0x75463B
            mouthStrokePaint.strokeWidth = 1.6f
            canvas.drawPath(mouthPath, mouthStrokePaint)
            return
        }

        mouthPath.reset()
        mouthPath.moveTo(l, yL)
        mouthPath.cubicTo(x - bend, topCtrl - g.skew * 0.45f, x + bend, topCtrl + g.skew * 0.45f, r, yR)
        mouthPath.cubicTo(x + bend, bottomCtrl + g.skew * 0.45f, x - bend, bottomCtrl - g.skew * 0.45f, l, yL)
        mouthPath.close()

        if (d < 1.6f) {
            mouthFillPaint.shader = LinearGradient(
                l, 0f, r, 0f,
                intArrayOf(0xFF44231E.toInt(), if (g.press > 0.4f) 0xFF9B5E50.toInt() else 0xFFB77869.toInt(), 0xFF44231E.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            mouthFillPaint.alpha = mAlpha
            canvas.drawPath(mouthPath, mouthFillPaint)
            mouthFillPaint.shader = null
            mouthStrokePaint.color = ((mAlpha * 0.42f).toInt().coerceIn(0, 255) shl 24) or 0x5F3028
            mouthStrokePaint.strokeWidth = 0.65f
            canvas.drawPath(mouthPath, mouthStrokePaint)
        } else {
            canvas.withClip(mouthPath) {
                val topY = min(yL, min(yR, upper)) - 2f
                val bottomY = max(yL, max(yR, lower)) + 2f
                dstRect.set(l, topY, r, bottomY)
                drawBitmap(assets.mouthInterior, null, dstRect, alphaPaint)
                if (pose.tongue > 0.01f) {
                    tonguePaint.alpha = (mAlpha * pose.tongue * LovqMath.clamp(d / 9f)).toInt().coerceIn(0, 255)
                    val rx = max(3f, w * 0.22f)
                    val ry = min(7f, d * 0.48f)
                    dstRect.set(x - rx, lower - 1f - ry, x + rx, lower - 1f + ry)
                    drawOval(dstRect, tonguePaint)
                }
                if (g.teeth > 0.005f) {
                    teethPaint.alpha = (mAlpha * g.teeth).toInt().coerceIn(0, 255)
                    val t = min(10f, d * (0.29f + 0.35f * pose.lipBite))
                    teethPath.reset()
                    teethPath.moveTo(l + 3f, yL)
                    teethPath.cubicTo(x - bend, topCtrl, x + bend, topCtrl, r - 3f, yR)
                    teethPath.cubicTo(x + bend, topCtrl + t * 1.5f, x - bend, topCtrl + t * 1.5f, l + 3f, yL)
                    teethPath.close()
                    drawPath(teethPath, teethPaint)
                }
            }
            mouthStrokePaint.color = (mAlpha shl 24) or 0x663A32
            mouthStrokePaint.strokeWidth = 1.35f
            canvas.drawPath(mouthPath, mouthStrokePaint)
        }
    }
}

/**
 * Composable living mascot renderer backed by [LovqSharedController] and [LovqAssetStore].
 * Suspends physics cleanly when hidden or disposed (`0` background frames).
 */
@Composable
fun LovqFaceCanvas(
    controller: LovqSharedController,
    assetStore: LovqAssetStore,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    monochromeStrength: Float = 0.59f
) {
    var bundle by remember { mutableStateOf(assetStore.peek()) }
    var pose by remember { mutableStateOf(controller.pose.value) }
    var frameTick by remember { mutableLongStateOf(0L) }
    val painter = remember(monochromeStrength) { LovqCanvasPainter(monochromeStrength) }

    LaunchedEffect(assetStore) {
        if (bundle == null) {
            bundle = assetStore.ensureLoaded()
        }
    }

    DisposableEffect(controller) {
        controller.acquireSurface()
        onDispose {
            controller.releaseSurface()
        }
    }

    LaunchedEffect(controller) {
        while (isActive) {
            withFrameNanos { ns ->
                pose = controller.stepFrameIfVisible(ns)
                frameTick = ns
            }
        }
    }

    val gestureMod = if (interactive) {
        modifier
            .pointerInput(controller) {
                detectTapGestures(
                    onTap = { controller.handleTouch("single") },
                    onDoubleTap = { controller.handleTouch("double") },
                    onLongPress = { controller.handleTouch("hold") }
                )
            }
            .pointerInput(controller) {
                detectDragGestures(
                    onDragEnd = { controller.clearPointerGaze() },
                    onDragCancel = { controller.clearPointerGaze() },
                    onDrag = { change, _ ->
                        val gx = LovqMath.clamp((change.position.x - size.width / 2f) / (size.width * 0.4f), -1f, 1f)
                        val gy = LovqMath.clamp((change.position.y - size.height * 0.45f) / (size.height * 0.4f), -1f, 1f)
                        controller.setPointerGaze(gx, gy)
                    }
                )
            }
    } else {
        modifier
    }

    Canvas(modifier = gestureMod) {
        // Read frameTick so Canvas invalidates cleanly per step
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick
        val assets = bundle ?: return@Canvas
        painter.draw(drawContext.canvas.nativeCanvas, size.width, size.height, assets, pose)
    }
}
