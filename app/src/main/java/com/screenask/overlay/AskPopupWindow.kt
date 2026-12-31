package com.screenask.overlay

import android.content.Context
import android.graphics.Bitmap
import android.view.WindowManager
import com.screenask.AppContainer
import kotlinx.coroutines.CoroutineScope

/** 悬浮多轮追问卡片对外门面，串联 [AskPopupWindowHost]、[AskPopupController] 与 Compose 界面模块 */
class AskPopupWindow(
    serviceContext: Context,
    windowManager: WindowManager,
    private val container: AppContainer,
    serviceScope: CoroutineScope,
    useAccessibilityOverlay: Boolean,
    private val onMinimize: () -> Unit,
    private val onRequestCaptureIntoCurrentCard: () -> Unit,
    private val onOpenProviderSettings: () -> Unit
) {
    private lateinit var controller: AskPopupController

    private val windowHost = AskPopupWindowHost(
        serviceContext = serviceContext,
        windowManager = windowManager,
        useAccessibilityOverlay = useAccessibilityOverlay,
        onOutsideTouch = { controller.showModelPickerSheet = false; controller.dismissDeleteConfirm() },
        onBackPressed = { handleBackAction() }
    )

    init {
        controller = AskPopupController(
            serviceContext = serviceContext,
            container = container,
            serviceScope = serviceScope,
            postOnWindowIfAttached = windowHost::postOnWindowIfAttached,
            onClearFocusAndHideKeyboard = windowHost::clearFocusAndHideKeyboard,
            onEnsureWindowAttached = ::attachWindowIfNeeded,
            onDetachWindowOnly = windowHost::detach
        )
    }

    val isShowing: Boolean get() = windowHost.isAttached
    val hasActiveCard: Boolean get() = controller.hasActiveCard(windowHost.isAttached)

    fun openNewCardWithBitmap(croppedBitmap: Bitmap) = controller.openNewCardWithBitmap(croppedBitmap)
    fun attachCapturedBitmapToCurrentCard(croppedBitmap: Bitmap) = controller.attachCapturedBitmapToCurrentCard(croppedBitmap)
    fun createFreshBlankCard() = controller.createFreshBlankCard()
    fun openSavedSessionById(sessionId: Long, showWindowIfHidden: Boolean = true) = controller.openSavedSessionById(sessionId, showWindowIfHidden)
    fun onConfigurationChanged() = windowHost.onConfigurationChanged()

    fun restoreCurrentCard(): Boolean {
        if (windowHost.isAttached) return true
        if (!hasActiveCard) return false
        controller.syncPreviewBitmapIfAvailable()
        attachWindowIfNeeded()
        return true
    }

    fun hideForMinimize() { windowHost.hideSoftKeyboard(); windowHost.detach() }

    fun destroyCompletely() {
        controller.destroyCompletely()
        windowHost.hideSoftKeyboard()
        windowHost.detach()
    }

    private fun attachWindowIfNeeded() {
        if (windowHost.isAttached) return
        windowHost.attach {
            AskPopupRootContent(container, controller, windowHost, onMinimize, onRequestCaptureIntoCurrentCard, onOpenProviderSettings)
        }
    }

    private fun handleBackAction(): Boolean =
        controller.dismissTopOverlayOnBack() || (windowHost.isFocusableNow().also { if (it) windowHost.setWindowFocusable(false) })
}
