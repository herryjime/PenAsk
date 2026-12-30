package com.screenask.data

import com.screenask.data.db.ChatHistoryDao
import com.screenask.data.db.ChatSessionEntity
import com.screenask.data.db.ChatSessionWithTurns
import com.screenask.data.db.ChatTurnEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/**
 * 历史记录单轮删除与轮数/摘要回退逻辑单元测试
 */
class HistoryRepositoryTest {

    private class FakeChatHistoryDao : ChatHistoryDao {
        private var nextSessionId = 1L
        private var nextTurnId = 1L
        private val sessions = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
        private val turns = mutableListOf<ChatTurnEntity>()

        override fun observeAllSessions(): Flow<List<ChatSessionEntity>> =
            sessions.map { list -> list.sortedWith(compareByDescending<ChatSessionEntity> { it.updatedAt }.thenByDescending { it.id }) }

        override suspend fun getSessionWithTurns(sessionId: Long): ChatSessionWithTurns? {
            val session = sessions.value.firstOrNull { it.id == sessionId } ?: return null
            val sessionTurns = turns.filter { it.sessionId == sessionId }
            return ChatSessionWithTurns(session = session, turns = sessionTurns)
        }

        override suspend fun getSessionById(sessionId: Long): ChatSessionEntity? {
            return sessions.value.firstOrNull { it.id == sessionId }
        }

        override suspend fun insertSession(session: ChatSessionEntity): Long {
            val id = if (session.id == 0L) nextSessionId++ else session.id
            val stored = session.copy(id = id)
            sessions.value = sessions.value.filterNot { it.id == id } + stored
            return id
        }

        override suspend fun updateSession(session: ChatSessionEntity) {
            sessions.value = sessions.value.map { if (it.id == session.id) session else it }
        }

        override suspend fun deleteSessionById(sessionId: Long) {
            sessions.value = sessions.value.filterNot { it.id == sessionId }
            turns.removeAll { it.sessionId == sessionId }
        }

        override suspend fun insertTurn(turn: ChatTurnEntity): Long {
            val id = if (turn.id == 0L) nextTurnId++ else turn.id
            val stored = turn.copy(id = id)
            turns.removeAll { it.id == id }
            turns.add(stored)
            return id
        }

        override suspend fun updateTurn(turn: ChatTurnEntity) {
            val idx = turns.indexOfFirst { it.id == turn.id }
            if (idx >= 0) {
                turns[idx] = turn
            }
        }

        override suspend fun deleteTurnById(turnId: Long) {
            turns.removeAll { it.id == turnId }
        }

        override suspend fun countTurnsForSession(sessionId: Long): Int {
            return turns.count { it.sessionId == sessionId }
        }
    }

    @Test
    fun `删除失败的第2轮空提问后回退轮数并保留第1轮摘要`() = runTest {
        val tempDir = Files.createTempDirectory("penask-history-test").toFile()
        try {
            val dao = FakeChatHistoryDao()
            val repo = HistoryRepository(tempDir, dao)

            val session = repo.createSession(title = "新对话")
            val turn1 = repo.appendTurn(session.id, 0, "求导 y = x^2", "Gemini 2.5 Flash")
            repo.updateTurnResult(turn1, "", "由幂函数求导得 **y' = 2x**。", "Gemini 2.5 Flash")

            val failedTurn2 = repo.appendTurn(session.id, 1, "再求二阶导", "Gemini 2.5 Flash")
            assertEquals(2, dao.getSessionById(session.id)?.turnCount)

            repo.deleteTurn(failedTurn2)

            val after = repo.getSessionWithTurns(session.id)!!
            assertEquals(1, after.session.turnCount)
            assertEquals(1, after.sortedTurns.size)
            assertEquals("求导 y = x^2", after.session.title)
            assertEquals("由幂函数求导得 y' = 2x 。", after.session.previewSnippet)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `删除首轮失败提问后将轮数清零并恢复默认标题`() = runTest {
        val tempDir = Files.createTempDirectory("penask-history-test-empty").toFile()
        try {
            val dao = FakeChatHistoryDao()
            val repo = HistoryRepository(tempDir, dao)

            val session = repo.createSession(title = "新对话")
            val failedTurn1 = repo.appendTurn(session.id, 0, "解释拉普拉斯变换", "DeepSeek")
            assertEquals(1, dao.getSessionById(session.id)?.turnCount)
            assertEquals("解释拉普拉斯变换", dao.getSessionById(session.id)?.title)

            repo.deleteTurn(failedTurn1)

            val afterDelete = repo.getSessionWithTurns(session.id)!!
            assertEquals(0, afterDelete.session.turnCount)
            assertEquals(0, afterDelete.sortedTurns.size)
            assertEquals("新对话", afterDelete.session.title)
            assertEquals("", afterDelete.session.previewSnippet)

            // 重试后重新入库轮数准确回到 1
            val retryTurn = repo.appendTurn(session.id, 0, "解释拉普拉斯变换", "DeepSeek")
            repo.updateTurnResult(retryTurn, "", "拉普拉斯变换将时域函数映射到复频域。", "DeepSeek")
            val afterRetry = repo.getSessionWithTurns(session.id)!!
            assertEquals(1, afterRetry.session.turnCount)
            assertEquals(1, afterRetry.sortedTurns.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
