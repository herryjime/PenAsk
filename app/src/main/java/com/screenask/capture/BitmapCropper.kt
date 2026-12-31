package com.screenask.capture

import android.graphics.Bitmap
import kotlin.math.roundToInt

/** 像素坐标系下的整数矩形（纯 Kotlin 数据类，供 JVM 单元测试） */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    fun isValid(minSizePx: Int = MIN_CROP_SIZE_PX): Boolean = width >= minSizePx && height >= minSizePx
    companion object { const val MIN_CROP_SIZE_PX = 16 }
}

/** 屏幕逻辑框选坐标与全屏物理截图 1:1 映射裁剪工具，严格回收源图防 OOM */
object BitmapCropper {
    fun mapViewRectToBitmapRect(
        selectionLeft: Float, selectionTop: Float, selectionRight: Float, selectionBottom: Float,
        overlayScreenX: Int, overlayScreenY: Int,
        displayWidth: Int, displayHeight: Int,
        bitmapWidth: Int, bitmapHeight: Int
    ): PixelRect? {
        if (displayWidth <= 0 || displayHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) return null
        val scaleX = bitmapWidth.toFloat() / displayWidth
        val scaleY = bitmapHeight.toFloat() / displayHeight
        val pxLeft = ((minOf(selectionLeft, selectionRight) + overlayScreenX) * scaleX).roundToInt().coerceIn(0, bitmapWidth - 1)
        val pxTop = ((minOf(selectionTop, selectionBottom) + overlayScreenY) * scaleY).roundToInt().coerceIn(0, bitmapHeight - 1)
        val pxRight = ((maxOf(selectionLeft, selectionRight) + overlayScreenX) * scaleX).roundToInt().coerceIn(pxLeft + 1, bitmapWidth)
        val pxBottom = ((maxOf(selectionTop, selectionBottom) + overlayScreenY) * scaleY).roundToInt().coerceIn(pxTop + 1, bitmapHeight)
        return PixelRect(pxLeft, pxTop, pxRight, pxBottom).takeIf { it.isValid() }
    }

    /** 裁剪新图并安全释放源全屏 Bitmap（全屏裁剪若返回原对象则不误回收） */
    fun cropAndRecycleSource(source: Bitmap, cropRect: PixelRect): Bitmap {
        require(!source.isRecycled) { "源截图 Bitmap 已被回收，无法裁剪" }
        val left = cropRect.left.coerceIn(0, source.width - 1)
        val top = cropRect.top.coerceIn(0, source.height - 1)
        val cropped = Bitmap.createBitmap(
            source, left, top,
            cropRect.width.coerceIn(1, source.width - left),
            cropRect.height.coerceIn(1, source.height - top)
        )
        if (cropped !== source) source.recycle()
        return cropped
    }

    fun safeRecycle(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
    }
}
