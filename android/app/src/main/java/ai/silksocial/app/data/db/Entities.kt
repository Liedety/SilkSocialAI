package ai.silksocial.app.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Persistence level of an AI persona in the infinite world. */
object Persistence {
    /** Generated for a feed page; garbage-collected after the retention window. */
    const val EPHEMERAL = 0
    /** Interacted with the user's content (like, reply, follow); kept while referenced. */
    const val REFERENCED = 1
    /** The user interacted with this persona; kept permanently. */
    const val SAVED = 2
}

object AuthorKind {
    const val BOT = 0
    const val USER = 1
}

object AvatarKind {
    const val GENERATED = "generated"
    const val INITIALS = "initials"
    const val FACE = "face"
    const val TOPIC = "topic"
}

@Entity(tableName = "profiles")
data class UserProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val handle: String,
    val name: String,
    val bio: String = "",
    val avatarPath: String? = null,
    val bannerPath: String? = null,
    val followers: Int = 0,
    val following: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "bots",
    indices = [Index(value = ["handle"], unique = true), Index("persistence"), Index("createdAt"), Index("ownerProfileId")],
)
data class BotEntity(
    @PrimaryKey val id: String,
    val handle: String,
    val name: String,
    val bio: String = "",
    val archetype: String = "",
    /** Comma separated lowercase interest tags. */
    val interests: String = "",
    val tone: String = "",
    val style: String = "",
    val location: String = "",
    /** 0..1, how often the persona posts organically. */
    val activity: Float = 0.5f,
    val followers: Int = 0,
    val following: Int = 0,
    val verified: Boolean = false,
    val avatarKind: String = AvatarKind.GENERATED,
    /** Search hint for avatar: gender for faces, keyword for topics. */
    val avatarHint: String = "",
    val avatarSeed: Long = 0,
    val avatarUrl: String? = null,
    val avatarLocal: String? = null,
    val bannerSeed: Long = 0,
    val persistence: Int = Persistence.EPHEMERAL,
    /** Short memory of the relationship with the user, injected into prompts. */
    val relationNote: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastActiveAt: Long = System.currentTimeMillis(),
    /** Owning user profile id so each account has its own isolated personas and interests. */
    val ownerProfileId: Long = 0,
    /** Muted personas stay in the DB (e.g. for history) without showing in feeds or joining new threads. */
    val muted: Boolean = false,
    /** Free-form instructions written by the user when creating or editing a custom persona. */
    val customPrompt: String = "",
)

@Entity(
    tableName = "posts",
    indices = [
        Index("authorId"), Index("replyToId"), Index("rootId"), Index("feedSlot"),
        Index("createdAt"), Index("profileId"), Index("feedProfileId"), Index("quotedPostId"),
    ],
)
data class PostEntity(
    @PrimaryKey val id: String,
    val authorKind: Int,
    /** Bot id or user profile id as string. */
    val authorId: String,
    /** Owning user profile for user posts (0 for bot posts). */
    val profileId: Long = 0,
    val text: String,
    val imagePath: String? = null,
    val imageDescription: String? = null,
    val replyToId: String? = null,
    val rootId: String? = null,
    /** Comma separated lowercase hashtags without '#'. */
    val hashtags: String = "",
    val topic: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val likes: Int = 0,
    val reposts: Int = 0,
    val replies: Int = 0,
    val views: Int = 0,
    val generatedReplies: Int = 0,
    val virality: Float = 5f,
    val controversy: Float = 3f,
    /** Order in the "For you" feed; null when the post is not in the feed. */
    val feedSlot: Long? = null,
    val seenAt: Long? = null,
    /** Owning user profile id for feed & recommendation isolation. */
    val feedProfileId: Long = 0,
    /** Post id quoted inside this post (quote repost). */
    val quotedPostId: String? = null,
    /** Hidden by "Not interested" so it never reappears in feeds. */
    val hidden: Boolean = false,
)

@Entity(tableName = "polls")
data class PollEntity(
    @PrimaryKey val postId: String,
    /** Options separated by '\n'. */
    val options: String,
    /** Vote counts separated by ','. */
    val votes: String,
    val endsAt: Long,
    /** Index chosen by the active profile, -1 if not voted. */
    val userVote: Int = -1,
    /** Target vote share separated by ',' (0..1) used by the promotion engine. */
    val split: String = "",
) {
    fun optionList(): List<String> = options.split('\n').filter { it.isNotBlank() }
    fun voteList(): List<Int> = votes.split(',').map { it.trim().toIntOrNull() ?: 0 }
}

object ActionKind {
    const val LIKE = 0
    const val REPOST = 1
    const val BOOKMARK = 2
}

@Entity(tableName = "actions", primaryKeys = ["profileId", "postId", "kind"], indices = [Index("postId")])
data class UserActionEntity(
    val profileId: Long,
    val postId: String,
    val kind: Int,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "follows", primaryKeys = ["profileId", "botId"], indices = [Index("botId")])
