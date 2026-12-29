package com.screenask.provider

import com.screenask.capture.EncodedImage
import com.screenask.data.prefs.GeminiThinkingMode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * OpenAI 兼容协议、Google Gemini 原生协议与 SSE 解析器的端到端单元测试
 */
class ProviderProtocolsTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `OpenAI 兼容协议流式解析思考流与正文并校验图片载荷与鉴权头`() = runTest {
        val sseBody = buildString {
            append("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先移项整理\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"解：\$x^2 - 4 = 0\$，\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"得 **x = ±2**。\"}}]}\n\n")
            append("data: [DONE]\n\n")
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody(sseBody))

        val provider = OpenAiCompatibleProvider(
            client = client,
            rawBaseUrl = server.url("/v1").toString(),
            apiKey = "test-openai-key",
            customHeaders = mapOf("X-Test-Header" to "screenask")
        )

        val request = ChatRequest(
            modelId = "gpt-4o",
            systemPrompt = "严谨数学老师",
            messages = listOf(
                ChatMessage(
                    role = ChatRole.USER,
                    text = "讲解这道题",
                    images = listOf(EncodedImage(base64 = "QUJD", mimeType = "image/jpeg", width = 100, height = 80, sizeBytes = 3))
                )
            ),
            temperature = 0.2f,
            maxTokens = 1024
        )

