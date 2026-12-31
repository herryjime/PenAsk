package com.screenask.provider

import com.screenask.data.prefs.GeminiThinkingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Google Gemini 原生协议实现：
 * 支持 x-goog-api-key 鉴权、inline_data 图片载荷、thinkingConfig 速度档位与 400 自动去参回退重试。
 */
class GeminiProvider(
    private val client: OkHttpClient,
    rawBaseUrl: String,
    private val apiKey: String,
    private val customHeaders: Map<String, String> = emptyMap()
) : LlmProvider {
    private val normalizedBaseUrl = normalizeBaseUrl(rawBaseUrl)

    override fun streamChat(request: ChatRequest): Flow<ChatDelta> =
        executeStream(request, allowThinkingConfig = true).catch { err ->
            val thinkingUnsupported = err is LlmException.ApiError && err.httpCode == 400 &&
                (err.userMessage.contains("thinking", true) || err.userMessage.contains("budget", true))
            if (thinkingUnsupported && request.thinkingMode != GeminiThinkingMode.AUTO) {
                emitAll(executeStream(request, allowThinkingConfig = false))
            } else {
                throw err
            }
        }

    private fun executeStream(request: ChatRequest, allowThinkingConfig: Boolean): Flow<ChatDelta> {
        val url = "$normalizedBaseUrl/v1beta/models/${normalizeModelId(request.modelId)}:streamGenerateContent?alt=sse"
        return SseParser.streamDataEvents(client) {
            buildRequest(url)
                .post(buildGenerateRequestBody(request, allowThinkingConfig).toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "text/event-stream")
                .build()
        }.transform { payload ->
            if (payload != "[DONE]") parseStreamChunk(payload).forEach { emit(it) }
        }
    }

    override suspend fun listModels(): List<RemoteModel> {
        val root = SseParser.executeJsonGet(
            client,
            buildRequest("$normalizedBaseUrl/v1beta/models?pageSize=100").get().build(),
            "解析 Gemini 模型列表失败"
        )
        val models = root["models"] as? JsonArray ?: return emptyList()
        return models.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            if ("generateContent" !in methods) return@mapNotNull null
            val id = obj["name"]?.jsonPrimitive?.contentOrNull?.let(::normalizeModelId)
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: id
            RemoteModel(id, displayName, VisionModelHeuristics.guessSupportsVision(id))
        }.distinctBy { it.id }.sortedBy { it.id }
    }

    override suspend fun testConnection(modelId: String): Long {
        val start = System.currentTimeMillis()
        streamChat(
            ChatRequest(modelId, "", listOf(ChatMessage(ChatRole.USER, "Reply OK")), 0f, 16, GeminiThinkingMode.FAST)
        ).firstOrNull()
        return (System.currentTimeMillis() - start).coerceAtLeast(1L)
    }

    internal fun buildGenerateRequestBody(request: ChatRequest, allowThinkingConfig: Boolean = true): JsonObject =
        buildJsonObject {
            if (request.systemPrompt.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", request.systemPrompt) }) })
                })
            }
            put("contents", buildJsonArray {
                for (msg in request.messages) {
                    add(buildJsonObject {
                        put("role", if (msg.role == ChatRole.ASSISTANT) "model" else "user")
                        put("parts", buildJsonArray {
                            if (msg.text.isNotBlank()) add(buildJsonObject { put("text", msg.text) })
                            for (img in msg.images) {
                                add(buildJsonObject {
                                    put("inline_data", buildJsonObject {
                                        put("mime_type", img.mimeType)
                                        put("data", img.base64)
                                    })
                                })
                            }
                        })
                    })
                }
            })
            val thinkingObj = if (allowThinkingConfig) {
                buildThinkingConfig(normalizeModelId(request.modelId), request.thinkingMode)
            } else {
                null
            }
            if (request.temperature != null || request.maxTokens != null || thinkingObj != null) {
                put("generationConfig", buildJsonObject {
                    request.temperature?.let { put("temperature", it) }
                    request.maxTokens?.let { put("maxOutputTokens", it) }
                    thinkingObj?.let { put("thinkingConfig", it) }
                })
            }
        }

    internal fun buildThinkingConfig(normalizedModelId: String, mode: GeminiThinkingMode): JsonObject? {
        if (mode == GeminiThinkingMode.AUTO) return null
        val lower = normalizedModelId.lowercase()
        return when {
            lower.startsWith("gemini-2.5") -> when (mode) {
                GeminiThinkingMode.FAST -> buildJsonObject {
                    if (lower.contains("pro")) {
                        put("thinkingBudget", 512)
                        put("includeThoughts", true)
                    } else {
                        put("thinkingBudget", 0)
                        put("includeThoughts", false)
                    }
                }
                GeminiThinkingMode.BALANCED -> buildJsonObject {
                    put("thinkingBudget", 1024)
                    put("includeThoughts", true)
                }
                GeminiThinkingMode.DEEP -> buildJsonObject { put("includeThoughts", true) }
                GeminiThinkingMode.AUTO -> null
            }
            lower.startsWith("gemini-3") || lower.startsWith("gemini-4") -> {
                val level = when (mode) {
                    GeminiThinkingMode.FAST -> "LOW"
                    GeminiThinkingMode.BALANCED -> "MEDIUM"
                    GeminiThinkingMode.DEEP -> "HIGH"
                    GeminiThinkingMode.AUTO -> return null
                }
                buildJsonObject {
                    put("thinkingLevel", level)
                    put("includeThoughts", true)
                }
            }
            else -> null
        }
    }

    internal fun parseStreamChunk(payload: String): List<ChatDelta> {
        val root = runCatching { SseParser.lenientJson.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: return emptyList()
        if (root.containsKey("error")) {
            throw LlmException.ApiError(200, "Gemini 流式响应报错：${SseParser.extractErrorMessage(payload)}")
        }
        val candidates = root["candidates"] as? JsonArray
        if (candidates.isNullOrEmpty()) {
            val block = (root["promptFeedback"] as? JsonObject)?.get("blockReason")?.jsonPrimitive?.contentOrNull
            if (!block.isNullOrBlank()) throw LlmException.ApiError(200, "Gemini 安全策略拦截了本次请求（$block）")
            return emptyList()
        }
        val parts = (((candidates.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray)
            ?: return emptyList()
        return parts.mapNotNull { el ->
            val part = el as? JsonObject ?: return@mapNotNull null
            val text = (part["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            if ((part["thought"] as? JsonPrimitive)?.booleanOrNull == true) {
                ChatDelta.Reasoning(text)
            } else {
                ChatDelta.Content(text)
            }
        }
    }

    private fun buildRequest(url: String): Request.Builder =
        Request.Builder().url(url).header("Content-Type", "application/json").apply {
            if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey.trim())
            customHeaders.forEach { (k, v) -> header(k, v) }
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        fun normalizeBaseUrl(raw: String): String =
            raw.trim().ifEmpty { DEFAULT_BASE_URL }.trimEnd('/').removeSuffix("/v1beta").removeSuffix("/v1")
        fun normalizeModelId(rawModelId: String): String = rawModelId.trim().removePrefix("models/")
    }
}
