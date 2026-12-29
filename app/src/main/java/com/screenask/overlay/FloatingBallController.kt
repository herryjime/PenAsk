package com.screenask.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.screenask.R
import com.screenask.data.prefs.AppSettings
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 常驻悬浮球控制器：
 * - 始终携带 FLAG_NOT_FOCUSABLE，绝不抢占底层笔记软件的手写笔与返回键焦点；
 * - 通过 View.setSystemGestureExclusionRects + 内侧隐藏抓握热区，避开 MagicOS 屏幕左右边缘返回手势；
 * - 支持自由拖动、松手左右贴边吸附、闲置 3 秒半隐藏、横/竖屏停靠位置独立记忆；
 * - 单击立即触发无残留截屏框选；长按弹出微型快捷菜单（进主界面 / 恢复上次会话 / 暂时隐藏）。
 */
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

    private var currentSettings: AppSettings = AppSettings()
    private var rootContainer: BallContainerView? = null
    private var ballVisualView: FrameLayout? = null
    private var ballIconView: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var quickMenuView: View? = null

    private var currentWindowType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    private var isDockedRight: Boolean = true
    private var isSemiHidden: Boolean = false
    private var isAttached: Boolean = false
    private var snapAnimator: ValueAnimator? = null

    private val semiHideRunnable = Runnable {
        if (isAttached && currentSettings.autoSemiHide && rootContainer?.visibility == View.VISIBLE) {
            applySemiHiddenState(semiHidden = true, animate = true)
        }
    }

    val isVisible: Boolean
        get() = isAttached && rootContainer?.visibility == View.VISIBLE

    /**
     * 更新偏好设置（大小、透明度、开关、贴边半隐藏、停靠位置）
     */
    fun applySettings(settings: AppSettings) {
        val oldSettings = currentSettings
        currentSettings = settings

        if (!settings.floatingBallEnabled) {
            detach()
            return
        }

        val desiredType = resolveBallWindowType()
        if (!isAttached) {
            attach()
            return
        }

        // 如果用户刚授予了悬浮窗权限，迁移到 TYPE_APPLICATION_OVERLAY，避免悬浮球挡住输入法边缘键
        if (desiredType != currentWindowType) {
            detach()
            attach()
            return
        }

        if (oldSettings.ballSizeDp != settings.ballSizeDp || oldSettings.ballAlpha != settings.ballAlpha) {
            updateBallAppearance()
            snapToCurrentDockPosition(animate = false)
        }

        if (!settings.autoSemiHide && isSemiHidden) {
            applySemiHiddenState(semiHidden = false, animate = true)
        } else if (settings.autoSemiHide && !oldSettings.autoSemiHide) {
            scheduleSemiHide()
        }
    }

    /**
     * 挂载悬浮球到屏幕
     */
    fun attach() {
        if (isAttached || !currentSettings.floatingBallEnabled) return

        currentWindowType = resolveBallWindowType()
        val isLandscape = isCurrentLandscape()
        val dock = if (isLandscape) currentSettings.landscapeDock else currentSettings.portraitDock
        isDockedRight = dock.dockRight
        isSemiHidden = false

        val container = BallContainerView(themedContext)
        val visual = FrameLayout(themedContext).apply {
            elevation = dpToPx(6f).toFloat()
        }
        val icon = ImageView(themedContext).apply {
            setImageResource(R.drawable.ic_floating_ball)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }

        val ballSizePx = dpToPx(currentSettings.ballSizeDp.toFloat())
        val iconSizePx = (ballSizePx * 0.56f).roundToInt()
        visual.addView(
            icon,
            FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER)
        )

        // 为避开 MagicOS 侧边返回手势，在容器内增加面向屏幕中心方向的透明抓握扩展热区
        val innerTouchExtendPx = dpToPx(INNER_TOUCH_EXTEND_DP)
        val containerWidth = ballSizePx + innerTouchExtendPx
        val containerHeight = ballSizePx + dpToPx(VERTICAL_TOUCH_PADDING_DP * 2)

        val visualGravity = if (isDockedRight) {
            Gravity.END or Gravity.CENTER_VERTICAL
        } else {
            Gravity.START or Gravity.CENTER_VERTICAL
        }
        container.addView(visual, FrameLayout.LayoutParams(ballSizePx, ballSizePx, visualGravity))

        ballVisualView = visual
        ballIconView = icon
        rootContainer = container
        updateBallAppearance()

        val bounds = getDisplayBounds()
        val safeRange = getSafeVerticalRange(bounds.height(), containerHeight)
        val initialY = (safeRange.first + (safeRange.last - safeRange.first) * dock.yFraction)
            .roundToInt()
            .coerceIn(safeRange.first, safeRange.last)
        val initialX = computeDockedX(
            displayWidth = bounds.width(),
            containerWidth = containerWidth,
            dockRight = isDockedRight,
            semiHidden = false
        )

        val params = WindowManager.LayoutParams(
            containerWidth,
            containerHeight,
            currentWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }
        layoutParams = params

        setupTouchHandling(container)

        try {
            windowManager.addView(container, params)
            isAttached = true
            scheduleSemiHide()
        } catch (_: Exception) {
            // 若 TYPE_APPLICATION_OVERLAY 异常，自动退回无障碍浮层兜底
            if (currentWindowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                currentWindowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                params.type = currentWindowType
                try {
                    windowManager.addView(container, params)
                    isAttached = true
                    scheduleSemiHide()
                } catch (_: Exception) {
                    cleanupReferences()
                }
            } else {
                cleanupReferences()
            }
        }
    }

    /**
     * 彻底移除悬浮球与快捷菜单
     */
    fun detach() {
        cancelSemiHide()
        snapAnimator?.cancel()
        snapAnimator = null
        dismissQuickMenu()
        OverlayWindowHelper.safeRemoveView(windowManager, rootContainer)
        cleanupReferences()
        isAttached = false
    }

    /**
     * 截屏瞬间将悬浮球设为 INVISIBLE（保留布局不闪烁），保证截图中完全不出现悬浮球自身
     */
    fun setInvisibleForCapture() {
        cancelSemiHide()
        dismissQuickMenu()
        snapAnimator?.cancel()
        rootContainer?.visibility = View.INVISIBLE
        rootContainer?.invalidate()
    }

    /**
     * 截屏/提问流程结束后恢复悬浮球可见
     */
    fun restoreVisibleAfterSession() {
        if (!currentSettings.floatingBallEnabled) {
            detach()
            return
        }
        if (!isAttached) {
            attach()
            return
        }
        rootContainer?.visibility = View.VISIBLE
        applySemiHiddenState(semiHidden = false, animate = false)
        scheduleSemiHide()
    }

    /**
     * 横竖屏切换或分屏尺寸变化时，恢复当前方向记忆的停靠位置
     */
    fun onConfigurationChanged() {
        if (!isAttached) return
        dismissQuickMenu()
        snapAnimator?.cancel()
        val isLandscape = isCurrentLandscape()
        val dock = if (isLandscape) currentSettings.landscapeDock else currentSettings.portraitDock
        isDockedRight = dock.dockRight
        updateVisualAlignmentForEdge()

        val bounds = getDisplayBounds()
        val params = layoutParams ?: return
        val safeRange = getSafeVerticalRange(bounds.height(), params.height)
        params.y = (safeRange.first + (safeRange.last - safeRange.first) * dock.yFraction)
            .roundToInt()
            .coerceIn(safeRange.first, safeRange.last)
        params.x = computeDockedX(
            displayWidth = bounds.width(),
            containerWidth = params.width,
            dockRight = isDockedRight,
            semiHidden = isSemiHidden
        )
        safeUpdateLayout()
        rootContainer?.updateGestureExclusion()
    }

    private fun resolveBallWindowType(): Int {
        return if (Settings.canDrawOverlays(serviceContext)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    private fun updateBallAppearance() {
        val visual = ballVisualView ?: return
        val icon = ballIconView ?: return
        val ballSizePx = dpToPx(currentSettings.ballSizeDp.toFloat())
        val innerExtendPx = dpToPx(INNER_TOUCH_EXTEND_DP)
        val containerHeight = ballSizePx + dpToPx(VERTICAL_TOUCH_PADDING_DP * 2)

        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#0F1E2A"), Color.parseColor("#1A4854"))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dpToPx(1.5f), Color.parseColor("#B8EBF5"))
        }
        visual.background = bg
        visual.alpha = if (isSemiHidden) {
            (currentSettings.ballAlpha * 0.60f).coerceAtLeast(0.25f)
        } else {
            currentSettings.ballAlpha
        }

        val lp = visual.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            lp.width = ballSizePx
            lp.height = ballSizePx
            lp.gravity = if (isDockedRight) {
                Gravity.END or Gravity.CENTER_VERTICAL
            } else {
                Gravity.START or Gravity.CENTER_VERTICAL
            }
            visual.layoutParams = lp
        }

        val iconSizePx = (ballSizePx * 0.56f).roundToInt()
        (icon.layoutParams as? FrameLayout.LayoutParams)?.let { iconLp ->
            iconLp.width = iconSizePx
            iconLp.height = iconSizePx
            icon.layoutParams = iconLp
        }

        layoutParams?.let { params ->
            params.width = ballSizePx + innerExtendPx
            params.height = containerHeight
            safeUpdateLayout()
        }
    }

    private fun updateVisualAlignmentForEdge() {
        val visual = ballVisualView ?: return
        val lp = visual.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetGravity = if (isDockedRight) {
            Gravity.END or Gravity.CENTER_VERTICAL
        } else {
            Gravity.START or Gravity.CENTER_VERTICAL
        }
        if (lp.gravity != targetGravity) {
            lp.gravity = targetGravity
            visual.layoutParams = lp
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling(container: BallContainerView) {
        val touchSlop = ViewConfiguration.get(themedContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startWindowX = 0
        var startWindowY = 0
        var isDragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!isDragging && isAttached) {
                longPressTriggered = true
                container.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showQuickMenu()
            }
        }

        container.setOnTouchListener { _, event ->
            val params = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dismissQuickMenu()
                    cancelSemiHide()
                    snapAnimator?.cancel()
                    if (isSemiHidden) {
                        // 手指/手写笔碰到半隐藏悬浮球时立即恢复全显，方便看清并拖出
                        applySemiHiddenState(semiHidden = false, animate = false)
                    }
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWindowX = params.x
                    startWindowY = params.y
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    // 手写笔点击时偶有微抖，适度提高拖动阈值避免误把单击判成拖动
                    val effectiveSlop = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
                        (touchSlop * 1.15f).roundToInt()
                    } else {
                        touchSlop
                    }
                    if (!isDragging && (abs(dx) > effectiveSlop || abs(dy) > effectiveSlop)) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val bounds = getDisplayBounds()
                        val safeRange = getSafeVerticalRange(bounds.height(), params.height)
                        params.x = (startWindowX + dx.roundToInt())
                            .coerceIn(-params.width / 3, bounds.width() - params.width * 2 / 3)
                        params.y = (startWindowY + dy.roundToInt())
                            .coerceIn(safeRange.first, safeRange.last)
                        safeUpdateLayout()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        val bounds = getDisplayBounds()
                        val centerX = params.x + params.width / 2
                        isDockedRight = centerX >= bounds.width() / 2
                        updateVisualAlignmentForEdge()
                        snapToCurrentDockPosition(animate = true)

                        val safeRange = getSafeVerticalRange(bounds.height(), params.height)
                        val span = (safeRange.last - safeRange.first).coerceAtLeast(1)
                        val yFraction = ((params.y - safeRange.first).toFloat() / span).coerceIn(0.05f, 0.92f)
                        onDockPositionChanged(isCurrentLandscape(), isDockedRight, yFraction)
                        scheduleSemiHide()
                    } else if (!longPressTriggered) {
                        // 单击：立即触发截屏框选
                        onSingleTapCapture()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        snapToCurrentDockPosition(animate = true)
                    }
                    scheduleSemiHide()
                    true
                }

                else -> false
            }
        }
    }

    private fun snapToCurrentDockPosition(animate: Boolean) {
        val params = layoutParams ?: return
        val bounds = getDisplayBounds()
        val targetX = computeDockedX(
            displayWidth = bounds.width(),
            containerWidth = params.width,
            dockRight = isDockedRight,
            semiHidden = false
        )
        isSemiHidden = false
        ballVisualView?.alpha = currentSettings.ballAlpha
        animateWindowX(targetX, animate)
    }

    private fun applySemiHiddenState(semiHidden: Boolean, animate: Boolean) {
        val params = layoutParams ?: return
        isSemiHidden = semiHidden
        val bounds = getDisplayBounds()
        val targetX = computeDockedX(
            displayWidth = bounds.width(),
            containerWidth = params.width,
            dockRight = isDockedRight,
            semiHidden = semiHidden
        )
        ballVisualView?.alpha = if (semiHidden) {
            (currentSettings.ballAlpha * 0.58f).coerceAtLeast(0.25f)
        } else {
            currentSettings.ballAlpha
        }
        animateWindowX(targetX, animate)
    }

    private fun animateWindowX(targetX: Int, animate: Boolean) {
        val params = layoutParams ?: return
        snapAnimator?.cancel()
        if (!animate || params.x == targetX) {
            params.x = targetX
            safeUpdateLayout()
            rootContainer?.updateGestureExclusion()
            return
        }
        val startX = params.x
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                safeUpdateLayout()
            }
            start()
        }
    }

    /**
     * 计算悬浮球贴边位置：
     * - 正常态：紧贴屏幕边缘并留 6dp 呼吸间距，彻底远离侧滑返回热区；
     * - 半隐藏态：仅向屏幕边缘缩进 40% 直径（仍露出约 60% 球体 + 12dp 内侧隐藏抓握区），
     *   既不遮挡享做笔记/云记工具栏，又让手指和手写笔在 MagicOS 上极易拖出而不误触返回手势。
     */
    private fun computeDockedX(
        displayWidth: Int,
        containerWidth: Int,
        dockRight: Boolean,
        semiHidden: Boolean
    ): Int {
        val ballPx = dpToPx(currentSettings.ballSizeDp.toFloat())
        val normalMargin = dpToPx(6f)
        val hiddenInset = (ballPx * 0.40f).roundToInt()
        return if (dockRight) {
            if (semiHidden) {
                displayWidth - containerWidth + hiddenInset
            } else {
                displayWidth - containerWidth - normalMargin
            }
        } else {
            if (semiHidden) {
                -hiddenInset
            } else {
                normalMargin
            }
        }
    }

    /**
     * 长按弹出的微型快捷菜单（进入主 App / 恢复上次解答 / 暂时隐藏悬浮球）
     */
    private fun showQuickMenu() {
        dismissQuickMenu()
        val ballParams = layoutParams ?: return
        val bounds = getDisplayBounds()

        val menuLayout = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dpToPx(8f)
            val padV = dpToPx(6f)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(14f).toFloat()
                setColor(Color.parseColor("#F520242C"))
                setStroke(dpToPx(1f), Color.parseColor("#33FFFFFF"))
            }
            elevation = dpToPx(10f).toFloat()
        }

        fun addMenuItem(label: String, accent: Boolean = false, onClick: () -> Unit) {
            val tv = TextView(themedContext).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (accent) Color.parseColor("#8AB4F8") else Color.WHITE)
                setPadding(dpToPx(14f), dpToPx(10f), dpToPx(14f), dpToPx(10f))
                setOnClickListener {
                    dismissQuickMenu()
                    onClick()
                }
            }
            menuLayout.addView(
                tv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        if (hasMinimizedSessionProvider()) {
            addMenuItem("恢复上次提问卡片", accent = true) {
                onRestoreMinimizedSession()
            }
        }
        addMenuItem("打开 笔问 主界面") {
            onOpenMainApp()
        }
        addMenuItem("暂时隐藏悬浮球") {
            onTemporaryHideBall()
        }

        // 点击菜单外部自动关闭，不阻塞底层应用
        val menuRoot = object : FrameLayout(themedContext) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismissQuickMenu()
                    scheduleSemiHide()
                    return true
                }
                return super.onTouchEvent(event)
            }
        }
        menuRoot.addView(menuLayout)

        val estimatedMenuWidth = dpToPx(176f)
        val estimatedMenuHeight = dpToPx(148f)
        val menuX = if (isDockedRight) {
            (ballParams.x - estimatedMenuWidth - dpToPx(8f)).coerceAtLeast(dpToPx(12f))
        } else {
            (ballParams.x + ballParams.width + dpToPx(8f))
                .coerceAtMost(bounds.width() - estimatedMenuWidth - dpToPx(12f))
        }
        val menuY = ballParams.y.coerceIn(
            dpToPx(40f),
            (bounds.height() - estimatedMenuHeight - dpToPx(32f)).coerceAtLeast(dpToPx(40f))
        )

        val menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            currentWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = menuX
            y = menuY
        }

        try {
            windowManager.addView(menuRoot, menuParams)
            quickMenuView = menuRoot
        } catch (_: Exception) {
            quickMenuView = null
        }
    }

    private fun dismissQuickMenu() {
        OverlayWindowHelper.safeRemoveView(windowManager, quickMenuView)
        quickMenuView = null
    }

    private fun scheduleSemiHide() {
        cancelSemiHide()
        if (currentSettings.autoSemiHide) {
            mainHandler.postDelayed(semiHideRunnable, IDLE_SEMI_HIDE_DELAY_MS)
        }
    }

    private fun cancelSemiHide() {
        mainHandler.removeCallbacks(semiHideRunnable)
    }

    private fun safeUpdateLayout() {
        val view = rootContainer ?: return
        val params = layoutParams ?: return
        if (!isAttached || !view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
            // 窗口分离瞬间忽略更新
        }
    }

    private fun getDisplayBounds(): Rect {
        return windowManager.maximumWindowMetrics.bounds
    }

    private fun getSafeVerticalRange(displayHeight: Int, containerHeight: Int): IntRange {
        val insets = windowManager.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val minY = (insets.top + dpToPx(8f)).coerceAtLeast(dpToPx(24f))
        val maxY = (displayHeight - insets.bottom - containerHeight - dpToPx(8f))
            .coerceAtLeast(minY + 1)
        return minY..maxY
    }

    private fun isCurrentLandscape(): Boolean {
        val bounds = getDisplayBounds()
        return if (bounds.width() != bounds.height()) {
            bounds.width() > bounds.height()
        } else {
            serviceContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            serviceContext.resources.displayMetrics
        ).roundToInt()
    }

    private fun cleanupReferences() {
        rootContainer = null
        ballVisualView = null
        ballIconView = null
        layoutParams = null
        quickMenuView = null
    }

    /**
     * 悬浮球容器：自动注册系统边缘手势排除区域（SystemGestureExclusionRects），
     * 防止 MagicOS 左右侧滑返回手势劫持悬浮球拖出与点击事件。
     */
    private inner class BallContainerView(context: Context) : FrameLayout(context) {
        private val exclusionRect = Rect()

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            updateGestureExclusion()
        }

        fun updateGestureExclusion() {
            if (width > 0 && height > 0) {
                exclusionRect.set(0, 0, width, height)
                systemGestureExclusionRects = listOf(exclusionRect)
            }
        }
    }

    companion object {
        private const val IDLE_SEMI_HIDE_DELAY_MS = 3_000L
        private const val LONG_PRESS_TIMEOUT_MS = 450L
        private const val INNER_TOUCH_EXTEND_DP = 14f
        private const val VERTICAL_TOUCH_PADDING_DP = 6f
    }
}
