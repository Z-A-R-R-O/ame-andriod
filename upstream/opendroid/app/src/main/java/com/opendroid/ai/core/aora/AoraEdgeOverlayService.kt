package com.opendroid.ai.core.aora

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.opendroid.ai.R
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.ui.lovq.LovqAssetStore
import com.opendroid.ai.ui.lovq.LovqCanvasPainter
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Native Universal EDGE v08 Overlay (`WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`).
 *
 * Implements the locked 3-window architecture cleanly:
 * 1. Narrow touchable `3 x 44 dp` side handle (left/right, tap / inward swipe / ~350 ms hold-to-talk).
 * 2. Compact smoked-black MONO control panel (`~132 x 168 dp`) mirroring the shared [LovqSharedController]
 *    frame ONLY when open, plus audio-reactive wave and Mic/Stop controls.
 * 3. Non-touchable (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) perimeter silver illumination layer,
 *    strictly dormant (`GONE`, `0` Choreographer callbacks) whenever activity is [EdgeActivityLighting.IDLE].
 *
 * Automatically hides and tears down windows on overlay permission revocation or user disable.
 */
@AndroidEntryPoint
class AoraEdgeOverlayService : Service() {

    @Inject lateinit var experienceController: AoraExperienceController
    @Inject lateinit var lovqController: LovqSharedController
    @Inject lateinit var assetStore: LovqAssetStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager

    private var perimeterView: EdgePerimeterView? = null
    private var handleView: EdgeHandleView? = null
    private var panelContainer: LinearLayout? = null
    private var panelCanvasView: EdgeMascotPortraitView? = null
    private var panelStateLabel: TextView? = null
    private var panelWaveView: EdgeWaveView? = null
    private var panelTasksLabel: TextView? = null

