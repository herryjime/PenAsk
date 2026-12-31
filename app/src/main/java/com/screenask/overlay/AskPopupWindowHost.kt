package com.screenask.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.screenask.ui.theme.ScreenAskTheme
import kotlin.math.roundToInt

/**
 * 悬浮提问卡片 WindowManager 宿主：
 * 负责浮层挂载/回退、方案 A 点击外部穿透、焦点切换、软键盘避让、拖拽缩放与防卡死返回键。
 */
internal class AskPopupWindowHost(
    private val serviceContext: Context,
    private val windowManager: WindowManager,
    private val useAccessibilityOverlay: Boolean,
    private val onOutsideTouch: () -> Unit,
    private val onBackPressed: () -> Boolean
) {
    private val themedContext = OverlayWindowHelper.createThemedContext(serviceContext)
    private val imm = serviceContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private var rootFrame: PopupRootFrame? = null
    private var lifecycleOwner: OverlayComposeLifecycleOwner? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var backInvokedCallback: OnBackInvokedCallback? = null

    private var isWindowFocusable = true
    private var pendingShowImeOnWindowFocus = false
    private var isAdjustedForIme = false
    private var preImeY = 0
    private var preImeHeight = 0

    var composeFocusManager: FocusManager? = null
    var isAttached = false; private set
    var actualUsingA11yOverlay = false; private set
    var isCardFocusedUiState by mutableStateOf(true); private set

    fun attach(content: @Composable () -> Unit) {
        if (isAttached) return
        val windowType = resolvePopupWindowType()
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = OverlayWindowHelper.systemBarInsets(windowManager)
        val isLandscape = bounds.width() > bounds.height()

        val defaultW = dp(if (isLandscape) 470f else 410f).coerceAtMost(bounds.width() - dp(if (isLandscape) 32f else 24f))
        val usableH = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(dp(380f))
        val defaultH = minOf(dp(640f), (usableH * 0.78f).roundToInt()).coerceAtLeast(dp(340f))
        val initX = if (isLandscape) (bounds.width() - defaultW - dp(24f)).coerceAtLeast(dp(12f))
        else ((bounds.width() - defaultW) / 2).coerceAtLeast(dp(12f))
        val initY = (insets.top + dp(20f)).coerceAtMost(
            (bounds.height() - insets.bottom - defaultH - dp(16f)).coerceAtLeast(insets.top + dp(12f))
        )

        isWindowFocusable = true; isCardFocusedUiState = true
        isAdjustedForIme = false; pendingShowImeOnWindowFocus = false

        val params = WindowManager.LayoutParams(
            defaultW, defaultH, windowType, buildWindowFlags(focusable = true), PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START; x = initX; y = initY
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        }
        windowParams = params

        val owner = OverlayComposeLifecycleOwner().apply { onCreate() }
        lifecycleOwner = owner
        val composeView = OverlayWindowHelper.createComposeView(themedContext, owner) { ScreenAskTheme { content() } }
        val root = PopupRootFrame(themedContext).apply {
            isFocusable = true; isFocusableInTouchMode = true
            addView(composeView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        owner.attachToView(root)
        setupImeInsetsListener(root)
        rootFrame = root

        OverlayWindowHelper.addViewWithA11yFallback(windowManager, root, params).fold(
            onSuccess = { type ->
                actualUsingA11yOverlay = (type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                owner.onResume()
                isAttached = true
                backInvokedCallback = OverlayWindowHelper.registerBackCallback(root) { onBackPressed() }
            },
            onFailure = { err ->
                owner.onDestroy(); lifecycleOwner = null; rootFrame = null; windowParams = null
                Toast.makeText(serviceContext, "悬浮窗创建失败：${err.localizedMessage ?: "请检查悬浮窗与无障碍权限"}", Toast.LENGTH_SHORT).show()
            }
        )
    }

    fun detach() {
        composeFocusManager = null
        rootFrame?.let {
            OverlayWindowHelper.unregisterBackCallback(it, backInvokedCallback)
            ViewCompat.setOnApplyWindowInsetsListener(it, null)
        }
        backInvokedCallback = null
        lifecycleOwner?.onDestroy(); lifecycleOwner = null
        OverlayWindowHelper.safeRemoveView(windowManager, rootFrame)
        rootFrame = null; windowParams = null
        isAttached = false; isAdjustedForIme = false; pendingShowImeOnWindowFocus = false
    }

    fun onConfigurationChanged() {
        if (!isAttached) return
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = OverlayWindowHelper.systemBarInsets(windowManager)
        params.width = params.width.coerceIn(dp(320f), (bounds.width() - dp(24f)).coerceAtLeast(dp(280f)))
        params.height = params.height.coerceIn(dp(280f), ((bounds.height() - insets.top - insets.bottom) * 0.82f).roundToInt().coerceAtLeast(dp(280f)))
        params.x = params.x.coerceIn(dp(8f), (bounds.width() - params.width - dp(8f)).coerceAtLeast(dp(8f)))
        params.y = params.y.coerceIn(insets.top + dp(8f), (bounds.height() - insets.bottom - params.height - dp(8f)).coerceAtLeast(insets.top + dp(8f)))
        isAdjustedForIme = false
        OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
    }

    fun postOnWindowIfAttached(action: () -> Unit): Boolean {
        val host = rootFrame?.takeIf { it.isAttachedToWindow } ?: return false
        host.post(action); return true
    }

    fun isFocusableNow(): Boolean = isWindowFocusable

    fun setWindowFocusable(focusable: Boolean) {
        if (isWindowFocusable == focusable) return
        val params = windowParams ?: return
        isWindowFocusable = focusable; isCardFocusedUiState = focusable
        params.flags = buildWindowFlags(focusable)
        OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
        if (!focusable) {
            pendingShowImeOnWindowFocus = false
            composeFocusManager?.clearFocus(force = true)
            rootFrame?.clearFocus()
            hideSoftKeyboard()
        }
    }

    fun clearFocusAndHideKeyboard() { composeFocusManager?.clearFocus(force = true); hideSoftKeyboard() }

    fun hideSoftKeyboard() {
        val token = rootFrame?.windowToken ?: return
        imm.hideSoftInputFromWindow(token, 0)
    }

    fun requestSoftKeyboard() {
        val root = rootFrame ?: return
        if (!isWindowFocusable) { pendingShowImeOnWindowFocus = true; setWindowFocusable(true); return }
        if (root.hasWindowFocus()) {
            val target = root.findFocus() ?: root
            target.post { imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            pendingShowImeOnWindowFocus = true
        }
    }

    fun dragWindowBy(dx: Float, dy: Float) {
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = OverlayWindowHelper.systemBarInsets(windowManager)
        val margin = dp(8f)
        params.x = (params.x + dx.roundToInt()).coerceIn(margin, (bounds.width() - params.width - margin).coerceAtLeast(margin))
        params.y = (params.y + dy.roundToInt()).coerceIn(insets.top + margin, (bounds.height() - insets.bottom - dp(64f)).coerceAtLeast(insets.top + margin))
        if (isAdjustedForIme) preImeY = params.y
        OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
    }

    fun resizeWindowBy(dx: Float, dy: Float) {
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = OverlayWindowHelper.systemBarInsets(windowManager)
        params.width = (params.width + dx.roundToInt()).coerceIn(dp(300f), (bounds.width() - params.x - dp(8f)).coerceAtLeast(dp(300f)))
        params.height = (params.height + dy.roundToInt()).coerceIn(dp(260f), (bounds.height() - params.y - insets.bottom - dp(8f)).coerceAtLeast(dp(260f)))
        if (isAdjustedForIme) preImeHeight = params.height
        OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
    }

    private fun resolvePopupWindowType(): Int {
        if (useAccessibilityOverlay) return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        if (Settings.canDrawOverlays(serviceContext)) return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        Toast.makeText(serviceContext, "未授权悬浮窗权限，已临时使用无障碍浮层；建议开启悬浮窗权限以防遮挡软键盘", Toast.LENGTH_LONG).show()
        return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    }

    private fun buildWindowFlags(focusable: Boolean): Int {
        val base = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return if (focusable) base else (base or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun setupImeInsetsListener(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val params = windowParams ?: return@setOnApplyWindowInsetsListener insets
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val imeOverlap = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val sysInsets = OverlayWindowHelper.systemBarInsets(windowManager)
            if (imeVisible && imeOverlap > 0) {
                if (!isAdjustedForIme) { preImeY = params.y; preImeHeight = params.height; isAdjustedForIme = true }
                val minY = sysInsets.top + dp(8f)
                val targetY = params.y - imeOverlap - dp(8f)
                if (targetY >= minY) params.y = targetY
                else { params.y = minY; params.height = (params.height - (minY - targetY)).coerceAtLeast(dp(240f)) }
                OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
            } else if (!imeVisible && isAdjustedForIme) {
                isAdjustedForIme = false
                val bounds = windowManager.maximumWindowMetrics.bounds
                params.height = preImeHeight.coerceAtMost(bounds.height() - sysInsets.top - sysInsets.bottom - dp(16f))
                params.y = preImeY.coerceIn(sysInsets.top + dp(8f), (bounds.height() - sysInsets.bottom - params.height - dp(8f)).coerceAtLeast(sysInsets.top + dp(8f)))
                OverlayWindowHelper.safeUpdateLayout(windowManager, rootFrame, params)
            }
            insets
        }
    }

    private fun dp(v: Float): Int = OverlayWindowHelper.dpToPx(serviceContext, v)

    private inner class PopupRootFrame(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { onOutsideTouch(); setWindowFocusable(false); return false }
                MotionEvent.ACTION_DOWN -> if (!isWindowFocusable) setWindowFocusable(true)
            }
            return super.dispatchTouchEvent(ev)
        }
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus && pendingShowImeOnWindowFocus) {
                pendingShowImeOnWindowFocus = false
                val target = findFocus() ?: this
                target.post { imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT) }
            }
        }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && onBackPressed()) return true
            return super.dispatchKeyEvent(event)
        }
    }
}
