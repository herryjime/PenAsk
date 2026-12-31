package com.screenask.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import com.screenask.R
import com.screenask.data.prefs.AppSettings
import kotlin.math.abs
import kotlin.math.roundToInt

/** 常驻悬浮球控制器：MagicOS 边缘防手势冲突、自由拖动吸附、闲置 3 秒半隐藏、横竖屏停靠记忆与长按菜单 */
class FloatingBallController(
    private val serviceContext: Context,
    private val windowManager: WindowManager,
    private val onSingleTapCapture: () -> Unit,
    private val onOpenMainApp: () -> Unit,
    private val onRestoreMinimizedSession: () -> Unit,
    private val onTemporaryHideBall: () -> Unit,
    private val hasMinimizedSessionProvider: () -> Boolean,
    private val onDockPositionChanged: (isLandscape: Boolean, dockRight: Boolean, yFraction: Float) -> Unit
) {
    private val themedContext = OverlayWindowHelper.createThemedContext(serviceContext)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentSettings = AppSettings()
    private var rootContainer: BallContainerView? = null
    private var ballVisualView: FrameLayout? = null
    private var ballIconView: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var quickMenuView: View? = null

    private var currentWindowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    private var isDockedRight = true
    private var isSemiHidden = false
    private var isAttached = false
    private var snapAnimator: ValueAnimator? = null

    private val semiHideRunnable = Runnable {
        if (isAttached && currentSettings.autoSemiHide && rootContainer?.visibility == View.VISIBLE) {
            applyDockState(semiHidden = true, animate = true)
        }
    }

    val isVisible: Boolean get() = isAttached && rootContainer?.visibility == View.VISIBLE

    fun applySettings(settings: AppSettings) {
        val old = currentSettings; currentSettings = settings
        if (!settings.floatingBallEnabled) { detach(); return }
        if (!isAttached) { attach(); return }
        if (resolveBallWindowType() != currentWindowType) { detach(); attach(); return }
        if (old.ballSizeDp != settings.ballSizeDp || old.ballAlpha != settings.ballAlpha) {
            updateBallAppearance(); applyDockState(semiHidden = false, animate = false)
        }
        if (!settings.autoSemiHide && isSemiHidden) applyDockState(semiHidden = false, animate = true)
        else if (settings.autoSemiHide && !old.autoSemiHide) scheduleSemiHide()
    }

    fun attach() {
        if (isAttached || !currentSettings.floatingBallEnabled) return
        currentWindowType = resolveBallWindowType()
        val dock = currentDock()
        isDockedRight = dock.dockRight; isSemiHidden = false

        val container = BallContainerView(themedContext)
        val visual = FrameLayout(themedContext).apply { elevation = dp(6f).toFloat() }
        val icon = ImageView(themedContext).apply { setImageResource(R.drawable.ic_floating_ball); scaleType = ImageView.ScaleType.CENTER_INSIDE }
        visual.addView(icon, FrameLayout.LayoutParams(0, 0, Gravity.CENTER))
        container.addView(visual, FrameLayout.LayoutParams(0, 0, edgeGravity()))

        ballVisualView = visual; ballIconView = icon; rootContainer = container
        val ballPx = dp(currentSettings.ballSizeDp.toFloat())
        val containerW = ballPx + dp(INNER_TOUCH_EXTEND_DP)
        val containerH = ballPx + dp(VERTICAL_TOUCH_PADDING_DP * 2)
        val bounds = displayBounds()
        val params = WindowManager.LayoutParams(
            containerW, containerH, currentWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = computeDockedX(bounds.width(), containerW, isDockedRight, false)
            y = computeDockedY(dock.yFraction, bounds.height(), containerH)
        }
        layoutParams = params
        updateBallAppearance()
        setupTouchHandling(container)

        OverlayWindowHelper.addViewWithA11yFallback(windowManager, container, params).fold(
            onSuccess = { type -> currentWindowType = type; isAttached = true; scheduleSemiHide() },
            onFailure = { cleanupReferences() }
        )
    }

    fun detach() {
        cancelSemiHide(); snapAnimator?.cancel(); snapAnimator = null; dismissQuickMenu()
        OverlayWindowHelper.safeRemoveView(windowManager, rootContainer)
        cleanupReferences(); isAttached = false
    }

    fun setInvisibleForCapture() {
        cancelSemiHide(); dismissQuickMenu(); snapAnimator?.cancel()
        rootContainer?.visibility = View.INVISIBLE; rootContainer?.invalidate()
    }

    fun restoreVisibleAfterSession() {
        if (!currentSettings.floatingBallEnabled) { detach(); return }
        if (!isAttached) { attach(); return }
        rootContainer?.visibility = View.VISIBLE
        applyDockState(semiHidden = false, animate = false); scheduleSemiHide()
    }

    fun onConfigurationChanged() {
        if (!isAttached) return
        dismissQuickMenu(); snapAnimator?.cancel()
        val dock = currentDock()
        isDockedRight = dock.dockRight
        updateBallAppearance()
        val bounds = displayBounds()
        val params = layoutParams ?: return
        params.y = computeDockedY(dock.yFraction, bounds.height(), params.height)
        params.x = computeDockedX(bounds.width(), params.width, isDockedRight, isSemiHidden)
        OverlayWindowHelper.safeUpdateLayout(windowManager, rootContainer, params)
        rootContainer?.updateGestureExclusion()
    }

    private fun resolveBallWindowType(): Int =
        if (Settings.canDrawOverlays(serviceContext)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private fun updateBallAppearance() {
        val visual = ballVisualView ?: return; val icon = ballIconView ?: return
        val ballPx = dp(currentSettings.ballSizeDp.toFloat())
        visual.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#0F1E2A"), Color.parseColor("#1A4854"))).apply {
            shape = GradientDrawable.OVAL; setStroke(dp(1.5f), Color.parseColor("#B8EBF5"))
        }
        visual.alpha = if (isSemiHidden) (currentSettings.ballAlpha * 0.58f).coerceAtLeast(0.25f) else currentSettings.ballAlpha
        (visual.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width = ballPx; it.height = ballPx; it.gravity = edgeGravity(); visual.layoutParams = it
        }
        val iconPx = (ballPx * 0.56f).roundToInt()
        (icon.layoutParams as? FrameLayout.LayoutParams)?.let { it.width = iconPx; it.height = iconPx; icon.layoutParams = it }
        layoutParams?.let { params ->
            params.width = ballPx + dp(INNER_TOUCH_EXTEND_DP)
            params.height = ballPx + dp(VERTICAL_TOUCH_PADDING_DP * 2)
            OverlayWindowHelper.safeUpdateLayout(windowManager, rootContainer, params)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling(container: BallContainerView) {
        val touchSlop = ViewConfiguration.get(themedContext).scaledTouchSlop
        var downRawX = 0f; var downRawY = 0f; var startX = 0; var startY = 0
        var isDragging = false; var longPressed = false
        val longPressRunnable = Runnable {
            if (!isDragging && isAttached) {
                longPressed = true; container.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showQuickMenu()
            }
        }
        container.setOnTouchListener { _, event ->
            val params = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dismissQuickMenu(); cancelSemiHide(); snapAnimator?.cancel()
                    if (isSemiHidden) applyDockState(semiHidden = false, animate = false)
                    downRawX = event.rawX; downRawY = event.rawY; startX = params.x; startY = params.y
                    isDragging = false; longPressed = false
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX; val dy = event.rawY - downRawY
                    val slop = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) (touchSlop * 1.15f).roundToInt() else touchSlop
                    if (!isDragging && (abs(dx) > slop || abs(dy) > slop)) { isDragging = true; mainHandler.removeCallbacks(longPressRunnable) }
                    if (isDragging) {
                        val b = displayBounds(); val safe = safeVerticalRange(b.height(), params.height)
                        params.x = (startX + dx.roundToInt()).coerceIn(-params.width / 3, b.width() - params.width * 2 / 3)
                        params.y = (startY + dy.roundToInt()).coerceIn(safe.first, safe.last)
                        OverlayWindowHelper.safeUpdateLayout(windowManager, rootContainer, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        val b = displayBounds()
                        isDockedRight = (params.x + params.width / 2) >= b.width() / 2
                        updateBallAppearance(); applyDockState(semiHidden = false, animate = true)
                        val safe = safeVerticalRange(b.height(), params.height)
                        val yFrac = ((params.y - safe.first).toFloat() / (safe.last - safe.first).coerceAtLeast(1)).coerceIn(0.05f, 0.92f)
                        onDockPositionChanged(isCurrentLandscape(), isDockedRight, yFrac); scheduleSemiHide()
                    } else if (!longPressed) onSingleTapCapture()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) applyDockState(semiHidden = false, animate = true)
                    scheduleSemiHide(); true
                }
                else -> false
            }
        }
    }

    private fun applyDockState(semiHidden: Boolean, animate: Boolean) {
        val params = layoutParams ?: return
        isSemiHidden = semiHidden
        val targetX = computeDockedX(displayBounds().width(), params.width, isDockedRight, semiHidden)
        ballVisualView?.alpha = if (semiHidden) (currentSettings.ballAlpha * 0.58f).coerceAtLeast(0.25f) else currentSettings.ballAlpha
        snapAnimator?.cancel()
        if (!animate || params.x == targetX) {
            params.x = targetX; OverlayWindowHelper.safeUpdateLayout(windowManager, rootContainer, params)
            rootContainer?.updateGestureExclusion(); return
        }
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 200L; interpolator = DecelerateInterpolator()
            addUpdateListener { params.x = it.animatedValue as Int; OverlayWindowHelper.safeUpdateLayout(windowManager, rootContainer, params) }
            start()
        }
    }

    private fun computeDockedX(displayW: Int, containerW: Int, dockRight: Boolean, semiHidden: Boolean): Int {
        val normalMargin = dp(6f)
        val hiddenInset = (dp(currentSettings.ballSizeDp.toFloat()) * 0.40f).roundToInt()
        return if (dockRight) (if (semiHidden) displayW - containerW + hiddenInset else displayW - containerW - normalMargin)
        else (if (semiHidden) -hiddenInset else normalMargin)
    }

    private fun computeDockedY(yFraction: Float, displayH: Int, containerH: Int): Int {
        val safe = safeVerticalRange(displayH, containerH)
        return (safe.first + (safe.last - safe.first) * yFraction).roundToInt().coerceIn(safe.first, safe.last)
    }

    private fun showQuickMenu() {
        dismissQuickMenu()
        val ballParams = layoutParams ?: return; val bounds = displayBounds()
        val menuLayout = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = OverlayWindowHelper.roundedBg("#F520242C", dp(14f).toFloat(), dp(1f), "#33FFFFFF")
            elevation = dp(10f).toFloat()
        }
        fun addItem(label: String, accent: Boolean = false, onClick: () -> Unit) {
            menuLayout.addView(TextView(themedContext).apply {
                text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (accent) Color.parseColor("#8AB4F8") else Color.WHITE)
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                setOnClickListener { dismissQuickMenu(); onClick() }
            })
        }
        if (hasMinimizedSessionProvider()) addItem("恢复上次提问卡片", true, onRestoreMinimizedSession)
        addItem("打开 笔问 主界面", onClick = onOpenMainApp)
        addItem("暂时隐藏悬浮球", onClick = onTemporaryHideBall)

        val menuRoot = object : FrameLayout(themedContext) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { dismissQuickMenu(); scheduleSemiHide(); return true }
                return super.onTouchEvent(event)
            }
        }.apply { addView(menuLayout) }

        val menuW = dp(176f); val menuH = dp(148f)
        val menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, currentWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (isDockedRight) (ballParams.x - menuW - dp(8f)).coerceAtLeast(dp(12f))
            else (ballParams.x + ballParams.width + dp(8f)).coerceAtMost(bounds.width() - menuW - dp(12f))
            y = ballParams.y.coerceIn(dp(40f), (bounds.height() - menuH - dp(32f)).coerceAtLeast(dp(40f)))
        }
        quickMenuView = runCatching { windowManager.addView(menuRoot, menuParams); menuRoot }.getOrNull()
    }

    private fun dismissQuickMenu() { OverlayWindowHelper.safeRemoveView(windowManager, quickMenuView); quickMenuView = null }
    private fun scheduleSemiHide() { cancelSemiHide(); if (currentSettings.autoSemiHide) mainHandler.postDelayed(semiHideRunnable, IDLE_SEMI_HIDE_DELAY_MS) }
    private fun cancelSemiHide() = mainHandler.removeCallbacks(semiHideRunnable)
    private fun displayBounds(): Rect = windowManager.maximumWindowMetrics.bounds
    private fun edgeGravity(): Int = (if (isDockedRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
    private fun currentDock() = if (isCurrentLandscape()) currentSettings.landscapeDock else currentSettings.portraitDock
    private fun dp(v: Float): Int = OverlayWindowHelper.dpToPx(serviceContext, v)

    private fun safeVerticalRange(displayH: Int, containerH: Int): IntRange {
        val insets = OverlayWindowHelper.systemBarInsets(windowManager)
        val minY = (insets.top + dp(8f)).coerceAtLeast(dp(24f))
        return minY..(displayH - insets.bottom - containerH - dp(8f)).coerceAtLeast(minY + 1)
    }

    private fun isCurrentLandscape(): Boolean {
        val b = displayBounds()
        return if (b.width() != b.height()) b.width() > b.height()
        else serviceContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun cleanupReferences() { rootContainer = null; ballVisualView = null; ballIconView = null; layoutParams = null; quickMenuView = null }

    /** 注册系统边缘手势排除区域，防止 MagicOS 左右侧滑返回劫持悬浮球 */
    private inner class BallContainerView(context: Context) : FrameLayout(context) {
        private val exclusionRect = Rect()
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) { super.onLayout(changed, left, top, right, bottom); updateGestureExclusion() }
        fun updateGestureExclusion() {
            if (width > 0 && height > 0) { exclusionRect.set(0, 0, width, height); systemGestureExclusionRects = listOf(exclusionRect) }
        }
    }

    companion object {
        private const val IDLE_SEMI_HIDE_DELAY_MS = 3_000L
        private const val LONG_PRESS_TIMEOUT_MS = 450L
        private const val INNER_TOUCH_EXTEND_DP = 14f
        private const val VERTICAL_TOUCH_PADDING_DP = 6f
    }
}
