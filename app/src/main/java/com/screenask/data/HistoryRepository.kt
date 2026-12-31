package com.screenask.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.screenask.data.db.ChatHistoryDao
import com.screenask.data.db.ChatSessionEntity
import com.screenask.data.db.ChatSessionWithTurns
import com.screenask.data.db.ChatTurnEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * 悬浮卡片历史记录仓库：
 * 负责 Room 多轮会话、题图磁盘持久化与 6MB LruCache 采样缩略图；
 * 构造阶段零磁盘 I/O，并支持响应 onTrimMemory 释放缩略图缓存。
 */
class HistoryRepository internal constructor(
    private val imageDir: File,
    private val historyDao: ChatHistoryDao
) {
    constructor(context: Context, historyDao: ChatHistoryDao) : this(
        imageDir = File(context.applicationContext.filesDir, "history_images"),
        historyDao = historyDao
    )

    private val thumbnailCacheLazy = lazy {
        object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }
    private val thumbnailCache: LruCache<String, Bitmap> get() = thumbnailCacheLazy.value

    val allSessionsFlow: Flow<List<ChatSessionEntity>> =
        historyDao.observeAllSessions().distinctUntilChanged()

    /** 系统内存紧张或退后台时清空缩略图缓存，不触发未初始化的缓存对象创建 */
    fun trimMemory() {
        if (thumbnailCacheLazy.isInitialized()) {
            thumbnailCacheLazy.value.evictAll()
        }
    }

    suspend fun saveBitmapToDisk(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        if (!imageDir.exists()) imageDir.mkdirs()
        val file = File(imageDir, "cap_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        file.absolutePath
    }

    suspend fun createSession(
        title: String,
        imageBitmap: Bitmap? = null,
        lastModelName: String = ""
    ): ChatSessionEntity {
        val now = System.currentTimeMillis()
        val savedPath = imageBitmap?.takeIf { !it.isRecycled }?.let { saveBitmapToDisk(it) }.orEmpty()
        val entity = ChatSessionEntity(
            title = title.trim().ifBlank { "新对话" },
            imagePath = savedPath,
            imageWidth = imageBitmap?.width ?: 0,
            imageHeight = imageBitmap?.height ?: 0,
            lastModelName = lastModelName,
            createdAt = now,
            updatedAt = now
        )
        return entity.copy(id = historyDao.insertSession(entity))
    }

    suspend fun updateSessionImage(sessionId: Long, newBitmap: Bitmap): ChatSessionEntity? {
        val existing = historyDao.getSessionById(sessionId) ?: return null
        val newPath = saveBitmapToDisk(newBitmap)
        if (existing.imagePath.isNotBlank() && existing.imagePath != newPath) {
            deleteImageFileSilently(existing.imagePath)
        }
        return existing.copy(
            imagePath = newPath,
            imageWidth = newBitmap.width,
            imageHeight = newBitmap.height,
            updatedAt = System.currentTimeMillis()
        ).also { historyDao.updateSession(it) }
    }

    suspend fun appendTurn(
        sessionId: Long,
        turnIndex: Int,
        userPrompt: String,
        modelDisplayName: String
    ): ChatTurnEntity {
        val now = System.currentTimeMillis()
        val turn = ChatTurnEntity(
            sessionId = sessionId,
            turnIndex = turnIndex,
            userPrompt = userPrompt,
            modelDisplayName = modelDisplayName,
            createdAt = now
        )
        val turnId = historyDao.insertTurn(turn)
        val actualCount = historyDao.countTurnsForSession(sessionId)
        historyDao.getSessionById(sessionId)?.let { s ->
            val newTitle = if (s.turnCount == 0 || s.title == "新对话" || s.title == "题目截屏") {
                userPrompt.trim().take(36).ifBlank { "题目提问" }
            } else {
                s.title
            }
            historyDao.updateSession(
                s.copy(
                    title = newTitle,
                    lastModelName = modelDisplayName,
                    turnCount = actualCount,
                    updatedAt = now
                )
            )
        }
        return turn.copy(id = turnId)
    }

    suspend fun updateTurnResult(
        turn: ChatTurnEntity,
        reasoningText: String,
        answerText: String,
        modelDisplayName: String
    ): ChatTurnEntity {
        val updated = turn.copy(
            reasoningText = reasoningText,
            answerText = answerText,
            modelDisplayName = modelDisplayName
        )
        historyDao.updateTurn(updated)
        historyDao.getSessionById(turn.sessionId)?.let { s ->
            val snippet = buildCleanSnippet(answerText.ifBlank { reasoningText })
            historyDao.updateSession(
                s.copy(
                    lastModelName = modelDisplayName,
                    previewSnippet = snippet.ifBlank { s.previewSnippet },
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        return updated
    }

    /** 删除失败或空白轮次，并同步回退该会话真实轮数、摘要与默认标题 */
    suspend fun deleteTurn(turn: ChatTurnEntity) {
        historyDao.deleteTurnById(turn.id)
        val remaining = historyDao.getSessionWithTurns(turn.sessionId) ?: return
        val sorted = remaining.sortedTurns
        val s = remaining.session
        val lastEffective = sorted.lastOrNull { it.answerText.isNotBlank() || it.reasoningText.isNotBlank() }
        val refreshedTitle = if (sorted.isEmpty()) {
            if (s.imagePath.isNotBlank()) "题目截屏" else "新对话"
        } else {
            s.title
        }
        historyDao.updateSession(
            s.copy(
                title = refreshedTitle,
                turnCount = sorted.size,
                previewSnippet = lastEffective?.let { buildCleanSnippet(it.answerText.ifBlank { it.reasoningText }) }.orEmpty(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun getSessionWithTurns(sessionId: Long): ChatSessionWithTurns? =
        historyDao.getSessionWithTurns(sessionId)

    suspend fun deleteSession(session: ChatSessionEntity) {
        historyDao.deleteSessionById(session.id)
        if (session.imagePath.isNotBlank()) deleteImageFileSilently(session.imagePath)
    }

    suspend fun loadThumbnail(imagePath: String, maxDimPx: Int = 360): Bitmap? {
        if (imagePath.isBlank()) return null
        thumbnailCache.get(imagePath)?.takeIf { !it.isRecycled }?.let { return it }
        return withContext(Dispatchers.IO) {
            if (!File(imagePath).exists()) return@withContext null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(imagePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxDimPx || bounds.outHeight / (sample * 2) >= maxDimPx) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    imagePath,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                )?.also { thumbnailCache.put(imagePath, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun loadFullImage(imagePath: String): Bitmap? = withContext(Dispatchers.IO) {
        if (imagePath.isBlank() || !File(imagePath).exists()) null
        else try { BitmapFactory.decodeFile(imagePath) } catch (_: Exception) { null }
    }

    private suspend fun deleteImageFileSilently(path: String) = withContext(Dispatchers.IO) {
        if (thumbnailCacheLazy.isInitialized()) {
            thumbnailCacheLazy.value.remove(path)
        }
        runCatching { File(path).takeIf { it.exists() }?.delete() }
    }

    private fun buildCleanSnippet(raw: String): String =
        raw.replace(Regex("[#*`$\\\\]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
}
