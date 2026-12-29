package com.screenask.capture

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 压缩并编码后的上传图像载荷
 */
data class EncodedImage(
    val base64: String,
    val mimeType: String = "image/jpeg",
    val width: Int,
    val height: Int,
    val sizeBytes: Int
)

/**
 * 题目图片压缩与 Base64 编码器：
 * - 按设置的长边上限（1024 / 1536 / 2048）等比缩放，不修改或回收调用方展示用的预览 Bitmap；
 * - 缩放产生的临时 Bitmap 在编码完成后于 finally 中立刻 recycle()，防止内存飙升。
 */
object ImageCompressor {

    suspend fun compressToJpegBase64(
        source: Bitmap,
        maxEdgePx: Int = 2048,
        jpegQuality: Int = 85
    ): EncodedImage = withContext(Dispatchers.Default) {
        require(!source.isRecycled) { "待压缩的题目图片已被回收" }
        val safeMaxEdge = maxEdgePx.coerceIn(512, 4096)
        val safeQuality = jpegQuality.coerceIn(50, 100)

        val srcW = source.width
        val srcH = source.height
        val longest = max(srcW, srcH)

        var tempScaled: Bitmap? = null
        val targetBitmap = if (longest > safeMaxEdge) {
            val scale = safeMaxEdge.toFloat() / longest.toFloat()
            val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
            val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, dstW, dstH, true).also { tempScaled = it }
        } else {
            source
        }

        try {
            val out = ByteArrayOutputStream(64 * 1024)
            targetBitmap.compress(Bitmap.CompressFormat.JPEG, safeQuality, out)
            val bytes = out.toByteArray()
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            EncodedImage(
                base64 = b64,
                mimeType = "image/jpeg",
                width = targetBitmap.width,
                height = targetBitmap.height,
                sizeBytes = bytes.size
            )
        } finally {
            // 仅回收本函数新建的临时缩放图，绝不误回收调用方正在展示的原裁剪图
            if (tempScaled != null && tempScaled !== source) {
                BitmapCropper.safeRecycle(tempScaled)
            }
        }
    }
}
