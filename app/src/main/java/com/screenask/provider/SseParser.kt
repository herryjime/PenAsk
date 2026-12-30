package com.screenask.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 基于 OkHttp BufferedSource 的轻量 SSE 逐行解析器：
 * - 不引入额外重型依赖，使用 callbackFlow + awaitClose 在取消协程瞬间立即 call.cancel() 切断底层连接；
 * - 同时兼容标准空行分隔 SSE 与部分中转站省略空行的连续 JSON data: 行；
 * - 统一完成网络异常与 HTTP 401/403/404/429/超时分类映射。
 */
object SseParser {

    val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    /**
     * 发起流式请求并逐条吐出 SSE 的 data 事件文本。
     * 采用 callbackFlow 承载，下游取消（如点击「停止」）时会立刻触发 awaitClose 中的 call.cancel()，
     * 立即中断阻塞中的 call.execute() 或 source.readUtf8Line()，无需等待下一行数据或超时。
     */
    fun streamDataEvents(client: OkHttpClient, request: Request): Flow<String> = callbackFlow {
        val call: Call = client.newCall(request)
        val ioJob = launch(Dispatchers.IO) {
            try {
                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    if (call.isCanceled()) {
                        close()
                        return@launch
                    }
                    close(mapIoException(e))
                    return@launch
                }

                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errorBody = resp.body?.string().orEmpty()
                        close(mapHttpError(resp.code, errorBody))
                        return@launch
                    }

                    val body = resp.body
                    if (body == null) {
                        close(LlmException.ApiError(resp.code, "服务端返回空响应体"))
                        return@launch
                    }

                    val source = body.source()
                    parseBufferedSource(source) { dataPayload ->
                        send(dataPayload)
                    }
                }
                close()
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (e: LlmException) {
                close(e)
            } catch (e: IOException) {
                if (call.isCanceled()) {
                    close()
                } else {
                    close(mapIoException(e))
                }
            } catch (e: Exception) {
                close(e)
            }
        }

        awaitClose {
            if (!call.isCanceled()) {
                call.cancel()
            }
            ioJob.cancel()
        }
    }

    /**
     * 纯 BufferedSource SSE 逐行解析核心（独立抽出便于单元测试直接覆盖）
     */
    suspend fun parseBufferedSource(
        source: BufferedSource,
        onDataEvent: suspend (String) -> Unit
    ) {
        val dataLines = StringBuilder()

        suspend fun flushIfNotEmpty() {
            if (dataLines.isNotEmpty()) {
                val payload = dataLines.toString().trim()
                dataLines.setLength(0)
                if (payload.isNotEmpty()) {
                    onDataEvent(payload)
                }
            }
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            when {
                line.isEmpty() -> {
                    // 标准 SSE 空行事件结束分隔
                    flushIfNotEmpty()
                }

                line.startsWith(":") -> {
                    // SSE 心跳注释行，忽略
                }

                line.startsWith("data:") -> {
                    val value = line.substring(5).let {
                        if (it.startsWith(" ")) it.substring(1) else it
                    }
                    // 兼容部分中转站未输出空行、连续拼接单行完整 JSON 的情况
                    val currentBuffered = dataLines.toString().trim()
                    if (currentBuffered.isNotEmpty() &&
                        ((currentBuffered.startsWith("{") && currentBuffered.endsWith("}")) ||
                            currentBuffered == "[DONE]")
                    ) {
                        flushIfNotEmpty()
                    }
                    if (dataLines.isNotEmpty()) {
                        dataLines.append('\n')
                    }
                    dataLines.append(value)
                }

                else -> {
                    // 忽略 event: / id: / retry: 等其他 SSE 字段
                }
            }
        }
        flushIfNotEmpty()
    }

    /**
     * 解析用户填写的自定义请求头 JSON（如 {"X-Custom-Header":"value"}）
     */
    fun parseCustomHeaders(customHeadersJson: String): Map<String, String> {
        val trimmed = customHeadersJson.trim()
        if (trimmed.isEmpty()) return emptyMap()
        return try {
            val obj = lenientJson.parseToJsonElement(trimmed).jsonObject
            obj.entries.mapNotNull { (k, v) ->
                val value = v.jsonPrimitive.contentOrNull
                if (k.isNotBlank() && value != null) k.trim() to value else null
            }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun mapIoException(e: IOException): LlmException {
        return when (e) {
            is SocketTimeoutException -> {
                val rawMsg = e.message.orEmpty().lowercase()
                val isConnectTimeout = rawMsg.contains("connect") || rawMsg.contains("failed to connect")
                if (isConnectTimeout) {
                    LlmException.Timeout(
                        message = "连接服务器超时：请检查平板 VPN/代理是否开启并代理了 ScreenAsk，或在首页设置 HTTP 代理 / 更换可直连中转地址",
                        cause = e
                    )
                } else {
                    LlmException.Timeout(
                        message = "已连上服务器，但等待模型首字输出超时：可在卡片切换为「⚡极速」模式或调大超时时间后重试",
                        cause = e
                    )
                }
            }

            is UnknownHostException, is ConnectException ->
                LlmException.NetworkUnavailable(
                    message = "无法连接服务器（${e.message ?: "请检查网络、VPN 或 Base URL"}）",
                    cause = e
                )

            else -> LlmException.NetworkUnavailable(
                message = "网络请求中断：${e.localizedMessage ?: "请检查网络连接"}",
                cause = e
            )
        }
    }

    fun mapHttpError(code: Int, rawBody: String): LlmException {
        val detail = extractErrorMessage(rawBody)
        val detailSuffix = if (detail.isNotBlank()) "：$detail" else ""

        // Gemini 在 Key 错误时可能返回 400 + API_KEY_INVALID
        if (code == 400 && rawBody.contains("API_KEY_INVALID", ignoreCase = true)) {
            return LlmException.Unauthorized("Gemini API Key 无效$detailSuffix")
        }

        return when (code) {
            401, 403 -> LlmException.Unauthorized("鉴权失败（HTTP $code）$detailSuffix")
            404 -> LlmException.ModelNotFound("模型或接口路径不存在（HTTP 404）$detailSuffix")
            429 -> LlmException.RateLimited("请求过多或额度受限（HTTP 429）$detailSuffix")
            408, 504 -> LlmException.Timeout("服务端响应超时（HTTP $code）$detailSuffix")
            else -> LlmException.ApiError(
                httpCode = code,
                message = "服务端返回错误（HTTP $code）$detailSuffix",
                shouldPromptConfigEdit = (code == 400)
            )
        }
    }

    /**
     * 兼容 OpenAI / Gemini / 通用网关的错误 JSON 结构提取可读提示
     */
    fun extractErrorMessage(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val root = lenientJson.parseToJsonElement(trimmed)
            if (root is JsonObject) {
                val errObj = root["error"] as? JsonObject
                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
                    ?: root["error"]?.jsonPrimitive?.contentOrNull
                msg?.take(200) ?: trimmed.take(180)
            } else {
                trimmed.take(180)
            }
        } catch (_: Exception) {
            trimmed.take(180)
        }
    }
}
