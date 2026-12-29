package com.screenask.provider

import com.screenask.data.prefs.GeminiThinkingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
 * Google Gemini 原生协议实现（遵循需求第 5 节规范并专项优化首字响应速度）：
 * - POST {baseUrl}/v1beta/models/{model}:streamGenerateContent?alt=sse
 * - 鉴权头：x-goog-api-key: {key}（不把密钥拼接在 URL 参数中）
 * - 图片载荷：{"inline_data":{"mime_type":"image/jpeg","data":"..."}}
 * - 系统提示词放顶层 systemInstruction
 * - 针对 Gemini 2.5 / 3 / 4 自动配置 thinkingConfig（开启 includeThoughts 与思考预算控制），
 *   防止 Gemini 2.5 Flash 静默深度思考几十秒不吐首字导致超时；遇不支持 thinkingConfig 的代理或旧模型自动无感回退重试。
 */
class GeminiProvider(
    private val client: OkHttpClient,
    rawBaseUrl: String,
    private val apiKey: String,
    private val customHeaders: Map<String, String> = emptyMap()
) : LlmProvider {

    private val normalizedBaseUrl: String = normalizeBaseUrl(rawBaseUrl)

    override fun streamChat(request: ChatRequest): Flow<ChatDelta> {
        val primaryStream = executeStream(request, allowThinkingConfig = true)
        return primaryStream.catch { err ->
            // 自愈兜底：若某个中转站或模型版本返回 400 提示不支持 thinkingConfig，自动去掉思考参数重试一次
            val isThinkingParamUnsupported = err is LlmException.ApiError &&
                err.httpCode == 400 &&
                (err.userMessage.contains("thinking", ignoreCase = true) ||
                    err.userMessage.contains("budget", ignoreCase = true))
            if (isThinkingParamUnsupported && request.thinkingMode != GeminiThinkingMode.AUTO) {
                emitAll(executeStream(request, allowThinkingConfig = false))
            } else {
                throw err
            }
        }
    }

    private fun executeStream(
        request: ChatRequest,
        allowThinkingConfig: Boolean
    ): Flow<ChatDelta> {
        val cleanModel = normalizeModelId(request.modelId)
        val endpoint = "$normalizedBaseUrl/v1beta/models/$cleanModel:streamGenerateContent?alt=sse"
        val bodyJson = buildGenerateRequestBody(request, allowThinkingConfig).toString()

        val httpRequest = buildRequestBuilder(endpoint)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "text/event-stream")
            .build()

        return SseParser.streamDataEvents(client, httpRequest).transform { payload ->
            if (payload == "[DONE]") return@transform
            val deltas = parseStreamChunk(payload)
            for (delta in deltas) {
                emit(delta)
            }
        }
    }

    override suspend fun listModels(): List<RemoteModel> = withContext(Dispatchers.IO) {
        val endpoint = "$normalizedBaseUrl/v1beta/models?pageSize=100"
        val httpRequest = buildRequestBuilder(endpoint)
            .get()
            .build()

        try {
            client.newCall(httpRequest).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SseParser.mapHttpError(resp.code, rawBody)
                }
                val root = SseParser.lenientJson.parseToJsonElement(rawBody).jsonObject
                val modelsArray = root["models"] as? JsonArray ?: return@withContext emptyList()
                modelsArray.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?: emptyList()
                    if ("generateContent" !in methods) return@mapNotNull null

                    val rawName = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val id = normalizeModelId(rawName)
                    if (id.isBlank()) return@mapNotNull null

                    val displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() } ?: id
                    RemoteModel(
                        id = id,
                        displayName = displayName,
                        supportsVisionHint = VisionModelHeuristics.guessSupportsVision(id)
                    )
                }.distinctBy { it.id }.sortedBy { it.id }
            }
        } catch (e: LlmException) {
            throw e
        } catch (e: IOException) {
            throw SseParser.mapIoException(e)
        } catch (e: Exception) {
            throw LlmException.ApiError(-1, "解析 Gemini 模型列表失败：${e.localizedMessage}", cause = e)
        }
    }

    override suspend fun testConnection(modelId: String): Long {
        val startMs = System.currentTimeMillis()
        val testReq = ChatRequest(
            modelId = modelId,
            systemPrompt = "",
            messages = listOf(ChatMessage(role = ChatRole.USER, text = "Reply OK")),
            temperature = 0f,
            maxTokens = 16,
            // 测速强制使用极速模式，准确反映真实网络与首字耗时
            thinkingMode = GeminiThinkingMode.FAST
        )
        streamChat(testReq).firstOrNull()
        return (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
    }

    internal fun buildGenerateRequestBody(
        request: ChatRequest,
        allowThinkingConfig: Boolean = true
    ): JsonObject = buildJsonObject {
        if (request.systemPrompt.isNotBlank()) {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", request.systemPrompt)
                    })
                })
            })
        }

        put("contents", buildJsonArray {
            for (msg in request.messages) {
                val geminiRole = if (msg.role == ChatRole.ASSISTANT) "model" else "user"
                add(buildJsonObject {
                    put("role", geminiRole)
                    put("parts", buildJsonArray {
                        if (msg.text.isNotBlank()) {
                            add(buildJsonObject {
                                put("text", msg.text)
                            })
                        }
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

        val thinkingConfigObj = if (allowThinkingConfig) {
            buildThinkingConfig(normalizeModelId(request.modelId), request.thinkingMode)
        } else {
            null
        }

        if (request.temperature != null || request.maxTokens != null || thinkingConfigObj != null) {
            put("generationConfig", buildJsonObject {
                request.temperature?.let { put("temperature", it) }
                request.maxTokens?.let { put("maxOutputTokens", it) }
                thinkingConfigObj?.let { put("thinkingConfig", it) }
            })
        }
    }

    /**
     * 按模型家族生成兼容的 thinkingConfig：
     * - Gemini 2.5 系列使用 thinkingBudget（Flash 极速模式支持 0 关闭思考，轻量模式 1024 + 思考流）；
     * - Gemini 3 / 4 系列使用 thinkingLevel（LOW / MEDIUM / HIGH + includeThoughts）；
     * - Gemini 2.0 / 1.5 等非思考模型不附加该字段，防止服务端返回 400。
     */
    internal fun buildThinkingConfig(
        normalizedModelId: String,
        mode: GeminiThinkingMode
    ): JsonObject? {
        if (mode == GeminiThinkingMode.AUTO) return null
        val lower = normalizedModelId.lowercase()

        return when {
            lower.startsWith("gemini-2.5") -> {
                val isPro = lower.contains("pro")
                when (mode) {
                    GeminiThinkingMode.FAST -> buildJsonObject {
                        if (isPro) {
                            put("thinkingBudget", 512)
                            put("includeThoughts", true)
                        } else {
                            // gemini-2.5-flash / flash-lite 支持 budget=0 彻底关闭思考实现 1-2s 极速直出
                            put("thinkingBudget", 0)
                            put("includeThoughts", false)
                        }
                    }

                    GeminiThinkingMode.BALANCED -> buildJsonObject {
                        put("thinkingBudget", 1024)
                        put("includeThoughts", true)
                    }

                    GeminiThinkingMode.DEEP -> buildJsonObject {
                        put("includeThoughts", true)
                    }

                    GeminiThinkingMode.AUTO -> null
                }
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
        val root = try {
            SseParser.lenientJson.parseToJsonElement(payload).jsonObject
        } catch (_: Exception) {
            return emptyList()
        }

        if (root.containsKey("error")) {
            val msg = SseParser.extractErrorMessage(payload)
            throw LlmException.ApiError(200, "Gemini 流式响应报错：$msg")
        }

        val candidates = root["candidates"] as? JsonArray
        if (candidates.isNullOrEmpty()) {
            val blockReason = (root["promptFeedback"] as? JsonObject)
                ?.get("blockReason")?.jsonPrimitive?.contentOrNull
            if (!blockReason.isNullOrBlank()) {
                throw LlmException.ApiError(200, "Gemini 安全策略拦截了本次请求（$blockReason）")
            }
            return emptyList()
        }

        val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return emptyList()
        val contentObj = firstCandidate["content"] as? JsonObject ?: return emptyList()
        val parts = contentObj["parts"] as? JsonArray ?: return emptyList()

        val result = ArrayList<ChatDelta>(parts.size)
        for (partElement in parts) {
            val part = partElement as? JsonObject ?: continue
            val text = (part["text"] as? JsonPrimitive)?.contentOrNull
            if (text.isNullOrEmpty()) continue
            val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
            if (isThought) {
                result.add(ChatDelta.Reasoning(text))
            } else {
                result.add(ChatDelta.Content(text))
            }
        }
        return result
    }

    private fun buildRequestBuilder(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
        if (apiKey.isNotBlank()) {
            builder.header("x-goog-api-key", apiKey.trim())
        }
        for ((k, v) in customHeaders) {
            builder.header(k, v)
        }
        return builder
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"

        fun normalizeBaseUrl(raw: String): String {
            var cleaned = raw.trim().ifEmpty { DEFAULT_BASE_URL }.trimEnd('/')
            if (cleaned.endsWith("/v1beta")) {
                cleaned = cleaned.removeSuffix("/v1beta")
            } else if (cleaned.endsWith("/v1")) {
                cleaned = cleaned.removeSuffix("/v1")
            }
            return cleaned
        }

        fun normalizeModelId(rawModelId: String): String {
            return rawModelId.trim().removePrefix("models/")
        }
    }
}
