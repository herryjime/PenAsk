package com.screenask.capture

import android.graphics.Bitmap

/**
 * 离线 OCR 引擎抽象接口（按规划预留，当前版本不内置重型 ML Kit 模型以保持 APK 轻量）
 */
interface OcrEngine {
    /** 当前设备/构建包是否已提供可用的本地 OCR 实现 */
    val isAvailable: Boolean

    /** 对裁剪后的题目图片执行本地文字识别 */
    suspend fun recognizeText(bitmap: Bitmap): Result<String>
}

/**
 * 默认轻量占位实现：后续需要本地离线 OCR 时可直接替换实现类
 */
class NoOpOcrEngine : OcrEngine {
    override val isAvailable: Boolean = false

    override suspend fun recognizeText(bitmap: Bitmap): Result<String> {
        return Result.failure(
            UnsupportedOperationException("当前轻量构建未内置离线 OCR 模型，请选择支持视觉输入的模型。")
        )
    }
}
