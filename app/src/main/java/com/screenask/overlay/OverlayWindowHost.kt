package com.screenask.overlay

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.screenask.R

/**
 * 为挂载在 WindowManager 中的 ComposeView 提供完整的 Lifecycle / SavedState / ViewModelStore 宿主。
 * 窗口销毁时严格推进至 DESTROYED 并清理 ViewModelStore，防止 Compose 协程与状态泄漏。
 */
class OverlayComposeLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    fun attachToView(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    fun onCreate() {
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    fun onResume() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
    }
}

/**
 * 悬浮窗上下文与 ComposeView 构建辅助工具
 */
object OverlayWindowHelper {

    /**
     * 使用 ContextThemeWrapper 包装 Service 上下文：
     * 不仅供 ComposeView 正常解析主题属性，也为后续 M1 在悬浮窗中创建 WebView 提供带主题的 Context。
     */
    fun createThemedContext(baseContext: Context): Context {
        return ContextThemeWrapper(baseContext, R.style.Theme_ScreenAsk_Overlay)
    }

    /**
     * 构建已绑定独立生命周期宿主的 ComposeView
     */
    fun createComposeView(
        themedContext: Context,
        lifecycleOwner: OverlayComposeLifecycleOwner,
        content: @Composable () -> Unit
    ): ComposeView {
        return ComposeView(themedContext).apply {
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycleOwner)
            )
            lifecycleOwner.attachToView(this)
            setContent(content)
        }
    }

    /**
     * 安全从 WindowManager 移除 View，忽略已分离或窗口失效异常
     */
    fun safeRemoveView(windowManager: WindowManager, view: View?) {
        if (view == null) return
        try {
            if (view.isAttachedToWindow) {
                windowManager.removeViewImmediate(view)
            }
        } catch (_: IllegalArgumentException) {
            // 视图可能已被系统提前回收或移除
        } catch (_: Exception) {
            // 兜底防崩溃
        }
    }
}
