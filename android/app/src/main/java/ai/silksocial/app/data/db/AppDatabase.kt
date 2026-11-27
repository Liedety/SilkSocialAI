package ai.silksocial.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserProfileEntity::class, BotEntity::class, PostEntity::class, PollEntity::class,
        UserActionEntity::class, FollowEntity::class, BotFollowerEntity::class,
        NotificationEntity::class, InterestEntity::class, PromotionEntity::class, TaskEntity::class,
        ChatEntity::class, ChatMessageEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun bots(): BotDao
    abstract fun posts(): PostDao
    abstract fun polls(): PollDao
    abstract fun actions(): ActionDao
    abstract fun follows(): FollowDao
    abstract fun botFollowers(): BotFollowerDao
    abstract fun notifications(): NotificationDao
    abstract fun interests(): InterestDao
    abstract fun promotions(): PromotionDao
    abstract fun tasks(): TaskDao
    abstract fun chats(): ChatDao
    abstract fun chatMessages(): ChatMessageDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bots ADD COLUMN ownerProfileId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bots_ownerProfileId ON bots(ownerProfileId)")
                db.execSQL(
                    "UPDATE bots SET ownerProfileId = COALESCE((SELECT id FROM profiles ORDER BY createdAt ASC LIMIT 1), 0)"
                )
                db.execSQL("ALTER TABLE posts ADD COLUMN feedProfileId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_posts_feedProfileId ON posts(feedProfileId)")
                db.execSQL(
                    "UPDATE posts SET feedProfileId = CASE WHEN profileId > 0 THEN profileId " +
                        "ELSE COALESCE((SELECT id FROM profiles ORDER BY createdAt ASC LIMIT 1), 0) END"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `chats` (
                        `id` TEXT NOT NULL,
                        `profileId` INTEGER NOT NULL,
                        `botId` TEXT NOT NULL,
                        `status` INTEGER NOT NULL,
                        `lastMessageText` TEXT NOT NULL,
                        `lastMessageAt` INTEGER NOT NULL,
                        `unreadCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )"""
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chats_profileId_botId` ON `chats` (`profileId`, `botId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chats_profileId` ON `chats` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chats_lastMessageAt` ON `chats` (`lastMessageAt`)")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `chat_messages` (
                        `id` TEXT NOT NULL,
                        `chatId` TEXT NOT NULL,
                        `fromUser` INTEGER NOT NULL,
                        `text` TEXT NOT NULL,
                        `imagePath` TEXT,
                        `imageDescription` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_chatId` ON `chat_messages` (`chatId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_createdAt` ON `chat_messages` (`createdAt`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bots ADD COLUMN muted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bots ADD COLUMN customPrompt TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE posts ADD COLUMN quotedPostId TEXT")
                db.execSQL("ALTER TABLE posts ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_posts_quotedPostId ON posts(quotedPostId)")
                db.execSQL("ALTER TABLE chats ADD COLUMN isGroup INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chats ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE chats ADD COLUMN memberIds TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN senderBotId TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN replyToMsgId TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN sharedPostId TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN reaction TEXT")
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "silksocial.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .fallbackToDestructiveMigration()
                .build()
    }
}
