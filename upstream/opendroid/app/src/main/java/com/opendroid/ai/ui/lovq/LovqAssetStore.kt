package com.opendroid.ai.ui.lovq

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

/**
 * Lazy-loaded asset store for the exact pinned MONO-08 LOVQ sprite sheet pack (`assets/lovq/`).
 *
 * Applies the authentic `blackAccent` monochrome tinting and `'A.M.E'` neck ink mark once at
 * decode time. Never initialized in background or `:aora` sentinel processes.
 */
@Singleton
class LovqAssetStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    class Bundle(
        val portrait: Bitmap,
        val irisL: Bitmap,
        val irisR: Bitmap,
        val eyeFramesL: Bitmap,
        val eyeFramesR: Bitmap,
        val gazeMaskL: Bitmap,
        val gazeMaskR: Bitmap,
        val masterLashL: Bitmap,
        val masterLashR: Bitmap,
        val browCleanL: Bitmap,
        val browCleanR: Bitmap,
        val browArtL: Bitmap,
        val browArtR: Bitmap,
        val browVisL: Bitmap,
        val browVisR: Bitmap,
        val mouthSkin: Bitmap,
        val mouthInterior: Bitmap,
        val butterfly: Bitmap?
    )

    private val mutex = Mutex()
    private var loaded: Bundle? = null

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    suspend fun ensureLoaded(): Bundle? {
        loaded?.let { return it }
        return mutex.withLock {
            loaded?.let { return it }
            val result = withContext(Dispatchers.IO) {
                runCatching { decodeAll() }.getOrNull()
            }
            if (result != null) {
                loaded = result
                _isReady.value = true
            }
            result
        }
    }

    fun peek(): Bundle? = loaded

    private fun decodeAll(): Bundle {
        val portrait = applyBlackAccent(decode("portrait.png"), mutable = true)
        stampNeckInk(portrait)
        val eyeFramesL = applyBlackAccent(decode("eye-frames-l.png"), mutable = true)
        val eyeFramesR = applyBlackAccent(decode("eye-frames-r.png"), mutable = true)
        val irisL = applyBlackAccent(decode("iris-l.png"), mutable = true)
        val irisR = applyBlackAccent(decode("iris-r.png"), mutable = true)
        val masterLashL = applyBlackAccent(decode("master-lash-l.png"), mutable = true)
        val masterLashR = applyBlackAccent(decode("master-lash-r.png"), mutable = true)
        val gazeMaskL = repairGazeMaskNotches(decode("gaze-mask-l.png"))
        val gazeMaskR = repairGazeMaskNotches(decode("gaze-mask-r.png"))
        return Bundle(
            portrait = portrait,
            irisL = irisL,
            irisR = irisR,
            eyeFramesL = eyeFramesL,
            eyeFramesR = eyeFramesR,
            gazeMaskL = gazeMaskL,
            gazeMaskR = gazeMaskR,
            masterLashL = masterLashL,
            masterLashR = masterLashR,
            browCleanL = decode("brow-clean-l.png"),
            browCleanR = decode("brow-clean-r.png"),
            browArtL = decode("brow-art-l.png"),
            browArtR = decode("brow-art-r.png"),
            browVisL = decode("brow-visibility-l.png"),
            browVisR = decode("brow-visibility-r.png"),
            mouthSkin = decode("mouth-skin.png"),
            mouthInterior = decode("mouth-interior.png"),
            butterfly = runCatching { decode("butterfly.png") }.getOrNull()
        )
    }

    /**
     * Bridges small concave eyelash/reflection notches inside each horizontal scanline of the
     * 3700x220 gaze aperture atlas so moving irises are never chewed by internal notches while
     * strictly preserving outer eyelid height and closed-eyelid frames.
     */
    private fun repairGazeMaskNotches(src: Bitmap): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val w = out.width
        val h = out.height
        val row = IntArray(w)
        val frameW = 148
        val colsCount = (w / frameW).coerceAtLeast(1)
        val rowsCount = 2
        val frameH = (h / rowsCount).coerceAtLeast(1)
        // Step 1: Fill interior horizontal holes to full 255 opacity so underlying neutral iris
        // never bleeds through.
        for (frRow in 0 until rowsCount) {
            for (yOffset in 0 until frameH) {
                val y = frRow * frameH + yOffset
                if (y >= h) break
                out.getPixels(row, 0, w, 0, y, w, 1)
                for (frCol in 0 until colsCount) {
                    val xStart = frCol * frameW
                    val xEnd = min(w, xStart + frameW)
                    var first = -1
                    var last = -1
                    for (x in xStart until xEnd) {
                        val a = (row[x] ushr 24) and 0xFF
                        if (a > 36) {
                            if (first < 0) first = x
                            last = x
                        }
                    }
                    if (last - first > 2) {
                        for (x in (first + 1) until last) {
                            row[x] = (255 shl 24) or (row[x] and 0x00FFFFFF)
                        }
                    }
                }
                out.setPixels(row, 0, w, 0, y, w, 1)
            }
        }
        // Step 2: Bridge vertical cleft gaps (<= 14 px tall, e.g., left-edge lash notch on gaze-mask-l)
        // within each open frame while leaving k=0..3 closed frames untouched.
        val col = IntArray(frameH)
        for (frRow in 0 until rowsCount) {
            val yStart = frRow * frameH
            for (frCol in 0 until colsCount) {
                val xStart = frCol * frameW
                val xEnd = min(w, xStart + frameW)
                for (x in xStart until xEnd) {
                    out.getPixels(col, 0, 1, x, yStart, 1, frameH)
                    var prevOpaqueY = -1
                    var changed = false
                    for (y in 0 until frameH) {
                        val a = (col[y] ushr 24) and 0xFF
                        if (a > 36) {
                            if (prevOpaqueY >= 0 && y - prevOpaqueY in 2..14) {
                                for (fillY in (prevOpaqueY + 1) until y) {
                                    col[fillY] = (255 shl 24) or (col[fillY] and 0x00FFFFFF)
                                }
                                changed = true
                            }
                            prevOpaqueY = y
                        }
                    }
                    if (changed) {
                        out.setPixels(col, 0, 1, x, yStart, 1, frameH)
                    }
                }
            }
        }
        return out
    }

    private fun decode(name: String): Bitmap {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        return context.assets.open("lovq/$name").use { stream ->
            requireNotNull(BitmapFactory.decodeStream(stream, null, opts)) {
                "Missing LOVQ asset: lovq/$name"
            }
        }
    }

    private fun applyBlackAccent(src: Bitmap, mutable: Boolean): Bitmap {
        val out = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, mutable)
        val w = out.width
        val h = out.height
        val row = IntArray(w)
        for (y in 0 until h) {
            out.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val a = (px ushr 24) and 0xFF
                if (a == 0) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val cyan = min(g, b) - r
                if (cyan <= 8 || g < b * 0.55f || b < g * 0.55f) continue
                val mixVal = min(1f, (cyan - 8) / 12f)
                val shade = r + 0.23f * ((g + b) * 0.5f - r)
                val nr = (r + (shade - r) * mixVal).toInt().coerceIn(0, 255)
                val ng = (g + (shade - g) * mixVal).toInt().coerceIn(0, 255)
                val nb = (b + (shade - b) * mixVal).toInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }

    private fun stampNeckInk(portrait: Bitmap) {
        val c = Canvas(portrait)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(194, 56, 46, 48)
            textSize = 19f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        c.drawText("A.M.E", 398f, 651f, paint)
    }

    /** Optional helper scaling down assets cleanly if needed on constrained surfaces. */
    fun createScaled(src: Bitmap, width: Int, height: Int): Bitmap {
        val m = Matrix()
        m.setScale(width.toFloat() / src.width, height.toFloat() / src.height)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }
}