data class FollowEntity(
    val profileId: Long,
    val botId: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/** A named bot that follows a user profile. */
@Entity(tableName = "bot_followers", primaryKeys = ["profileId", "botId"], indices = [Index("botId")])
data class BotFollowerEntity(
    val profileId: Long,
    val botId: String,
    val createdAt: Long = System.currentTimeMillis(),
)

object NotifKind {
    const val LIKE = "like"
    const val REPLY = "reply"
    const val MENTION = "mention"
    const val FOLLOW = "follow"
    const val REPOST = "repost"
    const val QUOTE = "quote"
    const val POLL = "poll"
    const val DM = "dm"
}

@Entity(
    tableName = "notifications",
    indices = [Index(value = ["profileId", "groupKey"], unique = true), Index("updatedAt")],
)
data class NotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val kind: String,
    val groupKey: String,
    val postId: String? = null,
    /** Reply post id for reply and mention notifications. */
    val refPostId: String? = null,
    /** Most recent named actors, comma separated bot ids. */
    val actorIds: String = "",
    val count: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val read: Boolean = false,
)

@Entity(tableName = "interests", primaryKeys = ["profileId", "tag"])
data class InterestEntity(
    val profileId: Long,
    val tag: String,
    val weight: Float,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "promotions", indices = [Index("done")])
data class PromotionEntity(
    @PrimaryKey val postId: String,
    val profileId: Long,
    val startedAt: Long,
    val durationMs: Long,
    val curve: Int,
    val targetViews: Int,
    val targetLikes: Int,
    val targetReposts: Int,
    val targetReplies: Int,
    val targetFollowers: Int,
    val targetVotes: Int = 0,
    val givenViews: Int = 0,
    val givenLikes: Int = 0,
    val givenReposts: Int = 0,
    val givenReplies: Int = 0,
    val givenFollowers: Int = 0,
    val givenVotes: Int = 0,
    /** Number of replies that will be written by the AI. */
    val aiReplies: Int = 0,
    val aiRepliesRequested: Int = 0,
    val relevanceTags: String = "",
    val viral: Boolean = false,
    val done: Boolean = false,
)

object TaskKind {
    const val FEED_PAGE = "feed_page"
    const val FOLLOWING_POSTS = "following_posts"
    const val CORE_BOTS = "core_bots"
    const val ORGANIC_POSTS = "organic_posts"
    const val THREAD_REPLIES = "thread_replies"
    const val USER_POST_REPLIES = "user_post_replies"
    const val REPLY_BACK = "reply_back"
    const val RATE_POST = "rate_post"
    const val DESCRIBE_IMAGE = "describe_image"
    const val RESOLVE_AVATAR = "resolve_avatar"
    const val DM_REPLY = "dm_reply"
    const val DM_INCOMING = "dm_incoming"
    const val DM_PROACTIVE = "dm_proactive"
    const val DM_OPENER = "dm_opener"
    const val QUOTE_USER_POST = "quote_user_post"
    const val GROUP_CHAT_BANTER = "group_chat_banter"
    const val BOT_BIO = "bot_bio"
}

/** A bot whose post the human replied to, with the human's reply text (grounds a DM opener). */
data class UserReplyTarget(val botId: String, val text: String)

object ChatStatus {
    const val ACTIVE = 0
    const val REQUEST = 1
}

@Entity(
    tableName = "chats",
    indices = [
        Index(value = ["profileId", "botId"], unique = true),
        Index("profileId"),
        Index("lastMessageAt"),
    ],
)
data class ChatEntity(
    @PrimaryKey val id: String,
    val profileId: Long,
    val botId: String,
    val status: Int = ChatStatus.ACTIVE,
    val lastMessageText: String = "",
    val lastMessageAt: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    /** True when this room is a multi-bot group chat (`memberIds` holds comma-separated bot IDs). */
    val isGroup: Boolean = false,
    val title: String = "",
    val memberIds: String = "",
)

@Entity(
    tableName = "chat_messages",
    indices = [Index("chatId"), Index("createdAt")],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    val fromUser: Boolean,
    val text: String = "",
    val imagePath: String? = null,
    val imageDescription: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Set in group chats to identify which persona sent this message. */
    val senderBotId: String? = null,
    /** Referenced message id when replying to a specific bubble. */
    val replyToMsgId: String? = null,
    /** Forwarded feed post id attached inside this message. */
    val sharedPostId: String? = null,
    /** Monochrome reaction key ("heart", "like", "plus1", "bang", "quest", "hah") or null. */
    val reaction: String? = null,
)

@Entity(
    tableName = "tasks",
    indices = [Index(value = ["dedupeKey"], unique = true), Index("scheduledAt")],
)
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    /** JSON payload. */
    val payload: String = "{}",
    /** Higher runs first. */
    val priority: Int = 0,
    val dedupeKey: String,
    val scheduledAt: Long = System.currentTimeMillis(),
    val attempts: Int = 0,
    val running: Boolean = false,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)
