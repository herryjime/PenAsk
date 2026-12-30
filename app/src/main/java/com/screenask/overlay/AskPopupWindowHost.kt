package com.screenask.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.screenask.ui.theme.ScreenAskTheme
import kotlin.math.roundToInt

/**
 * 悬浮提问卡片的 WindowManager 窗口宿主：
 * - 统一管理 TYPE_APPLICATION_OVERLAY / TYPE_ACCESSIBILITY_OVERLAY 挂载、拖拽位移、右下角缩放与横竖屏适配；
 * - 实现方案 A 点击卡片外部穿透到底层笔记 App、自动释放焦点并收起软键盘；
 * - 实现防卡死返回键与基于 WindowInsetsCompat.Type.ime() 的无抖动软键盘避让。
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

    private var isWindowFocusable: Boolean = true
    private var pendingShowImeOnWindowFocus: Boolean = false

    // 软键盘避让状态
    private var isAdjustedForIme: Boolean = false
    private var preImeY: Int = 0
    private var preImeHeight: Int = 0

    var composeFocusManager: FocusManager? = null
    var isAttached: Boolean = false
        private set
    var actualUsingA11yOverlay: Boolean = false
        private set
    var isCardFocusedUiState by mutableStateOf(true)
        private set

    fun attach(content: @Composable () -> Unit) {
        if (isAttached) return

        val windowType = resolvePopupWindowType()
        actualUsingA11yOverlay = (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val isLandscape = bounds.width() > bounds.height()

        val defaultWidth = if (isLandscape) {
            dpToPx(470f).coerceAtMost(bounds.width() - dpToPx(32f))
        } else {
            dpToPx(410f).coerceAtMost(bounds.width() - dpToPx(24f))
        }
        val usableHeight = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(dpToPx(380f))
        val defaultHeight = minOf(dpToPx(640f), (usableHeight * 0.78f).roundToInt())
            .coerceAtLeast(dpToPx(340f))

        val initialX = if (isLandscape) {
            (bounds.width() - defaultWidth - dpToPx(24f)).coerceAtLeast(dpToPx(12f))
        } else {
            ((bounds.width() - defaultWidth) / 2).coerceAtLeast(dpToPx(12f))
        }
        val initialY = (insets.top + dpToPx(20f))
            .coerceAtMost(
                (bounds.height() - insets.bottom - defaultHeight - dpToPx(16f))
                    .coerceAtLeast(insets.top + dpToPx(12f))
            )

        isWindowFocusable = true
        isCardFocusedUiState = true
        isAdjustedForIme = false
        pendingShowImeOnWindowFocus = false

        val params = WindowManager.LayoutParams(
            defaultWidth,
            defaultHeight,
            windowType,
            buildWindowFlags(focusable = true),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        }
        windowParams = params

        val owner = OverlayComposeLifecycleOwner()
        owner.onCreate()
        lifecycleOwner = owner

        val composeView = OverlayWindowHelper.createComposeView(themedContext, owner) {
            ScreenAskTheme {
                content()
            }
        }

        val root = PopupRootFrame(themedContext).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        owner.attachToView(root)
        setupImeInsetsListener(root)
        rootFrame = root

        try {
            windowManager.addView(root, params)
            owner.onResume()
            isAttached = true
            registerPredictiveBackHandler(root)
        } catch (e: Exception) {
            if (params.type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                actualUsingA11yOverlay = true
                try {
                    windowManager.addView(root, params)
                    owner.onResume()
                    isAttached = true
                    registerPredictiveBackHandler(root)
                } catch (_: Exception) {
                    owner.onDestroy()
                    lifecycleOwner = null
                    rootFrame = null
                    windowParams = null
                    Toast.makeText(serviceContext, "悬浮窗创建失败，请检查悬浮窗与无障碍权限", Toast.LENGTH_SHORT).show()
                }
            } else {
                owner.onDestroy()
                lifecycleOwner = null
                rootFrame = null
                windowParams = null
                Toast.makeText(serviceContext, "悬浮窗创建失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun detach() {
        composeFocusManager = null
        val root = rootFrame
        if (root != null) {
            unregisterPredictiveBackHandler(root)
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
        }
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
        OverlayWindowHelper.safeRemoveView(windowManager, root)
        rootFrame = null
        windowParams = null
        isAttached = false
        isAdjustedForIme = false
        pendingShowImeOnWindowFocus = false
    }

    fun onConfigurationChanged() {
        if (!isAttached) return
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val maxW = (bounds.width() - dpToPx(24f)).coerceAtLeast(dpToPx(280f))
        val maxH = ((bounds.height() - insets.top - insets.bottom) * 0.82f).roundToInt()
            .coerceAtLeast(dpToPx(280f))

        params.width = params.width.coerceIn(dpToPx(320f), maxW)
        params.height = params.height.coerceIn(dpToPx(280f), maxH)
        params.x = params.x.coerceIn(
            dpToPx(8f),
            (bounds.width() - params.width - dpToPx(8f)).coerceAtLeast(dpToPx(8f))
        )
        params.y = params.y.coerceIn(
            insets.top + dpToPx(8f),
            (bounds.height() - insets.bottom - params.height - dpToPx(8f))
                .coerceAtLeast(insets.top + dpToPx(8f))
        )
        isAdjustedForIme = false
        safeUpdateLayout()
    }

    fun postOnWindowIfAttached(action: () -> Unit): Boolean {
        val host = rootFrame
        if (host != null && host.isAttachedToWindow) {
            host.post(action)
            return true
        }
        return false
    }

    fun isFocusableNow(): Boolean = isWindowFocusable

    fun setWindowFocusable(focusable: Boolean) {
        if (isWindowFocusable == focusable) return
        val params = windowParams ?: return
        isWindowFocusable = focusable
        isCardFocusedUiState = focusable
        params.flags = buildWindowFlags(focusable)
        safeUpdateLayout()
        if (!focusable) {
            pendingShowImeOnWindowFocus = false
            composeFocusManager?.clearFocus(force = true)
            rootFrame?.clearFocus()
            hideSoftKeyboard()
        }
    }

    fun clearFocusAndHideKeyboard() {
        composeFocusManager?.clearFocus(force = true)
        hideSoftKeyboard()
    }

    fun hideSoftKeyboard() {
        val view = rootFrame ?: return
        val token = view.windowToken ?: return
        imm.hideSoftInputFromWindow(token, 0)
    }

    fun requestSoftKeyboard() {
        val root = rootFrame ?: return
        if (!isWindowFocusable) {
            pendingShowImeOnWindowFocus = true
            setWindowFocusable(true)
            return
        }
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
        val insets = getSystemBarInsets()
        val margin = dpToPx(8f)
        val maxX = (bounds.width() - params.width - margin).coerceAtLeast(margin)
        val minY = insets.top + margin
        val maxY = (bounds.height() - insets.bottom - dpToPx(64f)).coerceAtLeast(minY)

        params.x = (params.x + dx.roundToInt()).coerceIn(margin, maxX)
        params.y = (params.y + dy.roundToInt()).coerceIn(minY, maxY)
        if (isAdjustedForIme) preImeY = params.y
        safeUpdateLayout()
    }

    fun resizeWindowBy(dx: Float, dy: Float) {
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val maxW = (bounds.width() - params.x - dpToPx(8f)).coerceAtLeast(dpToPx(300f))
        val maxH = (bounds.height() - params.y - insets.bottom - dpToPx(8f)).coerceAtLeast(dpToPx(260f))

        params.width = (params.width + dx.roundToInt()).coerceIn(dpToPx(300f), maxW)
        params.height = (params.height + dy.roundToInt()).coerceIn(dpToPx(260f), maxH)
        if (isAdjustedForIme) preImeHeight = params.height
        safeUpdateLayout()
    }

    private fun resolvePopupWindowType(): Int {
        if (useAccessibilityOverlay) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        return if (Settings.canDrawOverlays(serviceContext)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            Toast.makeText(
                serviceContext,
                "未授权悬浮窗权限，已临时使用无障碍浮层；建议开启悬浮窗权限以防遮挡软键盘",
                Toast.LENGTH_LONG
            ).show()
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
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
            val statusTop = getSystemBarInsets().top

            if (imeVisible && imeOverlap > 0) {
                if (!isAdjustedForIme) {
                    preImeY = params.y
                    preImeHeight = params.height
                    isAdjustedForIme = true
                }
                val minY = statusTop + dpToPx(8f)
                val targetY = params.y - imeOverlap - dpToPx(8f)
                if (targetY >= minY) {
                    params.y = targetY
                } else {
                    val shortage = minY - targetY
                    params.y = minY
                    params.height = (params.height - shortage).coerceAtLeast(dpToPx(240f))
                }
                safeUpdateLayout()
            } else if (!imeVisible && isAdjustedForIme) {
                isAdjustedForIme = false
                val bounds = windowManager.maximumWindowMetrics.bounds
                val navBottom = getSystemBarInsets().bottom
                params.height = preImeHeight.coerceAtMost(bounds.height() - statusTop - navBottom - dpToPx(16f))
                params.y = preImeY.coerceIn(
                    statusTop + dpToPx(8f),
                    (bounds.height() - navBottom - params.height - dpToPx(8f))
                        .coerceAtLeast(statusTop + dpToPx(8f))
                )
                safeUpdateLayout()
            }
            insets
        }
    }

    private fun registerPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { onBackPressed() }
            backInvokedCallback = callback
            view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
        }
    }

    private fun unregisterPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { cb ->
                try {
                    view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb)
                } catch (_: Exception) {
                }
            }
            backInvokedCallback = null
        }
    }

    private fun safeUpdateLayout() {
        val root = rootFrame ?: return
        val params = windowParams ?: return
        if (!isAttached || !root.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: Exception) {
        }
    }

    private fun getSystemBarInsets(): android.graphics.Insets {
        return windowManager.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            serviceContext.resources.displayMetrics
        ).roundToInt()
    }

    private inner class PopupRootFrame(context: Context) : FrameLayout(context) {

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> {
                    onOutsideTouch()
                    setWindowFocusable(false)
                    return false
                }

                MotionEvent.ACTION_DOWN -> {
                    if (!isWindowFocusable) {
                        setWindowFocusable(true)
                    }
                }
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
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (onBackPressed()) return true
            }
            return super.dispatchKeyEvent(event)
        }
    }
}