    private var windowsAttached = false
    private var lastConfig = AoraEdgeConfig()
    private var lastExperience = AoraExperienceState()

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        scope.launch {
            experienceController.experience.collectLatest { state ->
                lastExperience = state
                applyExperienceState(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AoraHardwareCapabilityAudit.canDrawOverlays(this)) {
            detachWindows()
            stopSelf()
            return START_NOT_STICKY
        }
        experienceController.refreshOverlayPermission()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        detachWindows()
        scope.cancel()
        super.onDestroy()
    }

    private fun applyExperienceState(state: AoraExperienceState) {
        val cfg = state.edgeConfig.normalized()
        val locked = AoraHardwareCapabilityAudit.isSensitiveActionBlockedWhileLocked(this)
        val hideOnLock = locked && !state.aora.screenOffStandbyEnabled
        val allowed = state.overlayPermitted && cfg.enabled && !hideOnLock

        if (!allowed) {
            detachWindows()
            return
        }

        if (!windowsAttached) {
            attachWindows(cfg)
        } else if (cfg != lastConfig) {
            updateWindowLayouts(cfg)
        }
        lastConfig = cfg

        val reduced = cfg.reducedMotion
        val pView = perimeterView
        if (pView != null) {
            val animates = state.activity.animatesPerimeter &&
                ((state.activity == EdgeActivityLighting.WORKING && cfg.edgeBackgroundWorkingLightingEnabled) ||
                    (state.activity != EdgeActivityLighting.WORKING && cfg.edgeVoiceLightingEnabled))
            if (animates && state.activity != EdgeActivityLighting.IDLE && state.activity != EdgeActivityLighting.READY) {
                pView.visibility = View.VISIBLE
                pView.updateState(state.activity, state.audioAmplitude, cfg.lightingPct / 100f, reduced)
            } else {
                pView.stopLoop()
                pView.visibility = View.GONE
            }
        }

        handleView?.updateVisual(cfg, state.activity)

        val panel = panelContainer
        if (panel != null) {
            val shouldShowPanel = state.panelOpen
            panel.visibility = if (shouldShowPanel) View.VISIBLE else View.GONE
            panelStateLabel?.text = state.activity.label
            val tasksCount = state.tasks.size
            panelTasksLabel?.apply {
                visibility = if (tasksCount > 0) View.VISIBLE else View.GONE
                text = if (tasksCount == 1) "1 ACTIVE TASK" else "$tasksCount ACTIVE TASKS"
            }
            val showMascot = shouldShowPanel && cfg.liveMascot
            panelCanvasView?.setRenderActive(showMascot, assetStore, lovqController)
            panelCanvasView?.visibility = if (showMascot) View.VISIBLE else View.GONE
            panelWaveView?.updateWave(shouldShowPanel, state.audioAmplitude, state.activity, reduced)
        }
    }

    private fun dp(v: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        v,
        resources.displayMetrics
    ).toInt()

    private fun attachWindows(cfg: AoraEdgeConfig) {
        if (windowsAttached) return
        val perimeter = EdgePerimeterView(this).apply { visibility = View.GONE }
        val perimeterLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        val handle = EdgeHandleView(this).apply {
            contentDescription = "Ameila edge handle"
        }
        val handleLp = buildHandleLayoutParams(cfg)

        val panel = buildPanelView(cfg).apply { visibility = View.GONE }
        val panelLp = buildPanelLayoutParams(cfg)

        val ok = runCatching {
            windowManager.addView(perimeter, perimeterLp)
            windowManager.addView(panel, panelLp)
            windowManager.addView(handle, handleLp)
        }.isSuccess
        if (ok) {
            perimeterView = perimeter
            panelContainer = panel
            handleView = handle
            windowsAttached = true
            scope.launch { assetStore.ensureLoaded() }
        } else {
            runCatching { windowManager.removeViewImmediate(perimeter) }
            runCatching { windowManager.removeViewImmediate(panel) }
            runCatching { windowManager.removeViewImmediate(handle) }
        }
    }

    private fun updateWindowLayouts(cfg: AoraEdgeConfig) {
        if (!windowsAttached) return
        handleView?.let { runCatching { windowManager.updateViewLayout(it, buildHandleLayoutParams(cfg)) } }
        panelContainer?.let { runCatching { windowManager.updateViewLayout(it, buildPanelLayoutParams(cfg)) } }
    }

    private fun detachWindows() {
        perimeterView?.stopLoop()
        panelCanvasView?.setRenderActive(false, assetStore, lovqController)
        if (!windowsAttached) return
        perimeterView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        panelContainer?.let { runCatching { windowManager.removeViewImmediate(it) } }
        handleView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        perimeterView = null
        panelContainer = null
        handleView = null
        panelCanvasView = null
        panelStateLabel = null
        panelWaveView = null
        panelTasksLabel = null
        windowsAttached = false
    }

    private fun buildHandleLayoutParams(cfg: AoraEdgeConfig): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        val grav = if (cfg.side == EdgeSide.LEFT) Gravity.START or Gravity.TOP else Gravity.END or Gravity.TOP
        val topY = ((dm.heightPixels * (cfg.verticalBiasPct / 100f))).toInt()
        return WindowManager.LayoutParams(
            dp(26f),
            dp(maxOf(48f, cfg.handleSizeDp + 16f)),
            0,
            topY,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = grav
        }
    }

    private fun buildPanelLayoutParams(cfg: AoraEdgeConfig): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        val grav = if (cfg.side == EdgeSide.LEFT) Gravity.START or Gravity.TOP else Gravity.END or Gravity.TOP
        val topY = ((dm.heightPixels * (cfg.verticalBiasPct / 100f)) - dp(40f)).toInt().coerceAtLeast(dp(48f))
        return WindowManager.LayoutParams(
            dp(132f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            dp(12f),
            topY,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = grav
        }
    }

