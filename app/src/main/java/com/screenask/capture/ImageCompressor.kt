package com.screenask.capture

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class EncodedImage(
    val base64: String,
    val mimeType: String = "image/jpeg",
    val width: Int,
    val height: Int,
    val sizeBytes: Int
)

/** 题目图片按长边上限等比缩放并编码为 JPEG Base64，临时缩放图在 finally 立即回收 */
object ImageCompressor {
    suspend fun compressToJpegBase64(source: Bitmap, maxEdgePx: Int = 2048, jpegQuality: Int = 85): EncodedImage =
        withContext(Dispatchers.Default) {
            require(!source.isRecycled) { "待压缩的题目图片已被回收" }
            val safeMax = maxEdgePx.coerceIn(512, 4096)
            val longest = max(source.width, source.height)
            val tempScaled = if (longest > safeMax) {
                val scale = safeMax.toFloat() / longest
                Bitmap.createScaledBitmap(source, (source.width * scale).roundToInt().coerceAtLeast(1), (source.height * scale).roundToInt().coerceAtLeast(1), true)
            } else null
            val target = tempScaled ?: source
            try {
                val out = ByteArrayOutputStream(64 * 1024)
                target.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 100), out)
                val bytes = out.toByteArray()
                EncodedImage(Base64.encodeToString(bytes, Base64.NO_WRAP), "image/jpeg", target.width, target.height, bytes.size)
            } finally {
                if (tempScaled != null && tempScaled !== source) BitmapCropper.safeRecycle(tempScaled)
            }
        }
}
