package com.screenask.overlay

import android.content.Context
import android.graphics.Bitmap
import android.view.WindowManager
import com.screenask.AppContainer
import kotlinx.coroutines.CoroutineScope

/**
 * 原地悬浮多轮追问与历史卡片对外门面：
 * 内部已按职责拆分为四个独立模块协同工作：
 * - [AskPopupWindowHost]：WindowManager 挂载、焦点穿透、软键盘避让、拖拽缩放与返回键处理；
 * - [AskPopupController]：会话状态、题图安全回收、流式节流、纯文本拦图与历史持久化；
 * - [AskPopupRootContent] / [HistoryGalleryPanel] / [ModelPickerOverlay]：Compose 界面与卡片内浮层。
 */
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
        onOutsideTouch = {
            controller.showModelPickerSheet = false
            controller.dismissDeleteConfirm()
        },
        onBackPressed = { handleBackAction() }
    )

    init {
        controller = AskPopupController(
            serviceContext = serviceContext,
            container = container,
            serviceScope = serviceScope,
            postOnWindowIfAttached = { action -> windowHost.postOnWindowIfAttached(action) },
            onClearFocusAndHideKeyboard = { windowHost.clearFocusAndHideKeyboard() },
            onEnsureWindowAttached = { attachWindowIfNeeded() },
            onDetachWindowOnly = { windowHost.detach() }
        )
    }

    val isShowing: Boolean
        get() = windowHost.isAttached

    /** 当前是否存在活跃中的悬浮卡片（有题图、有会话记录、或已打开空白新卡片） */
    val hasActiveCard: Boolean
        get() = controller.hasActiveCard(windowHost.isAttached)

    /** 以新截取的题目图开启一张全新的悬浮卡片并立刻落库 */
    fun openNewCardWithBitmap(croppedBitmap: Bitmap) {
        controller.openNewCardWithBitmap(croppedBitmap)
    }

    /** 为当前悬浮卡片挂载/更换刚截取的新题图（用于点击「+」新建空白卡片后再点「框选题目」） */
    fun attachCapturedBitmapToCurrentCard(croppedBitmap: Bitmap) {
        controller.attachCapturedBitmapToCurrentCard(croppedBitmap)
    }

    /** 点击右上角「+」十字按钮：自动保留当前历史记录，原地创建一张全新的空白悬浮卡片 */
    fun createFreshBlankCard() {
        controller.createFreshBlankCard()
    }

    /** 从历史记录中打开指定会话（还原其保存的题图与全部多轮问答，且支持继续追问） */
    fun openSavedSessionById(sessionId: Long, showWindowIfHidden: Boolean = true) {
        controller.openSavedSessionById(sessionId, showWindowIfHidden)
    }

    /** 重新展开被收起的当前悬浮卡片（不离开原对话） */
    fun restoreCurrentCard(): Boolean {
        if (windowHost.isAttached) return true
        if (!hasActiveCard) return false
        controller.syncPreviewBitmapIfAvailable()
        attachWindowIfNeeded()
        return true
    }

    /** 收起悬浮卡片窗口，保留当前会话（含生成中的任务）不离开 */
    fun hideForMinimize() {
        windowHost.hideSoftKeyboard()
        windowHost.detach()
    }

    /** 仅在无障碍服务销毁时彻底释放全部窗口与内存 */
    fun destroyCompletely() {
        controller.destroyCompletely()
        windowHost.hideSoftKeyboard()
        windowHost.detach()
    }

    fun onConfigurationChanged() {
        windowHost.onConfigurationChanged()
    }

    private fun attachWindowIfNeeded() {
        if (windowHost.isAttached) return
        windowHost.attach {
            AskPopupRootContent(
                container = container,
                controller = controller,
                windowHost = windowHost,
                onMinimize = onMinimize,
                onRequestCaptureIntoCurrentCard = onRequestCaptureIntoCurrentCard,
                onOpenProviderSettings = onOpenProviderSettings
            )
        }
    }

    private fun handleBackAction(): Boolean {
        if (controller.dismissTopOverlayOnBack()) {
            return true
        }
        if (windowHost.isFocusableNow()) {
            windowHost.setWindowFocusable(false)
            return true
        }
        return false
    }
}
