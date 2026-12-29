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

/**
 * ScreenAsk 核心无障碍服务：
 * - 仅承担按需单帧截屏（takeScreenshot）与悬浮窗生命周期承载；
 * - accessibility_config.xml 已关闭事件订阅与节点读取，待机 CPU 近似 0%。
 */
class ScreenAskAccessibilityService : AccessibilityService() {

    private var serviceScope: CoroutineScope? = null
    private var coordinator: OverlaySessionCoordinator? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as ScreenAskApp
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope

        val sessionCoordinator = OverlaySessionCoordinator(
            service = this,
            windowManager = wm,
            container = app.container,
            serviceScope = scope
        )
        coordinator = sessionCoordinator
        activeInstance = WeakReference(this)

        app.container.updateServiceStatus { it.copy(accessibilityConnected = true) }

        // 持续订阅用户偏好，实时响应主界面开关、大小、透明度与浮层模式切换
        scope.launch {
            app.container.settingsDataStore.settingsFlow.collectLatest { settings ->
                sessionCoordinator.applySettings(settings)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 按零耗电设计，未订阅任何无障碍事件，此处保持空实现
    }

    override fun onInterrupt() {
        // 无需语音/反馈中断处理
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        coordinator?.onConfigurationChanged()
    }

    override fun onDestroy() {
        coordinator?.destroy()
        coordinator = null
        serviceScope?.cancel()
        serviceScope = null
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    fun triggerCaptureFromUi() {
        coordinator?.triggerNewCardCapture()
    }

    fun restoreMinimizedSessionFromUi(): Boolean {
        return coordinator?.restoreOrOpenActiveCard() ?: false
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<ScreenAskAccessibilityService>? = null

        fun current(): ScreenAskAccessibilityService? = activeInstance?.get()
    }
}
