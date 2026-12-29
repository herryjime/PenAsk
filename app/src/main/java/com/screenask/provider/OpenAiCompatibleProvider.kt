package com.screenask.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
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
import java.io.IOException

/**
 * OpenAI 兼容协议实现（适配 OpenAI、DeepSeek、通义千问、Kimi、智谱、豆包、硅基流动、OpenRouter、Ollama 等）：
 * - POST {baseUrl}/chat/completions
 * - Header: Authorization: Bearer {key}
 * - 图片载荷：{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}}
 * - 流式解析 choices[0].delta.reasoning_content（或 reasoning）与 choices[0].delta.content，遇 [DONE] 结束。
 */
class OpenAiCompatibleProvider(
    private val client: OkHttpClient,
    rawBaseUrl: String,
    private val apiKey: String,
    private val customHeaders: Map<String, String> = emptyMap()
) : LlmProvider {

    private val normalizedBaseUrl: String = normalizeBaseUrl(rawBaseUrl)

    override fun streamChat(request: ChatRequest): Flow<ChatDelta> {
        val bodyJson = buildChatRequestBody(request).toString()
        val httpRequest = buildRequestBuilder("$normalizedBaseUrl/chat/completions")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "text/event-stream")
            .build()

        return SseParser.streamDataEvents(client, httpRequest).transformWhile { payload ->
            if (payload == "[DONE]") {
                return@transformWhile false
            }
            val parsed = parseStreamChunk(payload)
            for (delta in parsed) {
                emit(delta)
            }
            true
        }
    }

    override suspend fun listModels(): List<RemoteModel> = withContext(Dispatchers.IO) {
        val httpRequest = buildRequestBuilder("$normalizedBaseUrl/models")
            .get()
            .build()

        try {
            client.newCall(httpRequest).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SseParser.mapHttpError(resp.code, rawBody)
                }
                val root = SseParser.lenientJson.parseToJsonElement(rawBody).jsonObject
                val dataArray = root["data"] as? JsonArray ?: return@withContext emptyList()
                dataArray.mapNotNull { item ->
                    val id = (item as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    RemoteModel(
                        id = id,
                        displayName = id,
                        supportsVisionHint = VisionModelHeuristics.guessSupportsVision(id)
                    )
                }.distinctBy { it.id }.sortedBy { it.id }
            }
        } catch (e: LlmException) {
            throw e
        } catch (e: IOException) {
            throw SseParser.mapIoException(e)
        } catch (e: Exception) {
            throw LlmException.ApiError(-1, "解析模型列表失败：${e.localizedMessage}", cause = e)
        }
    }

    override suspend fun testConnection(modelId: String): Long {
        val startMs = System.currentTimeMillis()
        val testReq = ChatRequest(
            modelId = modelId,
            systemPrompt = "",
            messages = listOf(ChatMessage(role = ChatRole.USER, text = "请仅回复 OK")),
            temperature = 0f,
            maxTokens = 16
        )
        // 等待首字返回（TTFT），收到任意有效分片即取消流并返回毫秒耗时
        streamChat(testReq).firstOrNull()
        return (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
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
                val roleName = if (msg.role == ChatRole.ASSISTANT) "assistant" else "user"
                add(buildJsonObject {
                    put("role", roleName)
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
        val root = try {
            SseParser.lenientJson.parseToJsonElement(payload).jsonObject
        } catch (_: Exception) {
            return emptyList()
        }

        // 部分中转站会在 200 SSE 流内联下发 error 对象
        if (root.containsKey("error") && root["choices"] == null) {
            val msg = SseParser.extractErrorMessage(payload)
            throw LlmException.ApiError(200, "接口流式返回异常：$msg")
        }

        val choices = root["choices"]?.jsonArray ?: return emptyList()
        val firstChoice = choices.firstOrNull() as? JsonObject ?: return emptyList()
        val delta = firstChoice["delta"] as? JsonObject ?: return emptyList()

        val result = ArrayList<ChatDelta>(2)
        val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
            ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
        if (!reasoning.isNullOrEmpty()) {
            result.add(ChatDelta.Reasoning(reasoning))
        }

        val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
        if (!content.isNullOrEmpty()) {
            result.add(ChatDelta.Content(content))
        }
        return result
    }

    private fun buildRequestBuilder(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
        if (apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        for ((k, v) in customHeaders) {
            builder.header(k, v)
        }
        return builder
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun normalizeBaseUrl(raw: String): String {
            var cleaned = raw.trim().trimEnd('/')
            if (cleaned.endsWith("/chat/completions")) {
                cleaned = cleaned.removeSuffix("/chat/completions")
            }
            return cleaned
        }
    }
}
