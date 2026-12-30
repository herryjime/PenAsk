package com.screenask.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * 悬浮卡片历史会话与多轮问答数据访问接口
 */
@Dao
interface ChatHistoryDao {

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC, id DESC")
    fun observeAllSessions(): Flow<List<ChatSessionEntity>>

    @Transaction
    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionWithTurns(sessionId: Long): ChatSessionWithTurns?

    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: Long): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ChatSessionEntity): Long

    @Update
    suspend fun updateSession(session: ChatSessionEntity)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSessionById(sessionId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTurn(turn: ChatTurnEntity): Long

    @Update
    suspend fun updateTurn(turn: ChatTurnEntity)

    @Query("DELETE FROM chat_turns WHERE id = :turnId")
    suspend fun deleteTurnById(turnId: Long)

    @Query("SELECT COUNT(*) FROM chat_turns WHERE sessionId = :sessionId")
    suspend fun countTurnsForSession(sessionId: Long): Int
}
