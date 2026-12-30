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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * 悬浮卡片历史记录仓库：
 * - 负责多轮会话与题图的本地持久化（Room + 私有目录 JPEG）；
 * - 历史卡片墙使用按尺寸采样 + 6MB 上限 LruCache 解码缩略图，滚动几十条记录也绝不 OOM。
 */
class HistoryRepository internal constructor(
    private val imageDir: File,
    private val historyDao: ChatHistoryDao
) {

    constructor(context: Context, historyDao: ChatHistoryDao) : this(
        imageDir = File(context.applicationContext.filesDir, "history_images"),
        historyDao = historyDao
    )

    init {
        if (!imageDir.exists()) imageDir.mkdirs()
    }

    // 历史卡片墙专用轻量缩略图缓存（上限 6MB，延迟初始化便于纯 JVM 单元测试）
    private val thumbnailCache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    val allSessionsFlow: Flow<List<ChatSessionEntity>> = historyDao.observeAllSessions()

    /**
     * 将裁剪出的题图安全持久化到本地私有目录，返回文件路径
     */
    suspend fun saveBitmapToDisk(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        if (!imageDir.exists()) imageDir.mkdirs()
        val file = File(imageDir, "cap_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        file.absolutePath
    }

    /**
     * 创建一条新的悬浮卡片会话记录（可带截屏题图，也可为空白文字卡片）
     */
    suspend fun createSession(
        title: String,
        imageBitmap: Bitmap? = null,
        lastModelName: String = ""
    ): ChatSessionEntity {
        val now = System.currentTimeMillis()
        val savedPath = if (imageBitmap != null && !imageBitmap.isRecycled) {
            saveBitmapToDisk(imageBitmap)
        } else {
            ""
        }
        val entity = ChatSessionEntity(
            title = title.trim().ifBlank { "新对话" },
            imagePath = savedPath,
            imageWidth = imageBitmap?.width ?: 0,
            imageHeight = imageBitmap?.height ?: 0,
            lastModelName = lastModelName,
            previewSnippet = "",
            turnCount = 0,
            createdAt = now,
            updatedAt = now
        )
        val id = historyDao.insertSession(entity)
        return entity.copy(id = id)
    }

    /**
     * 为当前空白或已有卡片挂载/替换新的截屏题图（自动清理被替换的旧磁盘图）
     */
    suspend fun updateSessionImage(sessionId: Long, newBitmap: Bitmap): ChatSessionEntity? {
        val existing = historyDao.getSessionById(sessionId) ?: return null
        val newPath = saveBitmapToDisk(newBitmap)
        if (existing.imagePath.isNotBlank() && existing.imagePath != newPath) {
            deleteImageFileSilently(existing.imagePath)
        }
        val updated = existing.copy(
            imagePath = newPath,
            imageWidth = newBitmap.width,
            imageHeight = newBitmap.height,
            updatedAt = System.currentTimeMillis()
        )
        historyDao.updateSession(updated)
        return updated
    }

    /**
     * 追加一轮新追问并同步刷新会话标题与轮数
     */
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
            reasoningText = "",
            answerText = "",
            modelDisplayName = modelDisplayName,
            createdAt = now
        )
        val turnId = historyDao.insertTurn(turn)

        val actualTurnCount = historyDao.countTurnsForSession(sessionId)
        historyDao.getSessionById(sessionId)?.let { session ->
            val newTitle = if (session.turnCount == 0 || session.title == "新对话" || session.title == "题目截屏") {
                userPrompt.trim().take(36).ifBlank { "题目提问" }
            } else {
                session.title
            }
            historyDao.updateSession(
                session.copy(
                    title = newTitle,
                    lastModelName = modelDisplayName,
                    turnCount = actualTurnCount,
                    updatedAt = now
                )
            )
        }
        return turn.copy(id = turnId)
    }

    /**
     * 保存某轮回答完成/中断时的思考过程与正文结果
     */
    suspend fun updateTurnResult(
        turn: ChatTurnEntity,
        reasoningText: String,
        answerText: String,
        modelDisplayName: String
    ): ChatTurnEntity {
        val updatedTurn = turn.copy(
            reasoningText = reasoningText,
            answerText = answerText,
            modelDisplayName = modelDisplayName
        )
        historyDao.updateTurn(updatedTurn)

        historyDao.getSessionById(turn.sessionId)?.let { session ->
            val snippet = buildCleanSnippet(answerText.ifBlank { reasoningText })
            historyDao.updateSession(
                session.copy(
                    lastModelName = modelDisplayName,
                    previewSnippet = snippet.ifBlank { session.previewSnippet },
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        return updatedTurn
    }

    /**
     * 删除单条失败或未产出任何内容的空轮次，并同步修正该会话的真实轮数、摘要与默认标题
     */
    suspend fun deleteTurn(turn: ChatTurnEntity) {
        historyDao.deleteTurnById(turn.id)
        val remaining = historyDao.getSessionWithTurns(turn.sessionId) ?: return
        val sorted = remaining.sortedTurns
        val session = remaining.session
        val lastEffectiveTurn = sorted.lastOrNull {
            it.answerText.isNotBlank() || it.reasoningText.isNotBlank()
        }
        val refreshedSnippet = lastEffectiveTurn?.let {
            buildCleanSnippet(it.answerText.ifBlank { it.reasoningText })
        }.orEmpty()
        val refreshedTitle = if (sorted.isEmpty()) {
            if (session.imagePath.isNotBlank()) "题目截屏" else "新对话"
        } else {
            session.title
        }
        historyDao.updateSession(
            session.copy(
                title = refreshedTitle,
                turnCount = sorted.size,
                previewSnippet = refreshedSnippet,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun getSessionWithTurns(sessionId: Long): ChatSessionWithTurns? {
        return historyDao.getSessionWithTurns(sessionId)
    }

    /**
     * 删除一条历史记录（连同其所有多轮问答与本地题图文件）
     */
    suspend fun deleteSession(session: ChatSessionEntity) {
        historyDao.deleteSessionById(session.id)
        if (session.imagePath.isNotBlank()) {
            deleteImageFileSilently(session.imagePath)
        }
    }

    /**
     * 读取用于历史卡片墙的低内存采样缩略图
     */
    suspend fun loadThumbnail(imagePath: String, maxDimPx: Int = 360): Bitmap? {
        if (imagePath.isBlank()) return null
        thumbnailCache.get(imagePath)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        return withContext(Dispatchers.IO) {
            val file = File(imagePath)
            if (!file.exists()) return@withContext null
            try {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(imagePath, boundsOpts)
                val srcW = boundsOpts.outWidth
                val srcH = boundsOpts.outHeight
                if (srcW <= 0 || srcH <= 0) return@withContext null

                var sample = 1
                while (srcW / (sample * 2) >= maxDimPx || srcH / (sample * 2) >= maxDimPx) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(imagePath, decodeOpts)?.also { bmp ->
                    thumbnailCache.put(imagePath, bmp)
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * 读取用于悬浮卡片内查看原题与上传追问的高清原图
     */
    suspend fun loadFullImage(imagePath: String): Bitmap? = withContext(Dispatchers.IO) {
        if (imagePath.isBlank()) return@withContext null
        val file = File(imagePath)
        if (!file.exists()) return@withContext null
        try {
            BitmapFactory.decodeFile(imagePath)
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun deleteImageFileSilently(path: String) = withContext(Dispatchers.IO) {
        thumbnailCache.remove(path)
        try {
            val file = File(path)
            if (file.exists()) file.delete()
        } catch (_: Exception) {
            // 忽略文件清理异常
        }
    }

    private fun buildCleanSnippet(raw: String): String {
        return raw
            .replace(Regex("[#*`$\\\\]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
    }
}
