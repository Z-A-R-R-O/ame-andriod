package com.opendroid.ai.core.aora

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.opendroid.ai.MainActivity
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
import kotlin.math.abs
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
    private var panelTranscriptView: TextView? = null
    private var panelActionStatusView: TextView? = null
    private var panelReplyScroll: ScrollView? = null
    private var panelReplyView: TextView? = null
    private var panelApprovalCard: LinearLayout? = null
    private var panelApprovalTitleView: TextView? = null
    private var panelApprovalDescView: TextView? = null
    private var panelApprovalActionsRow: LinearLayout? = null
    private var panelExpandBtn: TextView? = null
    private var panelMicBtn: TextView? = null

    private var windowsAttached = false
    private var lastConfig = AoraEdgeConfig()
    private var lastExperience = AoraExperienceState()
    private var lastPanelExpanded: Boolean = true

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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (windowsAttached) {
            perimeterView?.refreshCornersFromConfig()
            updateWindowLayouts(lastConfig)
        }
    }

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
        } else if (cfg != lastConfig || state.panelExpanded != lastPanelExpanded) {
            lastPanelExpanded = state.panelExpanded
            updateWindowLayouts(cfg)
        }
        lastConfig = cfg
        lastExperience = state
        lastPanelExpanded = state.panelExpanded

        val reduced = cfg.reducedMotion || state.powerSaveActive
        val pView = perimeterView
        if (pView != null) {
            val quietSuppress = state.dndQuietActive ||
                state.powerSaveActive ||
                (state.aora.tempSuspended && state.aora.suspendReason == "battery_saver_active")
            val isBackgroundOnly = state.activity == EdgeActivityLighting.WORKING ||
                state.activity == EdgeActivityLighting.LEARNING
            val allowedByState = state.activity.animatesPerimeter &&
                cfg.isLightingAllowedFor(state.activity) &&
                (!isBackgroundOnly || !quietSuppress)
            if (allowedByState) {
                pView.visibility = View.VISIBLE
                pView.updateLumenState(
                    next = state.activity,
                    rawAudioAmp = state.audioAmplitude,
                    vadActive = state.vadSpeechActive,
                    cfg = cfg,
                    reduced = reduced,
                    transitionNonce = state.transitionNonce
                )
            } else {
                pView.stopAndHide()
            }
        }

        handleView?.updateVisual(cfg, state.activity)

        val panel = panelContainer
        if (panel != null) {
            val shouldShowPanel = state.panelOpen
            val currentlyShowing = panel.isVisible && panel.alpha > 0.5f && panel.tag == true
            if (shouldShowPanel != currentlyShowing || panel.tag == null) {
                panel.tag = shouldShowPanel
                panel.animate().cancel()
                val offscreenShift = (if (cfg.side == EdgeSide.LEFT) -1f else 1f) * dp(288f).toFloat()
                if (shouldShowPanel) {
                    panel.isVisible = true
                    if (reduced) {
                        panel.translationX = 0f
                        panel.alpha = 1f
                    } else {
                        if (panel.alpha < 0.05f) {
                            panel.translationX = offscreenShift
                            panel.alpha = 0f
                        }
                        panel.animate()
                            .translationX(0f)
                            .alpha(1f)
                            .setDuration(280L)
                            .setInterpolator(DecelerateInterpolator())
                            .withEndAction(null)
                            .start()
                    }
                } else {
                    if (reduced || !panel.isVisible) {
                        panel.alpha = 0f
                        panel.isVisible = false
                    } else {
                        panel.animate()
                            .translationX(offscreenShift)
                            .alpha(0f)
                            .setDuration(220L)
                            .withEndAction {
                                if (panel.tag == false) {
                                    panel.isVisible = false
                                }
                            }
                            .start()
                    }
                }
            }
            val stageBadge = state.understandingStage.takeIf { it.isNotBlank() }
                ?: state.activeLearningLabel.takeIf { it.isNotBlank() }?.uppercase(java.util.Locale.US)
                ?: state.activity.label
            panelStateLabel?.text = stageBadge.uppercase(java.util.Locale.US)
            val tasksCount = state.tasks.size
            panelTasksLabel?.apply {
                val learningHint = state.activeLearningDetail.takeIf { it.isNotBlank() }?.take(38)
                visibility = if (state.panelExpanded && (tasksCount > 0 || learningHint != null)) View.VISIBLE else View.GONE
                text = when {
                    learningHint != null -> learningHint
                    tasksCount == 1 -> "1 ACTIVE TASK"
                    else -> "$tasksCount ACTIVE TASKS"
                }
            }

            // Live partial or final owner transcript (strip excess whitespace cleanly)
            val heardText = when {
                state.voice.state == com.opendroid.ai.core.voice.AudioSessionState.LISTENING &&
                    state.userPartialTranscript.isNotBlank() -> state.userPartialTranscript.trim()
                state.finalCommandText.isNotBlank() -> state.finalCommandText.trim()
                state.rawTranscript.isNotBlank() -> state.rawTranscript.trim()
                else -> ""
            }
            panelTranscriptView?.apply {
                visibility = if (heardText.isNotEmpty()) View.VISIBLE else View.GONE
                text = if (heardText.isNotEmpty()) "You: $heardText" else ""
                maxLines = if (state.panelExpanded) 3 else 1
            }

            panelActionStatusView?.apply {
                val statusMsg = state.actionStatusText.trim()
                visibility = if (statusMsg.isNotEmpty() && state.pendingApproval == null) View.VISIBLE else View.GONE
                text = statusMsg
            }

            // Streamed English response synced genuinely with AudioSessionCoordinator clause callbacks
            panelReplyScroll?.apply {
                val reply = state.streamingResponseText.trim()
                visibility = if (reply.isNotEmpty() && state.panelExpanded) View.VISIBLE else View.GONE
                val maxH = if (state.pendingApproval != null) dp(64f) else dp(112f)
                val lp = layoutParams
                if (lp != null && lp.height != ViewGroupLayoutParamsWrapHelper.WRAP_CONTENT && lp.height != maxH) {
                    layoutParams = lp
                }
                panelReplyView?.let { tv ->
                    val endIdx = state.spokenCharEndIndex.coerceIn(0, reply.length)
                    if (endIdx > 0 && reply.isNotEmpty()) {
                        val spannable = SpannableString(reply)
                        spannable.setSpan(
                            ForegroundColorSpan(0xFFFFFFFF.toInt()),
                            0,
                            endIdx,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        if (endIdx < reply.length) {
                            spannable.setSpan(
                                ForegroundColorSpan(0xFF8C8F98.toInt()),
                                endIdx,
                                reply.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        tv.text = spannable
                    } else {
                        tv.setTextColor(0xFFE0E2E8.toInt())
                        tv.text = reply
                    }
                }
            }

            // Inline Action Permission / App Disambiguation Card
            val pending = state.pendingApproval
            val approvalCard = panelApprovalCard
            if (approvalCard != null) {
                if (pending == null) {
                    approvalCard.visibility = View.GONE
                } else {
                    approvalCard.visibility = View.VISIBLE
                    panelApprovalTitleView?.text = pending.actionTitle
                    panelApprovalDescView?.text = pending.consequences
                    renderApprovalButtons(pending)
                }
            }

            panelExpandBtn?.text = if (state.panelExpanded) "⤡" else "⤢"
            panelMicBtn?.text = when (state.voice.state) {
                com.opendroid.ai.core.voice.AudioSessionState.LISTENING -> getString(R.string.ame_edge_listening)
                com.opendroid.ai.core.voice.AudioSessionState.SPEAKING -> getString(R.string.ame_edge_interrupt)
                else -> getString(R.string.ame_edge_speak)
            }

            val showMascot = shouldShowPanel && cfg.liveMascot && state.panelExpanded
            panelCanvasView?.setRenderActive(showMascot, assetStore, lovqController)
            panelCanvasView?.visibility = if (showMascot) View.VISIBLE else View.GONE
            panelWaveView?.updateWave(shouldShowPanel, state.audioAmplitude, state.activity, reduced)
        }
    }

    private object ViewGroupLayoutParamsWrapHelper {
        const val WRAP_CONTENT = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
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
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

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
        val touchH = dp(maxOf(56f, cfg.handleSizeDp + 16f))
        val maxTop = (dm.heightPixels - touchH - dp(24f)).coerceAtLeast(dp(48f))
        val topY = ((dm.heightPixels * (cfg.verticalBiasPct / 100f)) - touchH / 2f).toInt().coerceIn(dp(24f), maxTop)
        return WindowManager.LayoutParams(
            dp(28f),
            touchH,
            dp(cfg.handleHorizontalInsetDp.toFloat()),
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
        val expanded = lastExperience.panelExpanded
        val panelW = dp(if (expanded) 268f else 240f)
        val grav = if (cfg.side == EdgeSide.LEFT) Gravity.START or Gravity.TOP else Gravity.END or Gravity.TOP
        val maxTop = (dm.heightPixels - dp(460f)).coerceAtLeast(dp(48f))
        val topY = ((dm.heightPixels * (cfg.verticalBiasPct / 100f)) - dp(160f) + dp(cfg.panelVerticalOffsetDp.toFloat()))
            .toInt()
            .coerceIn(dp(36f), maxTop)
        return WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            dp(cfg.panelHorizontalOffsetDp.toFloat()),
            topY,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = grav
        }
    }

    private fun pillBackground(fillColor: Int, strokeColor: Int, radiusDp: Float = 14f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(1, strokeColor)
        }

    private fun renderApprovalButtons(pending: PendingEdgeApproval) {
        val row = panelApprovalActionsRow ?: return
        row.removeAllViews()
        row.orientation = if (pending.disambiguationOptions.isNotEmpty()) {
            LinearLayout.VERTICAL
        } else {
            LinearLayout.HORIZONTAL
        }

        if (pending.disambiguationOptions.isNotEmpty()) {
            for ((label, pkg) in pending.disambiguationOptions) {
                val btn = TextView(this).apply {
                    text = label
                    setTextColor(0xFF0E0F12.toInt())
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                    background = pillBackground(0xFFF2F3F7.toInt(), 0xFFFFFFFF.toInt(), 12f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6f) }
                    setOnClickListener {
                        experienceController.selectDisambiguatedApp(
                            candidatePackage = pkg,
                            candidateLabel = label,
                            rememberChoice = false
                        )
                    }
                }
                row.addView(btn)
            }
            val denyBtn = TextView(this).apply {
                text = getString(R.string.ame_edge_cancel)
                setTextColor(0xFFD0D2DA.toInt())
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = pillBackground(0xFF1D1F24.toInt(), 0xFF393C44.toInt(), 12f)
                setOnClickListener { experienceController.denyPendingAction() }
            }
            row.addView(denyBtn)
            return
        }

        fun makeActionChip(label: String, primary: Boolean, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(if (primary) 0xFF0E0F12.toInt() else 0xFFE6E8EE.toInt())
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", if (primary) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                background = if (primary) {
                    pillBackground(0xFFF4F5F8.toInt(), 0xFFFFFFFF.toInt(), 11f)
                } else {
                    pillBackground(0xFF1E2026.toInt(), 0xFF3B3E47.toInt(), 11f)
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4f)
                }
                setOnClickListener { onClick() }
            }
        }

        row.addView(makeActionChip(getString(R.string.ame_edge_allow), primary = true) {
            experienceController.allowPendingActionOnce()
        })
        if (pending.allowRemember) {
            row.addView(makeActionChip(getString(R.string.ame_edge_remember), primary = false) {
                experienceController.rememberPendingAction()
            })
        }
        row.addView(makeActionChip(getString(R.string.ame_edge_deny), primary = false) {
            experienceController.denyPendingAction()
        })
    }

    private fun buildPanelView(cfg: AoraEdgeConfig): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(280f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                setColor(0xF70D0E10.toInt())
                cornerRadius = dp(24f).toFloat()
                setStroke(1, 0xFF33363E.toInt())
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = getString(R.string.ame_edge_brand)
            setTextColor(0xFFF5F6FA.toInt())
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setOnClickListener { openMainAppFromOverlay(openSettings = false) }
        }
        val stateBadge = TextView(this).apply {
            text = getString(R.string.ame_edge_ready)
            setTextColor(0xFFB4B7C2.toInt())
            textSize = 9f
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.06f
            setPadding(dp(8f), 0, dp(4f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        }
        panelStateLabel = stateBadge

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            setTextColor(0xFFDADCE4.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            minWidth = dp(28f)
            minHeight = dp(28f)
            contentDescription = "Open Settings"
            setOnClickListener {
                experienceController.onEdgePanelMinimize()
                openMainAppFromOverlay(openSettings = true, settingsCategory = "EDGE")
            }
        }
        val expandBtn = TextView(this).apply {
            text = "⤡"
            setTextColor(0xFFDADCE4.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            minWidth = dp(28f)
            minHeight = dp(28f)
            contentDescription = "Toggle Compact or Expanded"
            setOnClickListener { experienceController.togglePanelExpanded() }
        }
        panelExpandBtn = expandBtn

        val closeBtn = TextView(this).apply {
            text = getString(R.string.ame_edge_close)
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
            minWidth = dp(28f)
            minHeight = dp(28f)
            contentDescription = "Minimize Panel"
            setOnClickListener { experienceController.onEdgePanelMinimize() }
        }
        header.addView(title)
        header.addView(stateBadge)
        header.addView(settingsBtn)
        header.addView(expandBtn)
        header.addView(closeBtn)
        root.addView(header)

        val portraitFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(88f)).apply {
                topMargin = dp(4f)
            }
        }
        val portrait = EdgeMascotPortraitView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        panelCanvasView = portrait
        portraitFrame.addView(portrait)
        root.addView(portraitFrame)

        val wave = EdgeWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(22f))
        }
        panelWaveView = wave
        root.addView(wave)

        val tasksLbl = TextView(this).apply {
            visibility = View.GONE
            setTextColor(0xFF90939C.toInt())
            textSize = 8.5f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, dp(2f), 0, dp(2f))
        }
        panelTasksLabel = tasksLbl
        root.addView(tasksLbl)

        val transcriptLbl = TextView(this).apply {
            visibility = View.GONE
            setTextColor(0xFFE6E8EF.toInt())
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = pillBackground(0xFF15171C.toInt(), 0xFF282B33.toInt(), 12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4f) }
        }
        panelTranscriptView = transcriptLbl
        root.addView(transcriptLbl)

        val actionStatusLbl = TextView(this).apply {
            visibility = View.GONE
            setTextColor(0xFFB7BCC8.toInt())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(dp(4f), dp(4f), dp(4f), dp(2f))
        }
        panelActionStatusView = actionStatusLbl
        root.addView(actionStatusLbl)

        val replyScroll = ScrollView(this).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(92f)
            ).apply { topMargin = dp(6f) }
        }
        val replyText = TextView(this).apply {
            setTextColor(0xFFE0E2E8.toInt())
            textSize = 12.5f
            setLineSpacing(dp(2f).toFloat(), 1.15f)
            setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
        }
        replyScroll.addView(replyText)
        panelReplyScroll = replyScroll
        panelReplyView = replyText
        root.addView(replyScroll)

        // Inline Action Permission & Disambiguation Card
        val approvalCard = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            background = pillBackground(0xFF17191F.toInt(), 0xFF3E424D.toInt(), 14f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8f) }
        }
        val approvalTitle = TextView(this).apply {
            setTextColor(0xFFF6F7FB.toInt())
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val approvalDesc = TextView(this).apply {
            setTextColor(0xFFA8ACB8.toInt())
            textSize = 10.5f
            setPadding(0, dp(2f), 0, dp(8f))
        }
        val approvalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        panelApprovalTitleView = approvalTitle
        panelApprovalDescView = approvalDesc
        panelApprovalActionsRow = approvalRow
        approvalCard.addView(approvalTitle)
        approvalCard.addView(approvalDesc)
        approvalCard.addView(approvalRow)
        panelApprovalCard = approvalCard
        root.addView(approvalCard)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        val micBtn = TextView(this).apply {
            text = getString(R.string.ame_edge_speak)
            setTextColor(0xFF0E0F12.toInt())
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = pillBackground(0xFFF2F3F7.toInt(), 0xFFFFFFFF.toInt(), 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginEnd = dp(6f)
            }
            setOnClickListener {
                val hasMic = ContextCompat.checkSelfPermission(
                    this@AoraEdgeOverlayService,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    openMainAppFromOverlay(openSettings = true, settingsCategory = "PERMISSIONS")
                } else {
                    experienceController.onEdgeHandleTap()
                }
            }
        }
        panelMicBtn = micBtn
        val stopBtn = TextView(this).apply {
            text = getString(R.string.ame_edge_stop)
            setTextColor(0xFFEEEEEE.toInt())
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = pillBackground(0xFF1D1F25.toInt(), 0xFF393D47.toInt(), 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
            alphaInt = when (activity) {
                EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING -> 235
                EdgeActivityLighting.ECHO -> maxOf(baseAlpha, 175)
                else -> baseAlpha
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

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && w > 0 && h > 0) {
                systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, w, h))
            }
        }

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
        private val drawer = LumenRenderer.CanvasDrawer()
        private val smoother = LumenSignalSmoother()
        private var displayCorners: LumenDisplayCorners? = null
        private var activity = EdgeActivityLighting.IDLE
        private var config = AoraEdgeConfig()
        private var rawAmp = 0f
        private var vadActive = false
        private var smoothedAudio = 0f
        private var reducedMotion = false
        private var running = false
        private var startedMs = 0L
        private var lastTransitionNonce = -1L

        private fun refreshCorners() {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w > 0f && h > 0f) {
                displayCorners = LumenDisplayCorners.resolveFromWindow(
                    context = context,
                    windowInsets = rootWindowInsets,
                    widthPx = w,
                    heightPx = h,
                    density = resources.displayMetrics.density
                )
            }
        }

        fun refreshCornersFromConfig() {
            displayCorners = null
            requestApplyInsets()
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            refreshCorners()
        }

        override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
            displayCorners = if (width > 0 && height > 0) {
                LumenDisplayCorners.resolveFromWindow(
                    context = context,
                    windowInsets = insets,
                    widthPx = width.toFloat(),
                    heightPx = height.toFloat(),
                    density = resources.displayMetrics.density
                )
            } else {
                null
            }
            return super.onApplyWindowInsets(insets)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            refreshCorners()
        }

        fun updateLumenState(
            next: EdgeActivityLighting,
            rawAudioAmp: Float,
            vadActive: Boolean,
            cfg: AoraEdgeConfig,
            reduced: Boolean,
            transitionNonce: Long
        ) {
            val stateChanged = activity != next || transitionNonce != lastTransitionNonce
            activity = next
            config = cfg
            rawAmp = rawAudioAmp
            this.vadActive = vadActive
            reducedMotion = reduced
            smoothedAudio = smoother.updateAudio(rawAudioAmp, cfg.audioSensitivity, vadActive)

            if (stateChanged) {
                lastTransitionNonce = transitionNonce
                startedMs = SystemClock.uptimeMillis()
            }

            if (reduced) {
                stopLoop()
                invalidate()
            } else if (!running) {
                running = true
                if (startedMs == 0L) startedMs = SystemClock.uptimeMillis()
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun stopAndHide() {
            stopLoop()
            smoother.reset()
            visibility = View.GONE
        }

        fun stopLoop() {
            if (running) {
                running = false
                Choreographer.getInstance().removeFrameCallback(this)
            }
        }

        override fun onDetachedFromWindow() {
            stopLoop()
            super.onDetachedFromWindow()
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running || visibility != VISIBLE) return
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val corners = displayCorners ?: LumenDisplayCorners.resolveFromWindow(
                context = context,
                windowInsets = rootWindowInsets,
                widthPx = w,
                heightPx = h,
                density = resources.displayMetrics.density
            ).also { displayCorners = it }

            smoothedAudio = smoother.updateAudio(rawAmp, config.audioSensitivity, vadActive)
            val elapsedMs = (SystemClock.uptimeMillis() - startedMs).coerceAtLeast(0L)
            val frame = LumenRenderer.computeFrame(
                activity = activity,
                elapsedMs = elapsedMs,
                smoothedAudioAmp = smoothedAudio,
                vadActive = vadActive,
                config = config,
                reducedMotion = reducedMotion,
                smoother = smoother
            )
            if (frame.isInvisible && !frame.needsContinuousFrames) {
                stopLoop()
                visibility = GONE
                return
            }
            drawer.draw(
                canvas = canvas,
                width = w,
                height = h,
                corners = corners,
                density = resources.displayMetrics.density,
                config = config,
                frame = frame
            )
            if (!frame.needsContinuousFrames && !reducedMotion) {
                stopLoop()
            }
        }
    }

    private inner class EdgeWaveView(context: Context) : View(context), Choreographer.FrameCallback {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFDDDDDD.toInt()
        }
        private val barRect = RectF()
        private var amp = 0f
        private var active = false
        private var animRunning = false
        private var startedMs = 0L
        private val barWeights = floatArrayOf(0.28f, 0.55f, 0.85f, 0.42f, 0.72f, 1f, 0.48f, 0.78f, 0.92f, 0.52f)

        fun updateWave(visible: Boolean, audioAmp: Float, activity: EdgeActivityLighting, reduced: Boolean) {
            amp = if (reduced) 0.3f else when (activity) {
                EdgeActivityLighting.LISTENING, EdgeActivityLighting.SPEAKING -> maxOf(0.22f, audioAmp)
                EdgeActivityLighting.THINKING, EdgeActivityLighting.WORKING -> 0.38f
                EdgeActivityLighting.ECHO -> 0.20f
                else -> 0.14f
            }
            active = visible
            val shouldAnimate = visible && !reduced && (
                activity == EdgeActivityLighting.LISTENING ||
                    activity == EdgeActivityLighting.SPEAKING ||
                    activity == EdgeActivityLighting.THINKING ||
                    activity == EdgeActivityLighting.WORKING
                )
            if (shouldAnimate && !animRunning) {
                animRunning = true
                startedMs = SystemClock.uptimeMillis()
                Choreographer.getInstance().postFrameCallback(this)
            } else if (!shouldAnimate && animRunning) {
                animRunning = false
                Choreographer.getInstance().removeFrameCallback(this)
            }
            if (visible) invalidate()
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!animRunning || !active || visibility != VISIBLE) {
                animRunning = false
                return
            }
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun onDetachedFromWindow() {
            animRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
            super.onDetachedFromWindow()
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
            val t = (SystemClock.uptimeMillis() - startedMs) / 1000f
            for (i in 0 until count) {
                val mod = if (animRunning) 0.65f + 0.35f * abs(sin(t * 5.2f + i * 0.68f)) else 1f
                val h = (barWeights[i] * amp * mod * maxHalfH).coerceAtLeast(dp(2f).toFloat())
                val x = startX + i * (barW + gap)
                barRect.set(x, midY - h, x + barW, midY + h)
                canvas.drawRoundRect(barRect, barW, barW, barPaint)
            }
        }
    }

    private fun openMainAppFromOverlay(openSettings: Boolean = false, settingsCategory: String? = null) {
        if (openSettings) {
            AoraOverlayNavigationBridge.requestSettings(categoryName = settingsCategory)
        }
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (openSettings) {
                    putExtra(MainActivity.EXTRA_EDGE_DESTINATION, "settings")
                    if (!settingsCategory.isNullOrBlank()) {
                        putExtra(MainActivity.EXTRA_EDGE_CATEGORY, settingsCategory)
                    }
                }
            }
            startActivity(intent)
        }
    }

    private inner class EdgeMascotPortraitView(context: Context) : View(context), Choreographer.FrameCallback {
        private var assetsRef: LovqAssetStore? = null
        private var ctrlRef: LovqSharedController? = null
        private var active = false
        private var painter: LovqCanvasPainter? = null
        private val fadePaint = Paint()
        private var lastFadeH = -1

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
            if (height > 0 && lastFadeH != height) {
                lastFadeH = height
                fadePaint.shader = LinearGradient(
                    0f, height * 0.72f, 0f, height.toFloat(),
                    0x00101012, 0xF5101012.toInt(),
                    Shader.TileMode.CLAMP
                )
            }
            if (height > 0) {
                canvas.drawRect(0f, height * 0.72f, width.toFloat(), height.toFloat(), fadePaint)
            }
        }
    }
}
