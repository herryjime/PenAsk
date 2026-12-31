package com.screenask.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 轻量 SSE 逐行解析与通用 HTTP/JSON 错误映射工具：
 * 1. 支持延迟在 Dispatchers.IO 构建请求体（避免大图 Base64 JSON 序列化阻塞主线程）；
 * 2. 使用 callbackFlow + awaitClose，在用户点击「停止」瞬间立即 call.cancel() 切断阻塞 Socket。
 */
object SseParser {
    val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    fun streamDataEvents(client: OkHttpClient, request: Request): Flow<String> =
        streamDataEvents(client) { request }

    fun streamDataEvents(client: OkHttpClient, requestFactory: () -> Request): Flow<String> = callbackFlow {
        val activeCallRef = AtomicReference<Call?>(null)
        val canceled = AtomicBoolean(false)
        val ioJob = launch(Dispatchers.IO) {
            try {
                if (canceled.get()) {
                    close()
                    return@launch
                }
                val call = client.newCall(requestFactory())
                activeCallRef.set(call)
                if (canceled.get()) {
                    call.cancel()
                    close()
                    return@launch
                }
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        close(mapHttpError(resp.code, resp.body?.string().orEmpty()))
                        return@launch
                    }
                    val body = resp.body ?: run {
                        close(LlmException.ApiError(resp.code, "服务端返回空响应体"))
                        return@launch
                    }
                    parseBufferedSource(body.source()) { send(it) }
                }
                close()
            } catch (e: CancellationException) {
                activeCallRef.get()?.cancel()
                throw e
            } catch (e: LlmException) {
                close(e)
            } catch (e: IOException) {
                if (canceled.get() || activeCallRef.get()?.isCanceled() == true) close() else close(mapIoException(e))
            } catch (e: Exception) {
                close(e)
            }
        }
        awaitClose {
            canceled.set(true)
            val call = activeCallRef.get()
            if (call != null && !call.isCanceled()) {
                call.cancel()
            }
            ioJob.cancel()
        }
    }

    /** 通用同步 GET JSON 执行器（供 OpenAI 与 Gemini listModels 复用，统一映射网络与 HTTP 异常） */
    suspend fun executeJsonGet(
        client: OkHttpClient,
        request: Request,
        errorPrefix: String
    ): JsonObject = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw mapHttpError(resp.code, raw)
                lenientJson.parseToJsonElement(raw).jsonObject
            }
        } catch (e: LlmException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        } catch (e: Exception) {
            throw LlmException.ApiError(-1, "$errorPrefix：${e.localizedMessage}", cause = e)
        }
    }

    suspend fun parseBufferedSource(source: BufferedSource, onDataEvent: suspend (String) -> Unit) {
        val buf = StringBuilder()
        suspend fun flush() {
            if (buf.isNotEmpty()) {
                val payload = buf.toString().trim()
                buf.setLength(0)
                if (payload.isNotEmpty()) onDataEvent(payload)
            }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            when {
                line.isEmpty() -> flush()
                line.startsWith(":") -> Unit
                line.startsWith("data:") -> {
                    val value = line.substring(5).removePrefix(" ")
                    val cur = buf.toString().trim()
                    if (cur.isNotEmpty() && ((cur.startsWith("{") && cur.endsWith("}")) || cur == "[DONE]")) {
                        flush()
                    }
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(value)
                }
            }
        }
        flush()
    }

    fun parseCustomHeaders(customHeadersJson: String): Map<String, String> =
        runCatching {
            val trimmed = customHeadersJson.trim()
            if (trimmed.isEmpty()) return emptyMap()
            lenientJson.parseToJsonElement(trimmed).jsonObject.entries.mapNotNull { (k, v) ->
                v.jsonPrimitive.contentOrNull?.takeIf { k.isNotBlank() }?.let { k.trim() to it }
            }.toMap()
        }.getOrDefault(emptyMap())

    fun mapIoException(e: IOException): LlmException = when (e) {
        is SocketTimeoutException -> {
            val lower = e.message.orEmpty().lowercase()
            if (lower.contains("connect") || lower.contains("failed to connect")) {
                LlmException.Timeout(
                    "连接服务器超时：请检查平板 VPN/代理是否开启并代理了 ScreenAsk，或在首页设置 HTTP 代理 / 更换可直连中转地址",
                    e
                )
            } else {
                LlmException.Timeout(
                    "已连上服务器，但等待模型首字输出超时：可在卡片切换为「⚡极速」模式或调大超时时间后重试",
                    e
                )
            }
        }
        is UnknownHostException, is ConnectException ->
            LlmException.NetworkUnavailable("无法连接服务器（${e.message ?: "请检查网络、VPN 或 Base URL"}）", e)
        else -> LlmException.NetworkUnavailable("网络请求中断：${e.localizedMessage ?: "请检查网络连接"}", e)
    }

    fun mapHttpError(code: Int, rawBody: String): LlmException {
        val suffix = extractErrorMessage(rawBody).takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
        if (code == 400 && rawBody.contains("API_KEY_INVALID", ignoreCase = true)) {
            return LlmException.Unauthorized("Gemini API Key 无效$suffix")
        }
        return when (code) {
            401, 403 -> LlmException.Unauthorized("鉴权失败（HTTP $code）$suffix")
            404 -> LlmException.ModelNotFound("模型或接口路径不存在（HTTP 404）$suffix")
            429 -> LlmException.RateLimited("请求过多或额度受限（HTTP 429）$suffix")
            408, 504 -> LlmException.Timeout("服务端响应超时（HTTP $code）$suffix")
            else -> LlmException.ApiError(code, "服务端返回错误（HTTP $code）$suffix", shouldPromptConfigEdit = (code == 400))
        }
    }

    fun extractErrorMessage(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val root = lenientJson.parseToJsonElement(trimmed) as? JsonObject ?: return trimmed.take(180)
            val errObj = root["error"] as? JsonObject
            val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: root["message"]?.jsonPrimitive?.contentOrNull
                ?: root["error"]?.jsonPrimitive?.contentOrNull
            msg?.take(200) ?: trimmed.take(180)
        }.getOrElse { trimmed.take(180) }
    }
}
