package com.screenask.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.Configuration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.screenask.ScreenAskApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/** 核心无障碍服务：仅承担按需截屏与悬浮窗托管，零事件订阅待机零耗电 */
class ScreenAskAccessibilityService : AccessibilityService() {
    private var serviceScope: CoroutineScope? = null
    private var coordinator: OverlaySessionCoordinator? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as ScreenAskApp
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { serviceScope = it }
        val session = OverlaySessionCoordinator(this, wm, app.container, scope).also { coordinator = it }
        activeInstance = WeakReference(this)
        app.container.updateServiceStatus { it.copy(accessibilityConnected = true) }
        scope.launch {
            app.container.settingsDataStore.settingsFlow.collectLatest(session::applySettings)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        coordinator?.onConfigurationChanged()
    }

    override fun onDestroy() {
        coordinator?.destroy()
        coordinator = null
        serviceScope?.cancel()
        serviceScope = null
        (application as? ScreenAskApp)?.container?.releaseOverlayResources()
        if (activeInstance?.get() === this) activeInstance = null
        super.onDestroy()
    }

    fun triggerCaptureFromUi() {
        coordinator?.triggerNewCardCapture()
    }

    fun restoreMinimizedSessionFromUi(): Boolean =
        coordinator?.restoreOrOpenActiveCard() ?: false

    companion object {
        @Volatile
        private var activeInstance: WeakReference<ScreenAskAccessibilityService>? = null

        fun current(): ScreenAskAccessibilityService? = activeInstance?.get()
    }
}
