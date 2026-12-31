package com.screenask.provider

import com.screenask.capture.EncodedImage
import com.screenask.ui.components.ConversationTurnUi

/** 多轮追问上下文消息组装器：过滤未产出回答的失败轮次，并将题图始终挂载在首轮 user 消息 */
object MultiTurnContextBuilder {
    fun buildMessages(
        previousTurns: List<ConversationTurnUi>,
        newUserPrompt: String,
        questionImages: List<EncodedImage>
    ): List<ChatMessage> {
        val valid = previousTurns.filter { it.userPrompt.isNotBlank() && it.answer.isNotBlank() }
        if (valid.isEmpty()) return listOf(ChatMessage(ChatRole.USER, newUserPrompt, questionImages))
        return buildList(valid.size * 2 + 1) {
            valid.forEachIndexed { idx, turn ->
                add(ChatMessage(ChatRole.USER, turn.userPrompt, if (idx == 0) questionImages else emptyList()))
                add(ChatMessage(ChatRole.ASSISTANT, turn.answer))
            }
            add(ChatMessage(ChatRole.USER, newUserPrompt))
        }
    }
}