        val deltas = provider.streamChat(request).toList()
        assertEquals(
            listOf(
                ChatDelta.Reasoning("先移项整理"),
                ChatDelta.Content("解：\$x^2 - 4 = 0\$，"),
                ChatDelta.Content("得 **x = ±2**。")
            ),
            deltas
        )

        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer test-openai-key", recorded.getHeader("Authorization"))
        assertEquals("screenask", recorded.getHeader("X-Test-Header"))
        val sentBody = recorded.body.readUtf8()
        assertTrue(sentBody.contains("data:image/jpeg;base64,QUJD"))
        assertTrue(sentBody.contains("\"stream\":true"))
    }

    @Test
    fun `Google Gemini 原生协议流式解析 thought 与正文并校验 x-goog-api-key 与 inline_data`() = runTest {
        val sseBody = buildString {
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"先分析积分上下限\",\"thought\":true}]}}]}\n\n")
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"由牛顿-莱布尼茨公式：\"}]}}]}\n\n")
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"\$\$\\\\int_0^1 x^2 dx = \\\\frac{1}{3}\$\$\"}]}}]}\n\n")
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody(sseBody))

        val provider = GeminiProvider(
            client = client,
            rawBaseUrl = server.url("/").toString(),
            apiKey = "test-gemini-key"
        )

        val request = ChatRequest(
            modelId = "models/gemini-2.5-flash",
            systemPrompt = "用简体中文分步骤推导",
            messages = listOf(
                ChatMessage(
                    role = ChatRole.USER,
                    text = "求该定积分",
                    images = listOf(EncodedImage(base64 = "WFla", mimeType = "image/jpeg", width = 320, height = 200, sizeBytes = 3))
                )
            ),
            temperature = 0.3f,
            maxTokens = 2048
        )

        val deltas = provider.streamChat(request).toList()
        assertEquals(3, deltas.size)
        assertEquals(ChatDelta.Reasoning("先分析积分上下限"), deltas[0])
        assertEquals(ChatDelta.Content("由牛顿-莱布尼茨公式："), deltas[1])
        assertEquals(ChatDelta.Content("\$\$\\int_0^1 x^2 dx = \\frac{1}{3}\$\$"), deltas[2])

        val recorded = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", recorded.path)
        assertEquals("test-gemini-key", recorded.getHeader("x-goog-api-key"))
        val sentBody = recorded.body.readUtf8()
        assertTrue(sentBody.contains("\"systemInstruction\""))
        assertTrue(sentBody.contains("\"inline_data\""))
        assertTrue(sentBody.contains("\"mime_type\":\"image/jpeg\""))
        assertTrue(sentBody.contains("\"data\":\"WFla\""))
        assertTrue(sentBody.contains("\"maxOutputTokens\":2048"))
    }

    @Test
    fun `Google Gemini 拉取模型列表过滤 generateContent 并去除 models 前缀`() = runTest {
        val json = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(json))

        val provider = GeminiProvider(
            client = client,
            rawBaseUrl = server.url("/").toString(),
            apiKey = "test-gemini-key"
        )

        val models = provider.listModels()
        assertEquals(1, models.size)
        assertEquals("gemini-2.5-flash", models[0].id)
        assertEquals("Gemini 2.5 Flash", models[0].displayName)
        assertTrue(models[0].supportsVisionHint)
    }

    @Test
    fun `HTTP 401 与 Gemini API_KEY_INVALID 精准映射为 Unauthorized`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"API key not valid.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""")
        )

        val provider = GeminiProvider(
            client = client,
            rawBaseUrl = server.url("/").toString(),
            apiKey = "bad-key"
        )

        val caught = runCatching { provider.listModels() }.exceptionOrNull()
        assertTrue("预期抛出 Unauthorized，实际为 $caught", caught is LlmException.Unauthorized)
    }

    @Test
    fun `SSE 解析器兼容中转站省略空行的连续 JSON 事件`() = runTest {
        val compactSse =
            "data: {\"choices\":[{\"delta\":{\"content\":\"第一段\"}}]}\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"第二段\"}}]}\n" +
                "data: [DONE]\n"
        server.enqueue(MockResponse().setResponseCode(200).setBody(compactSse))

        val provider = OpenAiCompatibleProvider(
            client = client,
            rawBaseUrl = server.url("/v1").toString(),
            apiKey = "k"
        )
        val deltas = provider.streamChat(
            ChatRequest(modelId = "m", systemPrompt = "", messages = listOf(ChatMessage(ChatRole.USER, "hi")))
        ).toList()

        assertEquals(
            listOf(ChatDelta.Content("第一段"), ChatDelta.Content("第二段")),
            deltas
        )
    }

    @Test
    fun `Gemini 思考档位按模型版本生成正确的 thinkingConfig`() {
        val provider = GeminiProvider(client = client, rawBaseUrl = "https://example.com", apiKey = "k")

        val fast25Flash = provider.buildGenerateRequestBody(
            ChatRequest(
                modelId = "gemini-2.5-flash",
                systemPrompt = "",
                messages = listOf(ChatMessage(ChatRole.USER, "hi")),
                thinkingMode = GeminiThinkingMode.FAST
            )
        ).toString()
        assertTrue(fast25Flash.contains("\"thinkingBudget\":0"))
        assertTrue(fast25Flash.contains("\"includeThoughts\":false"))

        val balanced25Flash = provider.buildGenerateRequestBody(
            ChatRequest(
                modelId = "gemini-2.5-flash",
                systemPrompt = "",
                messages = listOf(ChatMessage(ChatRole.USER, "hi")),
                thinkingMode = GeminiThinkingMode.BALANCED
            )
        ).toString()
        assertTrue(balanced25Flash.contains("\"thinkingBudget\":1024"))
        assertTrue(balanced25Flash.contains("\"includeThoughts\":true"))

        val gemini3Fast = provider.buildGenerateRequestBody(
            ChatRequest(
                modelId = "gemini-3.5-flash-lite",
                systemPrompt = "",
                messages = listOf(ChatMessage(ChatRole.USER, "hi")),
                thinkingMode = GeminiThinkingMode.FAST
            )
        ).toString()
        assertTrue(gemini3Fast.contains("\"thinkingLevel\":\"LOW\""))

        val gemini20 = provider.buildGenerateRequestBody(
            ChatRequest(
                modelId = "gemini-2.0-flash",
                systemPrompt = "",
                messages = listOf(ChatMessage(ChatRole.USER, "hi")),
                thinkingMode = GeminiThinkingMode.FAST
            )
        ).toString()
        assertFalse(gemini20.contains("thinkingConfig"))
    }

    @Test
    fun `Gemini 遇到不支持 thinkingConfig 的 400 时自动去参重试成功`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"Unknown name \"thinkingConfig\" in generationConfig"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"重试成功\"}]}}]}\n\n")
        )

        val provider = GeminiProvider(
            client = client,
            rawBaseUrl = server.url("/").toString(),
            apiKey = "test-key"
        )
        val deltas = provider.streamChat(
            ChatRequest(
                modelId = "gemini-2.5-flash",
                systemPrompt = "",
                messages = listOf(ChatMessage(ChatRole.USER, "hi")),
                thinkingMode = GeminiThinkingMode.BALANCED
            )
        ).toList()

        assertEquals(listOf(ChatDelta.Content("重试成功")), deltas)
        assertEquals(2, server.requestCount)
        val firstBody = server.takeRequest().body.readUtf8()
        val secondBody = server.takeRequest().body.readUtf8()
        assertTrue(firstBody.contains("thinkingConfig"))
        assertFalse(secondBody.contains("thinkingConfig"))
    }

    @Test
    fun `SocketTimeoutException 精准区分连接超时与等待首字超时`() {
        val connectErr = SseParser.mapIoException(SocketTimeoutException("failed to connect to generativelanguage.googleapis.com"))
        val readErr = SseParser.mapIoException(SocketTimeoutException("Read timed out"))
        assertTrue(connectErr.userMessage.contains("连接服务器超时"))
        assertTrue(readErr.userMessage.contains("等待模型首字输出超时"))
    }
}
