package com.zerolag.livestudio.streaming.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.DisplayMetrics
import android.util.Log
import android.view.*
import android.widget.*
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.example.R
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

class FloatingControlManager private constructor(private val context: Context) {
    companion object {
        private const val TAG = "FloatingControlManager"
        const val DUAL_MIC_WARNING_TEXT =
            "Dual Mic is off. Enable it in Settings to use mic in two apps."
        const val DUAL_MIC_WARNING_DURATION_MS = 4000L

        internal const val PANEL_WIDTH_DP = 172
        internal const val BUBBLE_SIZE_DP = 34
        internal const val BUBBLE_RESTING_ALPHA = 0.40f
        private const val COLOR_PANEL_BG = "#E6141A2A"
        private const val COLOR_PANEL_BORDER = "#2B3654"
        private const val COLOR_SURFACE = "#1B2338"
        private const val COLOR_SCENE_CONTAINER = "#101624"
        private const val COLOR_PURPLE = "#8B5CF6"
        private const val COLOR_RED = "#EF4444"
        private const val COLOR_RED_BG = "#26EF4444"
        private const val COLOR_TEXT_PRIMARY = "#F1F5F9"
        private const val COLOR_TEXT_SECONDARY = "#94A3B8"
        private const val COLOR_WARNING = "#F59E0B"
        private const val COLOR_WARNING_TEXT = "#FCD34D"
        private const val COLOR_WARNING_BG = "#33F59E0B"
        private const val COLOR_SUCCESS = "#20B878"
        private const val COLOR_SUCCESS_BG = "#2920B878"

        @Volatile
        private var INSTANCE: FloatingControlManager? = null

        fun getInstance(context: Context): FloatingControlManager {
            return INSTANCE ?: synchronized(this) {
                val instance = FloatingControlManager(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var bubbleView: View? = null
    private var panelView: View? = null
    private var warningPillView: View? = null
    private var isBubbleAdded = false
    private var isPanelOpen = false
    private var isWarningPillAdded = false
    private var bubbleObserverJob: Job? = null
    private var panelStateObserverJob: Job? = null

    @Volatile
    var isCaptureSafeNotificationMode: Boolean = false
        private set

    fun isBubbleVisible(): Boolean = isBubbleAdded && bubbleView != null
    fun isPanelShowing(): Boolean = isPanelOpen && panelView != null
    fun isDualMicWarningShowing(): Boolean = isWarningPillAdded && warningPillView != null
    internal fun getPanelViewForTest(): View? = panelView
    internal fun getWarningPillViewForTest(): View? = warningPillView
    internal fun openPanelForTest() = openPanel()

    private val prefs = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
    private var posX = prefs.getInt("bubble_x", 0)
    private var posY = prefs.getInt("bubble_y", 300)

    private val inactivityHandler = Handler(Looper.getMainLooper())
    private val inactivityRunnable = Runnable {
        closePanel()
    }
    private val warningHideRunnable = Runnable {
        fadeOutAndRemoveWarningPill()
    }
    private val warningForceCleanupRunnable = Runnable {
        removeWarningPillWindowOnly()
    }

    private fun resetInactivityTimer() {
        inactivityHandler.removeCallbacks(inactivityRunnable)
        inactivityHandler.postDelayed(inactivityRunnable, 4000L)
    }

    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private var displayListener: DisplayManager.DisplayListener? = null
    private var bubbleParamsRef: WindowManager.LayoutParams? = null
    private var panelParamsRef: WindowManager.LayoutParams? = null
    private var warningPillParamsRef: WindowManager.LayoutParams? = null

    private fun getRealScreenSize(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.maximumWindowMetrics.bounds
                bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
            }
        } catch (_: Exception) {
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    fun isFlagSecureEnabled(): Boolean {
        val bubbleHasSecure = ((bubbleParamsRef?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE) != 0
        val panelHasSecure = ((panelParamsRef?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE) != 0
        return bubbleHasSecure || panelHasSecure
    }

    internal fun createBubbleLayoutParams(x: Int, y: Int, sizePx: Int): WindowManager.LayoutParams {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            sizePx,
            sizePx,
            x,
            y,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    internal fun createPanelLayoutParams(x: Int, y: Int, widthPx: Int): WindowManager.LayoutParams {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            x,
            y,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    internal fun createDualMicWarningLayoutParams(): WindowManager.LayoutParams {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            0,
            dipToPx(48),
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
    }

    internal fun computePanelPositionForScreen(
        bubbleX: Int,
        bubbleY: Int,
        screenW: Int,
        screenH: Int,
        bubbleSize: Int,
        panelWidth: Int,
        panelHeightEstimate: Int
    ): Pair<Int, Int> {
        val maxPanelX = (screenW - panelWidth).coerceAtLeast(0)
        val maxPanelY = (screenH - panelHeightEstimate).coerceAtLeast(0)
        val gap = dipToPx(8)
        val rawPanelX = if (bubbleX + bubbleSize / 2 < screenW / 2) {
            bubbleX + bubbleSize + gap
        } else {
            bubbleX - panelWidth - gap
        }
        return rawPanelX.coerceIn(0, maxPanelX) to bubbleY.coerceIn(0, maxPanelY)
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                mainHandler.post {
                    val bubble = bubbleView ?: return@post
                    val params = bubbleParamsRef ?: return@post
                    val (screenW, screenH) = getRealScreenSize()
                    val bubbleSize = dipToPx(BUBBLE_SIZE_DP)
                    val maxX = (screenW - bubbleSize).coerceAtLeast(0)
                    val maxY = (screenH - bubbleSize).coerceAtLeast(0)
                    params.x = if (params.x + bubbleSize / 2 < screenW / 2) 0 else maxX
                    params.y = params.y.coerceIn(0, maxY)
                    posX = params.x
                    posY = params.y
                    try {
                        windowManager.updateViewLayout(bubble, params)
                    } catch (_: Exception) {}

                    val panel = panelView
                    val panelParams = panelParamsRef
                    if (isPanelOpen && panel != null && panelParams != null) {
                        val panelW = panel.width.takeIf { it > 0 } ?: dipToPx(PANEL_WIDTH_DP)
                        val panelH = panel.height.takeIf { it > 0 } ?: dipToPx(270)
                        val (newPX, newPY) = computePanelPositionForScreen(
                            bubbleX = posX,
                            bubbleY = posY,
                            screenW = screenW,
                            screenH = screenH,
                            bubbleSize = bubbleSize,
                            panelWidth = panelW,
                            panelHeightEstimate = panelH
                        )
                        panelParams.x = newPX
                        panelParams.y = newPY
                        try {
                            windowManager.updateViewLayout(panel, panelParams)
                        } catch (_: Exception) {}
                    }

                    bubble.post { updateOverlayRect() }
                }
            }
        }
        displayListener = listener
        displayManager.registerDisplayListener(listener, mainHandler)
    }

    private fun unregisterDisplayListener() {
        displayListener?.let {
            try {
                displayManager.unregisterDisplayListener(it)
            } catch (_: Exception) {}
        }
        displayListener = null
    }

    fun show() {
        mainHandler.post {
            try {
                if (prefs.getBoolean("capture_safe_notification_mode", false)) {
                    isCaptureSafeNotificationMode = true
                    dismissOverlayWindowsOnly()
                    Log.i(TAG, "Capture-safe notification controls enabled; keeping floating overlay hidden.")
                    return@post
                }
                isCaptureSafeNotificationMode = false
                if (isBubbleAdded || bubbleView != null) return@post
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !android.provider.Settings.canDrawOverlays(context)) {
                    Log.w(TAG, "Cannot show floating bubble: overlay permission missing")
                    return@post
                }

                val bubbleSize = dipToPx(BUBBLE_SIZE_DP)
                val (screenW, screenH) = getRealScreenSize()
                val maxX = (screenW - bubbleSize).coerceAtLeast(0)
                val maxY = (screenH - bubbleSize).coerceAtLeast(0)
                posX = posX.coerceIn(0, maxX)
                posY = posY.coerceIn(0, maxY)

                val bubble = FrameLayout(context).apply {
                    background = null
                    alpha = BUBBLE_RESTING_ALPHA
                    elevation = 10f
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setOval(0, 0, view.width, view.height)
                        }
                    }
                }

                val bubbleIcon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                bubble.addView(
                    bubbleIcon,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )

                val bubbleMicProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = 0
                    isClickable = false
                    isFocusable = false
                    progressTintList = ColorStateList.valueOf(Color.parseColor(COLOR_PURPLE))
                    progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(COLOR_PANEL_BORDER))
                }
                bubble.addView(
                    bubbleMicProgress,
                    FrameLayout.LayoutParams(
                        dipToPx(18),
                        dipToPx(3),
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    ).apply {
                        bottomMargin = dipToPx(4)
                    }
                )

                // Capture-safe overlay: intentionally omit FLAG_SECURE and CONTENT_SENSITIVITY_SENSITIVE
                // so MediaProjection never injects black rectangles or hides real gameplay.
                val bubbleParams = createBubbleLayoutParams(posX, posY, bubbleSize)
                bubbleParamsRef = bubbleParams

                var initialX = 0
                var initialY = 0
                var initialTouchX = 0f
                var initialTouchY = 0f
                var isDragging = false

                bubble.setOnTouchListener { _, event ->
                    try {
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> {
                                bubble.alpha = 1.0f
                                initialX = bubbleParams.x
                                initialY = bubbleParams.y
                                initialTouchX = event.rawX
                                initialTouchY = event.rawY
                                isDragging = false
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val dx = abs(event.rawX - initialTouchX)
                                val dy = abs(event.rawY - initialTouchY)
                                if (dx > 10 || dy > 10) {
                                    isDragging = true
                                }
                                if (isDragging) {
                                    val (curW, curH) = getRealScreenSize()
                                    val curMaxX = (curW - bubbleSize).coerceAtLeast(0)
                                    val curMaxY = (curH - bubbleSize).coerceAtLeast(0)
                                    bubbleParams.x = (initialX + (event.rawX - initialTouchX).toInt()).coerceIn(0, curMaxX)
                                    bubbleParams.y = (initialY + (event.rawY - initialTouchY).toInt()).coerceIn(0, curMaxY)
                                    try {
                                        windowManager.updateViewLayout(bubble, bubbleParams)
                                        updateOverlayRect()
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Error updating bubble position: ${e.message}", e)
                                    }
                                }
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                if (!isDragging) {
                                    togglePanel()
                                } else {
                                    bubble.alpha = if (isPanelOpen) 1.0f else BUBBLE_RESTING_ALPHA
                                    val (curW, _) = getRealScreenSize()
                                    val midX = curW / 2
                                    val targetX = if (bubbleParams.x + (bubbleSize / 2) < midX) 0 else (curW - bubbleSize).coerceAtLeast(0)
                                    bubbleParams.x = targetX
                                    try {
                                        windowManager.updateViewLayout(bubble, bubbleParams)
                                        posX = bubbleParams.x
                                        posY = bubbleParams.y
                                        prefs.edit().putInt("bubble_x", posX).putInt("bubble_y", posY).apply()
                                        bubble.post { updateOverlayRect() }
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Error snapping bubble: ${e.message}", e)
                                    }
                                }
                                true
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                bubble.alpha = if (isPanelOpen) 1.0f else BUBBLE_RESTING_ALPHA
                                true
                            }
                            else -> false
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in bubble touch listener: ${e.message}", e)
                        false
                    }
                }

                windowManager.addView(bubble, bubbleParams)
                bubbleView = bubble
                isBubbleAdded = true
                registerDisplayListener()
                updateOverlayRect()
                bubble.post { updateOverlayRect() }

                bubbleObserverJob?.cancel()
                bubbleObserverJob = scope.launch {
                    val engine = runCatching { RtmpStreamEngine.getInstance(context) }.getOrNull() ?: return@launch
                    launch {
                        try {
                            combine(engine.micLevel, engine.isMicMuted) { level, muted ->
                                if (muted) 0 else (level.coerceIn(0f, 1f) * 100f).toInt()
                            }.collect { pct ->
                                bubbleMicProgress.progress = pct
                                val barColor = if (pct > 80) COLOR_WARNING else COLOR_PURPLE
                                bubbleMicProgress.progressTintList = ColorStateList.valueOf(
                                    Color.parseColor(barColor)
                                )
                            }
                        } catch (_: Exception) {}
                    }
                    launch {
                        try {
                            engine.networkPolicyNotice.collect { notice ->
                                if (!notice.isNullOrBlank()) {
                                    showTransientNoticePill(notice, accentColorHex = "#FB923C")
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error showing bubble: ${e.message}", e)
            }
        }
    }

    private fun togglePanel() {
        mainHandler.post {
            if (isPanelOpen) {
                closePanel()
            } else {
                openPanel()
            }
        }
    }

    private fun openPanel() {
        if (isPanelOpen || panelView != null) return
        isPanelOpen = true
        resetInactivityTimer()

        val engine = try {
            RtmpStreamEngine.getInstance(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get RtmpStreamEngine: ${e.message}", e)
            isPanelOpen = false
            return
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 14f
            setPadding(dipToPx(10), dipToPx(10), dipToPx(10), dipToPx(10))
            background = createRoundedBackground(
                fillColorHex = COLOR_PANEL_BG,
                cornerDp = 16,
                strokeColorHex = COLOR_PANEL_BORDER,
                strokeDp = 1
            )
        }

        // Close panel when touch events land outside the panel window
        panel.setOnTouchListener { _, event ->
            try {
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    closePanel()
                    true
                } else {
                    resetInactivityTimer()
                    false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling panel touch: ${e.message}", e)
                false
            }
        }

        // Header
        val headerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(COLOR_PURPLE))
            }
        }
        val titleText = TextView(context).apply {
            text = "KU LIVE"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = ImageView(context).apply {
            setImageDrawable(tintedIconDrawable(R.drawable.ic_fp_close, COLOR_TEXT_SECONDARY, iconDp = 16))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Close panel"
            setPadding(dipToPx(4), dipToPx(4), dipToPx(4), dipToPx(4))
            setOnClickListener {
                try {
                    closePanel()
                } catch (e: Exception) {
                    Log.e(TAG, "Error closing panel: ${e.message}", e)
                }
            }
        }
        headerLayout.addView(
            titleDot,
            LinearLayout.LayoutParams(dipToPx(6), dipToPx(6)).apply {
                marginEnd = dipToPx(6)
            }
        )
        headerLayout.addView(titleText)
        headerLayout.addView(closeBtn, LinearLayout.LayoutParams(dipToPx(24), dipToPx(24)))
        panel.addView(headerLayout)

        val statusBannerText = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dipToPx(8), dipToPx(4), dipToPx(8), dipToPx(4))
            visibility = View.GONE
        }
        panel.addView(
            statusBannerText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dipToPx(6)
            }
        )

        val micLevelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val micLabelText = TextView(context).apply {
            text = "Mic 0%"
            setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
            textSize = 11f
            maxLines = 1
        }
        val panelMicBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor(COLOR_PURPLE))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(COLOR_SURFACE))
        }
        micLevelRow.addView(
            micLabelText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dipToPx(6)
            }
        )
        micLevelRow.addView(
            panelMicBar,
            LinearLayout.LayoutParams(0, dipToPx(5), 1f)
        )
        panel.addView(
            micLevelRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dipToPx(6)
            }
        )

        panel.addView(Space(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(6)) })

        val isPausedState = engine.isPaused.value
        val isMicMutedState = engine.isMicMuted.value

        // 1. Mute / Unmute Mic Button (touches ONLY mic mute; leaves internal audio untouched)
        val muteBtn = Button(context)
        fun applyMicButtonStyle(micMuted: Boolean, paused: Boolean) {
            muteBtn.text = if (micMuted) "Mic off" else "Mic"
            styleCompactButton(
                button = muteBtn,
                textSizeSp = 12f,
                fillColorHex = if (micMuted) COLOR_RED_BG else COLOR_SURFACE,
                textColorHex = if (micMuted) COLOR_RED else COLOR_TEXT_PRIMARY,
                strokeColorHex = if (micMuted) COLOR_RED else null,
                startIconRes = if (micMuted) R.drawable.ic_fp_mic_off else R.drawable.ic_fp_mic,
                startIconColorHex = if (micMuted) COLOR_RED else COLOR_PURPLE,
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            )
            muteBtn.isEnabled = !paused
            muteBtn.alpha = if (paused) 0.5f else 1.0f
        }
        applyMicButtonStyle(isMicMutedState, isPausedState)
        muteBtn.setOnClickListener {
            try {
                resetInactivityTimer()
                if (engine.isPaused.value) return@setOnClickListener
                val nextMicMuted = !engine.isMicMuted.value
                engine.setMicMuted(nextMicMuted)
                applyMicButtonStyle(nextMicMuted, false)
            } catch (e: Exception) {
                Log.e(TAG, "Error in mute button click: ${e.message}", e)
            }
        }
        panel.addView(muteBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(36)))

        panel.addView(Space(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(6)) })

        // 2. Pause / Resume Toggle Button
        val pauseBtn = Button(context)
        fun applyPauseButtonStyle(paused: Boolean) {
            pauseBtn.text = if (paused) "Resume" else "Pause"
            styleCompactButton(
                button = pauseBtn,
                textSizeSp = 12f,
                fillColorHex = if (paused) COLOR_PURPLE else COLOR_SURFACE,
                textColorHex = if (paused) "#FFFFFF" else COLOR_TEXT_PRIMARY,
                startIconRes = if (paused) R.drawable.ic_fp_play else R.drawable.ic_fp_pause,
                startIconColorHex = if (paused) "#FFFFFF" else COLOR_TEXT_PRIMARY,
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            )
        }
        applyPauseButtonStyle(isPausedState)
        pauseBtn.setOnClickListener {
            try {
                resetInactivityTimer()
                val nextPaused = !engine.isPaused.value
                engine.setPaused(nextPaused)
                applyPauseButtonStyle(nextPaused)
                applyMicButtonStyle(engine.isMicMuted.value, nextPaused)
            } catch (e: Exception) {
                Log.e(TAG, "Error in pause button click: ${e.message}", e)
            }
        }
        panel.addView(pauseBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(36)))

        panel.addView(Space(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(6)) })

        // 3. In-panel Scene Selector Button + Vertical Scrollable Scene List (no Spinner/Dialog/PopupWindow)
        var currentScenesList = emptyList<SceneEntity>()
        var currentActiveSceneId: Long? = engine.activeSceneId.value
            ?: engine.activeSources.value.firstOrNull()?.sceneId
        var isSceneListExpanded = false

        val sceneBtn = Button(context)
        panel.addView(sceneBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(36)))

        val sceneListLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dipToPx(4), dipToPx(4), dipToPx(4), dipToPx(4))
        }
        val sceneScrollView = ScrollView(context).apply {
            visibility = View.GONE
            background = createRoundedBackground(
                fillColorHex = COLOR_SCENE_CONTAINER,
                cornerDp = 10,
                strokeColorHex = COLOR_PANEL_BORDER,
                strokeDp = 1
            )
            addView(sceneListLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            setOnTouchListener { _, _ ->
                resetInactivityTimer()
                false
            }
        }
        val sceneScrollParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dipToPx(4)
        }
        panel.addView(sceneScrollView, sceneScrollParams)

        fun updateSceneButtonText() {
            val activeScene = currentScenesList.firstOrNull { it.id == currentActiveSceneId }
                ?: currentScenesList.firstOrNull()
            sceneBtn.text = if (currentScenesList.isEmpty()) {
                "No scenes"
            } else {
                activeScene?.name ?: "Default"
            }
            styleCompactButton(
                button = sceneBtn,
                textSizeSp = 12f,
                fillColorHex = COLOR_SURFACE,
                textColorHex = COLOR_TEXT_PRIMARY,
                strokeColorHex = if (isSceneListExpanded) COLOR_PURPLE else null,
                startIconRes = R.drawable.ic_fp_layers,
                startIconColorHex = COLOR_PURPLE,
                endIconRes = if (isSceneListExpanded) R.drawable.ic_fp_chevron_up else R.drawable.ic_fp_chevron_down,
                endIconColorHex = COLOR_TEXT_SECONDARY,
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            )
        }
        updateSceneButtonText()

        fun renderSceneList() {
            sceneListLayout.removeAllViews()
            if (currentScenesList.isEmpty()) {
                val emptyView = TextView(context).apply {
                    text = "No scenes"
                    setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setPadding(dipToPx(6), dipToPx(8), dipToPx(6), dipToPx(8))
                }
                sceneListLayout.addView(emptyView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                sceneScrollParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
                sceneScrollView.layoutParams = sceneScrollParams
                updateSceneButtonText()
                return
            }

            sceneScrollParams.height = if (currentScenesList.size > 3) {
                dipToPx(112)
            } else {
                LinearLayout.LayoutParams.WRAP_CONTENT
            }
            sceneScrollView.layoutParams = sceneScrollParams

            for ((index, scene) in currentScenesList.withIndex()) {
                val isSelected = scene.id == currentActiveSceneId
                val itemBtn = Button(context).apply {
                    text = scene.name
                    styleCompactButton(
                        button = this,
                        textSizeSp = 11f,
                        fillColorHex = if (isSelected) COLOR_PURPLE else COLOR_SURFACE,
                        textColorHex = if (isSelected) "#FFFFFF" else COLOR_TEXT_PRIMARY,
                        startIconRes = if (isSelected) R.drawable.ic_fp_check else null,
                        startIconColorHex = "#FFFFFF",
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL,
                        cornerDp = 8,
                        horizontalPadDp = 8,
                        iconDp = 13,
                        bold = isSelected
                    )
                    setOnClickListener {
                        try {
                            resetInactivityTimer()
                            currentActiveSceneId = scene.id
                            isSceneListExpanded = false
                            sceneScrollView.visibility = View.GONE
                            renderSceneList()
                            panel.post { updateOverlayRect() }

                            scope.launch {
                                try {
                                    engine.activateSceneAndAwait(
                                        sceneId = scene.id,
                                        restartMediaFromStart = true
                                    )
                                } catch (e: Exception) {
                                    Log.e(TAG, "Error switching scene sources: ${e.message}", e)
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error selecting scene from panel: ${e.message}", e)
                        }
                    }
                }
                val itemParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dipToPx(32)
                ).apply {
                    bottomMargin = if (index < currentScenesList.lastIndex) dipToPx(4) else 0
                }
                sceneListLayout.addView(itemBtn, itemParams)
            }
            updateSceneButtonText()
        }

        sceneBtn.setOnClickListener {
            try {
                resetInactivityTimer()
                isSceneListExpanded = !isSceneListExpanded
                sceneScrollView.visibility = if (isSceneListExpanded) View.VISIBLE else View.GONE
                updateSceneButtonText()
                panel.post { updateOverlayRect() }
            } catch (e: Exception) {
                Log.e(TAG, "Error toggling scene list: ${e.message}", e)
            }
        }

        scope.launch {
            try {
                val repo = StudioRepository(context)
                val activeMode = StudioPreferences(context).getActiveCanvasModeSync()
                val scenes = withContext(Dispatchers.IO) { repo.getScenesByModeSync(activeMode) }
                currentScenesList = scenes
                if (scenes.isNotEmpty() && (currentActiveSceneId == null || scenes.none { it.id == currentActiveSceneId })) {
                    currentActiveSceneId = scenes.first().id
                }
                renderSceneList()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load scenes for overlay: ${e.message}", e)
                currentScenesList = emptyList()
                renderSceneList()
            }
        }

        panelStateObserverJob?.cancel()
        panelStateObserverJob = scope.launch {
            launch {
                combine(engine.micLevel, engine.isMicMuted) { level, muted ->
                    muted to if (muted) 0 else (level.coerceIn(0f, 1f) * 100f).toInt()
                }.collect { (muted, pct) ->
                    panelMicBar.progress = pct
                    micLabelText.text = if (muted) "Mic 0%" else "Mic $pct%"
                    val colorHex = when {
                        muted -> COLOR_TEXT_SECONDARY
                        pct > 80 -> COLOR_WARNING
                        else -> COLOR_PURPLE
                    }
                    panelMicBar.progressTintList = ColorStateList.valueOf(
                        Color.parseColor(colorHex)
                    )
                }
            }
            launch {
                engine.isMicMuted.collect { micMuted ->
                    applyMicButtonStyle(micMuted, engine.isPaused.value)
                }
            }
            launch {
                engine.isPaused.collect { paused ->
                    applyPauseButtonStyle(paused)
                    applyMicButtonStyle(engine.isMicMuted.value, paused)
                }
            }
            launch {
                engine.activeSceneId.collect { sceneId ->
                    if (sceneId != null && currentActiveSceneId != sceneId &&
                        (currentScenesList.isEmpty() || currentScenesList.any { it.id == sceneId })
                    ) {
                        currentActiveSceneId = sceneId
                        if (currentScenesList.isNotEmpty()) {
                            renderSceneList()
                        }
                    }
                }
            }
            launch {
                combine(
                    engine.rtmpClient.streamState,
                    engine.rtmpClient.reconnectStatus
                ) { st, rec -> st to rec }.collect { (st, rec) ->
                    when {
                        st == StreamState.RECONNECTING || rec.isReconnecting -> {
                            statusBannerText.visibility = View.VISIBLE
                            statusBannerText.text = if (rec.nextRetrySeconds > 0) {
                                "Reconnecting #${rec.attempt.coerceAtLeast(1)} (${rec.nextRetrySeconds}s)"
                            } else {
                                "Reconnecting #${rec.attempt.coerceAtLeast(1)}"
                            }
                            statusBannerText.setTextColor(Color.parseColor(COLOR_WARNING_TEXT))
                            statusBannerText.background = createRoundedBackground(COLOR_WARNING_BG, cornerDp = 8)
                        }
                        st == StreamState.STALLED -> {
                            statusBannerText.visibility = View.VISIBLE
                            statusBannerText.text = "⚠ Stalled (no send)"
                            statusBannerText.setTextColor(Color.parseColor(COLOR_WARNING_TEXT))
                            statusBannerText.background = createRoundedBackground(COLOR_WARNING_BG, cornerDp = 8)
                        }
                        !rec.justReconnectedMessage.isNullOrEmpty() -> {
                            statusBannerText.visibility = View.VISIBLE
                            statusBannerText.text = rec.justReconnectedMessage
                            statusBannerText.setTextColor(Color.parseColor(COLOR_SUCCESS))
                            statusBannerText.background = createRoundedBackground(COLOR_SUCCESS_BG, cornerDp = 8)
                        }
                        st == StreamState.LIVE -> {
                            statusBannerText.visibility = View.VISIBLE
                            val liveText = SpannableString("● LIVE").apply {
                                setSpan(
                                    ForegroundColorSpan(Color.parseColor(COLOR_RED)),
                                    0,
                                    1,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                )
                                setSpan(
                                    ForegroundColorSpan(Color.parseColor(COLOR_TEXT_PRIMARY)),
                                    1,
                                    length,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                )
                            }
                            statusBannerText.text = liveText
                            statusBannerText.background = createRoundedBackground(COLOR_RED_BG, cornerDp = 8)
                        }
                        else -> {
                            statusBannerText.visibility = View.GONE
                        }
                    }
                }
            }
        }

        panel.addView(Space(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(6)) })

        // Notification fallback switch button (keeps Stop, Mute, Pause, Scene in Notification shade)
        val notifModeBtn = Button(context).apply {
            text = "Hide icon"
            styleCompactButton(
                button = this,
                textSizeSp = 12f,
                fillColorHex = COLOR_SURFACE,
                textColorHex = COLOR_TEXT_SECONDARY,
                startIconRes = R.drawable.ic_fp_visibility_off,
                startIconColorHex = COLOR_TEXT_SECONDARY,
                gravity = Gravity.START or Gravity.CENTER_VERTICAL,
                bold = false
            )
            setOnClickListener {
                try {
                    scope.launch {
                        com.zerolag.livestudio.data.preferences.StudioPreferences(context)
                            .setCaptureSafeNotificationMode(true)
                        setCaptureSafeNotificationModeEnabled(enabled = true, isStreamLive = engine.isSessionLive())
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error switching to notification controls: ${e.message}", e)
                }
            }
        }
        panel.addView(notifModeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(34)))

        panel.addView(Space(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(6)) })

        // 4. Off Button with Inline Confirmation
        var confirmLayoutRef: LinearLayout? = null
        val offBtn = Button(context).apply {
            text = "Stop"
            styleCompactButton(
                button = this,
                textSizeSp = 12f,
                fillColorHex = COLOR_RED,
                textColorHex = "#FFFFFF",
                startIconRes = R.drawable.ic_fp_stop,
                startIconColorHex = "#FFFFFF",
                gravity = Gravity.CENTER
            )
            setOnClickListener {
                try {
                    resetInactivityTimer()
                    if (confirmLayoutRef != null) return@setOnClickListener
                    val confirmLayout = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dipToPx(6), dipToPx(6), dipToPx(6), dipToPx(6))
                        background = createRoundedBackground(
                            fillColorHex = COLOR_SCENE_CONTAINER,
                            cornerDp = 10,
                            strokeColorHex = COLOR_PANEL_BORDER,
                            strokeDp = 1
                        )
                    }
                    val confirmText = TextView(context).apply {
                        text = "Stop stream?"
                        setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
                        textSize = 11f
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                    }
                    val btnRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                    }
                    val yesBtn = Button(context).apply {
                        text = "Yes"
                        styleCompactButton(
                            button = this,
                            textSizeSp = 11f,
                            fillColorHex = COLOR_RED,
                            textColorHex = "#FFFFFF",
                            gravity = Gravity.CENTER,
                            cornerDp = 8,
                            horizontalPadDp = 6
                        )
                        setOnClickListener {
                            try {
                                closePanel()
                                LiveStreamService.stopService(context)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error stopping stream from overlay: ${e.message}", e)
                            }
                        }
                    }
                    val noBtn = Button(context).apply {
                        text = "No"
                        styleCompactButton(
                            button = this,
                            textSizeSp = 11f,
                            fillColorHex = COLOR_SURFACE,
                            textColorHex = COLOR_TEXT_PRIMARY,
                            gravity = Gravity.CENTER,
                            cornerDp = 8,
                            horizontalPadDp = 6
                        )
                        setOnClickListener {
                            try {
                                confirmLayout.visibility = View.GONE
                                panel.removeView(confirmLayout)
                                confirmLayoutRef = null
                                panel.post { updateOverlayRect() }
                            } catch (e: Exception) {
                                Log.e(TAG, "Error dismissing confirmation: ${e.message}", e)
                            }
                        }
                    }
                    btnRow.addView(
                        yesBtn,
                        LinearLayout.LayoutParams(0, dipToPx(32), 1f).apply {
                            marginEnd = dipToPx(6)
                        }
                    )
                    btnRow.addView(noBtn, LinearLayout.LayoutParams(0, dipToPx(32), 1f))
                    confirmLayout.addView(confirmText)
                    confirmLayout.addView(
                        btnRow,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dipToPx(6)
                        }
                    )
                    confirmLayoutRef = confirmLayout
                    panel.addView(
                        confirmLayout,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dipToPx(6)
                        }
                    )
                    panel.post { updateOverlayRect() }
                } catch (e: Exception) {
                    Log.e(TAG, "Error in stop stream button click: ${e.message}", e)
                }
            }
        }
        panel.addView(offBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dipToPx(36)))

        val (screenWidth, screenHeight) = getRealScreenSize()
        val bubbleSize = dipToPx(BUBBLE_SIZE_DP)
        val panelWidth = dipToPx(PANEL_WIDTH_DP)
        val (panelX, panelY) = computePanelPositionForScreen(
            bubbleX = posX,
            bubbleY = posY,
            screenW = screenWidth,
            screenH = screenHeight,
            bubbleSize = bubbleSize,
            panelWidth = panelWidth,
            panelHeightEstimate = dipToPx(270)
        )

        // Capture-safe panel layout params: no FLAG_SECURE to prevent black capture holes
        val panelParams = createPanelLayoutParams(panelX, panelY, panelWidth)
        panelParamsRef = panelParams

        try {
            bubbleView?.alpha = 1.0f
            windowManager.addView(panel, panelParams)
            panelView = panel
            updateOverlayRect()
            panel.post { updateOverlayRect() }
        } catch (e: Exception) {
            Log.e(TAG, "Error opening panel: ${e.message}", e)
            isPanelOpen = false
            panelView = null
            panelParamsRef = null
        }
    }

    private fun closePanel() {
        mainHandler.post {
            if (!isPanelOpen && panelView == null) return@post
            isPanelOpen = false
            panelStateObserverJob?.cancel()
            panelStateObserverJob = null
            inactivityHandler.removeCallbacks(inactivityRunnable)
            bubbleView?.alpha = BUBBLE_RESTING_ALPHA
            try {
                panelView?.let { windowManager.removeView(it) }
            } catch (e: Exception) {
                Log.e(TAG, "Error closing panel: ${e.message}", e)
            } finally {
                panelView = null
                panelParamsRef = null
                updateOverlayRect()
            }
        }
    }

    private fun updateOverlayRect() {
        try {
            val (screenW, screenH) = getRealScreenSize()
            var combinedRect: Rect? = null

            val bubble = bubbleView
            if (bubble != null && isBubbleAdded) {
                val loc = IntArray(2)
                bubble.getLocationOnScreen(loc)
                val bw = bubble.width.takeIf { it > 0 } ?: dipToPx(BUBBLE_SIZE_DP)
                val bh = bubble.height.takeIf { it > 0 } ?: dipToPx(BUBBLE_SIZE_DP)
                val bx = if (loc[0] == 0 && loc[1] == 0) posX else loc[0]
                val by = if (loc[0] == 0 && loc[1] == 0) posY else loc[1]
                val bubbleRect = Rect(bx, by, bx + bw, by + bh)

                if (isPanelOpen) {
                    val panel = panelView
                    if (panel != null) {
                        val pLoc = IntArray(2)
                        panel.getLocationOnScreen(pLoc)
                        val pw = panel.width.takeIf { it > 0 } ?: dipToPx(PANEL_WIDTH_DP)
                        val ph = panel.height.takeIf { it > 0 } ?: dipToPx(240)
                        val pParams = panelParamsRef
                        val px = if (pLoc[0] == 0 && pLoc[1] == 0 && pParams != null) pParams.x else pLoc[0]
                        val py = if (pLoc[0] == 0 && pLoc[1] == 0 && pParams != null) pParams.y else pLoc[1]
                        bubbleRect.union(px, py, px + pw, py + ph)
                    }
                }
                combinedRect = bubbleRect
            }

            val warningPill = warningPillView
            if (warningPill != null && isWarningPillAdded) {
                val wLoc = IntArray(2)
                warningPill.getLocationOnScreen(wLoc)
                val wWidth = warningPill.width.takeIf { it > 0 } ?: dipToPx(280)
                val wHeight = warningPill.height.takeIf { it > 0 } ?: dipToPx(44)
                val wParams = warningPillParamsRef
                val wx = if (wLoc[0] == 0 && wLoc[1] == 0) {
                    ((screenW - wWidth) / 2).coerceAtLeast(0)
                } else {
                    wLoc[0]
                }
                val wy = if (wLoc[0] == 0 && wLoc[1] == 0 && wParams != null) wParams.y else wLoc[1]
                val warningRect = Rect(wx, wy, wx + wWidth, wy + wHeight)
                if (combinedRect == null) {
                    combinedRect = warningRect
                } else {
                    combinedRect.union(warningRect)
                }
            }

            if (combinedRect != null) {
                RtmpStreamEngine.getInstance(context).setOverlayRect(combinedRect, screenW, screenH)
            } else {
                RtmpStreamEngine.getInstance(context).compositor.clearOverlayMasking()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating overlay rect: ${e.message}", e)
        }
    }

    fun showDualMicWarningPill() {
        showTransientNoticePill(DUAL_MIC_WARNING_TEXT, accentColorHex = "#FB923C")
    }

    internal fun showTransientNoticePill(
        message: String,
        accentColorHex: String = "#FB923C",
        durationMs: Long = DUAL_MIC_WARNING_DURATION_MS
    ) {
        mainHandler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !android.provider.Settings.canDrawOverlays(context)
                ) {
                    Log.d(TAG, "Skipping notice pill: overlay permission missing")
                    return@post
                }

                mainHandler.removeCallbacks(warningHideRunnable)
                mainHandler.removeCallbacks(warningForceCleanupRunnable)
                removeWarningPillWindowOnly()

                val strokeHex = if (accentColorHex.startsWith("#") && accentColorHex.length == 7) {
                    "#CC${accentColorHex.substring(1)}"
                } else {
                    "#CCFB923C"
                }

                val (screenW, _) = getRealScreenSize()
                val pill = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dipToPx(14), dipToPx(9), dipToPx(14), dipToPx(9))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = dipToPx(24).toFloat()
                        setColor(android.graphics.Color.parseColor("#EB141A2A"))
                        setStroke(dipToPx(1), android.graphics.Color.parseColor(strokeHex))
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        elevation = dipToPx(6).toFloat()
                    }

                    val iconView = ImageView(context).apply {
                        setImageResource(android.R.drawable.ic_dialog_alert)
                        setColorFilter(android.graphics.Color.parseColor(accentColorHex))
                    }
                    addView(iconView, LinearLayout.LayoutParams(dipToPx(16), dipToPx(16)))

                    addView(Space(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dipToPx(8), 1)
                    })

                    val textView = TextView(context).apply {
                        text = message
                        setTextColor(android.graphics.Color.WHITE)
                        textSize = 12f
                        maxWidth = (screenW - dipToPx(48)).coerceAtLeast(dipToPx(180))
                    }
                    addView(textView)
                }

                val params = createDualMicWarningLayoutParams()
                pill.alpha = 0f
                windowManager.addView(pill, params)
                warningPillView = pill
                warningPillParamsRef = params
                isWarningPillAdded = true

                updateOverlayRect()
                pill.post {
                    updateOverlayRect()
                    try {
                        pill.animate().alpha(1f).setDuration(180L).start()
                    } catch (_: Exception) {
                        pill.alpha = 1f
                    }
                }
                mainHandler.postDelayed(warningHideRunnable, durationMs)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show notice pill: ${e.message}")
                removeWarningPillWindowOnly()
            }
        }
    }

    fun dismissDualMicWarningPill() {
        mainHandler.post {
            mainHandler.removeCallbacks(warningHideRunnable)
            mainHandler.removeCallbacks(warningForceCleanupRunnable)
            removeWarningPillWindowOnly()
        }
    }

    private fun fadeOutAndRemoveWarningPill() {
        val pill = warningPillView
        if (pill == null || !isWarningPillAdded) {
            removeWarningPillWindowOnly()
            return
        }
        try {
            mainHandler.postDelayed(warningForceCleanupRunnable, 350L)
            pill.animate()
                .alpha(0f)
                .setDuration(280L)
                .withEndAction {
                    mainHandler.removeCallbacks(warningForceCleanupRunnable)
                    removeWarningPillWindowOnly()
                }
                .start()
        } catch (_: Exception) {
            removeWarningPillWindowOnly()
        }
    }

    private fun removeWarningPillWindowOnly() {
        val pill = warningPillView
        warningPillView = null
        warningPillParamsRef = null
        val wasAdded = isWarningPillAdded
        isWarningPillAdded = false
        if (pill != null) {
            try {
                pill.animate().cancel()
            } catch (_: Exception) {}
            if (wasAdded) {
                try {
                    windowManager.removeView(pill)
                } catch (e: Exception) {
                    Log.w(TAG, "Error removing Dual Mic warning pill: ${e.message}")
                }
            }
        }
        updateOverlayRect()
    }

    /**
     * Called when MediaProjection + FLAG_SECURE shows black pixels behind the overlay.
     * Keeps the floating bubble and panel visible on screen; the compositor fills the masked area
     * using live surrounding pixels. Notification mode is controlled exclusively by Settings.
     */
    fun onCaptureBlackHoleDetected(
        diagnostics: com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor.OverlayCaptureDiagnostics
    ) {
        if (prefs.getBoolean("show_overlay_in_stream", false)) return
        Log.i(
            TAG,
            "FLAG_SECURE black patch detected at ${diagnostics.mappedBufferMaskRect}; " +
                "keeping floating controls on screen (compositor live perimeter fill active)."
        )
    }

    fun setCaptureSafeNotificationModeEnabled(enabled: Boolean, isStreamLive: Boolean) {
        isCaptureSafeNotificationMode = enabled
        if (enabled) {
            if (isStreamLive) {
                dismissOverlayWindowsOnly()
                LiveStreamService.notifyCaptureSafeNotificationMode(context)
            }
        } else {
            val floatingEnabled = prefs.getBoolean("floating_controls_enabled", true)
            val hasPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                android.provider.Settings.canDrawOverlays(context)
            if (isStreamLive) {
                if (floatingEnabled && hasPerm) {
                    show()
                }
                LiveStreamService.notifyCaptureSafeNotificationMode(context)
            }
        }
    }

    private fun dismissOverlayWindowsOnly() {
        mainHandler.post {
            unregisterDisplayListener()
            bubbleObserverJob?.cancel()
            bubbleObserverJob = null
            panelStateObserverJob?.cancel()
            panelStateObserverJob = null
            inactivityHandler.removeCallbacks(inactivityRunnable)
            mainHandler.removeCallbacks(warningHideRunnable)
            mainHandler.removeCallbacks(warningForceCleanupRunnable)
            isPanelOpen = false
            try {
                panelView?.let { windowManager.removeView(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Error removing panel window: ${e.message}")
            } finally {
                panelView = null
                panelParamsRef = null
            }
            try {
                if (isBubbleAdded && bubbleView != null) {
                    windowManager.removeView(bubbleView)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error removing bubble window: ${e.message}")
            } finally {
                bubbleView = null
                bubbleParamsRef = null
                isBubbleAdded = false
            }
            removeWarningPillWindowOnly()
        }
    }

    fun dismiss() {
        isCaptureSafeNotificationMode = false
        dismissOverlayWindowsOnly()
    }

    private fun createRoundedBackground(
        fillColorHex: String,
        cornerDp: Int,
        strokeColorHex: String? = null,
        strokeDp: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dipToPx(cornerDp).toFloat()
            setColor(Color.parseColor(fillColorHex))
            if (strokeColorHex != null) {
                setStroke(dipToPx(strokeDp), Color.parseColor(strokeColorHex))
            }
        }
    }

    private fun tintedIconDrawable(
        @DrawableRes resId: Int,
        colorHex: String,
        iconDp: Int = 15
    ): Drawable? {
        val drawable = ContextCompat.getDrawable(context, resId)?.mutate() ?: return null
        val wrapped = DrawableCompat.wrap(drawable)
        DrawableCompat.setTint(wrapped, Color.parseColor(colorHex))
        val sizePx = dipToPx(iconDp)
        wrapped.setBounds(0, 0, sizePx, sizePx)
        return wrapped
    }

    private fun styleCompactButton(
        button: Button,
        textSizeSp: Float,
        fillColorHex: String,
        textColorHex: String,
        strokeColorHex: String? = null,
        @DrawableRes startIconRes: Int? = null,
        startIconColorHex: String = textColorHex,
        @DrawableRes endIconRes: Int? = null,
        endIconColorHex: String = COLOR_TEXT_SECONDARY,
        gravity: Int = Gravity.START or Gravity.CENTER_VERTICAL,
        cornerDp: Int = 10,
        horizontalPadDp: Int = 10,
        iconDp: Int = 14,
        bold: Boolean = true
    ) {
        val startDrawable = startIconRes?.let { tintedIconDrawable(it, startIconColorHex, iconDp) }
        val endDrawable = endIconRes?.let { tintedIconDrawable(it, endIconColorHex, iconDp) }
        button.apply {
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            stateListAnimator = null
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textSize = textSizeSp
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            this.gravity = gravity
            compoundDrawablePadding = dipToPx(6)
            setPadding(dipToPx(horizontalPadDp), 0, dipToPx(horizontalPadDp), 0)
            background = createRoundedBackground(fillColorHex, cornerDp, strokeColorHex, strokeDp = 1)
            setTextColor(Color.parseColor(textColorHex))
            setCompoundDrawablesRelative(startDrawable, null, endDrawable, null)
        }
    }

    private fun dipToPx(dp: Int): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }
}
