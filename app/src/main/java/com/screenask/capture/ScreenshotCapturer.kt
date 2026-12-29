package com.screenask.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Choreographer
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 截屏执行结果
 */
sealed interface ScreenshotResult {
    data class Success(val bitmap: Bitmap) : ScreenshotResult
    data class Failure(val errorCode: Int, val userMessage: String) : ScreenshotResult
}

/**
 * 基于 AccessibilityService.takeScreenshot() 的按需单帧截屏采集器：
 * 1. 先回调隐藏悬浮球并等待下一帧合成（Choreographer + 50ms 缓冲），保证截图中零悬浮球残留；
 * 2. 拿到 HardwareBuffer 后立刻拷贝为软件 ARGB_8888 Bitmap 并关闭 HardwareBuffer、回收硬件图；
 * 3. 遇到截屏冷却错误（ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT）自动延迟 300ms 重试一次；
 * 4. 针对 FLAG_SECURE 等受保护页面返回清晰中文错误提示。
 */
class ScreenshotCapturer(
    private val service: AccessibilityService
) {

    /**
     * 执行完整无残留截屏流程
     *
     * @param hideOverlayAction 截屏前隐藏悬浮球/浮窗的动作（必须在主线程执行）
     */
    suspend fun captureWithoutOverlay(hideOverlayAction: () -> Unit): ScreenshotResult {
        // 第一步：在主线程将悬浮球设为 INVISIBLE 并等待至少一次 VSync 合成 + 50ms 缓冲
        withContext(Dispatchers.Main.immediate) {
            hideOverlayAction()
            awaitNextFrame()
        }
        delay(PRE_CAPTURE_COMPOSITION_DELAY_MS)

        // 第二步：首次截屏
        val firstAttempt = takeSingleScreenshot()
        if (firstAttempt is ScreenshotResult.Failure &&
            firstAttempt.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
        ) {
            // 需求 F2.5：连点触发截屏冷却时自动延迟 300ms 重试一次
            delay(COOL_DOWN_RETRY_DELAY_MS)
            return takeSingleScreenshot()
        }
        return firstAttempt
    }

    private suspend fun takeSingleScreenshot(): ScreenshotResult =
        suspendCancellableCoroutine { continuation ->
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            if (!continuation.isActive) {
                                screenshot.hardwareBuffer.close()
                                return
                            }
                            val softwareBitmap = convertHardwareToSoftwareBitmap(screenshot)
                            if (softwareBitmap != null && softwareBitmap.width > 0 && softwareBitmap.height > 0) {
                                continuation.resume(ScreenshotResult.Success(softwareBitmap))
                            } else {
                                BitmapCropper.safeRecycle(softwareBitmap)
                                continuation.resume(
                                    ScreenshotResult.Failure(
                                        errorCode = ERROR_BITMAP_CONVERSION_FAILED,
                                        userMessage = "截屏画面转换失败，当前页面可能受防截屏保护（FLAG_SECURE）"
                                    )
                                )
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (!continuation.isActive) return
                            continuation.resume(
                                ScreenshotResult.Failure(
                                    errorCode = errorCode,
                                    userMessage = mapErrorCodeToMessage(errorCode)
                                )
                            )
                        }
                    }
                )
            } catch (e: SecurityException) {
                if (continuation.isActive) {
                    continuation.resume(
                        ScreenshotResult.Failure(
                            errorCode = ERROR_SECURITY_EXCEPTION,
                            userMessage = "无障碍截屏权限异常，请在系统设置中重新开启 ScreenAsk 无障碍服务"
                        )
                    )
                }
            } catch (e: Exception) {
                if (continuation.isActive) {
                    continuation.resume(
                        ScreenshotResult.Failure(
                            errorCode = ERROR_UNEXPECTED,
                            userMessage = "截屏异常：${e.localizedMessage ?: "未知错误"}"
                        )
                    )
                }
            }
        }

    /**
     * 将系统返回的 HardwareBuffer 转为可裁剪、可压缩的软件 ARGB_8888 Bitmap，
     * 并在 finally 块中立刻回收硬件包装 Bitmap、关闭 HardwareBuffer，防止显存与堆内存泄漏。
     */
    private fun convertHardwareToSoftwareBitmap(
        screenshot: AccessibilityService.ScreenshotResult
    ): Bitmap? {
        return screenshot.hardwareBuffer.use { buffer ->
            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return null
            try {
                hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                if (!hwBitmap.isRecycled) {
                    hwBitmap.recycle()
                }
            }
        }
    }

    private suspend fun awaitNextFrame() = suspendCancellableCoroutine { continuation ->
        val callback = Choreographer.FrameCallback {
            if (continuation.isActive) {
                continuation.resume(Unit)
            }
        }
        Choreographer.getInstance().postFrameCallback(callback)
        continuation.invokeOnCancellation {
            Choreographer.getInstance().removeFrameCallback(callback)
        }
    }

    private fun mapErrorCodeToMessage(errorCode: Int): String {
        val secureWindowCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
        } else {
            6
        }
        return when (errorCode) {
            secureWindowCode ->
                "当前页面开启了加密防截屏保护（FLAG_SECURE），无法截屏"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                "截屏过于频繁，请稍候再试"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                "无障碍截屏权限未生效，请重新开启无障碍服务"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                "未找到可用的主屏幕显示设备"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW ->
                "当前窗口不支持截屏"
            else ->
                "截屏失败（错误码 $errorCode），当前页面可能禁止截屏"
        }
    }

    companion object {
        private const val PRE_CAPTURE_COMPOSITION_DELAY_MS = 55L
        private const val COOL_DOWN_RETRY_DELAY_MS = 300L
        private const val ERROR_BITMAP_CONVERSION_FAILED = -1001
        private const val ERROR_SECURITY_EXCEPTION = -1002
        private const val ERROR_UNEXPECTED = -1003
    }
}
