package com.screenask.data.db

import androidx.room.*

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

@Entity(
    tableName = "chat_turns",
    foreignKeys = [ForeignKey(ChatSessionEntity::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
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

data class ChatSessionWithTurns(
    @Embedded val session: ChatSessionEntity,
    @Relation(parentColumn = "id", entityColumn = "sessionId") val turns: List<ChatTurnEntity>
) {
    val sortedTurns: List<ChatTurnEntity> get() = turns.sortedWith(compareBy<ChatTurnEntity> { it.turnIndex }.thenBy { it.id })
}
