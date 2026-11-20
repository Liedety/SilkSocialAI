package ai.silksocial.app.data.repo

import ai.silksocial.app.data.db.ActionKind
import ai.silksocial.app.data.db.AppDatabase
import ai.silksocial.app.data.db.AuthorKind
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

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
    fun userPosts(profileId: Long) = activeProfileId.flatMapLatest { db.posts().observeUserPosts(profileId) }
    fun userReplies(profileId: Long) = db.posts().observeUserReplies(profileId)
    fun userLikes(profileId: Long) = db.posts().observeLiked(profileId)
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
        db.interests().deleteForProfile(id)
        db.profiles().get(id)?.let { p ->
            world.addInterests(id, Topics.classify(p.bio), InterestModel.W_BIO)
        }
        engine.onProfileSwitched(id)
    }

    // ---- Interactions -----------------------------------------------------------------------

    private suspend fun saveAuthor(post: PostEntity) {
        if (post.authorKind != AuthorKind.BOT) return
        db.bots().promote(post.authorId, Persistence.SAVED)
        scope.launch { avatars.persist(post.authorId) }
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
        scope.launch { avatars.persist(botId) }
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

    /** Publishes a post or a reply by the active profile and starts the simulation reaction. */
    suspend fun publish(text: String, imagePath: String?, pollOptions: List<String>, pollHours: Int, replyTo: PostEntity?): PostEntity? {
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
        }
        world.addInterests(profile.id, tags, InterestModel.W_OWN_HASHTAG)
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

    suspend fun sendDirectMessage(chatId: String, text: String, imagePath: String?) {
        val clean = text.trim().take(1000)
        if (clean.isBlank() && imagePath.isNullOrBlank()) return
        val chat = db.chats().get(chatId) ?: return
        val now = System.currentTimeMillis()
        val msg = ChatMessageEntity(
            id = "m_" + java.util.UUID.randomUUID().toString().replace("-", "").take(18),
            chatId = chatId,
            fromUser = true,
            text = clean,
            imagePath = imagePath,
            createdAt = now,
        )
        db.withTransaction {
            db.chatMessages().insert(msg)
            db.chats().update(
                chat.copy(
                    status = ChatStatus.ACTIVE,
                    lastMessageText = clean.ifBlank { if (MediaStore.isGif(imagePath)) "GIF" else "Фото" }.take(120),
                    lastMessageAt = now,
                    unreadCount = 0,
                )
            )
        }
        db.bots().promote(chat.botId, Persistence.SAVED, now)
        engine.requestDmReply(chatId)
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
        media.delete(target.avatarPath)
        media.delete(target.bannerPath)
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

    /** Deletes all personas and their content, keeps profiles and user posts, then rebuilds. */
    suspend fun resetWorld() = withContext(Dispatchers.IO) {
        engine.pauseForReset()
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
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        world.invalidateTrends()
        engine.resumeAfterReset()
        engine.startGenesis()
    }

    /** Removes every profile, bot, post, chat, notification, local media file and per-profile setting, returning to onboarding. */
    suspend fun resetAll() = withContext(Dispatchers.IO) {
        engine.pauseForReset()
        db.clearAllTables()
        media.deleteAll()
        postCache.clear()
        repliesCache.clear()
        ancestorsCache.clear()
        world.invalidateTrends()
        settings.update { old ->
            ai.silksocial.app.data.settings.AppSettings(uiLanguage = old.uiLanguage)
        }
    }
}
