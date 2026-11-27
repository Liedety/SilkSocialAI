package ai.silksocial.app.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

const val BOT_COLS = "b.id AS b_id, b.handle AS b_handle, b.name AS b_name, b.bio AS b_bio, " +
    "b.archetype AS b_archetype, b.interests AS b_interests, b.tone AS b_tone, b.style AS b_style, " +
    "b.location AS b_location, b.activity AS b_activity, b.followers AS b_followers, " +
    "b.following AS b_following, b.verified AS b_verified, b.avatarKind AS b_avatarKind, " +
    "b.avatarHint AS b_avatarHint, b.avatarSeed AS b_avatarSeed, b.avatarUrl AS b_avatarUrl, " +
    "b.avatarLocal AS b_avatarLocal, b.bannerSeed AS b_bannerSeed, b.persistence AS b_persistence, " +
    "b.relationNote AS b_relationNote, b.createdAt AS b_createdAt, b.lastActiveAt AS b_lastActiveAt, " +
    "b.ownerProfileId AS b_ownerProfileId, b.muted AS b_muted, b.customPrompt AS b_customPrompt"

const val USER_COLS = "u.id AS u_id, u.handle AS u_handle, u.name AS u_name, u.bio AS u_bio, " +
    "u.avatarPath AS u_avatarPath, u.bannerPath AS u_bannerPath, u.followers AS u_followers, " +
    "u.following AS u_following, u.createdAt AS u_createdAt"

const val POLL_COLS = "pl.postId AS pl_postId, pl.options AS pl_options, pl.votes AS pl_votes, " +
    "pl.endsAt AS pl_endsAt, pl.userVote AS pl_userVote, pl.split AS pl_split"

const val POST_ROW_SELECT = "SELECT p.*, " + BOT_COLS + ", " + USER_COLS + ", " + POLL_COLS + ", " +
    "EXISTS(SELECT 1 FROM actions a WHERE a.postId = p.id AND a.profileId = :pid AND a.kind = 0) AS liked, " +
    "EXISTS(SELECT 1 FROM actions a WHERE a.postId = p.id AND a.profileId = :pid AND a.kind = 1) AS reposted, " +
    "EXISTS(SELECT 1 FROM actions a WHERE a.postId = p.id AND a.profileId = :pid AND a.kind = 2) AS bookmarked " +
    "FROM posts p " +
    "LEFT JOIN bots b ON p.authorKind = 0 AND b.id = p.authorId " +
    "LEFT JOIN profiles u ON p.authorKind = 1 AND u.id = p.profileId " +
    "LEFT JOIN polls pl ON pl.postId = p.id "

