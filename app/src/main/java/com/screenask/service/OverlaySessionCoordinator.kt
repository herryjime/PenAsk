package com.screenask.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.view.WindowManager
import android.widget.Toast
import com.screenask.AppContainer
import com.screenask.MainActivity
import com.screenask.capture.BitmapCropper
import com.screenask.capture.PixelRect
import com.screenask.capture.ScreenshotCapturer
import com.screenask.capture.ScreenshotResult
import com.screenask.data.prefs.AppSettings
import com.screenask.overlay.AskPopupWindow
import com.screenask.overlay.CropOverlayController
import com.screenask.overlay.FloatingBallController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 悬浮交互会话状态机与全屏原图内存管理者：
 * - 实现「不点卡片右上角 + 号就不离开当前悬浮卡片」逻辑：
 *   - 卡片收起后再次单击悬浮球，优先原样回到当前悬浮卡片继续追问；
 *   - 仅当尚无活跃卡片（或通过新卡片内「框选题目」/长按菜单新建）时，才触发截屏框选；
 * - 严格在解绑全屏框选层后第一时间 recycle() 全屏原图，杜绝 OOM。
 */
class OverlaySessionCoordinator(
    private val service: AccessibilityService,
    private val windowManager: WindowManager,
    private val container: AppContainer,
    private val serviceScope: CoroutineScope
) {

    private enum class SessionState {
        IDLE,
        CAPTURING,
        CROPPING,
        ASKING
    }

    private enum class CapturePurpose {
        NEW_CARD,
        ATTACH_TO_CURRENT_CARD
    }

    private var state: SessionState = SessionState.IDLE
    private var capturePurpose: CapturePurpose = CapturePurpose.NEW_CARD
    private var hadCardOpenBeforeCapture: Boolean = false
    private var currentSettings: AppSettings = AppSettings()
    private var captureJob: Job? = null

    private val screenshotCapturer = ScreenshotCapturer(service)
    private var cropOverlayController: CropOverlayController? = null
    private var askPopupWindow: AskPopupWindow? = null

    // 框选期间短暂持有的全屏原图，确认裁剪或取消后立刻 recycle()
    private var pendingFullScreenBitmap: Bitmap? = null

    private val floatingBallController = FloatingBallController(
        serviceContext = service,
        windowManager = windowManager,
        onSingleTapCapture = { handleFloatingBallSingleTap() },
        onOpenMainApp = { openMainActivity(MainActivity.TAB_HOME) },
        onRestoreMinimizedSession = { restoreOrOpenActiveCard() },
        onTemporaryHideBall = {
            serviceScope.launch {
                container.settingsDataStore.setFloatingBallEnabled(false)
            }
        },
        hasMinimizedSessionProvider = { hasRestorableSession() },
        onDockPositionChanged = { isLandscape, dockRight, yFraction ->
            serviceScope.launch {
                container.settingsDataStore.saveDockPosition(isLandscape, dockRight, yFraction)
            }
        }
    )

    fun applySettings(settings: AppSettings) {
        val popupTypeChanged =
            currentSettings.useAccessibilityOverlayForPopup != settings.useAccessibilityOverlayForPopup
        currentSettings = settings

        if (state == SessionState.IDLE) {
            floatingBallController.applySettings(settings)
        } else if (!settings.floatingBallEnabled) {
            floatingBallController.detach()
        }

        if (popupTypeChanged && state == SessionState.IDLE && askPopupWindow != null && askPopupWindow?.isShowing == false) {
            askPopupWindow?.destroyCompletely()
            askPopupWindow = null
        }

        syncRuntimeStatus()
    }

    /**
     * 单击悬浮球逻辑（呼应“不点十字按钮就不会离开这个悬浮卡片”）：
     * - 卡片当前正开着 -> 暂时收起到悬浮球，不离开当前卡片；
     * - 内存或上次锁定会话仍存在 -> 立刻恢复原悬浮卡片继续追问；
     * - 还没有活跃卡片（或刚点过 + 号清空了锁定状态）-> 直接无残留截屏框选开启新卡片。
     */
    private fun handleFloatingBallSingleTap() {
        if (state == SessionState.CAPTURING || state == SessionState.CROPPING) return

        val popup = askPopupWindow
        if (popup != null && popup.isShowing) {
            minimizeAskPopup()
            return
        }

        if (popup != null && popup.hasActiveCard) {
            if (popup.restoreCurrentCard()) {
                state = SessionState.ASKING
                syncRuntimeStatus()
                return
            }
        }

        // 若服务曾被系统重启，检查 DataStore 记住的上次锁定会话并自动恢复
        serviceScope.launch {
            val savedId = container.settingsDataStore.settingsFlow.first().lastActiveSessionId
            if (savedId > 0L && container.historyRepository.getSessionWithTurns(savedId) != null) {
                val restoredPopup = ensureAskPopupWindow()
                restoredPopup.openSavedSessionById(savedId, showWindowIfHidden = true)
                state = SessionState.ASKING
                syncRuntimeStatus()
            } else {
                startCaptureFlow(CapturePurpose.NEW_CARD)
            }
        }
    }

    /**
     * 供主界面「立即截屏提问」调用：直接进入新一轮截屏框选开启新卡片
     */
    fun triggerNewCardCapture() {
        startCaptureFlow(CapturePurpose.NEW_CARD)
    }

    private fun startCaptureFlow(purpose: CapturePurpose) {
        if (state == SessionState.CAPTURING || state == SessionState.CROPPING) return

        capturePurpose = purpose
        hadCardOpenBeforeCapture = (askPopupWindow?.isShowing == true)

        // 截屏前先暂时隐藏悬浮卡片（绝不销毁当前对话，取消框选时可无损恢复）
        askPopupWindow?.hideForMinimize()

        state = SessionState.CAPTURING
        captureJob?.cancel()
        captureJob = serviceScope.launch {
            val result = screenshotCapturer.captureWithoutOverlay {
                floatingBallController.setInvisibleForCapture()
            }

            when (result) {
                is ScreenshotResult.Success -> {
                    pendingFullScreenBitmap = result.bitmap
                    showCropOverlay(result.bitmap)
                }

                is ScreenshotResult.Failure -> {
                    state = SessionState.IDLE
                    floatingBallController.restoreVisibleAfterSession()
                    if (hadCardOpenBeforeCapture) {
                        askPopupWindow?.restoreCurrentCard()
                        state = SessionState.ASKING
                    }
                    Toast.makeText(service, result.userMessage, Toast.LENGTH_LONG).show()
                    syncRuntimeStatus(debugInfo = "截屏失败：${result.userMessage}")
                }
            }
        }
    }

    /**
     * 恢复当前悬浮卡片
     */
    fun restoreOrOpenActiveCard(): Boolean {
        val popup = askPopupWindow
        if (popup != null && popup.hasActiveCard) {
            if (popup.restoreCurrentCard()) {
                state = SessionState.ASKING
                floatingBallController.restoreVisibleAfterSession()
                syncRuntimeStatus()
                return true
            }
        }
        serviceScope.launch {
            val savedId = container.settingsDataStore.settingsFlow.first().lastActiveSessionId
            if (savedId > 0L && container.historyRepository.getSessionWithTurns(savedId) != null) {
                ensureAskPopupWindow().openSavedSessionById(savedId, showWindowIfHidden = true)
                state = SessionState.ASKING
                floatingBallController.restoreVisibleAfterSession()
                syncRuntimeStatus()
            }
        }
        return false
    }

    fun onConfigurationChanged() {
        floatingBallController.onConfigurationChanged()
        when (state) {
            SessionState.CROPPING -> {
                cancelCropping()
                Toast.makeText(service, "屏幕方向已切换，请重新框选", Toast.LENGTH_SHORT).show()
            }

            SessionState.ASKING -> {
                askPopupWindow?.onConfigurationChanged()
            }

            else -> Unit
        }
    }

    fun destroy() {
        captureJob?.cancel()
        captureJob = null
        dismissCropOverlayAndRecycleFullBitmap()
        askPopupWindow?.destroyCompletely()
        askPopupWindow = null
        floatingBallController.detach()
        state = SessionState.IDLE
        container.updateServiceStatus {
            it.copy(
                accessibilityConnected = false,
                floatingBallVisible = false,
                hasMinimizedSession = false
            )
        }
    }

    private fun showCropOverlay(fullBitmap: Bitmap) {
        state = SessionState.CROPPING
        val controller = CropOverlayController(
            serviceContext = service,
            windowManager = windowManager,
            instantPopupOnRelease = currentSettings.instantPopupOnCropRelease,
            onConfirmCrop = { pixelRect -> handleCropConfirmed(pixelRect) },
            onCancel = { cancelCropping() }
        )
        cropOverlayController = controller
        try {
            controller.show(fullBitmap)
            syncRuntimeStatus(debugInfo = "已捕获全屏 ${fullBitmap.width}×${fullBitmap.height}，等待框选")
        } catch (e: Exception) {
            cancelCropping()
            Toast.makeText(service, "框选浮层展示失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCropConfirmed(pixelRect: PixelRect) {
        val fullBitmap = pendingFullScreenBitmap
        pendingFullScreenBitmap = null

        // 第一步：先从 WindowManager 移除框选层并清空其对全屏图的引用
        cropOverlayController?.dismissAndDetach()
        cropOverlayController = null

        if (fullBitmap == null || fullBitmap.isRecycled) {
            state = SessionState.IDLE
            floatingBallController.restoreVisibleAfterSession()
            syncRuntimeStatus()
            return
        }

        // 第二步：1:1 物理像素裁剪新图，并立即 recycle() 巨大的全屏原图
        val cropped = try {
            BitmapCropper.cropAndRecycleSource(fullBitmap, pixelRect)
        } catch (e: Exception) {
            BitmapCropper.safeRecycle(fullBitmap)
            state = SessionState.IDLE
            floatingBallController.restoreVisibleAfterSession()
            Toast.makeText(service, "裁剪失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            syncRuntimeStatus()
            return
        }

        // 第三步：根据触发来源决定开启全新卡片还是挂载进当前新建空白卡片
        state = SessionState.ASKING
        floatingBallController.restoreVisibleAfterSession()
        val popup = ensureAskPopupWindow()
        when (capturePurpose) {
            CapturePurpose.ATTACH_TO_CURRENT_CARD -> popup.attachCapturedBitmapToCurrentCard(cropped)
            CapturePurpose.NEW_CARD -> popup.openNewCardWithBitmap(cropped)
        }
        syncRuntimeStatus(debugInfo = "最近裁剪：${cropped.width}×${cropped.height} px")
    }

    private fun cancelCropping() {
        dismissCropOverlayAndRecycleFullBitmap()
        floatingBallController.restoreVisibleAfterSession()
        if (hadCardOpenBeforeCapture && askPopupWindow != null) {
            askPopupWindow?.restoreCurrentCard()
            state = SessionState.ASKING
        } else {
            state = SessionState.IDLE
        }
        syncRuntimeStatus()
    }

    private fun dismissCropOverlayAndRecycleFullBitmap() {
        cropOverlayController?.dismissAndDetach()
        cropOverlayController = null
        BitmapCropper.safeRecycle(pendingFullScreenBitmap)
        pendingFullScreenBitmap = null
    }

    private fun ensureAskPopupWindow(): AskPopupWindow {
        return askPopupWindow ?: AskPopupWindow(
            serviceContext = service,
            windowManager = windowManager,
            container = container,
            serviceScope = serviceScope,
            useAccessibilityOverlay = currentSettings.useAccessibilityOverlayForPopup,
            onMinimize = { minimizeAskPopup() },
            onRequestCaptureIntoCurrentCard = {
                startCaptureFlow(CapturePurpose.ATTACH_TO_CURRENT_CARD)
            },
            onOpenProviderSettings = { openMainActivity(MainActivity.TAB_PROVIDERS) }
        ).also { askPopupWindow = it }
    }

    private fun minimizeAskPopup() {
        askPopupWindow?.hideForMinimize()
        state = SessionState.IDLE
        floatingBallController.restoreVisibleAfterSession()
        syncRuntimeStatus()
    }

    private fun hasRestorableSession(): Boolean {
        val popup = askPopupWindow
        return state == SessionState.IDLE && popup != null && popup.hasActiveCard
    }

    private fun openMainActivity(initialTab: String = MainActivity.TAB_HOME) {
        val intent = Intent(service, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_INITIAL_TAB, initialTab)
        }
        service.startActivity(intent)
    }

    private fun syncRuntimeStatus(debugInfo: String? = null) {
        container.updateServiceStatus { current ->
            current.copy(
                accessibilityConnected = true,
                floatingBallVisible = floatingBallController.isVisible,
                hasMinimizedSession = hasRestorableSession(),
                lastCaptureDebugInfo = debugInfo ?: current.lastCaptureDebugInfo
            )
        }
    }
}
