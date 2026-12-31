package com.screenask.overlay

/** 纯文本模型带图发送拦截决策结果 */
sealed interface VisionSendDecision {
    data object AllowWithImage : VisionSendDecision
    data object AllowTextOnly : VisionSendDecision
    data class AllowWithOcrText(val ocrText: String, val noticeBanner: String) : VisionSendDecision
    data class BlockRequireVisionModel(val errorMessage: String) : VisionSendDecision
}

/** 纯文本模型带图拦截策略：禁止存在题图时静默丢图仍发往纯文本模型 */
object VisionSendGuard {
    fun evaluate(
        hasQuestionImage: Boolean,
        modelSupportsVision: Boolean,
        modelDisplayName: String,
        ocrAvailable: Boolean,
        ocrExtractedText: String? = null
    ): VisionSendDecision = when {
        !hasQuestionImage -> VisionSendDecision.AllowTextOnly
        modelSupportsVision -> VisionSendDecision.AllowWithImage
        ocrAvailable && !ocrExtractedText.isNullOrBlank() -> VisionSendDecision.AllowWithOcrText(
            ocrText = ocrExtractedText.trim(),
            noticeBanner = "当前模型不支持图片，已自动通过本地 OCR 识别题图文字发送"
        )
        else -> {
            val name = modelDisplayName.ifBlank { "当前模型" }
            val reason = if (ocrAvailable) "「$name」是纯文本模型（📄），且本地 OCR 未能从题图中识别出有效文字。"
            else "「$name」是纯文本模型（📄），无法识别题目截图，已取消发送避免浪费额度。"
            VisionSendDecision.BlockRequireVisionModel(
                "${reason}请点击下方「切换视觉模型」，改选带 👁️ 标识的视觉模型（如 DeepSeek-Flash、GLM-4.6V-Flash、Qwen-VL、Gemini Flash）后再发送。"
            )
        }
    }
}

/** 长回答流式渲染节流策略：首帧 0ms 立即上屏，随后按字数平滑拉大最小刷新间隔 */
class StreamRenderThrottlePolicy(
    private val shortIntervalMs: Long = 60L,
    private val mediumIntervalMs: Long = 120L,
    private val longIntervalMs: Long = 220L,
    private val mediumThresholdChars: Int = 600,
    private val longThresholdChars: Int = 2000
) {
    private var hasEmittedFirst = false
    private var lastEmitMs = 0L

    fun intervalForLength(totalChars: Int): Long = when {
        totalChars >= longThresholdChars -> longIntervalMs
        totalChars >= mediumThresholdChars -> mediumIntervalMs
        else -> shortIntervalMs
    }

    fun remainingDelayMs(nowMs: Long, totalChars: Int): Long {
        if (!hasEmittedFirst) return 0L
        return (intervalForLength(totalChars) - (nowMs - lastEmitMs).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun markEmitted(nowMs: Long) { hasEmittedFirst = true; lastEmitMs = nowMs }
    fun reset() { hasEmittedFirst = false; lastEmitMs = 0L }
}
