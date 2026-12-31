package com.screenask.capture

import android.graphics.Bitmap

/** 离线 OCR 引擎抽象接口（按规划预留，当前轻量版不内置重型 ML Kit 模型） */
interface OcrEngine {
    val isAvailable: Boolean
    suspend fun recognizeText(bitmap: Bitmap): Result<String>
}

class NoOpOcrEngine : OcrEngine {
    override val isAvailable: Boolean = false
    override suspend fun recognizeText(bitmap: Bitmap): Result<String> =
        Result.failure(UnsupportedOperationException("当前轻量构建未内置离线 OCR 模型，请选择支持视觉输入的模型。"))
}
