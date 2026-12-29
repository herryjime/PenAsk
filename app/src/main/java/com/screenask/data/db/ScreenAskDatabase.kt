package com.screenask.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * ScreenAsk 本地 Room 数据库（Room 2.7.2）：
 * v1 -> v2 无损迁移，新增悬浮卡片多轮历史表，完整保留用户已配置的供应商与加密 API Key。
 */
@Database(
    entities = [
        ProviderEntity::class,
        ModelEntity::class,
        ChatSessionEntity::class,
        ChatTurnEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class ScreenAskDatabase : RoomDatabase() {

    abstract fun providerDao(): ProviderDao
    abstract fun chatHistoryDao(): ChatHistoryDao

    companion object {
        internal const val CREATE_CHAT_SESSIONS_SQL = """
            CREATE TABLE IF NOT EXISTS `chat_sessions` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `title` TEXT NOT NULL,
                `imagePath` TEXT NOT NULL,
                `imageWidth` INTEGER NOT NULL,
                `imageHeight` INTEGER NOT NULL,
                `lastModelName` TEXT NOT NULL,
                `previewSnippet` TEXT NOT NULL,
                `turnCount` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL
            )
        """

        internal const val CREATE_CHAT_TURNS_SQL = """
            CREATE TABLE IF NOT EXISTS `chat_turns` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `sessionId` INTEGER NOT NULL,
                `turnIndex` INTEGER NOT NULL,
                `userPrompt` TEXT NOT NULL,
                `reasoningText` TEXT NOT NULL,
                `answerText` TEXT NOT NULL,
                `modelDisplayName` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                FOREIGN KEY(`sessionId`) REFERENCES `chat_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """

        internal const val CREATE_CHAT_TURNS_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS `index_chat_turns_sessionId` ON `chat_turns` (`sessionId`)"

        /**
         * v1 -> v2 无损迁移：仅追加历史会话与多轮消息表，不触动现有 providers / models 表
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_CHAT_SESSIONS_SQL)
                db.execSQL(CREATE_CHAT_TURNS_SQL)
                db.execSQL(CREATE_CHAT_TURNS_INDEX_SQL)
            }
        }

        fun build(context: Context): ScreenAskDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                ScreenAskDatabase::class.java,
                "screenask.db"
            )
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
