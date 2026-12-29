package com.screenask.capture

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * 像素坐标系下的整数矩形（纯 Kotlin 数据类，方便本地 JVM 单元测试）
 */
data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun isValid(minSizePx: Int = MIN_CROP_SIZE_PX): Boolean {
        return width >= minSizePx && height >= minSizePx
    }

    companion object {
        const val MIN_CROP_SIZE_PX = 16
    }
}

/**
 * 屏幕逻辑框选坐标与全屏物理截图 1:1 映射裁剪工具，严格处理 Bitmap 内存释放防 OOM
 */
object BitmapCropper {

    /**
     * 将框选视图内的选区坐标精确换算为截屏 Bitmap 的物理像素区域。
     *
     * @param selectionLeft 选区在 CropOverlayView 内部的左边界
     * @param selectionTop 选区在 CropOverlayView 内部的上边界
     * @param selectionRight 选区在 CropOverlayView 内部的右边界
     * @param selectionBottom 选区在 CropOverlayView 内部的下边界
     * @param overlayScreenX CropOverlayView 左上角在物理屏幕上的 X 偏移（应对异形屏/OEM 状态栏偏移）
     * @param overlayScreenY CropOverlayView 左上角在物理屏幕上的 Y 偏移
     * @param displayWidth 物理显示区域总宽度（WindowManager.maximumWindowMetrics.bounds.width()）
     * @param displayHeight 物理显示区域总高度（WindowManager.maximumWindowMetrics.bounds.height()）
     * @param bitmapWidth 截屏 Bitmap 实际像素宽度
     * @param bitmapHeight 截屏 Bitmap 实际像素高度
     */
    fun mapViewRectToBitmapRect(
        selectionLeft: Float,
        selectionTop: Float,
        selectionRight: Float,
        selectionBottom: Float,
        overlayScreenX: Int,
        overlayScreenY: Int,
        displayWidth: Int,
        displayHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int
    ): PixelRect? {
        if (displayWidth <= 0 || displayHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
            return null
        }

        val normLeft = minOf(selectionLeft, selectionRight)
        val normRight = maxOf(selectionLeft, selectionRight)
        val normTop = minOf(selectionTop, selectionBottom)
        val normBottom = maxOf(selectionTop, selectionBottom)

        val scaleX = bitmapWidth.toFloat() / displayWidth.toFloat()
        val scaleY = bitmapHeight.toFloat() / displayHeight.toFloat()

        val pxLeft = ((normLeft + overlayScreenX) * scaleX).roundToInt().coerceIn(0, bitmapWidth - 1)
        val pxTop = ((normTop + overlayScreenY) * scaleY).roundToInt().coerceIn(0, bitmapHeight - 1)
        val pxRight = ((normRight + overlayScreenX) * scaleX).roundToInt().coerceIn(pxLeft + 1, bitmapWidth)
        val pxBottom = ((normBottom + overlayScreenY) * scaleY).roundToInt().coerceIn(pxTop + 1, bitmapHeight)

        val rect = PixelRect(pxLeft, pxTop, pxRight, pxBottom)
        return if (rect.isValid()) rect else null
    }

    /**
     * 按映射后的像素区域裁剪新 Bitmap，并在完成后安全释放源全屏 Bitmap。
     * 注意：调用前必须确保所有视图已解绑并清空对 [source] 的引用。
     */
    fun cropAndRecycleSource(source: Bitmap, cropRect: PixelRect): Bitmap {
        require(!source.isRecycled) { "源截图 Bitmap 已被回收，无法裁剪" }
        val safeLeft = cropRect.left.coerceIn(0, source.width - 1)
        val safeTop = cropRect.top.coerceIn(0, source.height - 1)
        val safeWidth = cropRect.width.coerceIn(1, source.width - safeLeft)
        val safeHeight = cropRect.height.coerceIn(1, source.height - safeTop)

        // 当选区为完整全屏时，Bitmap.createBitmap 可能直接返回 source 自身，切勿误 recycle 结果图
        val cropped = Bitmap.createBitmap(source, safeLeft, safeTop, safeWidth, safeHeight)
        if (cropped !== source) {
            source.recycle()
        }
        return cropped
    }

    /**
     * 安全回收不再使用的 Bitmap（幂等）
     */
    fun safeRecycle(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) {
            bitmap.recycle()
        }
    }
}
