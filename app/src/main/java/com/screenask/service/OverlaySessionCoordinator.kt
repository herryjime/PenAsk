package com.screenask.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.view.WindowManager
import android.widget.Toast
import com.screenask.AppContainer
import com.screenask.MainActivity
import com.screenask.capture.*
import com.screenask.data.prefs.AppSettings
import com.screenask.overlay.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/**
 * 悬浮交互会话状态机与全屏原图内存管理者：
 * 遵循「不点卡片右上角 + 号就不离开当前悬浮卡片」交互，并在裁剪后第一时间 recycle() 全屏原图。
 */
class OverlaySessionCoordinator(
    private val service: AccessibilityService,
    private val windowManager: WindowManager,
    private val container: AppContainer,
    private val serviceScope: CoroutineScope
) {
    private enum class SessionState { IDLE, CAPTURING, CROPPING, ASKING }
    private enum class CapturePurpose { NEW_CARD, ATTACH_TO_CURRENT_CARD }

    private var state = SessionState.IDLE
    private var capturePurpose = CapturePurpose.NEW_CARD
    private var hadCardOpenBeforeCapture = false
    private var currentSettings = AppSettings()
    private var captureJob: Job? = null

    private val screenshotCapturer = ScreenshotCapturer(service)
    private var cropOverlayController: CropOverlayController? = null
    private var askPopupWindow: AskPopupWindow? = null
    private var pendingFullScreenBitmap: Bitmap? = null

    private val floatingBallController = FloatingBallController(
        serviceContext = service,
        windowManager = windowManager,
        onSingleTapCapture = ::handleFloatingBallSingleTap,
        onOpenMainApp = { openMainActivity(MainActivity.TAB_HOME) },
        onRestoreMinimizedSession = { restoreOrOpenActiveCard() },
        onTemporaryHideBall = { serviceScope.launch { container.settingsDataStore.setFloatingBallEnabled(false) } },
        hasMinimizedSessionProvider = ::hasRestorableSession,
        onDockPositionChanged = { isLand, right, yFrac ->
            serviceScope.launch { container.settingsDataStore.saveDockPosition(isLand, right, yFrac) }
        }
    )

    fun applySettings(settings: AppSettings) {
        val popupTypeChanged = currentSettings.useAccessibilityOverlayForPopup != settings.useAccessibilityOverlayForPopup
        currentSettings = settings
        if (state == SessionState.IDLE) floatingBallController.applySettings(settings)
        else if (!settings.floatingBallEnabled) floatingBallController.detach()
        if (popupTypeChanged && state == SessionState.IDLE && askPopupWindow?.isShowing == false) {
            askPopupWindow?.destroyCompletely(); askPopupWindow = null
        }
        syncRuntimeStatus()
    }

    private fun handleFloatingBallSingleTap() {
        if (state == SessionState.CAPTURING || state == SessionState.CROPPING) return
        val popup = askPopupWindow
        if (popup != null && popup.isShowing) { minimizeAskPopup(); return }
        if (popup != null && popup.hasActiveCard && popup.restoreCurrentCard()) {
            state = SessionState.ASKING; syncRuntimeStatus(); return
        }
        restorePersistedSessionOr { startCaptureFlow(CapturePurpose.NEW_CARD) }
    }

    fun triggerNewCardCapture() = startCaptureFlow(CapturePurpose.NEW_CARD)

    fun restoreOrOpenActiveCard(): Boolean {
        val popup = askPopupWindow
        if (popup != null && popup.hasActiveCard && popup.restoreCurrentCard()) {
            state = SessionState.ASKING
            floatingBallController.restoreVisibleAfterSession()
            syncRuntimeStatus()
            return true
        }
        restorePersistedSessionOr(restoreBallAfter = true, onMissing = {})
        return false
    }

    private fun restorePersistedSessionOr(restoreBallAfter: Boolean = false, onMissing: () -> Unit) {
        serviceScope.launch {
            val savedId = container.settingsDataStore.settingsFlow.first().lastActiveSessionId
            if (savedId > 0L && container.historyRepository.getSessionWithTurns(savedId) != null) {
                ensureAskPopupWindow().openSavedSessionById(savedId, showWindowIfHidden = true)
                state = SessionState.ASKING
                if (restoreBallAfter) floatingBallController.restoreVisibleAfterSession()
                syncRuntimeStatus()
            } else {
                onMissing()
            }
        }
    }

    private fun startCaptureFlow(purpose: CapturePurpose) {
        if (state == SessionState.CAPTURING || state == SessionState.CROPPING) return
        capturePurpose = purpose
        hadCardOpenBeforeCapture = (askPopupWindow?.isShowing == true)
        askPopupWindow?.hideForMinimize()
        state = SessionState.CAPTURING
        captureJob?.cancel()
        captureJob = serviceScope.launch {
            when (val result = screenshotCapturer.captureWithoutOverlay { floatingBallController.setInvisibleForCapture() }) {
                is ScreenshotResult.Success -> { pendingFullScreenBitmap = result.bitmap; showCropOverlay(result.bitmap) }
                is ScreenshotResult.Failure -> {
                    state = SessionState.IDLE
                    floatingBallController.restoreVisibleAfterSession()
                    if (hadCardOpenBeforeCapture) { askPopupWindow?.restoreCurrentCard(); state = SessionState.ASKING }
                    Toast.makeText(service, result.userMessage, Toast.LENGTH_LONG).show()
                    syncRuntimeStatus("截屏失败：${result.userMessage}")
                }
            }
        }
    }

    fun onConfigurationChanged() {
        floatingBallController.onConfigurationChanged()
        when (state) {
            SessionState.CROPPING -> { cancelCropping(); Toast.makeText(service, "屏幕方向已切换，请重新框选", Toast.LENGTH_SHORT).show() }
            SessionState.ASKING -> askPopupWindow?.onConfigurationChanged()
            else -> Unit
        }
    }

    fun destroy() {
        captureJob?.cancel(); captureJob = null
        dismissCropOverlayAndRecycleFullBitmap()
        askPopupWindow?.destroyCompletely(); askPopupWindow = null
        floatingBallController.detach()
        state = SessionState.IDLE
        container.updateServiceStatus { it.copy(accessibilityConnected = false, floatingBallVisible = false, hasMinimizedSession = false) }
    }

    private fun showCropOverlay(fullBitmap: Bitmap) {
        state = SessionState.CROPPING
        val controller = CropOverlayController(
            service, windowManager, currentSettings.instantPopupOnCropRelease, ::handleCropConfirmed, ::cancelCropping
        )
        cropOverlayController = controller
        try {
            controller.show(fullBitmap)
            syncRuntimeStatus("已捕获全屏 ${fullBitmap.width}×${fullBitmap.height}，等待框选")
        } catch (e: Exception) {
            cancelCropping()
            Toast.makeText(service, "框选浮层展示失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCropConfirmed(pixelRect: PixelRect) {
        val fullBitmap = pendingFullScreenBitmap.also { pendingFullScreenBitmap = null }
        cropOverlayController?.dismissAndDetach(); cropOverlayController = null
        if (fullBitmap == null || fullBitmap.isRecycled) {
            state = SessionState.IDLE; floatingBallController.restoreVisibleAfterSession(); syncRuntimeStatus(); return
        }
        val cropped = try {
            BitmapCropper.cropAndRecycleSource(fullBitmap, pixelRect)
        } catch (e: Exception) {
            BitmapCropper.safeRecycle(fullBitmap)
            state = SessionState.IDLE; floatingBallController.restoreVisibleAfterSession()
            Toast.makeText(service, "裁剪失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            syncRuntimeStatus(); return
        }
        state = SessionState.ASKING
        floatingBallController.restoreVisibleAfterSession()
        val popup = ensureAskPopupWindow()
        if (capturePurpose == CapturePurpose.ATTACH_TO_CURRENT_CARD) popup.attachCapturedBitmapToCurrentCard(cropped)
        else popup.openNewCardWithBitmap(cropped)
        syncRuntimeStatus("最近裁剪：${cropped.width}×${cropped.height} px")
    }

    private fun cancelCropping() {
        dismissCropOverlayAndRecycleFullBitmap()
        floatingBallController.restoreVisibleAfterSession()
        if (hadCardOpenBeforeCapture && askPopupWindow != null) {
            askPopupWindow?.restoreCurrentCard(); state = SessionState.ASKING
        } else {
            state = SessionState.IDLE
        }
        syncRuntimeStatus()
    }

    private fun dismissCropOverlayAndRecycleFullBitmap() {
        cropOverlayController?.dismissAndDetach(); cropOverlayController = null
        BitmapCropper.safeRecycle(pendingFullScreenBitmap); pendingFullScreenBitmap = null
    }

    private fun ensureAskPopupWindow(): AskPopupWindow = askPopupWindow ?: AskPopupWindow(
        service, windowManager, container, serviceScope, currentSettings.useAccessibilityOverlayForPopup,
        onMinimize = ::minimizeAskPopup,
        onRequestCaptureIntoCurrentCard = { startCaptureFlow(CapturePurpose.ATTACH_TO_CURRENT_CARD) },
        onOpenProviderSettings = { openMainActivity(MainActivity.TAB_PROVIDERS) }
    ).also { askPopupWindow = it }

    private fun minimizeAskPopup() {
        askPopupWindow?.hideForMinimize(); state = SessionState.IDLE
        floatingBallController.restoreVisibleAfterSession(); syncRuntimeStatus()
    }

    private fun hasRestorableSession(): Boolean = state == SessionState.IDLE && askPopupWindow?.hasActiveCard == true

    private fun openMainActivity(initialTab: String = MainActivity.TAB_HOME) {
        service.startActivity(Intent(service, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_INITIAL_TAB, initialTab)
        })
    }

    private fun syncRuntimeStatus(debugInfo: String? = null) {
        container.updateServiceStatus {
            it.copy(
                accessibilityConnected = true,
                floatingBallVisible = floatingBallController.isVisible,
                hasMinimizedSession = hasRestorableSession(),
                lastCaptureDebugInfo = debugInfo ?: it.lastCaptureDebugInfo
            )
        }
    }
}