/** A post joined with its author, poll and the active profile's actions. */
data class PostRow(
    @Embedded val post: PostEntity,
    @Embedded(prefix = "b_") val bot: BotEntity?,
    @Embedded(prefix = "u_") val user: UserProfileEntity?,
    @Embedded(prefix = "pl_") val poll: PollEntity?,
    val liked: Boolean,
    val reposted: Boolean,
    val bookmarked: Boolean = false,
)

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY createdAt")
    fun observeAll(): Flow<List<UserProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY createdAt")
    suspend fun all(): List<UserProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    fun observe(id: Long): Flow<UserProfileEntity?>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun get(id: Long): UserProfileEntity?

    @Query("SELECT * FROM profiles WHERE handle = :handle COLLATE NOCASE LIMIT 1")
    suspend fun byHandle(handle: String): UserProfileEntity?

    @Insert
    suspend fun insert(profile: UserProfileEntity): Long

    @Update
    suspend fun update(profile: UserProfileEntity)

    @Query("UPDATE profiles SET followers = followers + :delta WHERE id = :id")
    suspend fun addFollowers(id: Long, delta: Int)

    @Query("UPDATE profiles SET following = MAX(0, following + :delta) WHERE id = :id")
    suspend fun addFollowing(id: Long, delta: Int)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface BotDao {
    @Query("SELECT * FROM bots WHERE id = :id")
    suspend fun get(id: String): BotEntity?

    @Query("SELECT * FROM bots WHERE id = :id")
    fun observe(id: String): Flow<BotEntity?>

    @Query("SELECT * FROM bots WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<BotEntity>

    @Query("SELECT * FROM bots WHERE handle = :handle COLLATE NOCASE LIMIT 1")
    suspend fun byHandle(handle: String): BotEntity?

    @Query("SELECT handle FROM bots WHERE handle IN (:handles)")
    suspend fun existingHandles(handles: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(bots: List<BotEntity>): List<Long>

    @Update
    suspend fun update(bot: BotEntity)

    @Query("UPDATE bots SET persistence = MAX(persistence, :level), lastActiveAt = :now WHERE id = :id")
    suspend fun promote(id: String, level: Int, now: Long = System.currentTimeMillis())

    @Query("UPDATE bots SET persistence = :level WHERE id = :id")
    suspend fun setPersistence(id: String, level: Int)

    @Query("UPDATE bots SET avatarUrl = :url WHERE id = :id")
    suspend fun setAvatarUrl(id: String, url: String?)

    @Query("UPDATE bots SET avatarLocal = :path WHERE id = :id")
    suspend fun setAvatarLocal(id: String, path: String?)

    @Query("UPDATE bots SET relationNote = :note WHERE id = :id")
    suspend fun setRelationNote(id: String, note: String)

    @Query("UPDATE bots SET bio = :bio WHERE id = :id")
    suspend fun setBio(id: String, bio: String)

    @Query("UPDATE bots SET followers = MAX(0, followers + :delta) WHERE id = :id")
    suspend fun addFollowers(id: String, delta: Int)

    @Query("UPDATE bots SET lastActiveAt = :now WHERE id IN (:ids)")
    suspend fun touch(ids: List<String>, now: Long)

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND persistence = 2 ORDER BY lastActiveAt DESC")
    fun observeSaved(pid: Long): Flow<List<BotEntity>>

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND persistence = 2")
    suspend fun saved(pid: Long): List<BotEntity>

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND persistence >= :minLevel AND muted = 0 ORDER BY RANDOM() LIMIT :limit")
    suspend fun random(pid: Long, limit: Int, minLevel: Int = 0): List<BotEntity>

    @Query("UPDATE bots SET muted = :muted WHERE id = :id")
    suspend fun setMuted(id: String, muted: Boolean)

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND (name LIKE '%' || :q || '%' OR handle LIKE '%' || :q || '%' OR bio LIKE '%' || :q || '%' OR interests LIKE '%' || :q || '%') ORDER BY persistence DESC, followers DESC LIMIT :limit")
    suspend fun search(pid: Long, q: String, limit: Int = 30): List<BotEntity>

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND muted = 0 ORDER BY persistence DESC, lastActiveAt DESC LIMIT :limit")
    suspend fun explorePeople(pid: Long, limit: Int = 20): List<BotEntity>

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recent(pid: Long, limit: Int): List<BotEntity>

    @Query("SELECT name FROM bots WHERE ownerProfileId = :pid ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentNames(pid: Long, limit: Int): List<String>

    /** Topic avatars created before profile-picture search (their hint has no "pfp" marker). */
    @Query("SELECT * FROM bots WHERE avatarKind = 'topic' AND avatarHint NOT LIKE '%pfp%' LIMIT :limit")
    suspend fun legacyTopicAvatars(limit: Int): List<BotEntity>

    /** Bots that replied directly under [postId] (so the same persona does not reply again as a "new" voice). */
    @Query("SELECT DISTINCT authorId FROM posts WHERE replyToId = :postId AND authorKind = 0")
    suspend fun repliedUnder(postId: String): List<String>

    @Query("SELECT COUNT(*) FROM bots WHERE ownerProfileId = :pid AND persistence = :level")
    suspend fun countByLevel(pid: Long, level: Int): Int

    @Query("SELECT COUNT(*) FROM bots WHERE ownerProfileId = :pid")
    suspend fun countForProfile(pid: Long): Int

    @Query("SELECT COUNT(*) FROM bots")
    fun observeCount(): Flow<Int>

    @Query(
        "SELECT id FROM bots WHERE persistence = 0 AND createdAt < :before " +
            "AND id NOT IN (SELECT botId FROM follows) " +
            "AND id NOT IN (SELECT botId FROM chats) LIMIT :limit"
    )
    suspend fun gcEphemeral(before: Long, limit: Int = 300): List<String>

    @Query(
        "SELECT id FROM bots WHERE persistence = 1 AND lastActiveAt < :before " +
            "AND id NOT IN (SELECT botId FROM follows) " +
            "AND id NOT IN (SELECT botId FROM chats) LIMIT :limit"
    )
    suspend fun gcReferenced(before: Long, limit: Int = 300): List<String>

    @Query("DELETE FROM bots WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT * FROM bots WHERE ownerProfileId = :pid AND avatarUrl IS NOT NULL AND avatarUrl != '' ORDER BY lastActiveAt DESC LIMIT :limit")
    fun observeBotsWithInternetAvatars(pid: Long, limit: Int = 500): Flow<List<BotEntity>>

    @Query("UPDATE bots SET avatarUrl = NULL, avatarLocal = NULL, avatarKind = 'generated' WHERE id = :id")
    suspend fun clearAvatar(id: String)

    @Query("DELETE FROM bots WHERE ownerProfileId = :pid")
    suspend fun deleteForProfile(pid: Long)

    @Query("DELETE FROM bots")
    suspend fun deleteAll()
}

@Dao
interface PostDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(posts: List<PostEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(post: PostEntity)

    @Update
    suspend fun update(post: PostEntity)

    @Query("SELECT * FROM posts WHERE id = :id")
    suspend fun get(id: String): PostEntity?

    @Query("SELECT * FROM posts WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<PostEntity>

    @Query(POST_ROW_SELECT + "WHERE p.id = :id")
    fun observeRow(id: String, pid: Long): Flow<PostRow?>

    @Query(POST_ROW_SELECT + "WHERE p.id IN (:ids)")
    suspend fun rows(ids: List<String>, pid: Long): List<PostRow>

    @Query(POST_ROW_SELECT + "WHERE p.feedSlot IS NOT NULL AND p.replyToId IS NULL AND p.feedProfileId = :pid AND p.hidden = 0 AND (p.authorKind = 1 OR COALESCE(b.muted, 0) = 0) ORDER BY p.feedSlot ASC")
    fun observeForYou(pid: Long): Flow<List<PostRow>>

    @Query(
        POST_ROW_SELECT + "WHERE p.replyToId IS NULL AND p.hidden = 0 AND (" +
            "(p.authorKind = 0 AND COALESCE(b.muted, 0) = 0 AND p.authorId IN (SELECT botId FROM follows WHERE profileId = :pid)) " +
            "OR (p.authorKind = 1 AND p.profileId = :pid)) ORDER BY p.createdAt DESC LIMIT :limit"
    )
    fun observeFollowing(pid: Long, limit: Int): Flow<List<PostRow>>

    @Query(POST_ROW_SELECT + "WHERE p.replyToId = :postId AND p.hidden = 0 ORDER BY p.createdAt ASC")
    fun observeReplies(postId: String, pid: Long): Flow<List<PostRow>>

    @Query(POST_ROW_SELECT + "WHERE p.replyToId IN (:parentIds) AND p.hidden = 0 ORDER BY p.createdAt ASC")
    fun observeRepliesOf(parentIds: List<String>, pid: Long): Flow<List<PostRow>>

    @Query(POST_ROW_SELECT + "WHERE p.id = :id LIMIT 1")
    suspend fun rowOnce(id: String, pid: Long): PostRow?

    @Query(POST_ROW_SELECT + "WHERE p.authorKind = 1 AND p.profileId = :pid AND p.replyToId IS NULL ORDER BY p.createdAt DESC")
    fun observeUserPosts(pid: Long): Flow<List<PostRow>>

    @Query(POST_ROW_SELECT + "WHERE p.authorKind = 1 AND p.profileId = :pid AND p.replyToId IS NOT NULL ORDER BY p.createdAt DESC")
    fun observeUserReplies(pid: Long): Flow<List<PostRow>>

    @Query(
        POST_ROW_SELECT + "JOIN actions la ON la.postId = p.id AND la.profileId = :pid AND la.kind = 0 " +
            "ORDER BY la.createdAt DESC"
    )
    fun observeLiked(pid: Long): Flow<List<PostRow>>

    @Query(
        POST_ROW_SELECT + "JOIN actions ba ON ba.postId = p.id AND ba.profileId = :pid AND ba.kind = 2 " +
            "ORDER BY ba.createdAt DESC"
    )
    fun observeBookmarked(pid: Long): Flow<List<PostRow>>

    @Query("UPDATE posts SET hidden = 1 WHERE id = :id")
    suspend fun hide(id: String)

    @Query(
        POST_ROW_SELECT + "WHERE p.feedProfileId = :pid AND p.hidden = 0 AND (p.authorKind = 1 OR COALESCE(b.muted, 0) = 0) " +
            "AND (p.text LIKE '%' || :q || '%' OR p.hashtags LIKE '%' || :q || '%') ORDER BY p.createdAt DESC LIMIT :limit"
    )
    suspend fun search(pid: Long, q: String, limit: Int = 50): List<PostRow>

    @Query(POST_ROW_SELECT + "WHERE p.authorKind = 0 AND p.authorId = :botId AND p.replyToId IS NULL ORDER BY p.createdAt DESC")
    fun observeBotPosts(botId: String, pid: Long): Flow<List<PostRow>>

    @Query(POST_ROW_SELECT + "WHERE p.authorKind = 0 AND p.authorId = :botId AND p.replyToId IS NOT NULL ORDER BY p.createdAt DESC")
    fun observeBotReplies(botId: String, pid: Long): Flow<List<PostRow>>

    @Query("SELECT * FROM posts WHERE replyToId = :postId ORDER BY createdAt ASC")
    suspend fun replies(postId: String): List<PostEntity>

    @Query("SELECT * FROM posts WHERE authorKind = 0 AND authorId = :botId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentByBot(botId: String, limit: Int): List<PostEntity>

    @Query("SELECT * FROM posts WHERE authorKind = 1 AND profileId = :pid AND replyToId IS NULL ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentByUser(pid: Long, limit: Int): List<PostEntity>

    @Query("SELECT COUNT(*) FROM posts WHERE authorKind = 1 AND profileId = :pid")
    suspend fun userContentCount(pid: Long): Int

    /** Bots whose posts the human replied to recently, newest first. */
    @Query(
        "SELECT p.authorId AS botId, u.text AS text FROM posts u JOIN posts p ON u.replyToId = p.id " +
            "WHERE u.authorKind = 1 AND u.profileId = :pid AND p.authorKind = 0 ORDER BY u.createdAt DESC LIMIT :limit"
    )
    suspend fun userReplyTargets(pid: Long, limit: Int): List<UserReplyTarget>

    /** Bots whose posts the human liked or reposted recently, newest first. */
    @Query(
        "SELECT p.authorId AS botId, p.text AS text FROM actions a JOIN posts p ON p.id = a.postId " +
            "WHERE a.profileId = :pid AND p.authorKind = 0 ORDER BY a.createdAt DESC LIMIT :limit"
    )
    suspend fun userLikedBotPosts(pid: Long, limit: Int): List<UserReplyTarget>

    @Query("SELECT MIN(feedSlot) FROM posts WHERE feedProfileId = :pid AND feedSlot IS NOT NULL")
    suspend fun minSlot(pid: Long): Long?

    @Query("SELECT MAX(feedSlot) FROM posts WHERE feedProfileId = :pid AND feedSlot IS NOT NULL")
    suspend fun maxSlot(pid: Long): Long?

    @Query("SELECT COUNT(*) FROM posts WHERE feedProfileId = :pid AND feedSlot IS NOT NULL AND replyToId IS NULL")
    suspend fun feedCount(pid: Long): Int

    @Query("SELECT COUNT(*) FROM posts WHERE feedProfileId = :pid AND feedSlot IS NOT NULL AND replyToId IS NULL AND seenAt IS NULL")
    suspend fun unseenFeedCount(pid: Long): Int

    @Query("UPDATE posts SET seenAt = :now WHERE id IN (:ids) AND seenAt IS NULL")
    suspend fun markSeen(ids: List<String>, now: Long)

    @Query("UPDATE posts SET feedSlot = :slot WHERE id = :id")
    suspend fun setSlot(id: String, slot: Long?)

    @Query(
        "UPDATE posts SET likes = likes + :likes, reposts = reposts + :reposts, " +
            "replies = replies + :replies, views = views + :views WHERE id = :id"
    )
    suspend fun addCounters(id: String, likes: Int = 0, reposts: Int = 0, replies: Int = 0, views: Int = 0)

    @Query("UPDATE posts SET generatedReplies = generatedReplies + :delta WHERE id = :id")
    suspend fun addGenerated(id: String, delta: Int)

    /** Self-heal: the generated counter equals the replies that really exist (they may have been cleaned up). */
    @Query("UPDATE posts SET generatedReplies = (SELECT COUNT(*) FROM posts c WHERE c.replyToId = :id) WHERE id = :id")
    suspend fun resyncGenerated(id: String)

    @Query("SELECT COUNT(*) FROM posts WHERE replyToId = :id")
    suspend fun replyCount(id: String): Int

    @Query("UPDATE posts SET replies = MAX(replies, generatedReplies) WHERE id IN (:ids)")
    suspend fun syncReplyCounts(ids: List<String>)

    @Query("UPDATE posts SET virality = :virality, controversy = :controversy, topic = :topic WHERE id = :id")
    suspend fun setScores(id: String, virality: Float, controversy: Float, topic: String)

    @Query("UPDATE posts SET imageDescription = :description WHERE id = :id")
    suspend fun setImageDescription(id: String, description: String)

    @Query("UPDATE posts SET imagePath = :path, imageDescription = COALESCE(:description, imageDescription) WHERE id = :id")
    suspend fun setImagePath(id: String, path: String, description: String? = null)

    @Query("SELECT * FROM posts WHERE feedProfileId = :pid AND authorKind = 0 AND imagePath IS NOT NULL AND imagePath != '' ORDER BY createdAt DESC LIMIT :limit")
    fun observeBotMediaPosts(pid: Long, limit: Int = 500): Flow<List<PostEntity>>

    @Query("UPDATE posts SET imagePath = NULL, imageDescription = NULL WHERE id = :id")
    suspend fun clearImage(id: String)

    @Query("SELECT hashtags FROM posts WHERE feedProfileId = :pid AND createdAt > :since AND hashtags != ''")
    suspend fun hashtagsSince(pid: Long, since: Long): List<String>

    @Query("SELECT * FROM posts WHERE feedProfileId = :pid AND authorKind = 0 AND createdAt > :since AND replyToId IS NULL ORDER BY RANDOM() LIMIT :limit")
    suspend fun randomRecentBotRoots(pid: Long, since: Long, limit: Int): List<PostEntity>

    @Query("UPDATE posts SET feedSlot = NULL WHERE feedSlot IS NOT NULL AND seenAt IS NOT NULL AND seenAt < :before")
    suspend fun dropOldFromFeed(before: Long)

    @Query("UPDATE posts SET feedSlot = NULL WHERE feedProfileId = :pid AND feedSlot IS NOT NULL")
    suspend fun clearFeedSlots(pid: Long)

    @Query("SELECT * FROM posts WHERE feedProfileId = :pid AND authorKind = 0 AND replyToId IS NULL AND feedSlot IS NULL AND seenAt IS NULL ORDER BY createdAt DESC LIMIT :limit")
    suspend fun bufferedUnseenBotRoots(pid: Long, limit: Int): List<PostEntity>

    /** Older user posts whose initial promotion already completed (candidates for occasional late organic comments). */
    @Query(
        "SELECT p.* FROM posts p LEFT JOIN promotions pr ON pr.postId = p.id " +
            "WHERE p.authorKind = 1 AND p.profileId = :pid AND p.replyToId IS NULL " +
            "AND p.createdAt < :before AND (pr.done IS NULL OR pr.done = 1) " +
            "ORDER BY RANDOM() LIMIT :limit"
    )
    suspend fun olderUserPosts(pid: Long, before: Long, limit: Int): List<PostEntity>

    @Query("UPDATE posts SET text = :text, hashtags = :hashtags WHERE id = :id")
    suspend fun updateText(id: String, text: String, hashtags: String)

    @Query("DELETE FROM posts WHERE id = :id OR replyToId = :id OR rootId = :id")
    suspend fun deleteSubtree(id: String)

    @Query("SELECT id FROM posts WHERE authorKind = 0 AND authorId IN (:botIds)")
    suspend fun idsByBots(botIds: List<String>): List<String>

    /** Posts authored by these bots that contain a reply from a user profile in their subtree root. */
    @Query(
        "SELECT DISTINCT p.authorId FROM posts p WHERE p.authorKind = 0 AND p.authorId IN (:botIds) AND " +
            "(p.id IN (SELECT rootId FROM posts WHERE authorKind = 1 AND rootId IS NOT NULL) " +
            "OR p.id IN (SELECT replyToId FROM posts WHERE authorKind = 1 AND replyToId IS NOT NULL) " +
            "OR p.replyToId IN (SELECT id FROM posts WHERE authorKind = 1))"
    )
    suspend fun botsInUserThreads(botIds: List<String>): List<String>

    @Query("DELETE FROM posts WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM posts WHERE replyToId IS NOT NULL AND replyToId NOT IN (SELECT id FROM posts)")
    suspend fun deleteOrphans(): Int

    @Query("DELETE FROM posts")
    suspend fun deleteAll()

    @Query("DELETE FROM posts WHERE profileId = :pid OR feedProfileId = :pid")
    suspend fun deleteForProfile(pid: Long)

    @Query("DELETE FROM posts WHERE authorKind = 0")
    suspend fun deleteBotPosts()
}

@Dao
interface PollDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(poll: PollEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(polls: List<PollEntity>)

    @Query("SELECT * FROM polls WHERE postId = :postId")
    suspend fun get(postId: String): PollEntity?

    @Update
    suspend fun update(poll: PollEntity)

    @Query("DELETE FROM polls WHERE postId NOT IN (SELECT id FROM posts)")
    suspend fun deleteOrphans()
}

@Dao
interface ActionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(action: UserActionEntity): Long

    @Query("DELETE FROM actions WHERE profileId = :pid AND postId = :postId AND kind = :kind")
    suspend fun delete(pid: Long, postId: String, kind: Int): Int

    @Query("SELECT EXISTS(SELECT 1 FROM actions WHERE profileId = :pid AND postId = :postId AND kind = :kind)")
    suspend fun exists(pid: Long, postId: String, kind: Int): Boolean

    @Query("SELECT p.hashtags FROM actions a JOIN posts p ON p.id = a.postId WHERE a.profileId = :pid ORDER BY a.createdAt DESC LIMIT :limit")
    suspend fun recentTags(pid: Long, limit: Int): List<String>

    @Query("DELETE FROM actions WHERE postId NOT IN (SELECT id FROM posts)")
    suspend fun deleteOrphans()

    @Query("DELETE FROM actions WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)
}

@Dao
interface FollowDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(follow: FollowEntity): Long

    @Query("DELETE FROM follows WHERE profileId = :pid AND botId = :botId")
    suspend fun delete(pid: Long, botId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM follows WHERE profileId = :pid AND botId = :botId)")
    fun observeIsFollowing(pid: Long, botId: String): Flow<Boolean>

    @Query("SELECT botId FROM follows WHERE profileId = :pid")
    suspend fun followedIds(pid: Long): List<String>

    @Query("SELECT COUNT(*) FROM follows WHERE profileId = :pid")
    fun observeCount(pid: Long): Flow<Int>

    @Query("DELETE FROM follows WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)
}

@Dao
interface BotFollowerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: BotFollowerEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM bot_followers WHERE profileId = :pid AND botId = :botId)")
    fun observeFollowsYou(pid: Long, botId: String): Flow<Boolean>

    @Query("SELECT botId FROM bot_followers WHERE profileId = :pid")
    suspend fun followerIds(pid: Long): List<String>

    @Query("DELETE FROM bot_followers WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)

    @Query("DELETE FROM bot_followers WHERE botId NOT IN (SELECT id FROM bots)")
    suspend fun deleteOrphans()
}

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notifications WHERE profileId = :pid ORDER BY updatedAt DESC LIMIT 200")
    fun observe(pid: Long): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE profileId = :pid AND read = 0")
    fun observeUnread(pid: Long): Flow<Int>

    @Query("SELECT * FROM notifications WHERE profileId = :pid AND groupKey = :key LIMIT 1")
    suspend fun byKey(pid: Long, key: String): NotificationEntity?

    @Insert
    suspend fun insert(n: NotificationEntity): Long

    @Update
    suspend fun update(n: NotificationEntity)

    @Query("UPDATE notifications SET read = 1 WHERE profileId = :pid")
    suspend fun markAllRead(pid: Long)

    @Query("SELECT actorIds FROM notifications WHERE updatedAt > :since")
    suspend fun actorIdsSince(since: Long): List<String>

    @Query("SELECT COUNT(*) FROM notifications WHERE profileId = :pid AND updatedAt > :since")
    suspend fun countSince(pid: Long, since: Long): Int

    @Query("DELETE FROM notifications WHERE updatedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM notifications WHERE postId = :postId OR refPostId = :postId")
    suspend fun deleteForPost(postId: String)

    @Query("DELETE FROM notifications WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)

    @Query("DELETE FROM notifications")
    suspend fun deleteAll()
}

@Dao
interface InterestDao {
    @Upsert
    suspend fun upsert(items: List<InterestEntity>)

    @Query("SELECT * FROM interests WHERE profileId = :pid")
    suspend fun all(pid: Long): List<InterestEntity>

    @Query("SELECT * FROM interests WHERE profileId = :pid ORDER BY weight DESC LIMIT :limit")
    suspend fun top(pid: Long, limit: Int): List<InterestEntity>

    @Query("DELETE FROM interests WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)
}

@Dao
interface PromotionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(p: PromotionEntity)

    @Update
    suspend fun update(p: PromotionEntity)

    @Query("SELECT * FROM promotions WHERE done = 0")
    suspend fun active(): List<PromotionEntity>

    @Query("SELECT * FROM promotions WHERE postId = :postId")
    suspend fun get(postId: String): PromotionEntity?

    @Query("DELETE FROM promotions WHERE postId NOT IN (SELECT id FROM posts)")
    suspend fun deleteOrphans()
}

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(task: TaskEntity): Long

    @Query("SELECT * FROM tasks WHERE running = 0 AND scheduledAt <= :now ORDER BY priority DESC, scheduledAt ASC LIMIT :limit")
    suspend fun due(now: Long, limit: Int): List<TaskEntity>

    @Query("UPDATE tasks SET running = 1 WHERE id = :id AND running = 0")
    suspend fun claim(id: Long): Int

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE tasks SET running = 0, attempts = attempts + 1, scheduledAt = :at, lastError = :error WHERE id = :id")
    suspend fun retry(id: Long, at: Long, error: String?)

    @Query("UPDATE tasks SET running = 0")
    suspend fun resetRunning()

    @Query("UPDATE tasks SET running = 0, attempts = 0, scheduledAt = :now")
    suspend fun rescheduleAll(now: Long)

    @Query("UPDATE tasks SET scheduledAt = :now WHERE dedupeKey = :key AND running = 0 AND scheduledAt > :now")
    suspend fun wakeKey(key: String, now: Long): Int

    @Query("SELECT COUNT(*) FROM tasks")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM tasks WHERE kind = :kind")
    suspend fun countKind(kind: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE dedupeKey = :key)")
    suspend fun exists(key: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE substr(dedupeKey, 1, length(:prefix)) = :prefix)")
    suspend fun existsPrefix(prefix: String): Boolean

    @Query("DELETE FROM tasks WHERE dedupeKey IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()
}

/** A DM chat joined with its bot persona. */
data class ChatRow(
    @Embedded val chat: ChatEntity,
    @Embedded(prefix = "b_") val bot: BotEntity?,
)

@Dao
interface ChatDao {
    @Query(
        "SELECT c.*, " + BOT_COLS + " FROM chats c " +
            "LEFT JOIN bots b ON b.id = c.botId " +
            "WHERE c.profileId = :pid AND c.status = :status " +
            "ORDER BY c.lastMessageAt DESC"
    )
    fun observeByStatus(pid: Long, status: Int): Flow<List<ChatRow>>

    @Query("SELECT c.*, " + BOT_COLS + " FROM chats c LEFT JOIN bots b ON b.id = c.botId WHERE c.id = :chatId LIMIT 1")
    fun observeRow(chatId: String): Flow<ChatRow?>

    @Query("SELECT COALESCE(SUM(unreadCount), 0) + (SELECT COUNT(*) FROM chats WHERE profileId = :pid AND status = 1) FROM chats WHERE profileId = :pid AND status = 0")
    fun observeBadgeCount(pid: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM chats WHERE profileId = :pid AND status = 1")
    fun observeRequestCount(pid: Long): Flow<Int>

    @Query("SELECT * FROM chats WHERE id = :chatId LIMIT 1")
    suspend fun get(chatId: String): ChatEntity?

    @Query("SELECT * FROM chats WHERE profileId = :pid AND botId = :botId LIMIT 1")
    suspend fun byBot(pid: Long, botId: String): ChatEntity?

    @Query("SELECT botId FROM chats WHERE profileId = :pid")
    suspend fun chatBotIds(pid: Long): List<String>

    @Query("SELECT * FROM chats WHERE profileId = :pid AND status = 0 ORDER BY lastMessageAt ASC")
    suspend fun activeChats(pid: Long): List<ChatEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(chat: ChatEntity): Long

    @Update
    suspend fun update(chat: ChatEntity)

    @Query("UPDATE chats SET status = 0, unreadCount = 0 WHERE id = :chatId")
    suspend fun accept(chatId: String)

    @Query("UPDATE chats SET unreadCount = 0 WHERE id = :chatId")
    suspend fun markRead(chatId: String)

    @Query("DELETE FROM chats WHERE id = :chatId")
    suspend fun delete(chatId: String)

    @Query("DELETE FROM chats WHERE profileId = :pid")
    suspend fun deleteForProfile(pid: Long)

    @Query("DELETE FROM chats")
    suspend fun deleteAll()
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY createdAt ASC")
    fun observeMessages(chatId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recent(chatId: String, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :id LIMIT 1")
    suspend fun get(id: String): ChatMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(msg: ChatMessageEntity)

    @Query("UPDATE chat_messages SET imageDescription = :desc WHERE id = :id")
    suspend fun setImageDescription(id: String, desc: String)

    @Query("UPDATE chat_messages SET imagePath = :path WHERE id = :id")
    suspend fun setImagePath(id: String, path: String)

    @Query("SELECT m.* FROM chat_messages m INNER JOIN chats c ON c.id = m.chatId WHERE c.profileId = :pid AND m.fromUser = 0 AND m.imagePath IS NOT NULL AND m.imagePath != '' ORDER BY m.createdAt DESC LIMIT :limit")
    fun observeBotMediaMessages(pid: Long, limit: Int = 500): Flow<List<ChatMessageEntity>>

    @Query("UPDATE chat_messages SET imagePath = NULL, imageDescription = NULL WHERE id = :id")
    suspend fun clearImage(id: String)

    @Query("DELETE FROM chat_messages WHERE id = :id AND TRIM(text) = '' AND sharedPostId IS NULL")
    suspend fun deleteIfEmpty(id: String)

    @Query("UPDATE chat_messages SET reaction = :reaction WHERE id = :id")
    suspend fun setReaction(id: String, reaction: String?)

    @Query("DELETE FROM chat_messages WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM chat_messages WHERE chatId = :chatId")
    suspend fun deleteForChat(chatId: String)

    @Query("DELETE FROM chat_messages WHERE chatId NOT IN (SELECT id FROM chats)")
    suspend fun deleteOrphans()
}
