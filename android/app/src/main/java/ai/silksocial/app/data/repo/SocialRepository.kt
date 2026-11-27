package ai.silksocial.app.data.repo

import ai.silksocial.app.data.db.ActionKind
import ai.silksocial.app.data.db.AppDatabase
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.BotFollowerEntity
import ai.silksocial.app.data.db.ChatEntity
import ai.silksocial.app.data.db.ChatMessageEntity
import ai.silksocial.app.data.db.ChatRow
import ai.silksocial.app.data.db.ChatStatus
import ai.silksocial.app.data.db.FollowEntity
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.PollEntity
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.data.db.UserActionEntity
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.data.settings.SettingsRepository
import ai.silksocial.app.sim.AvatarResolver
import ai.silksocial.app.sim.InterestModel
import ai.silksocial.app.sim.SimulationEngine
import ai.silksocial.app.sim.Topics
import ai.silksocial.app.sim.World
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class AiMediaKind { POST, AVATAR, CHAT }

data class AiMediaItem(
    val key: String,
    val kind: AiMediaKind,
    val targetId: String,
    val chatId: String? = null,
    val imagePath: String,
    val remoteUrl: String?,
    val caption: String,
    val createdAt: Long,
)

/** Everything the human user does, plus the queries the UI observes. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocialRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val world: World,
    private val engine: SimulationEngine,
    private val avatars: AvatarResolver,
    private val media: MediaStore,
    private val scope: CoroutineScope,
) {
    val activeProfileId: Flow<Long> = settings.state.map { it.activeProfileId }.distinctUntilChanged()

    val activeProfile: StateFlow<UserProfileEntity?> = activeProfileId.flatMapLatest { db.profiles().observe(it) }
        .stateIn(scope, SharingStarted.WhileSubscribed(30_000), null)
    val profiles: Flow<List<UserProfileEntity>> = db.profiles().observeAll()

    private val pid: Long get() = settings.current.activeProfileId

    /** Hot StateFlows so returning to the Home screen never flashes an empty list or resets scroll position. */
    val forYouState: StateFlow<List<PostRow>> = activeProfileId.flatMapLatest { db.posts().observeForYou(it) }
        .stateIn(scope, SharingStarted.WhileSubscribed(30_000), emptyList())
    val followingState: StateFlow<List<PostRow>> = activeProfileId.flatMapLatest { db.posts().observeFollowing(it, 300) }
        .stateIn(scope, SharingStarted.WhileSubscribed(30_000), emptyList())

    private val postCache = ConcurrentHashMap<String, PostRow>()
    private val repliesCache = ConcurrentHashMap<String, List<PostRow>>()
    private val ancestorsCache = ConcurrentHashMap<String, List<PostRow>>()

    fun cachedPost(id: String): PostRow? = postCache[id]
    fun cachedReplies(id: String): List<PostRow> = repliesCache[id] ?: emptyList()
    fun cachedAncestors(id: String): List<PostRow> = ancestorsCache[id] ?: emptyList()

    fun forYou(): Flow<List<PostRow>> = forYouState
    fun following(limit: Int = 300): Flow<List<PostRow>> = followingState
    fun post(id: String): Flow<PostRow?> = activeProfileId.flatMapLatest { db.posts().observeRow(id, it) }
        .onEach { row -> if (row != null) postCache[id] = row }
    fun replies(id: String): Flow<List<PostRow>> = activeProfileId.flatMapLatest { db.posts().observeReplies(id, it) }
        .onEach { list -> repliesCache[id] = list }
    fun nestedReplies(parentIds: List<String>): Flow<List<PostRow>> =
        if (parentIds.isEmpty()) flowOf(emptyList())
        else activeProfileId.flatMapLatest { db.posts().observeRepliesOf(parentIds, it) }
    fun userPosts(profileId: Long) = activeProfileId.flatMapLatest { db.posts().observeUserPosts(profileId) }
    fun userReplies(profileId: Long) = db.posts().observeUserReplies(profileId)
    fun userLikes(profileId: Long) = db.posts().observeLiked(profileId)
    fun userBookmarks(profileId: Long) = db.posts().observeBookmarked(profileId)
    fun bot(id: String) = db.bots().observe(id)
    fun botPosts(id: String) = activeProfileId.flatMapLatest { db.posts().observeBotPosts(id, it) }
    fun botReplies(id: String) = activeProfileId.flatMapLatest { db.posts().observeBotReplies(id, it) }
    fun isFollowing(botId: String) = activeProfileId.flatMapLatest { db.follows().observeIsFollowing(it, botId) }
    fun followsYou(botId: String) = activeProfileId.flatMapLatest { db.botFollowers().observeFollowsYou(it, botId) }
    fun followingCount() = activeProfileId.flatMapLatest { db.follows().observeCount(it) }
    fun unreadCount() = activeProfileId.flatMapLatest { db.notifications().observeUnread(it) }
    fun savedBots() = activeProfileId.flatMapLatest { db.bots().observeSaved(it) }
    fun activeChats(): Flow<List<ChatRow>> = activeProfileId.flatMapLatest { db.chats().observeByStatus(it, ChatStatus.ACTIVE) }
    fun chatRequests(): Flow<List<ChatRow>> = activeProfileId.flatMapLatest { db.chats().observeByStatus(it, ChatStatus.REQUEST) }
    fun chatBadgeCount(): Flow<Int> = activeProfileId.flatMapLatest { db.chats().observeBadgeCount(it) }
    fun chatRequestCount(): Flow<Int> = activeProfileId.flatMapLatest { db.chats().observeRequestCount(it) }
    fun chatRow(chatId: String): Flow<ChatRow?> = db.chats().observeRow(chatId)
    fun chatMessages(chatId: String): Flow<List<ChatMessageEntity>> = db.chatMessages().observeMessages(chatId)

    suspend fun quotedPost(postId: String): PostRow? = db.posts().rowOnce(postId, pid)
    suspend fun searchPosts(query: String): List<PostRow> {
        val q = query.trim().removePrefix("#")
        return if (q.isBlank()) emptyList() else db.posts().search(pid, q)
    }
    suspend fun searchBots(query: String): List<BotEntity> {
        val q = query.trim().removePrefix("@")
        return if (q.isBlank()) emptyList() else db.bots().search(pid, q)
    }
    suspend fun explorePeople(limit: Int = 20): List<BotEntity> = db.bots().explorePeople(pid, limit)
    suspend fun trendingTopics(limit: Int = 12): List<String> = world.trends(pid, limit)
    suspend fun botByHandle(handle: String): BotEntity? = db.bots().byHandle(normalizeHandle(handle))
    suspend fun profileByHandle(handle: String): UserProfileEntity? = db.profiles().byHandle(normalizeHandle(handle))
    suspend fun botsByIds(ids: List<String>): List<BotEntity> = if (ids.isEmpty()) emptyList() else db.bots().getMany(ids)
    suspend fun botHandleAvailable(handle: String, exceptBotId: String? = null): Boolean {
        val h = normalizeHandle(handle)
        if (h.length < 3) return false
        if (db.profiles().byHandle(h) != null) return false
        val b = db.bots().byHandle(h)
        return b == null || b.id == exceptBotId
    }

    suspend fun followedBots(): List<ai.silksocial.app.data.db.BotEntity> {
        val ids = db.follows().followedIds(pid)
        return if (ids.isEmpty()) emptyList() else db.bots().getMany(ids).sortedByDescending { it.lastActiveAt }
    }

    suspend fun ancestors(post: PostEntity): List<PostRow> {
        val ids = mutableListOf<String>()
        var cur = post.replyToId
        var guard = 0
        while (cur != null && guard < 30) {
            ids.add(0, cur)
            cur = db.posts().get(cur)?.replyToId
            guard++
        }
        if (ids.isEmpty()) return emptyList()
        val rows = db.posts().rows(ids, pid).associateBy { it.post.id }
        return ids.mapNotNull { rows[it] }.also { ancestorsCache[post.id] = it }
    }

    // ---- Profiles ---------------------------------------------------------------------------

    fun normalizeHandle(raw: String): String =
        raw.trim().removePrefix("@").lowercase().replace(Regex("[^a-z0-9_]"), "").take(15)

    suspend fun handleAvailable(handle: String, exceptProfile: Long = -1): Boolean {
        val h = normalizeHandle(handle)
        if (h.length < 3) return false
        val p = db.profiles().byHandle(h)
        if (p != null && p.id != exceptProfile) return false
        return db.bots().byHandle(h) == null
    }

    suspend fun createProfile(name: String, handle: String, bio: String, avatarPath: String?, bannerPath: String?): Long {
        val hadProfile = settings.current.activeProfileId > 0
        val id = db.profiles().insert(UserProfileEntity(
            handle = normalizeHandle(handle), name = name.trim().take(50), bio = bio.trim().take(160),
            avatarPath = avatarPath, bannerPath = bannerPath, followers = if (hadProfile) 0 else settings.current.startFollowers,
        ))
        world.addInterests(id, Topics.classify(bio), InterestModel.W_BIO)
        if (hadProfile) {
            settings.update { it.switchToProfile(id, resetToDefaults = true) }
            engine.onProfileSwitched(id)
        } else {
            settings.update { it.copy(activeProfileId = id) }
        }
        return id
    }

    suspend fun updateProfile(profile: UserProfileEntity) {
        val old = db.profiles().get(profile.id)
        db.profiles().update(profile.copy(handle = normalizeHandle(profile.handle), name = profile.name.trim().take(50), bio = profile.bio.trim().take(160)))
        if (old != null) {
            if (old.avatarPath != profile.avatarPath) media.delete(old.avatarPath)
            if (old.bannerPath != profile.bannerPath) media.delete(old.bannerPath)
            if (old.bio != profile.bio) world.addInterests(profile.id, Topics.classify(profile.bio), InterestModel.W_BIO)
        }
    }

    /** Switches active profile, saving the current profile's settings and restoring the target profile's own saved settings. */
    suspend fun switchProfile(id: Long) {
        if (id == settings.current.activeProfileId) return
        settings.update { it.switchToProfile(id, resetToDefaults = false) }
        // Interests are stored per profile: keep what this account learned, only refresh the bio signal.
        db.profiles().get(id)?.let { p ->
            world.addInterests(id, Topics.classify(p.bio), InterestModel.W_BIO)
        }
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        engine.onProfileSwitched(id)
    }

    // ---- Interactions -----------------------------------------------------------------------

    private suspend fun saveAuthor(post: PostEntity) {
        if (post.authorKind != AuthorKind.BOT) return
        db.bots().promote(post.authorId, Persistence.SAVED)
        world.mediaScope.launch { avatars.persist(post.authorId) }
    }

    private suspend fun interestTags(post: PostEntity): List<String> {
        val bot = if (post.authorKind == AuthorKind.BOT) db.bots().get(post.authorId) else null
        return post.hashtags.split(',').filter { it.isNotBlank() } +
            post.topic.split(',').filter { it in Topics.all } +
            (bot?.interests?.split(',')?.filter { it.isNotBlank() }?.take(2) ?: emptyList())
    }

    suspend fun toggleLike(post: PostEntity) {
        val profile = pid
        if (db.actions().exists(profile, post.id, ActionKind.LIKE)) {
            db.actions().delete(profile, post.id, ActionKind.LIKE)
            db.posts().addCounters(post.id, likes = -1)
        } else {
            db.actions().insert(UserActionEntity(profile, post.id, ActionKind.LIKE))
            db.posts().addCounters(post.id, likes = 1)
            saveAuthor(post)
            world.addInterests(profile, interestTags(post), InterestModel.W_LIKE)
        }
    }

    suspend fun toggleRepost(post: PostEntity) {
        val profile = pid
        if (db.actions().exists(profile, post.id, ActionKind.REPOST)) {
            db.actions().delete(profile, post.id, ActionKind.REPOST)
            db.posts().addCounters(post.id, reposts = -1)
        } else {
            db.actions().insert(UserActionEntity(profile, post.id, ActionKind.REPOST))
            db.posts().addCounters(post.id, reposts = 1)
            saveAuthor(post)
            world.addInterests(profile, interestTags(post), InterestModel.W_REPOST)
        }
    }

    suspend fun toggleBookmark(post: PostEntity) {
        val profile = pid
        if (db.actions().exists(profile, post.id, ActionKind.BOOKMARK)) {
            db.actions().delete(profile, post.id, ActionKind.BOOKMARK)
        } else {
            db.actions().insert(UserActionEntity(profile, post.id, ActionKind.BOOKMARK))
            saveAuthor(post)
        }
    }

    suspend fun markNotInterested(post: PostEntity) {
        db.posts().hide(post.id)
        world.addInterests(pid, interestTags(post), -InterestModel.W_LIKE)
    }

    suspend fun toggleMuteBot(botId: String) {
        val bot = db.bots().get(botId) ?: return
        db.bots().setMuted(botId, !bot.muted)
    }

    suspend fun toggleFollow(botId: String) {
        val profile = pid
        val bot = db.bots().get(botId) ?: return
        if (db.follows().delete(profile, botId) > 0) {
            db.profiles().addFollowing(profile, -1)
            db.bots().addFollowers(botId, -1)
            return
        }
        db.follows().insert(FollowEntity(profile, botId))
        db.profiles().addFollowing(profile, 1)
        db.bots().addFollowers(botId, 1)
        db.bots().promote(botId, Persistence.SAVED)
        world.mediaScope.launch { avatars.persist(botId) }
        world.addInterests(profile, bot.interests.split(',').filter { it.isNotBlank() }, InterestModel.W_FOLLOW)
        // Some people follow back.
        val chance = if (bot.followers < 2000) 0.45f else 0.12f
        if (world.rnd.nextFloat() < chance && db.botFollowers().insert(BotFollowerEntity(profile, botId)) > 0) {
            db.profiles().addFollowers(profile, 1)
            world.notifications.push(profile, NotifKind.FOLLOW, "follow:${System.currentTimeMillis() / 3_600_000L}", actorIds = listOf(botId))
        }
        engine.requestFollowingPosts()
    }

    suspend fun vote(post: PostEntity, poll: PollEntity, option: Int) {
        if (poll.userVote >= 0 || System.currentTimeMillis() > poll.endsAt) return
        val votes = poll.voteList().toMutableList().also { while (it.size <= option) it += 0 }
        votes[option]++
        db.polls().update(poll.copy(votes = votes.joinToString(","), userVote = option))
        saveAuthor(post)
    }

    suspend fun markSeen(ids: List<String>) {
        if (ids.isNotEmpty()) db.posts().markSeen(ids, System.currentTimeMillis())
    }

    /** Publishes a post, quote post, or reply by the active profile and starts the simulation reaction. */
    suspend fun publish(
        text: String,
        imagePath: String?,
        pollOptions: List<String>,
        pollHours: Int,
        replyTo: PostEntity?,
        quotedPostId: String? = null,
    ): PostEntity? {
        val profile = db.profiles().get(pid) ?: return null
        val now = System.currentTimeMillis()
        val tags = world.hashtags(text, emptyList())
        val post = PostEntity(
            id = world.newPostId(),
            authorKind = AuthorKind.USER,
            authorId = profile.id.toString(),
            profileId = profile.id,
            text = text.trim(),
            imagePath = imagePath,
            replyToId = replyTo?.id,
            rootId = replyTo?.let { it.rootId ?: it.id },
            hashtags = tags.joinToString(","),
            createdAt = now,
            views = 1,
            feedProfileId = if (replyTo != null && replyTo.feedProfileId > 0) replyTo.feedProfileId else profile.id,
            quotedPostId = quotedPostId,
        )
        val options = pollOptions.map { it.trim() }.filter { it.isNotEmpty() }
        db.withTransaction {
            db.posts().insert(post)
            if (options.size >= 2 && replyTo == null) {
                db.polls().insert(PollEntity(post.id, options.joinToString("\n"), options.joinToString(",") { "0" }, now + pollHours * 3_600_000L))
            }
            if (replyTo != null) {
                db.posts().addCounters(replyTo.id, replies = 1)
                db.posts().addGenerated(replyTo.id, 1)
            } else {
                val slot = (db.posts().minSlot(profile.id) ?: 1_000_000L) - 1
                db.posts().setSlot(post.id, slot)
            }
            if (quotedPostId != null) {
                db.posts().addCounters(quotedPostId, reposts = 1)
            }
        }
        world.addInterests(profile.id, tags, InterestModel.W_OWN_HASHTAG)
        if (quotedPostId != null) {
            db.posts().get(quotedPostId)?.let { q ->
                saveAuthor(q)
                world.addInterests(profile.id, interestTags(q), InterestModel.W_REPOST)
            }
        }
        val mentions = Regex("@([A-Za-z0-9_]{3,15})").findAll(text).toList().mapNotNull { db.bots().byHandle(it.groupValues[1]) }
        mentions.forEach { db.bots().promote(it.id, Persistence.SAVED) }
        if (replyTo != null) {
            saveAuthor(replyTo)
            world.addInterests(profile.id, interestTags(replyTo), InterestModel.W_REPLY)
            engine.onUserReply(post, mentions.map { it.id }, profile.followers)
        } else {
            engine.onUserPost(post)
        }
        return post
    }

    /** Edits the text of one of the user's own posts or replies and updates its hashtags/interests. */
    suspend fun editPost(postId: String, newText: String): Boolean {
        val post = db.posts().get(postId) ?: return false
        if (post.authorKind != AuthorKind.USER || post.profileId != pid) return false
        val clean = newText.trim().take(1000)
        if (clean.isBlank() && post.imagePath == null) return false
        val tags = world.hashtags(clean, emptyList())
        db.posts().updateText(postId, clean, tags.joinToString(","))
        world.addInterests(post.profileId, tags, InterestModel.W_OWN_HASHTAG)
        return true
    }

    /** Deletes one of the user's own posts (and its subtree, poll, actions, promotion, notifications and image). */
    suspend fun deletePost(postId: String): Boolean {
        val post = db.posts().get(postId) ?: return false
        if (post.authorKind != AuthorKind.USER || post.profileId != pid) return false
        val parentId = post.replyToId
        db.withTransaction {
            db.posts().deleteSubtree(postId)
            var guard = 0
            while (db.posts().deleteOrphans() > 0 && guard < 8) guard++
            db.polls().deleteOrphans()
            db.actions().deleteOrphans()
            db.promotions().deleteOrphans()
            db.notifications().deleteForPost(postId)
            if (parentId != null) {
                db.posts().addCounters(parentId, replies = -1)
                db.posts().addGenerated(parentId, -1)
            }
        }
        media.delete(post.imagePath)
        return true
    }

    suspend fun forgetBot(botId: String) {
        db.follows().delete(pid, botId)
        db.bots().setPersistence(botId, Persistence.EPHEMERAL)
    }

    /** Creates or updates a user-authored custom persona and optionally follows it immediately. */
    suspend fun saveCustomBot(
        existingId: String?,
        name: String,
        handle: String,
        bio: String,
        tone: String,
        interests: String,
        customPrompt: String,
        verified: Boolean,
        avatarLocalPath: String?,
        autoFollow: Boolean,
    ): String {
        val profileId = pid
        val cleanHandle = normalizeHandle(handle)
        val cleanName = name.trim().take(50)
        val cleanBio = bio.trim().take(200)
        val cleanTone = tone.trim().take(80)
        val cleanInterests = interests.split(',').map { it.trim().lowercase().removePrefix("#") }
            .filter { it.isNotBlank() }.distinct().take(10).joinToString(",")
        val cleanPrompt = customPrompt.trim().take(600)
        val now = System.currentTimeMillis()
        val existing = existingId?.let { db.bots().get(it) }
        val botId: String
        if (existing != null) {
            botId = existing.id
            if (avatarLocalPath != null && existing.avatarLocal != null && existing.avatarLocal != avatarLocalPath) {
                media.delete(existing.avatarLocal)
            }
            db.bots().update(
                existing.copy(
                    name = cleanName.ifBlank { existing.name },
                    handle = cleanHandle.ifBlank { existing.handle },
                    bio = cleanBio,
                    tone = cleanTone,
                    interests = cleanInterests,
                    customPrompt = cleanPrompt,
                    verified = verified,
                    persistence = Persistence.SAVED,
                    avatarKind = if (!avatarLocalPath.isNullOrBlank()) AvatarKind.FACE else existing.avatarKind,
                    avatarLocal = avatarLocalPath ?: existing.avatarLocal,
                    avatarUrl = if (avatarLocalPath != null) null else existing.avatarUrl,
                    lastActiveAt = now,
                )
            )
        } else {
            botId = "b_" + UUID.randomUUID().toString().replace("-", "").take(16)
            val bot = BotEntity(
                id = botId,
                ownerProfileId = profileId,
                handle = cleanHandle,
                name = cleanName,
                bio = cleanBio,
                interests = cleanInterests,
                tone = cleanTone,
                customPrompt = cleanPrompt,
                verified = verified,
                avatarKind = if (!avatarLocalPath.isNullOrBlank()) AvatarKind.FACE else AvatarKind.GENERATED,
                avatarLocal = avatarLocalPath,
                avatarSeed = world.rnd.nextLong(),
                bannerSeed = world.rnd.nextLong(),
                persistence = Persistence.SAVED,
                followers = world.rnd.nextInt(40, 600),
                following = world.rnd.nextInt(20, 250),
                lastActiveAt = now,
            )
            db.bots().insertAll(listOf(bot))
        }
        if (autoFollow && db.follows().insert(FollowEntity(profileId, botId)) > 0) {
            db.profiles().addFollowing(profileId, 1)
            db.bots().addFollowers(botId, 1)
            engine.requestFollowingPosts()
        }
        return botId
    }

    // ---- Direct Messages (Chats) ------------------------------------------------------------

    /** Opens an existing chat with [botId] or creates a new active chat for the current profile. */
    suspend fun openOrCreateChat(botId: String): String {
        val profileId = pid
        val existing = db.chats().byBot(profileId, botId)
        if (existing != null) return existing.id
        val now = System.currentTimeMillis()
        val id = "c_${profileId}_$botId"
        db.chats().insert(ChatEntity(id = id, profileId = profileId, botId = botId, status = ChatStatus.ACTIVE, createdAt = now, lastMessageAt = now))
        db.bots().promote(botId, Persistence.SAVED, now)
        return id
    }

    /** Creates a multi-bot group chat room with 2..5 participants. */
    suspend fun createGroupChat(title: String, memberBotIds: List<String>): String {
        val profileId = pid
        val cleanMembers = memberBotIds.distinct().take(5)
        val groupId = "g_" + UUID.randomUUID().toString().replace("-", "").take(16)
        val now = System.currentTimeMillis()
        db.withTransaction {
            db.chats().insert(
                ChatEntity(
                    id = groupId,
                    profileId = profileId,
                    botId = "group:$groupId",
                    status = ChatStatus.ACTIVE,
                    isGroup = true,
                    title = title.trim().take(50),
                    memberIds = cleanMembers.joinToString(","),
                    lastMessageAt = now,
                    createdAt = now,
                )
            )
            cleanMembers.forEach { db.bots().promote(it, Persistence.SAVED, now) }
        }
        return groupId
    }

    /** Updates group chat title and participant roster. */
    suspend fun updateGroupMembers(chatId: String, title: String, memberBotIds: List<String>) {
        val chat = db.chats().get(chatId) ?: return
        if (!chat.isGroup) return
        val cleanMembers = memberBotIds.distinct().take(5)
        if (cleanMembers.isEmpty()) return
        val now = System.currentTimeMillis()
        db.chats().update(chat.copy(title = title.trim().take(50), memberIds = cleanMembers.joinToString(",")))
        cleanMembers.forEach { db.bots().promote(it, Persistence.SAVED, now) }
    }

    suspend fun sendDirectMessage(
        chatId: String,
        text: String,
        imagePath: String?,
        replyToMsgId: String? = null,
        sharedPostId: String? = null,
    ) {
        val clean = text.trim().take(1000)
        if (clean.isBlank() && imagePath.isNullOrBlank() && sharedPostId == null) return
        val chat = db.chats().get(chatId) ?: return
        val now = System.currentTimeMillis()
        val msg = ChatMessageEntity(
            id = "m_" + UUID.randomUUID().toString().replace("-", "").take(18),
            chatId = chatId,
            fromUser = true,
            text = clean,
            imagePath = imagePath,
            replyToMsgId = replyToMsgId,
            sharedPostId = sharedPostId,
            createdAt = now,
        )
        val preview = clean.ifBlank {
            when {
                imagePath != null -> if (MediaStore.isGif(imagePath)) "GIF" else "Фото"
                sharedPostId != null -> "Пост"
                else -> ""
            }
        }.take(120)
        db.withTransaction {
            db.chatMessages().insert(msg)
            db.chats().update(
                chat.copy(
                    status = ChatStatus.ACTIVE,
                    lastMessageText = preview,
                    lastMessageAt = now,
                    unreadCount = 0,
                )
            )
        }
        if (!chat.isGroup) {
            db.bots().promote(chat.botId, Persistence.SAVED, now)
        }
        engine.requestDmReply(chatId)
    }

    suspend fun forwardPostToChat(chatId: String, postId: String, note: String) {
        sendDirectMessage(chatId, note, null, sharedPostId = postId)
    }

    suspend fun toggleMessageReaction(msgId: String, reactionKey: String) {
        val msg = db.chatMessages().get(msgId) ?: return
        val next = if (msg.reaction == reactionKey) null else reactionKey
        db.chatMessages().setReaction(msgId, next)
    }

    /** Deletes the trailing bot turn(s) in [chatId] and immediately requests a fresh reply. */
    suspend fun regenerateLastDm(chatId: String) {
        val chat = db.chats().get(chatId) ?: return
        val recent = db.chatMessages().recent(chatId, 20).asReversed()
        val trailingBot = recent.takeLastWhile { !it.fromUser }
        if (trailingBot.isEmpty()) return
        val ids = trailingBot.map { it.id }
        val remaining = recent.dropLast(trailingBot.size).lastOrNull()
        val preview = remaining?.text?.ifBlank {
            when {
                remaining.imagePath != null -> if (MediaStore.isGif(remaining.imagePath)) "GIF" else "Фото"
                remaining.sharedPostId != null -> "Пост"
                else -> ""
            }
        }?.take(120) ?: ""
        db.withTransaction {
            db.chatMessages().deleteByIds(ids)
            db.chats().update(
                chat.copy(
                    lastMessageText = preview,
                    lastMessageAt = remaining?.createdAt ?: chat.createdAt,
                )
            )
        }
        trailingBot.forEach { media.delete(it.imagePath) }
        engine.requestDmReply(chatId)
    }

    /** Observes all AI-sourced internet photos across bot posts, internet avatars, and DM messages. */
    fun aiMediaItems(): Flow<List<AiMediaItem>> = activeProfileId.flatMapLatest { pid ->
        combine(
            db.posts().observeBotMediaPosts(pid),
            db.bots().observeBotsWithInternetAvatars(pid),
            db.chatMessages().observeBotMediaMessages(pid),
        ) { posts, bots, msgs ->
            val out = ArrayList<AiMediaItem>(posts.size + bots.size + msgs.size)
            posts.forEach { p ->
                val path = p.imagePath ?: return@forEach
                out += AiMediaItem(
                    key = "post:${p.id}",
                    kind = AiMediaKind.POST,
                    targetId = p.id,
                    imagePath = path,
                    remoteUrl = path.takeIf { MediaStore.isRemote(it) },
                    caption = p.text.take(90),
                    createdAt = p.createdAt,
                )
            }
            bots.forEach { b ->
                val displayPath = b.avatarLocal?.takeIf { File(it).exists() } ?: b.avatarUrl ?: return@forEach
                out += AiMediaItem(
                    key = "avatar:${b.id}",
                    kind = AiMediaKind.AVATAR,
                    targetId = b.id,
                    imagePath = displayPath,
                    remoteUrl = b.avatarUrl?.takeIf { MediaStore.isRemote(it) },
                    caption = "${b.name} (@${b.handle})",
                    createdAt = b.lastActiveAt,
                )
            }
            msgs.forEach { m ->
                val path = m.imagePath ?: return@forEach
                out += AiMediaItem(
                    key = "chat:${m.id}",
                    kind = AiMediaKind.CHAT,
                    targetId = m.id,
                    chatId = m.chatId,
                    imagePath = path,
                    remoteUrl = path.takeIf { MediaStore.isRemote(it) },
                    caption = m.text.take(90),
                    createdAt = m.createdAt,
                )
            }
            out.sortedByDescending { it.createdAt }
        }
    }

    /** Deletes the selected AI media items, evicts image caches, and blocklists their remote URLs. */
    suspend fun deleteAiMedia(items: List<AiMediaItem>) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        val localFilesToDelete = mutableListOf<String>()
        val affectedChatIds = items.mapNotNull { if (it.kind == AiMediaKind.CHAT) it.chatId else null }.distinct()
        db.withTransaction {
            for (item in items) {
                item.remoteUrl?.let { world.mediaSearch.blockUrl(it) }
                when (item.kind) {
                    AiMediaKind.POST -> {
                        db.posts().clearImage(item.targetId)
                        localFilesToDelete += item.imagePath
                    }
                    AiMediaKind.AVATAR -> {
                        val bot = db.bots().get(item.targetId)
                        bot?.avatarLocal?.let { localFilesToDelete += it }
                        db.bots().clearAvatar(item.targetId)
                    }
                    AiMediaKind.CHAT -> {
                        db.chatMessages().clearImage(item.targetId)
                        db.chatMessages().deleteIfEmpty(item.targetId)
                        localFilesToDelete += item.imagePath
                    }
                }
            }
            for (cid in affectedChatIds) {
                val chat = db.chats().get(cid) ?: continue
                val last = db.chatMessages().recent(cid, 1).firstOrNull()
                val preview = last?.text?.ifBlank {
                    when {
                        last.imagePath != null -> if (MediaStore.isGif(last.imagePath)) "GIF" else "Фото"
                        last.sharedPostId != null -> "Пост"
                        else -> ""
                    }
                }?.take(120) ?: ""
                db.chats().update(chat.copy(lastMessageText = preview, lastMessageAt = last?.createdAt ?: chat.createdAt))
            }
        }
        localFilesToDelete.forEach { path ->
            if (!MediaStore.isRemote(path) && !MediaStore.isContentUri(path)) {
                media.delete(path)
                runCatching { File(path).delete() }
            }
        }
        media.clearImageCache()
    }

    suspend fun acceptChatRequest(chatId: String) {
        db.chats().accept(chatId)
    }

    suspend fun markChatRead(chatId: String) {
        db.chats().markRead(chatId)
    }

    suspend fun deleteChat(chatId: String) {
        val msgs = db.chatMessages().recent(chatId, 200)
        db.withTransaction {
            db.chatMessages().deleteForChat(chatId)
            db.chats().delete(chatId)
        }
        msgs.forEach { media.delete(it.imagePath) }
    }

    /** Deletes a single user profile and all its isolated bots, posts, chats, follows and notifications. */
    suspend fun deleteProfile(profileId: Long): Long? = withContext(Dispatchers.IO) {
        val target = db.profiles().get(profileId) ?: return@withContext settings.current.activeProfileId.takeIf { it > 0 }
        engine.pauseForReset()
        world.cancelBackgroundMedia()
        val doomedAvatars = db.bots().saved(profileId).mapNotNull { it.avatarLocal }
        val doomedPosts = db.posts().recentByUser(profileId, 500).mapNotNull { it.imagePath }
        val remaining = db.withTransaction {
            db.tasks().deleteAll()
            db.chats().deleteForProfile(profileId)
            db.chatMessages().deleteOrphans()
            db.follows().deleteForProfile(profileId)
            db.botFollowers().deleteForProfile(profileId)
            db.actions().deleteForProfile(profileId)
            db.interests().deleteForProfile(profileId)
            db.notifications().deleteForProfile(profileId)
            db.posts().deleteForProfile(profileId)
            db.bots().deleteForProfile(profileId)
            db.profiles().delete(profileId)
            db.profiles().all()
        }
        var guard = 0
        while (db.posts().deleteOrphans() > 0 && guard < 8) guard++
        db.polls().deleteOrphans()
        db.actions().deleteOrphans()
        db.promotions().deleteOrphans()
        avatars.deleteLocal(doomedAvatars)
        doomedPosts.forEach { media.delete(it) }
        media.delete(target.avatarPath)
        media.delete(target.bannerPath)
        media.clearImageCache()
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        world.invalidateTrends()

        val next = remaining.firstOrNull()
        if (next != null) {
            settings.update { s ->
                val cleaned = s.profilePrefs - profileId
                if (s.activeProfileId == profileId) {
                    s.copy(profilePrefs = cleaned).switchToProfile(next.id, resetToDefaults = false)
                } else {
                    s.copy(profilePrefs = cleaned)
                }
            }
            engine.resumeAfterReset()
            engine.onProfileSwitched(next.id)
            next.id
        } else {
            settings.update { s -> s.copy(activeProfileId = 0, profilePrefs = emptyMap()) }
            engine.resumeAfterReset()
            null
        }
    }

    /** Deletes all personas and their content, keeps profiles and user posts, wipes cached bot images/avatars, then rebuilds. */
    suspend fun resetWorld() = withContext(Dispatchers.IO) {
        engine.pauseForReset()
        world.cancelBackgroundMedia()
        db.withTransaction {
            db.tasks().deleteAll()
            db.chats().deleteAll()
            db.chatMessages().deleteOrphans()
            db.posts().deleteBotPosts()
            db.bots().deleteAll()
            db.notifications().deleteAll()
            db.profiles().all().forEach {
                db.follows().deleteForProfile(it.id)
                db.botFollowers().deleteForProfile(it.id)
                db.profiles().update(it.copy(followers = 0, following = 0))
            }
        }
        var guard = 0
        while (db.posts().deleteOrphans() > 0 && guard < 8) guard++
        db.polls().deleteOrphans()
        db.actions().deleteOrphans()
        db.promotions().deleteOrphans()
        media.deleteAvatars()
        media.clearImageCache()
        world.mediaSearch.clearHistory()
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        world.invalidateTrends()
        engine.resumeAfterReset()
        engine.startGenesis()
    }

    /** Removes every profile, bot, post, chat, notification, local media file, cached images and per-profile setting, returning to onboarding. */
    suspend fun resetAll() = withContext(Dispatchers.IO) {
        engine.pauseForReset()
        world.cancelBackgroundMedia()
        db.clearAllTables()
        media.deleteAll()
        world.mediaSearch.clearHistory()
        world.mediaSearch.clearBlockedUrls()
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        world.invalidateTrends()
        settings.update { old ->
            ai.silksocial.app.data.settings.AppSettings(uiLanguage = old.uiLanguage)
        }
    }
}
