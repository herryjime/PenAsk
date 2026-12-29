package com.screenask.provider

import com.screenask.capture.EncodedImage
import com.screenask.data.prefs.GeminiThinkingMode
import kotlinx.coroutines.flow.Flow

/**
 * 大模型流式返回片段（兼容推理模型的思考过程流与正文回答流）
 */
sealed interface ChatDelta {
    data class Reasoning(val text: String) : ChatDelta
    data class Content(val text: String) : ChatDelta
}

enum class ChatRole {
    USER,
    ASSISTANT
}

data class ChatMessage(
    val role: ChatRole,
    val text: String,
    val images: List<EncodedImage> = emptyList()
)

data class ChatRequest(
    val modelId: String,
    val systemPrompt: String,
    val messages: List<ChatMessage>,
    val temperature: Float? = null,
    val maxTokens: Int? = null,
    val thinkingMode: GeminiThinkingMode = GeminiThinkingMode.BALANCED
)

data class RemoteModel(
    val id: String,
    val displayName: String,
    val supportsVisionHint: Boolean
)

/**
 * 三类协议统一的 LLM 适配接口（遵循需求第 5 节规范）
 */
interface LlmProvider {
    fun streamChat(request: ChatRequest): Flow<ChatDelta>
    suspend fun listModels(): List<RemoteModel>
    suspend fun testConnection(modelId: String): Long // 返回延迟 ms
}

/**
 * 面向界面展示的细分网络与接口异常类型（需求 F4.7）
 */
sealed class LlmException(
    val userMessage: String,
    val shouldPromptConfigEdit: Boolean = false,
    cause: Throwable? = null
) : Exception(userMessage, cause) {

    class NetworkUnavailable(
        message: String = "无法连接到服务器，请检查网络连接、代理或 Base URL 是否正确",
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = false, cause = cause)

    class Unauthorized(
        message: String = "鉴权失败（401/403），请检查 API Key 是否有效或具备该模型权限",
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = true, cause = cause)

    class RateLimited(
        message: String = "请求频率超限或额度不足（429），请稍后重试或切换模型",
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = false, cause = cause)

    class ModelNotFound(
        message: String = "模型 ID 或接口路径不存在（404），请检查模型名称与 Base URL",
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = true, cause = cause)

    class Timeout(
        message: String = "请求超时，可重试或在设置中适当调大请求超时时间",
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = false, cause = cause)

    class ApiError(
        val httpCode: Int,
        message: String,
        shouldPromptConfigEdit: Boolean = false,
        cause: Throwable? = null
    ) : LlmException(message, shouldPromptConfigEdit = shouldPromptConfigEdit, cause = cause)
}

/**
 * 按模型名称常见规律猜测是否支持视觉图片输入（拉取 /models 后用作默认勾选参考，用户可手动修改）
 */
object VisionModelHeuristics {
    private val visionKeywords = listOf(
        "vision", "-vl", "_vl", "vl-", "gpt-4o", "gpt-4.1", "gpt-5",
        "o1", "o3", "o4", "gemini", "claude-3", "claude-4",
        "deepseek-flash", "deepseek-v4-flash", "deepseek-v4.1-flash",
        "glm-4v", "glm-4.5v", "glm-4.6v", "glm-5", "pixtral", "llava", "gemma-3",
        "qvq", "qwen3-vl", "qwen2.5-vl", "qwen2-vl", "qwen-vl", "internvl", "minicpm-v"
    )

    private val nonVisionKeywords = listOf(
        "embedding", "embed", "tts", "whisper", "dall-e", "imagen",
        "moderation", "aqa", "bison", "gecko", "deepseek-chat", "deepseek-reasoner", "deepseek-v4-pro"
    )

    fun guessSupportsVision(modelId: String): Boolean {
        val lower = modelId.lowercase()
        if (nonVisionKeywords.any { lower.contains(it) }) return false
        return visionKeywords.any { lower.contains(it) }
    }
}
