package com.screenask.capture

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

data class EncodedImage(
    val base64: String,
    val mimeType: String = "image/jpeg",
    val width: Int,
    val height: Int,
    val sizeBytes: Int
)

/**
 * 纯 JVM 可测的单槽弱引用编码缓存：
 * 用 WeakReference 绑定源对象实例（绝不阻止源 Bitmap 回收），
 * 同一题图在多轮追问或失败重试时直接 0ms 命中缓存，跳过缩放、JPEG 压缩与 Base64 编码。
 */
class SingleSlotImageEncodeCache<K : Any> {
    private data class Entry<K : Any>(
        val sourceRef: WeakReference<K>,
        val width: Int,
        val height: Int,
        val maxEdgePx: Int,
        val jpegQuality: Int,
        val encoded: EncodedImage
    )

    private val cached = AtomicReference<Entry<K>?>(null)

    suspend fun getOrEncode(
        source: K,
        width: Int,
        height: Int,
        maxEdgePx: Int,
        jpegQuality: Int,
        encoder: suspend () -> EncodedImage
    ): EncodedImage {
        val safeMax = maxEdgePx.coerceIn(512, 4096)
        val safeQuality = jpegQuality.coerceIn(50, 100)
        val existing = cached.get()
        if (existing != null &&
            existing.sourceRef.get() === source &&
            existing.width == width &&
            existing.height == height &&
            existing.maxEdgePx == safeMax &&
            existing.jpegQuality == safeQuality
        ) {
            return existing.encoded
        }
        val fresh = encoder()
        cached.set(Entry(WeakReference(source), width, height, safeMax, safeQuality, fresh))
        return fresh
    }

    fun clear() {
        cached.set(null)
    }
}

/** 面向 Android Bitmap 的编码缓存封装，兼容内存回收与多轮复用 */
class ImageEncodeCache {
    private val delegate = SingleSlotImageEncodeCache<Bitmap>()

    suspend fun getOrEncode(
        source: Bitmap,
        maxEdgePx: Int = 2048,
        jpegQuality: Int = 85
    ): EncodedImage {
        require(!source.isRecycled) { "待压缩的题目图片已被回收" }
        return delegate.getOrEncode(
            source = source,
            width = source.width,
            height = source.height,
            maxEdgePx = maxEdgePx,
            jpegQuality = jpegQuality
        ) {
            ImageCompressor.compressToJpegBase64(source, maxEdgePx, jpegQuality)
        }
    }

    fun clear() = delegate.clear()
}

/** 题目图片按长边上限等比缩放并编码为 JPEG Base64，临时缩放图在 finally 立即回收 */
object ImageCompressor {
    suspend fun compressToJpegBase64(
        source: Bitmap,
        maxEdgePx: Int = 2048,
        jpegQuality: Int = 85
    ): EncodedImage = withContext(Dispatchers.Default) {
        require(!source.isRecycled) { "待压缩的题目图片已被回收" }
        val safeMax = maxEdgePx.coerceIn(512, 4096)
        val safeQuality = jpegQuality.coerceIn(50, 100)
        val longest = max(source.width, source.height)
        val tempScaled = if (longest > safeMax) {
            val scale = safeMax.toFloat() / longest
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).roundToInt().coerceAtLeast(1),
                (source.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            null
        }
        val target = tempScaled ?: source
        try {
            val out = ByteArrayOutputStream(64 * 1024)
            target.compress(Bitmap.CompressFormat.JPEG, safeQuality, out)
            val bytes = out.toByteArray()
            EncodedImage(
                base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                mimeType = "image/jpeg",
                width = target.width,
                height = target.height,
                sizeBytes = bytes.size
            )
        } finally {
            if (tempScaled != null && tempScaled !== source) {
                BitmapCropper.safeRecycle(tempScaled)
            }
        }
    }
}
