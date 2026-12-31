package com.screenask.capture

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ImageEncodeCacheTest {

    @Test
    fun getOrEncode_hitsCacheForSameSourceAndParams_andInvalidatesOnAnyChange() = runTest {
        val cache = SingleSlotImageEncodeCache<Any>()
        val encodeCalls = AtomicInteger(0)
        val bitmapTokenA = Any()
        val bitmapTokenB = Any()

        suspend fun encode(src: Any, w: Int = 800, h: Int = 600, maxEdge: Int = 1536, q: Int = 80): EncodedImage =
            cache.getOrEncode(src, w, h, maxEdge, q) {
                val n = encodeCalls.incrementAndGet()
                EncodedImage(base64 = "b64_$n", width = w, height = h, sizeBytes = 1024 * n)
            }

        val first = encode(bitmapTokenA)
        val second = encode(bitmapTokenA)
        assertSame("同题图同参数多轮追问应 0ms 直接命中缓存", first, second)
        assertEquals(1, encodeCalls.get())

        val changedQuality = encode(bitmapTokenA, q = 90)
        assertEquals("质量参数变化应重新编码", "b64_2", changedQuality.base64)
        assertEquals(2, encodeCalls.get())

        val changedMaxEdge = encode(bitmapTokenA, maxEdge = 2048, q = 90)
        assertEquals("长边上限变化应重新编码", "b64_3", changedMaxEdge.base64)
        assertEquals(3, encodeCalls.get())

        val newSource = encode(bitmapTokenB, maxEdge = 2048, q = 90)
        assertEquals("切换新截屏对象实例应重新编码", "b64_4", newSource.base64)
        assertEquals(4, encodeCalls.get())

        cache.clear()
        val afterClear = encode(bitmapTokenB, maxEdge = 2048, q = 90)
        assertEquals("clear() 后应清空缓存槽位", "b64_5", afterClear.base64)
        assertEquals(5, encodeCalls.get())
    }
}
