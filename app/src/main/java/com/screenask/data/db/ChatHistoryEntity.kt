package com.screenask.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * 悬浮卡片对话历史会话表（每张独立悬浮卡片对应一条记录）
 */
@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val imagePath: String = "",
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val lastModelName: String = "",
    val previewSnippet: String = "",
    val turnCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * 单张悬浮卡片内的多轮问答消息表（按 turnIndex 顺序排列）
 */
@Entity(
    tableName = "chat_turns",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class ChatTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: Long,
    val turnIndex: Int,
    val userPrompt: String,
    val reasoningText: String = "",
    val answerText: String = "",
    val modelDisplayName: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 含全部多轮问答记录的完整会话聚合对象
 */
data class ChatSessionWithTurns(
    @Embedded val session: ChatSessionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "sessionId"
    )
    val turns: List<ChatTurnEntity>
) {
    val sortedTurns: List<ChatTurnEntity>
        get() = turns.sortedWith(compareBy<ChatTurnEntity> { it.turnIndex }.thenBy { it.id })
}
