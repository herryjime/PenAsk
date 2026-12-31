package com.screenask.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Choreographer
import android.view.Display
import kotlinx.coroutines.*
import kotlin.coroutines.resume

sealed interface ScreenshotResult {
    data class Success(val bitmap: Bitmap) : ScreenshotResult
    data class Failure(val errorCode: Int, val userMessage: String) : ScreenshotResult
}

/**
 * 基于 AccessibilityService.takeScreenshot() 的按需单帧截屏采集器：
 * 先隐藏悬浮球并等待 VSync + 55ms 合成；拿到 HardwareBuffer 立即转软件图并回收；遇冷却自动延迟 300ms 重试。
 */
class ScreenshotCapturer(private val service: AccessibilityService) {

    suspend fun captureWithoutOverlay(hideOverlayAction: () -> Unit): ScreenshotResult {
        withContext(Dispatchers.Main.immediate) {
            hideOverlayAction()
            awaitNextFrame()
        }
        delay(PRE_CAPTURE_DELAY_MS)
        val first = takeSingleScreenshot()
        if (first is ScreenshotResult.Failure && first.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(COOLDOWN_RETRY_MS)
            return takeSingleScreenshot()
        }
        return first
    }

    private suspend fun takeSingleScreenshot(): ScreenshotResult = suspendCancellableCoroutine { cont ->
        fun resumeFailure(code: Int, msg: String) {
            if (cont.isActive) cont.resume(ScreenshotResult.Failure(code, msg))
        }
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        if (!cont.isActive) { screenshot.hardwareBuffer.close(); return }
                        val bmp = convertToSoftwareBitmap(screenshot)
                        if (bmp != null && bmp.width > 0 && bmp.height > 0) cont.resume(ScreenshotResult.Success(bmp))
                        else {
                            BitmapCropper.safeRecycle(bmp)
                            resumeFailure(-1001, "截屏画面转换失败，当前页面可能受防截屏保护（FLAG_SECURE）")
                        }
                    }
                    override fun onFailure(errorCode: Int) = resumeFailure(errorCode, mapErrorMessage(errorCode))
                }
            )
        } catch (_: SecurityException) {
            resumeFailure(-1002, "无障碍截屏权限异常，请在系统设置中重新开启 ScreenAsk 无障碍服务")
        } catch (e: Exception) {
            resumeFailure(-1003, "截屏异常：${e.localizedMessage ?: "未知错误"}")
        }
    }

    /** HardwareBuffer 转软件 ARGB_8888 Bitmap 后立即回收硬件图并关闭 Buffer 防泄漏 */
    private fun convertToSoftwareBitmap(screenshot: AccessibilityService.ScreenshotResult): Bitmap? =
        screenshot.hardwareBuffer.use { buffer ->
            val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return null
            try { hw.copy(Bitmap.Config.ARGB_8888, false) } finally { if (!hw.isRecycled) hw.recycle() }
        }

    private suspend fun awaitNextFrame() = suspendCancellableCoroutine { cont ->
        val cb = Choreographer.FrameCallback { if (cont.isActive) cont.resume(Unit) }
        Choreographer.getInstance().postFrameCallback(cb)
        cont.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(cb) }
    }

    private fun mapErrorMessage(code: Int): String {
        val secureCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
        } else 6
        return when (code) {
            secureCode -> "当前页面开启了加密防截屏保护（FLAG_SECURE），无法截屏"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截屏过于频繁，请稍候再试"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "无障碍截屏权限未生效，请重新开启无障碍服务"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "未找到可用的主屏幕显示设备"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "当前窗口不支持截屏"
            else -> "截屏失败（错误码 $code），当前页面可能禁止截屏"
        }
    }

    private companion object {
        const val PRE_CAPTURE_DELAY_MS = 55L
        const val COOLDOWN_RETRY_MS = 300L
    }
}
