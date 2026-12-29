package com.screenask.provider

import com.screenask.capture.EncodedImage
import com.screenask.ui.components.ConversationTurnUi

/**
 * 多轮追问上下文消息组装器（纯逻辑，便于 JVM 单元测试覆盖）：
 * - 完整保留之前已成功的每一轮问答，自动跳过无回答的失败轮次避免破坏 user/assistant 交替结构；
 * - 若当前卡片带有题目图片，始终将题图挂载在首轮 user 消息中，确保第 2、3…N 轮追问依然记得原题内容。
 */
object MultiTurnContextBuilder {

    fun buildMessages(
        previousTurns: List<ConversationTurnUi>,
        newUserPrompt: String,
        questionImages: List<EncodedImage>
    ): List<ChatMessage> {
        val validHistory = previousTurns.filter {
            it.userPrompt.isNotBlank() && it.answer.isNotBlank()
        }

        if (validHistory.isEmpty()) {
            return listOf(
                ChatMessage(
                    role = ChatRole.USER,
                    text = newUserPrompt,
                    images = questionImages
                )
            )
        }

        val result = ArrayList<ChatMessage>(validHistory.size * 2 + 1)
        validHistory.forEachIndexed { idx, turn ->
            result.add(
                ChatMessage(
                    role = ChatRole.USER,
                    text = turn.userPrompt,
                    images = if (idx == 0) questionImages else emptyList()
                )
            )
            result.add(
                ChatMessage(
                    role = ChatRole.ASSISTANT,
                    text = turn.answer
                )
            )
        }
        result.add(
            ChatMessage(
                role = ChatRole.USER,
                text = newUserPrompt,
                images = emptyList()
            )
        )
        return result
    }
}
