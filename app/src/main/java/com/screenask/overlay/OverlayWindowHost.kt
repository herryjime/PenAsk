package com.screenask.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Insets
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.*
import androidx.savedstate.*
import com.screenask.R
import kotlin.math.roundToInt

/** 为 WindowManager 内的 ComposeView 提供完整的 Lifecycle / SavedState / ViewModelStore 宿主 */
class OverlayComposeLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    fun attachToView(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    fun onCreate() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    fun onResume() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        val state = lifecycleRegistry.currentState
        if (state != Lifecycle.State.DESTROYED) {
            if (state.isAtLeast(Lifecycle.State.RESUMED)) lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            if (state.isAtLeast(Lifecycle.State.STARTED)) lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
    }
}

/** 悬浮窗通用上下文、WindowManager 挂载、系统栏 Insets 与预测返回键辅助工具 */
object OverlayWindowHelper {
    /** 使用 ContextThemeWrapper 包装 Service 上下文，兼容 ComposeView 与悬浮窗 WebView */
    fun createThemedContext(baseContext: Context): Context =
        ContextThemeWrapper(baseContext, R.style.Theme_ScreenAsk_Overlay)

    fun createComposeView(
        themedContext: Context,
        lifecycleOwner: OverlayComposeLifecycleOwner,
        content: @Composable () -> Unit
    ): ComposeView = ComposeView(themedContext).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycleOwner))
        lifecycleOwner.attachToView(this)
        setContent(content)
    }

    fun safeRemoveView(windowManager: WindowManager, view: View?) {
        if (view == null) return
        try {
            if (view.isAttachedToWindow) windowManager.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    fun safeUpdateLayout(wm: WindowManager, view: View?, params: WindowManager.LayoutParams?) {
        if (view == null || params == null || !view.isAttachedToWindow) return
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    /** 尝试按首选窗口类型挂载，失败且非无障碍层时自动回退 TYPE_ACCESSIBILITY_OVERLAY */
    fun addViewWithA11yFallback(
        wm: WindowManager,
        view: View,
        params: WindowManager.LayoutParams
    ): Result<Int> = try {
        wm.addView(view, params)
        Result.success(params.type)
    } catch (e: Exception) {
        if (params.type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            Result.failure(e)
        } else {
            params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            try {
                wm.addView(view, params)
                Result.success(params.type)
            } catch (fallbackErr: Exception) {
                Result.failure(fallbackErr)
            }
        }
    }

    fun systemBarInsets(wm: WindowManager): Insets =
        wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())

    fun dpToPx(context: Context, dp: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.resources.displayMetrics).roundToInt()

    fun roundedBg(fillHex: String, radiusPx: Float, strokePx: Int = 0, strokeHex: String? = null) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(fillHex))
            if (strokePx > 0 && strokeHex != null) setStroke(strokePx, Color.parseColor(strokeHex))
        }

    fun registerBackCallback(view: View, onBack: () -> Unit): OnBackInvokedCallback? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val cb = OnBackInvokedCallback { onBack() }
        view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        return cb
    }

    fun unregisterBackCallback(view: View, callback: OnBackInvokedCallback?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && callback != null) {
            try {
                view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
            } catch (_: Exception) {
            }
        }
    }
}
