package com.screenask.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯文本模型带图拦截策略与长回答流式渲染节流策略单元测试
 */
class AskPopupPoliciesTest {

    @Test
    fun `有题图且选用纯文本模型且无OCR时必须拦截并提示切换视觉模型`() {
        val decision = VisionSendGuard.evaluate(
            hasQuestionImage = true,
            modelSupportsVision = false,
            modelDisplayName = "DeepSeek-V4-Pro",
            ocrAvailable = false
        )
        assertTrue(decision is VisionSendDecision.BlockRequireVisionModel)
        val blocked = decision as VisionSendDecision.BlockRequireVisionModel
        assertTrue(blocked.errorMessage.contains("DeepSeek-V4-Pro"))
        assertTrue(blocked.errorMessage.contains("切换视觉模型"))
    }

    @Test
    fun `有题图且选用纯文本模型但OCR识别为空时仍拦截不丢图硬发`() {
        val decision = VisionSendGuard.evaluate(
            hasQuestionImage = true,
            modelSupportsVision = false,
            modelDisplayName = "纯文本模型",
            ocrAvailable = true,
            ocrExtractedText = "   "
        )
        assertTrue(decision is VisionSendDecision.BlockRequireVisionModel)
    }

    @Test
    fun `有题图且OCR成功识别文字时允许纯文本模型带OCR文本发送`() {
        val decision = VisionSendGuard.evaluate(
            hasQuestionImage = true,
            modelSupportsVision = false,
            modelDisplayName = "DeepSeek-V4-Pro",
            ocrAvailable = true,
            ocrExtractedText = "  已知 f(x) = x^2，求 f'(2)  "
        )
        assertTrue(decision is VisionSendDecision.AllowWithOcrText)
        val allowed = decision as VisionSendDecision.AllowWithOcrText
        assertEquals("已知 f(x) = x^2，求 f'(2)", allowed.ocrText)
    }

    @Test
    fun `视觉模型带图与空白卡片纯文本模型均正常放行`() {
        assertEquals(
            VisionSendDecision.AllowWithImage,
            VisionSendGuard.evaluate(
                hasQuestionImage = true,
                modelSupportsVision = true,
                modelDisplayName = "DeepSeek-V4.1-Flash",
                ocrAvailable = false
            )
        )
        assertEquals(
            VisionSendDecision.AllowTextOnly,
            VisionSendGuard.evaluate(
                hasQuestionImage = false,
                modelSupportsVision = false,
                modelDisplayName = "DeepSeek-V4-Pro",
                ocrAvailable = false
            )
        )
    }

    @Test
    fun `长回答节流策略保证首帧零延迟并随字数阶梯拉大刷新间隔`() {
        val policy = StreamRenderThrottlePolicy(
            shortIntervalMs = 60L,
            mediumIntervalMs = 120L,
            longIntervalMs = 220L,
            mediumThresholdChars = 600,
            longThresholdChars = 2000
        )

        // 首字无论字数多少都必须 0ms 立即上屏
        assertEquals(0L, policy.remainingDelayMs(nowMs = 1000L, totalChars = 10))
        policy.markEmitted(nowMs = 1000L)

        // 短回答（< 600 字）：60ms 窗口内等待剩余时间，到达 60ms 立即放行
        assertEquals(40L, policy.remainingDelayMs(nowMs = 1020L, totalChars = 120))
        assertEquals(0L, policy.remainingDelayMs(nowMs = 1060L, totalChars = 120))
        policy.markEmitted(nowMs = 1060L)

        // 中等回答（>= 600 字）：切换为 120ms 间隔
        assertEquals(70L, policy.remainingDelayMs(nowMs = 1110L, totalChars = 850))
        assertEquals(0L, policy.remainingDelayMs(nowMs = 1180L, totalChars = 850))
        policy.markEmitted(nowMs = 1180L)

        // 长回答（>= 2000 字）：切换为 220ms 间隔
        assertEquals(120L, policy.remainingDelayMs(nowMs = 1280L, totalChars = 2600))
        assertEquals(0L, policy.remainingDelayMs(nowMs = 1400L, totalChars = 2600))

        // 重置后恢复首帧 0ms
        policy.reset()
        assertEquals(0L, policy.remainingDelayMs(nowMs = 1405L, totalChars = 3000))
    }
}
