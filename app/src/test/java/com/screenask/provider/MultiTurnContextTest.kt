package com.screenask.provider

import com.screenask.capture.EncodedImage
import com.screenask.data.db.ScreenAskDatabase
import com.screenask.ui.components.ConversationTurnUi
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多轮追问上下文组装、跨协议多轮载荷及 Room v1->v2 迁移语句单元测试
 */
class MultiTurnContextTest {

    private val sampleImg = EncodedImage(
        base64 = "QUJDREVGRw==",
        mimeType = "image/jpeg",
        width = 480,
        height = 160,
        sizeBytes = 1024
    )

    @Test
    fun `首轮提问正确携带题目图片`() {
        val msgs = MultiTurnContextBuilder.buildMessages(
            previousTurns = emptyList(),
            newUserPrompt = "讲解这道题",
            questionImages = listOf(sampleImg)
        )

        assertEquals(1, msgs.size)
        assertEquals(ChatRole.USER, msgs[0].role)
        assertEquals("讲解这道题", msgs[0].text)
        assertEquals(1, msgs[0].images.size)
    }

    @Test
    fun `多轮追问完整保留前序问答并仅在首轮携带题图`() {
        val history = listOf(
            ConversationTurnUi(
                key = "t1",
                userPrompt = "讲解这道题",
                answer = "由牛顿-莱布尼茨公式可得结果为 1/2。"
            ),
            // 模拟中途报错未产出回答的空轮次，应被自动忽略
            ConversationTurnUi(
                key = "t_failed",
                userPrompt = "失败的提问",
                answer = ""
            ),
            ConversationTurnUi(
                key = "t2",
                userPrompt = "为什么这里可以用洛必达法则？",
                answer = "因为分子分母均趋于 0 且满足可导条件。"
            )
        )

        val msgs = MultiTurnContextBuilder.buildMessages(
            previousTurns = history,
            newUserPrompt = "再举一个类似例题",
            questionImages = listOf(sampleImg)
        )

        assertEquals(5, msgs.size)
        assertEquals(ChatRole.USER, msgs[0].role)
        assertEquals(1, msgs[0].images.size)
        assertEquals(ChatRole.ASSISTANT, msgs[1].role)
        assertEquals(ChatRole.USER, msgs[2].role)
        assertEquals(0, msgs[2].images.size)
        assertEquals(ChatRole.ASSISTANT, msgs[3].role)
        assertEquals(ChatRole.USER, msgs[4].role)
        assertEquals("再举一个类似例题", msgs[4].text)
        assertEquals(0, msgs[4].images.size)
    }

    @Test
    fun `OpenAI 与 Gemini 协议均正确序列化多轮追问载荷`() {
        val msgs = MultiTurnContextBuilder.buildMessages(
            previousTurns = listOf(
                ConversationTurnUi(key = "1", userPrompt = "第一问", answer = "第一答")
            ),
            newUserPrompt = "第二轮追问",
            questionImages = listOf(sampleImg)
        )
        val req = ChatRequest(modelId = "glm-4v-flash", systemPrompt = "数学老师", messages = msgs)

        val openaiBody = OpenAiCompatibleProvider(OkHttpClient(), "https://open.bigmodel.cn/api/paas/v4", "k")
            .buildChatRequestBody(req)
            .toString()
        assertTrue(openaiBody.contains("\"role\":\"assistant\""))
        assertTrue(openaiBody.contains("第一答"))
        assertTrue(openaiBody.contains("第二轮追问"))
        assertTrue(openaiBody.contains("data:image/jpeg;base64,QUJDREVGRw=="))

        val geminiBody = GeminiProvider(OkHttpClient(), "https://generativelanguage.googleapis.com", "k")
            .buildGenerateRequestBody(req.copy(modelId = "gemini-2.5-flash"))
            .toString()
        assertTrue(geminiBody.contains("\"role\":\"model\""))
        assertTrue(geminiBody.contains("第一答"))
        assertTrue(geminiBody.contains("第二轮追问"))
        assertTrue(geminiBody.contains("\"inline_data\""))
    }

    @Test
    fun `Room v1到v2 迁移建表语句包含历史会话表、多轮表与外键索引`() {
        assertTrue(ScreenAskDatabase.CREATE_CHAT_SESSIONS_SQL.contains("chat_sessions"))
        assertTrue(ScreenAskDatabase.CREATE_CHAT_TURNS_SQL.contains("chat_turns"))
        assertTrue(ScreenAskDatabase.CREATE_CHAT_TURNS_SQL.contains("ON DELETE CASCADE"))
        assertTrue(ScreenAskDatabase.CREATE_CHAT_TURNS_INDEX_SQL.contains("index_chat_turns_sessionId"))
    }

    @Test
    fun `视觉模型识别规则正确识别 deepseek-flash 与 glm-4_6v-flash`() {
        assertTrue(VisionModelHeuristics.guessSupportsVision("deepseek-flash"))
        assertTrue(VisionModelHeuristics.guessSupportsVision("glm-4.6v-flash"))
        assertTrue(VisionModelHeuristics.guessSupportsVision("gemini-2.5-flash"))
        assertEquals(false, VisionModelHeuristics.guessSupportsVision("deepseek-v4-pro"))
    }
}
