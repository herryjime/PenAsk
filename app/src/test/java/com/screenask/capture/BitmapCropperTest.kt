package com.screenask.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 1:1 屏幕框选坐标到物理截图映射的单元测试（覆盖荣耀平板 9 2560×1600 横竖屏与异形屏偏移）
 */
class BitmapCropperTest {

    @Test
    fun `横屏 2560x1600 无偏移时 1比1 精确映射`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = 320f,
            selectionTop = 180f,
            selectionRight = 1480f,
            selectionBottom = 920f,
            overlayScreenX = 0,
            overlayScreenY = 0,
            displayWidth = 2560,
            displayHeight = 1600,
            bitmapWidth = 2560,
            bitmapHeight = 1600
        )

        assertEquals(PixelRect(320, 180, 1480, 920), mapped)
    }

    @Test
    fun `竖屏 1600x2560 存在状态栏垂直偏移时仍精准映射不偏移`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = 100f,
            selectionTop = 200f,
            selectionRight = 900f,
            selectionBottom = 1000f,
            overlayScreenX = 0,
            overlayScreenY = 72,
            displayWidth = 1600,
            displayHeight = 2560,
            bitmapWidth = 1600,
            bitmapHeight = 2560
        )

        assertEquals(PixelRect(100, 272, 900, 1072), mapped)
    }

    @Test
    fun `从右下向左上反向框选时自动归一化坐标`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = 1200f,
            selectionTop = 900f,
            selectionRight = 400f,
            selectionBottom = 300f,
            overlayScreenX = 0,
            overlayScreenY = 0,
            displayWidth = 2560,
            displayHeight = 1600,
            bitmapWidth = 2560,
            bitmapHeight = 1600
        )

        assertEquals(PixelRect(400, 300, 1200, 900), mapped)
    }

    @Test
    fun `超出边界时安全裁剪在位图范围内`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = -20f,
            selectionTop = -15f,
            selectionRight = 2700f,
            selectionBottom = 1700f,
            overlayScreenX = 0,
            overlayScreenY = 0,
            displayWidth = 2560,
            displayHeight = 1600,
            bitmapWidth = 2560,
            bitmapHeight = 1600
        )

        assertNotNull(mapped)
        assertEquals(PixelRect(0, 0, 2560, 1600), mapped)
    }

    @Test
    fun `过小误触选区返回 null`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = 500f,
            selectionTop = 500f,
            selectionRight = 510f,
            selectionBottom = 508f,
            overlayScreenX = 0,
            overlayScreenY = 0,
            displayWidth = 2560,
            displayHeight = 1600,
            bitmapWidth = 2560,
            bitmapHeight = 1600
        )

        assertNull(mapped)
    }

    @Test
    fun `缩放比例非 1比1 时按比例映射`() {
        val mapped = BitmapCropper.mapViewRectToBitmapRect(
            selectionLeft = 100f,
            selectionTop = 50f,
            selectionRight = 500f,
            selectionBottom = 250f,
            overlayScreenX = 0,
            overlayScreenY = 0,
            displayWidth = 1280,
            displayHeight = 800,
            bitmapWidth = 2560,
            bitmapHeight = 1600
        )

        assertEquals(PixelRect(200, 100, 1000, 500), mapped)
    }
}
