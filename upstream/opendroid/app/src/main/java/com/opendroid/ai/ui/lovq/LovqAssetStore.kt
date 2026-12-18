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
        return Bundle(
            portrait = portrait,
            irisL = irisL,
            irisR = irisR,
            eyeFramesL = eyeFramesL,
            eyeFramesR = eyeFramesR,
            gazeMaskL = decode("gaze-mask-l.png"),
            gazeMaskR = decode("gaze-mask-r.png"),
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