    private fun buildPanelView(cfg: AoraEdgeConfig): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            background = GradientDrawable().apply {
                setColor(0xF5101012.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(1, 0xFF444444.toInt())
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = getString(R.string.ame_edge_brand)
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = getString(R.string.ame_edge_close)
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 18f
            gravity = Gravity.CENTER
            minWidth = dp(32f)
            minHeight = dp(32f)
            setOnClickListener { experienceController.onEdgePanelMinimize() }
        }
        header.addView(title)
        header.addView(closeBtn)
        root.addView(header)

        val portraitFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(88f))
        }
        val portrait = EdgeMascotPortraitView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        panelCanvasView = portrait
        portraitFrame.addView(portrait)
        root.addView(portraitFrame)

        val label = TextView(this).apply {
            text = getString(R.string.ame_edge_ready)
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            letterSpacing = 0.08f
        }
        panelStateLabel = label
        root.addView(label)

        val tasksLbl = TextView(this).apply {
            visibility = View.GONE
            setTextColor(0xFF909090.toInt())
            textSize = 8.5f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }
        panelTasksLabel = tasksLbl
        root.addView(tasksLbl)

        val wave = EdgeWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f))
        }
        panelWaveView = wave
        root.addView(wave)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, 0)
        }
        val micBtn = TextView(this).apply {
            text = "◉"
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
            minWidth = dp(44f)
            minHeight = dp(38f)
            setOnClickListener { experienceController.startAuthorizedVoiceQuery(openPanel = true) }
        }
        val stopBtn = TextView(this).apply {
            text = "□"
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            minWidth = dp(44f)
            minHeight = dp(38f)
            setOnClickListener { experienceController.onEdgeStop() }
        }
        actions.addView(micBtn)
        actions.addView(stopBtn)
        root.addView(actions)

        return root
    }

    private inner class EdgeHandleView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillRect = RectF()
        private var side = EdgeSide.RIGHT
        private var handleLenPx = dp(44f).toFloat()
        private var alphaInt = 115

        private val mainHandler = Handler(Looper.getMainLooper())
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var startX = 0f
        private var startY = 0f
        private var gesture = ""
        private val holdRunnable = Runnable {
            gesture = "hold"
            experienceController.onEdgeHoldStart()
        }

        fun updateVisual(cfg: AoraEdgeConfig, activity: EdgeActivityLighting) {
            side = cfg.side
            handleLenPx = dp(cfg.handleSizeDp.toFloat()).toFloat()
            val baseAlpha = (cfg.visibilityPct / 100f * 255f).toInt().coerceIn(25, 255)
            alphaInt = if (activity == EdgeActivityLighting.LISTENING || activity == EdgeActivityLighting.SPEAKING) {
                235
            } else {
                baseAlpha
            }
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    gesture = ""
                    mainHandler.postDelayed(holdRunnable, 350L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (gesture.isEmpty()) {
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        val inward = if (side == EdgeSide.RIGHT) -dx else dx
                        if (inward > maxOf(touchSlop, dp(16f).toFloat()) && abs(dx) > abs(dy)) {
                            mainHandler.removeCallbacks(holdRunnable)
                            gesture = "swipe"
                            experienceController.onEdgeHandleSwipeInward()
                        } else if (abs(dy) > dp(24f) && abs(dy) > abs(dx)) {
                            mainHandler.removeCallbacks(holdRunnable)
                            gesture = "cancel"
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    when (gesture) {
                        "hold" -> experienceController.onEdgeHoldRelease()
                        "" -> {
                            performClick()
                            experienceController.onEdgeHandleTap()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    if (gesture == "hold") {
                        experienceController.onEdgeHoldCancel()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean = super.performClick()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val barW = dp(3f).toFloat()
            val top = ((height - handleLenPx) / 2f).coerceAtLeast(0f)
            val left = if (side == EdgeSide.LEFT) 0f else (width - barW)
            val right = if (side == EdgeSide.LEFT) barW else width.toFloat()
            pillRect.set(left, top, right, top + handleLenPx)
            barPaint.color = Color.argb(alphaInt, 224, 224, 224)
            canvas.drawRoundRect(pillRect, barW, barW, barPaint)
        }
    }

    private inner class EdgePerimeterView(context: Context) : View(context), Choreographer.FrameCallback {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val rect = RectF()
        private var activity = EdgeActivityLighting.IDLE
        private var amp = 0f
        private var lightingScale = 0.65f
        private var reducedMotion = false
        private var running = false
        private var startedMs = 0L

        fun updateState(next: EdgeActivityLighting, audioAmp: Float, light: Float, reduced: Boolean) {
            activity = next
            amp = audioAmp
            lightingScale = light
            reducedMotion = reduced
            if (reduced) {
                stopLoop()
                invalidate()
            } else if (!running) {
                running = true
                startedMs = SystemClock.uptimeMillis()
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun stopLoop() {
            if (running) {
                running = false
                Choreographer.getInstance().removeFrameCallback(this)
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running || visibility != VISIBLE) return
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (activity == EdgeActivityLighting.IDLE || activity == EdgeActivityLighting.READY) return
            val elapsedSec = (SystemClock.uptimeMillis() - startedMs) / 1000f
            val baseAlpha = when (activity) {
                EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING ->
                    (0.35f + 0.65f * amp) * (0.72f + 0.28f * sin(elapsedSec * 5f))
                EdgeActivityLighting.THINKING, EdgeActivityLighting.TRANSCRIBING ->
                    0.45f + 0.35f * (0.5f + 0.5f * cos(elapsedSec * 2.5f))
                EdgeActivityLighting.WORKING ->
                    0.22f + 0.22f * (0.5f + 0.5f * sin(elapsedSec * 1.4f))
                EdgeActivityLighting.COMPLETE ->
                    (1f - (elapsedSec / 1.4f).coerceIn(0f, 1f)) * 0.9f
                EdgeActivityLighting.ERROR -> {
                    val pulse = abs(sin(elapsedSec * PI.toFloat() * 4f))
                    if (elapsedSec > 1.0f) 0f else pulse
                }
                else -> 0f
            }
            val finalAlpha = (baseAlpha * lightingScale * 255f).toInt().coerceIn(0, 230)
            if (finalAlpha <= 2) return
            val sw = dp(2f).toFloat()
            strokePaint.strokeWidth = sw
            strokePaint.color = Color.argb(finalAlpha, 235, 235, 235)
            val corner = dp(24f).toFloat()
            rect.set(sw / 2f, sw / 2f, width - sw / 2f, height - sw / 2f)
            canvas.drawRoundRect(rect, corner, corner, strokePaint)
        }
    }

    private inner class EdgeWaveView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFDDDDDD.toInt()
        }
        private val barRect = RectF()
        private var amp = 0f
        private var active = false
        private val barWeights = floatArrayOf(0.28f, 0.55f, 0.85f, 0.42f, 0.72f, 1f, 0.48f, 0.78f, 0.92f, 0.52f)

        fun updateWave(visible: Boolean, audioAmp: Float, activity: EdgeActivityLighting, reduced: Boolean) {
            amp = if (reduced) 0.3f else when (activity) {
                EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING -> maxOf(0.18f, audioAmp)
                EdgeActivityLighting.THINKING, EdgeActivityLighting.WORKING -> 0.32f
                else -> 0.14f
            }
            active = visible
            if (visible) invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!active) return
            val count = barWeights.size
            val barW = dp(2f).toFloat()
            val gap = dp(3.5f).toFloat()
            val totalW = count * barW + (count - 1) * gap
            val startX = (width - totalW) / 2f
            val midY = height / 2f
            val maxHalfH = (height * 0.42f)
            for (i in 0 until count) {
                val h = (barWeights[i] * amp * maxHalfH).coerceAtLeast(dp(2f).toFloat())
                val x = startX + i * (barW + gap)
                barRect.set(x, midY - h, x + barW, midY + h)
                canvas.drawRoundRect(barRect, barW, barW, barPaint)
            }
        }
    }

    private inner class EdgeMascotPortraitView(context: Context) : View(context), Choreographer.FrameCallback {
        private var assetsRef: LovqAssetStore? = null
        private var ctrlRef: LovqSharedController? = null
        private var active = false
        private var painter: LovqCanvasPainter? = null

        fun setRenderActive(shouldRender: Boolean, store: LovqAssetStore, ctrl: LovqSharedController) {
            assetsRef = store
            ctrlRef = ctrl
            if (shouldRender == active) return
            active = shouldRender
            if (shouldRender) {
                if (painter == null) painter = LovqCanvasPainter(monochromeStrength = 0.14f)
                ctrl.acquireSurface()
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                Choreographer.getInstance().removeFrameCallback(this)
                ctrl.releaseSurface()
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!active || visibility != VISIBLE) return
            ctrlRef?.stepFrameIfVisible(frameTimeNanos)
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!active) return
            val assets = assetsRef?.peek() ?: return
            val pose = ctrlRef?.pose?.value ?: return
            painter?.draw(canvas, width.toFloat(), height.toFloat(), assets, pose)
        }
    }
}
