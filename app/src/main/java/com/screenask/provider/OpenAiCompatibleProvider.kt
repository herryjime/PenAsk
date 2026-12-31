package com.screenask.provider

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** OpenAI 兼容协议实现（适配 OpenAI、DeepSeek、通义千问、Kimi、智谱、豆包、硅基流动、OpenRouter、Ollama 等） */
class OpenAiCompatibleProvider(
    private val client: OkHttpClient,
    rawBaseUrl: String,
    private val apiKey: String,
    private val customHeaders: Map<String, String> = emptyMap()
) : LlmProvider {
    private val normalizedBaseUrl = normalizeBaseUrl(rawBaseUrl)

    override fun streamChat(request: ChatRequest): Flow<ChatDelta> {
        return SseParser.streamDataEvents(client) {
            buildRequest("$normalizedBaseUrl/chat/completions")
                .post(buildChatRequestBody(request).toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "text/event-stream")
                .build()
        }.transformWhile { payload ->
            if (payload == "[DONE]") return@transformWhile false
            parseStreamChunk(payload).forEach { emit(it) }
            true
        }
    }

    override suspend fun listModels(): List<RemoteModel> {
        val root = SseParser.executeJsonGet(
            client,
            buildRequest("$normalizedBaseUrl/models").get().build(),
            "解析模型列表失败"
        )
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { item ->
            val id = (item as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RemoteModel(id, id, VisionModelHeuristics.guessSupportsVision(id))
        }.distinctBy { it.id }.sortedBy { it.id }
    }

    override suspend fun testConnection(modelId: String): Long {
        val start = System.currentTimeMillis()
        streamChat(
            ChatRequest(modelId, "", listOf(ChatMessage(ChatRole.USER, "请仅回复 OK")), 0f, 16)
        ).firstOrNull()
        return (System.currentTimeMillis() - start).coerceAtLeast(1L)
    }

    internal fun buildChatRequestBody(request: ChatRequest): JsonObject = buildJsonObject {
        put("model", request.modelId)
        put("stream", true)
        request.temperature?.let { put("temperature", it) }
        request.maxTokens?.let { put("max_tokens", it) }
        put("messages", buildJsonArray {
            if (request.systemPrompt.isNotBlank()) {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", request.systemPrompt)
                })
            }
            for (msg in request.messages) {
                add(buildJsonObject {
                    put("role", if (msg.role == ChatRole.ASSISTANT) "assistant" else "user")
                    if (msg.images.isEmpty()) {
                        put("content", msg.text)
                    } else {
                        put("content", buildJsonArray {
                            if (msg.text.isNotBlank()) {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.text)
                                })
                            }
                            for (img in msg.images) {
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:${img.mimeType};base64,${img.base64}")
                                    })
                                })
                            }
                        })
                    }
                })
            }
        })
    }

    internal fun parseStreamChunk(payload: String): List<ChatDelta> {
        val root = runCatching { SseParser.lenientJson.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: return emptyList()
        if (root.containsKey("error") && root["choices"] == null) {
            throw LlmException.ApiError(200, "接口流式返回异常：${SseParser.extractErrorMessage(payload)}")
        }
        val delta = ((root["choices"]?.jsonArray?.firstOrNull() as? JsonObject)?.get("delta") as? JsonObject)
            ?: return emptyList()
        return buildList(2) {
            val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
            if (!reasoning.isNullOrEmpty()) add(ChatDelta.Reasoning(reasoning))
            val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
            if (!content.isNullOrEmpty()) add(ChatDelta.Content(content))
        }
    }

    private fun buildRequest(url: String): Request.Builder =
        Request.Builder().url(url).header("Content-Type", "application/json").apply {
            if (apiKey.isNotBlank()) header("Authorization", "Bearer ${apiKey.trim()}")
            customHeaders.forEach { (k, v) -> header(k, v) }
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        fun normalizeBaseUrl(raw: String): String =
            raw.trim().trimEnd('/').removeSuffix("/chat/completions")
    }
}
