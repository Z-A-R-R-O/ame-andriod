package com.opendroid.ai.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.toColorInt
import com.opendroid.ai.R
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import android.os.Build
import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@AndroidEntryPoint
class OpenDroidAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var agentLoop: AgentLoop

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var audioSessionCoordinator: AudioSessionCoordinator

    @Inject
    lateinit var nodeTraversal: AccessibilityNodeTraversal

    @Inject
    lateinit var habitRoutineEngine: dagger.Lazy<com.opendroid.ai.core.routine.HabitRoutineEngine>

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var windowManager: WindowManager? = null
    private var floatingView: FloatingWidgetView? = null
    private var touchTargetView: TouchTargetView? = null
    private var isButtonAdded = false
    private var isDeviceLocked = false
    private var showFloatingButtonSetting = false
    private val imeSubmitLabels = listOf("search", "go", "send", "done", "submit", "ok", "enter")

    /**
     * BroadcastReceiver that tracks device lock/unlock state.
     * Hides the floating button when the device is locked to prevent
     * unintended interaction from the lock screen.
     */
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isDeviceLocked = true
                    refreshFloatingButtonVisibility()
                }
                Intent.ACTION_USER_PRESENT -> {
                    // ACTION_USER_PRESENT is broadcast when the user unlocks the device
                    isDeviceLocked = false
                    refreshFloatingButtonVisibility()
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Screen turned on but may still be locked; check KeyguardManager
                    val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    isDeviceLocked = keyguardManager?.isKeyguardLocked == true
                    refreshFloatingButtonVisibility()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        // Initialize lock state
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        isDeviceLocked = keyguardManager?.isKeyguardLocked == true

        // Register receiver for screen on/off/unlock events
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenStateReceiver, filter)

        serviceScope.launch {
            settingsRepository.llmConfig
                .map { it.showFloatingButton }
                .collectLatest { show ->
                    showFloatingButtonSetting = show
                    refreshFloatingButtonVisibility()
                }
        }

        serviceScope.launch {
            agentLoop.agentState.collectLatest { state ->
                floatingView?.updateAgentState(state)
            }
        }

        serviceScope.launch {
            audioSessionCoordinator.snapshot.collectLatest { snap ->
                floatingView?.updateAudioState(snap.state)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank() && pkg != packageName) {
                habitRoutineEngine.get().recordAppOpen(pkg)
            }
        }
    }

    override fun onInterrupt() {
        // Handle interruption
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
            // Receiver may not have been registered
        }
        serviceScope.cancel()
        removeFloatingButton()
        instance = null
    }

    /**
     * Refreshes the floating button visibility based on both the user setting
     * and the device lock state. The button is only shown when the setting is
     * enabled AND the device is unlocked.
     */
    private fun refreshFloatingButtonVisibility() {
        if (showFloatingButtonSetting && !isDeviceLocked) {
            addFloatingButton()
        } else {
            removeFloatingButton()
        }
    }

    private fun addFloatingButton() {
        if (isButtonAdded) return

        if (windowManager == null) {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }

        val view = FloatingWidgetView(this)
        view.updateAgentState(agentLoop.agentState.value)
        view.updateAudioState(audioSessionCoordinator.snapshot.value.state)
        floatingView = view

        // Draw layer: renders the icon, including its animated glow, which can reach the
        // full edge of this 64dp box. It is deliberately not touchable (FLAG_NOT_TOUCHABLE):
        // without that, the transparent margin around the visible icon (the box is a square,
        // the icon is a circle inscribed in it) would swallow taps meant for whatever app is
        // underneath. See #107.
        val params = WindowManager.LayoutParams(
            dpToPx(64),
            dpToPx(64),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 300
        }

        // Touch layer: an invisible window sized and centered to match the icon's static
        // footprint (matches the inset used in FloatingWidgetView.onDraw's radius calc), kept
        // in lockstep with the draw layer's position. This is the only part of the widget that
        // is actually touchable, so a tap or drag has to land on the visible icon to be caught
        // by the widget at all — everywhere else in the old 64dp square now falls through to
        // whatever is underneath, same as if the widget weren't there.
        val touchTarget = TouchTargetView(this)
        touchTargetView = touchTarget

        val touchInset = dpToPx(8)
        val touchParams = WindowManager.LayoutParams(
            dpToPx(64) - 2 * touchInset,
            dpToPx(64) - 2 * touchInset,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = params.x + touchInset
            y = params.y + touchInset
        }

        touchTarget.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isClick = false
            private val touchSlop = 10f
            private val longPressRunnable = Runnable {
                isClick = false
                triggerMicrophoneAction()
            }

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isClick = true
                        touchTarget.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                            if (isClick) {
                                isClick = false
                                touchTarget.removeCallbacks(longPressRunnable)
                            }
                        }
                        params.x = initialX + dx.toInt()
                        params.y = initialY + dy.toInt()

                        val displayMetrics = resources.displayMetrics
                        val screenWidth = displayMetrics.widthPixels
                        val screenHeight = displayMetrics.heightPixels
                        params.x = params.x.coerceIn(0, screenWidth - params.width)
                        params.y = params.y.coerceIn(0, screenHeight - params.height)

                        touchParams.x = params.x + touchInset
                        touchParams.y = params.y + touchInset

                        try {
                            windowManager?.updateViewLayout(view, params)
                            windowManager?.updateViewLayout(touchTarget, touchParams)
                        } catch (e: Exception) {
                            // View might have been removed
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        touchTarget.removeCallbacks(longPressRunnable)
                        if (isClick) {
                            touchTarget.performClick()
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        touchTarget.removeCallbacks(longPressRunnable)
                        return true
                    }
                }
                return false
            }
        })

        try {
            windowManager?.addView(view, params)
            windowManager?.addView(touchTarget, touchParams)
            isButtonAdded = true
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                windowManager?.removeView(view)
            } catch (removeError: Exception) {
                // Ignore: view may not have been added.
            }
            try {
                windowManager?.removeView(touchTarget)
            } catch (removeError: Exception) {
                // Ignore: view may not have been added.
            }
            floatingView = null
            touchTargetView = null
        }
    }

    private fun removeFloatingButton() {
        if (!isButtonAdded) return
        try {
            floatingView?.let { windowManager?.removeView(it) }
            touchTargetView?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            floatingView = null
            touchTargetView = null
            isButtonAdded = false
        }
    }

    private fun triggerMicrophoneAction() {
        val intent = Intent(this, OpenDroidService::class.java).apply {
            action = OpenDroidService.ACTION_TRIGGER_RECORD
        }
        try {
            startForegroundService(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun openMainActivityAction() {
        val intent = Intent(this, com.opendroid.ai.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun dpToPx(dp: Float): Float {
        return dp * resources.displayMetrics.density
    }

    private fun dpToPx(dp: Int): Int {
        return Math.round(dp * resources.displayMetrics.density)
    }

    /**
     * The invisible window that actually receives touches for the floating widget, sized to
     * just the icon's footprint (see [addFloatingButton]). Given its own named type — rather
     * than plain [android.view.View] — so it draws the same treatment [FloatingWidgetView]
     * already gets from the Lint `StaticFieldLeak` check.
     */
    private inner class TouchTargetView(context: Context) : View(context) {
        override fun performClick(): Boolean {
            super.performClick()
            openMainActivityAction()
            return true
        }
    }

    enum class FloatingPresenceMode {
        IDLE,
        LISTENING,
        THINKING,
        SPEAKING,
        INTERRUPTED
    }

    /**
     * Minimalist circular AURA presence indicator for floating accessibility mode,
     * centered with the official AME monochrome butterfly silhouette.
     */
    inner class FloatingWidgetView(context: Context) : View(context) {

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val butterflySourcePath: Path by lazy {
            androidx.core.graphics.PathParser.createPathFromPathData(AME_BUTTERFLY_PATH_24)
        }
        private val butterflyTransformedPath = Path()
        private val butterflyMatrix = Matrix()
        private var cachedWidth = -1
        private var cachedHeight = -1
        private var breathPhase = 0.25f
        private var agentState: AgentState = AgentState.Idle
        private var audioState: AudioSessionState = AudioSessionState.DISABLED
        private var presenceMode: FloatingPresenceMode = FloatingPresenceMode.IDLE

        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { animation ->
                breathPhase = animation.animatedValue as Float
                invalidate()
            }
        }

        fun updateAgentState(newState: AgentState) {
            if (agentState == newState) return
            agentState = newState
            recomputeMode()
        }

        fun updateAudioState(newAudioState: AudioSessionState) {
            if (audioState == newAudioState) return
            audioState = newAudioState
            recomputeMode()
        }

        private fun recomputeMode() {
            val next = when {
                audioState == AudioSessionState.INTERRUPTED -> FloatingPresenceMode.INTERRUPTED
                audioState == AudioSessionState.LISTENING ||
                    audioState == AudioSessionState.WAKE_DETECTED ||
                    agentState is AgentState.Listening -> FloatingPresenceMode.LISTENING
                audioState == AudioSessionState.SPEAKING ||
                    agentState is AgentState.Speaking -> FloatingPresenceMode.SPEAKING
                audioState == AudioSessionState.THINKING ||
                    audioState == AudioSessionState.TRANSCRIBING ||
                    agentState is AgentState.Thinking ||
                    agentState is AgentState.ExecutingPlan -> FloatingPresenceMode.THINKING
                else -> FloatingPresenceMode.IDLE
            }
            if (presenceMode == next) return
            presenceMode = next

            animator.cancel()
            when (presenceMode) {
                FloatingPresenceMode.THINKING -> animator.duration = 1150L
                FloatingPresenceMode.LISTENING -> animator.duration = 1400L
                FloatingPresenceMode.SPEAKING -> animator.duration = 900L
                FloatingPresenceMode.INTERRUPTED -> animator.duration = 1800L
                FloatingPresenceMode.IDLE -> animator.duration = 2800L
            }
            if (isAttachedToWindow && presenceMode != FloatingPresenceMode.IDLE) {
                animator.start()
            } else {
                breathPhase = 0.2f
            }
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (presenceMode != FloatingPresenceMode.IDLE) {
                animator.start()
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            animator.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val maxRadius = (minOf(width, height) / 2f) - dpToPx(6f)
            if (maxRadius <= 0f) return

            val accentColor = when (presenceMode) {
                FloatingPresenceMode.IDLE -> "#64748B".toColorInt()        // Serene slate
                FloatingPresenceMode.LISTENING -> "#60A5FA".toColorInt()   // Soft AURA cobalt
                FloatingPresenceMode.THINKING -> "#818CF8".toColorInt()    // Soft indigo
                FloatingPresenceMode.SPEAKING -> "#34D399".toColorInt()    // Calm emerald
                FloatingPresenceMode.INTERRUPTED -> "#F59E0B".toColorInt() // Warm amber
            }

            // Soft subtle ambient halo when active (no heavy glowing borders).
            if (presenceMode != FloatingPresenceMode.IDLE) {
                haloPaint.color = accentColor
                haloPaint.alpha = (22 + (breathPhase * 22)).toInt()
                canvas.drawCircle(cx, cy, maxRadius * (0.86f + breathPhase * 0.12f), haloPaint)
            }

            // Obsidian frosted disc matching the official AME adaptive background.
            val discRadius = maxRadius * 0.74f
            fillPaint.color = "#0C0D12".toColorInt()
            fillPaint.alpha = 240
            canvas.drawCircle(cx, cy, discRadius, fillPaint)

            // Fine hairline circular ring.
            strokePaint.color = accentColor
            strokePaint.strokeWidth = dpToPx(1.5f)
            strokePaint.alpha = if (presenceMode == FloatingPresenceMode.IDLE) 135 else 220
            canvas.drawCircle(cx, cy, discRadius, strokePaint)

            if (cachedWidth != width || cachedHeight != height) {
                cachedWidth = width
                cachedHeight = height
                val targetSize = discRadius * 1.15f
                val scale = targetSize / 24f
                butterflyMatrix.reset()
                butterflyMatrix.postScale(scale, scale)
                butterflyMatrix.postTranslate(cx - (12f * scale), cy - (12f * scale))
                butterflySourcePath.transform(butterflyMatrix, butterflyTransformedPath)
            }

            fillPaint.color = if (presenceMode == FloatingPresenceMode.IDLE) {
                "#F5F5F7".toColorInt()
            } else {
                accentColor
            }
            fillPaint.alpha = if (presenceMode == FloatingPresenceMode.IDLE) 232 else 255
            canvas.drawPath(butterflyTransformedPath, fillPaint)
        }
    }

    // --- Node Automation Methods ---

    fun findAndClick(text: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        return nodeTraversal.findAndClick(rootNode, text)
    }

    fun findAndClickById(viewId: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val nodes = rootNode.findAccessibilityNodeInfosByViewId(viewId)
        for (node in nodes) {
            if (node.isClickable) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                node.recycle()
                return true
            }
            var parent = node.parent
            while (parent != null) {
                if (parent.isClickable) {
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    parent.recycle()
                    node.recycle()
                    return true
                }
                parent = parent.parent
            }
            node.recycle()
        }
        return false
    }

    fun findAndType(searchText: String, content: String): Boolean =
        findAndTypeOutcome(searchText, content).typed

    fun findAndTypeOutcome(searchText: String, content: String): TypeOutcome {
        val rootNode = rootInActiveWindow ?: return TypeOutcome.NOT_FOUND
        return nodeTraversal.findAndType(rootNode, searchText, content)
    }

    fun findAndTypeById(viewId: String, content: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val nodes = rootNode.findAccessibilityNodeInfosByViewId(viewId)
        for (node in nodes) {
            if (node.isEditable) {
                val arguments = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, content)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                node.recycle()
                return true
            }
            node.recycle()
        }
        return false
    }

    /**
     * Performs the IME 'enter/search/go' action on the currently focused editable
     * field — used to submit a search box after TYPE_TEXT/TYPE_ID types into it.
     * Uses AccessibilityNodeInfo.ACTION_IME_ENTER on API 30+ (the only reliable way
     * to trigger the IME action programmatically). On older API levels — or if that
     * fails — falls back to tapping a nearby clickable control whose label reads like
     * a submit action ("search", "go", "send", "done", "submit", "ok", "enter").
     */
    fun performImeEnter(): Boolean {
        val focusedNode = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val success = if (focusedNode != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    false
                }
            } finally {
                focusedNode.recycle()
            }
        } else {
            false
        }
        return success || performSubmitFallback()
    }

    private fun performSubmitFallback(): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val result = nodeTraversal.findAndClickSubmitControl(rootNode, imeSubmitLabels)
        rootNode.recycle()
        return result
    }

    fun performScroll(forward: Boolean): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val success = performScrollOnNode(rootNode, action)
        rootNode.recycle()
        return success
    }

    private fun performScrollOnNode(node: AccessibilityNodeInfo, action: Int): Boolean {
        if (node.isScrollable) {
            return node.performAction(action)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (performScrollOnNode(child, action)) {
                child.recycle()
                return true
            }
            child.recycle()
        }
        return false
    }

    // --- Gesture Automation Methods (Coordinate Taps) ---

    fun clickCoordinates(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 100)
        val gesture = GestureDescription.Builder().apply {
            addStroke(stroke)
        }.build()

        return dispatchGesture(gesture, null, null)
    }

    // --- Screen Text Extraction ---

    fun getScreenText(): String {
        val rootNode = rootInActiveWindow ?: return ""
        val text = nodeTraversal.screenText(rootNode)
        rootNode.recycle()
        return text
    }

    suspend fun takeScreenshotAndEncode(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        return suspendCoroutine { continuation ->
            try {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshotResult: ScreenshotResult) {
                            try {
                                val hardwareBuffer = screenshotResult.hardwareBuffer
                                val colorSpace = screenshotResult.colorSpace
                                val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                if (bitmap == null) {
                                    continuation.resume(null)
                                    return
                                }
                                val softwareBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                bitmap.recycle()
                                hardwareBuffer.close()

                                if (softwareBitmap == null) {
                                    continuation.resume(null)
                                    return
                                }

                                val outputStream = ByteArrayOutputStream()
                                softwareBitmap.compress(Bitmap.CompressFormat.JPEG, 70, outputStream)
                                val byteArray = outputStream.toByteArray()
                                val base64String = Base64.encodeToString(byteArray, Base64.NO_WRAP)
                                softwareBitmap.recycle()
                                continuation.resume(base64String)
                            } catch (e: Exception) {
                                e.printStackTrace()
                                continuation.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            continuation.resume(null)
                        }
                    }
                )
            } catch (e: Exception) {
                e.printStackTrace()
                continuation.resume(null)
            }
        }
    }

    companion object {
        private const val AME_BUTTERFLY_PATH_24 =
            "M20.63,3.41L20.78,3.39L20.89,3.43L21.07,3.7L21.3,4.32L21.48,5.24L21.57,6.05L21.57,7.22L21.48,8.02L21.32,8.68L21.01,9.45L20.74,9.89L20.37,10.35L19.57,11.12L17.67,12.68L17.73,12.68L18.72,12.16L19.64,11.79L19.97,11.72L20.23,11.7L20.4,11.76L20.49,11.87L20.54,12.09L20.53,12.42L20.31,13.59L19.95,14.99L19.57,16.09L19.14,17.04L18.63,17.81L18.09,18.36L17.48,18.73L17.07,18.87L16.78,18.93L15.87,18.97L14.84,18.88L13.39,18.61L13.64,19.24L13.84,19.93L13.89,20.45L13.87,20.56L13.81,20.6L13.67,20.49L11.95,18.74L11.56,18.39L11.18,18.19L10.48,18.0L10.26,17.86L10.14,17.73L10.04,17.55L9.93,17.1L9.6,16.99L9.12,16.93L8.83,16.96L8.28,17.16L8.19,17.15L8.17,17.01L8.28,16.87L8.46,16.76L8.68,16.69L9.2,16.67L9.49,16.72L9.89,16.86L9.95,16.85L9.93,16.82L9.54,16.38L9.2,16.07L7.58,14.82L6.67,14.05L5.9,13.31L5.2,12.53L4.31,11.36L3.51,10.11L2.81,8.76L2.59,8.21L2.45,7.73L2.42,7.33L2.47,7.25L2.56,7.25L3.63,8.04L6.16,9.66L7.04,10.34L7.58,10.86L8.29,11.69L9.03,12.82L9.69,14.11L10.7,16.28L10.71,16.16L10.36,14.62L10.25,13.7L10.25,13.15L10.29,12.93L10.36,12.79L10.44,12.73L10.59,12.72L10.99,12.9L11.91,13.5L12.49,14.0L12.75,14.3L12.93,14.63L13.06,15.02L13.12,15.49L13.74,13.45L14.33,11.88L15.12,10.19L15.93,8.79L17.09,7.11L18.53,5.35L19.27,4.54L19.87,3.96L20.31,3.59Z"

        @Volatile
        private var instance: OpenDroidAccessibilityService? = null

        fun getInstance(): OpenDroidAccessibilityService? = instance
    }
}
