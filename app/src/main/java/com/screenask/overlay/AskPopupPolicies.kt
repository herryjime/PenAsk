package com.screenask.overlay

/**
 * 纯文本模型带图发送拦截决策结果
 */
sealed interface VisionSendDecision {
    /** 携带题图正常发送给视觉模型 */
    data object AllowWithImage : VisionSendDecision

    /** 当前卡片无题图，正常发送纯文本 */
    data object AllowTextOnly : VisionSendDecision

    /** 纯文本模型但本地 OCR 已成功提取题目文字，附带 OCR 文本发送 */
    data class AllowWithOcrText(val ocrText: String, val noticeBanner: String) : VisionSendDecision

    /** 有题图但模型不支持视觉且无可用 OCR：阻止发送并引导用户切换视觉模型 */
    data class BlockRequireVisionModel(val errorMessage: String) : VisionSendDecision
}

/**
 * 纯文本模型带图发送拦截策略：
 * 严禁在存在题目截图时静默丢弃图片仍发往纯文本模型，避免白花 Token 且得到“看不到图”的无效回答。
 */
object VisionSendGuard {

    fun evaluate(
        hasQuestionImage: Boolean,
        modelSupportsVision: Boolean,
        modelDisplayName: String,
        ocrAvailable: Boolean,
        ocrExtractedText: String? = null
    ): VisionSendDecision {
        if (!hasQuestionImage) {
            return VisionSendDecision.AllowTextOnly
        }
        if (modelSupportsVision) {
            return VisionSendDecision.AllowWithImage
        }
        if (ocrAvailable && !ocrExtractedText.isNullOrBlank()) {
            return VisionSendDecision.AllowWithOcrText(
                ocrText = ocrExtractedText.trim(),
                noticeBanner = "当前模型不支持图片，已自动通过本地 OCR 识别题图文字发送"
            )
        }
        val cleanName = modelDisplayName.ifBlank { "当前模型" }
        val reason = if (ocrAvailable) {
            "「$cleanName」是纯文本模型（📄），且本地 OCR 未能从题图中识别出有效文字。"
        } else {
            "「$cleanName」是纯文本模型（📄），无法识别题目截图，已取消发送避免浪费额度。"
        }
        return VisionSendDecision.BlockRequireVisionModel(
            errorMessage = "${reason}请点击下方「切换视觉模型」，改选带 👁️ 标识的视觉模型（如 DeepSeek-Flash、GLM-4.6V-Flash、Qwen-VL、Gemini Flash）后再发送。"
        )
    }
}

/**
 * 长回答流式渲染节流策略：
 * - 首帧（尚未渲染任何内容时）延迟为 0ms，保证首字到达立刻上屏；
 * - 随已生成字符数增长平滑提高最小刷新间隔，避免长数学公式回答在流式期间高频触发全量 Markdown + KaTeX 重排。
 */
class StreamRenderThrottlePolicy(
    private val shortIntervalMs: Long = 60L,
    private val mediumIntervalMs: Long = 120L,
    private val longIntervalMs: Long = 220L,
    private val mediumThresholdChars: Int = 600,
    private val longThresholdChars: Int = 2000
) {
    private var hasEmittedFirstChunk: Boolean = false
    private var lastEmitTimeMs: Long = 0L

    fun intervalForLength(totalChars: Int): Long {
        return when {
            totalChars >= longThresholdChars -> longIntervalMs
            totalChars >= mediumThresholdChars -> mediumIntervalMs
            else -> shortIntervalMs
        }
    }

    /**
     * 计算距离下一次允许刷新 UI 还需要等待的毫秒数：
     * 返回 0 表示应当立即刷新（首帧或已超过节流间隔）。
     */
    fun remainingDelayMs(nowMs: Long, totalChars: Int): Long {
        if (!hasEmittedFirstChunk) return 0L
        val interval = intervalForLength(totalChars)
        val elapsed = (nowMs - lastEmitTimeMs).coerceAtLeast(0L)
        return (interval - elapsed).coerceAtLeast(0L)
    }

    /**
     * 标记已执行一次渲染刷新
     */
    fun markEmitted(nowMs: Long) {
        hasEmittedFirstChunk = true
        lastEmitTimeMs = nowMs
    }

    fun reset() {
        hasEmittedFirstChunk = false
        lastEmitTimeMs = 0L
    }
}
