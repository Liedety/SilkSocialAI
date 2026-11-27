package ai.silksocial.app.sim

import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.LlmException
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.TaskEntity
import ai.silksocial.app.data.db.TaskKind
import ai.silksocial.app.data.settings.BackgroundMode
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class GenesisSnapshot(val core: Int, val coreTarget: Int, val feed: Int, val feedTarget: Int, val threads: Int, val threadsTarget: Int)

/**
 * Orchestrates the world: a single loop that runs while a holder (UI, foreground service or
 * periodic worker) is active, executes queued AI tasks and advances numeric promotions.
 */
class SimulationEngine(private val w: World) {
    val queue = TaskQueue(w.db.tasks())
    val chats = ChatEngine(w)
    private val actions = BotActions(w, queue)
    private val feed = FeedGenerator(w)
    private val conversations = ConversationEngine(w, actions)
    private val promotions = PromotionEngine(w, queue, actions)
    private val gc = WorldGc(w)

    private val holders = mutableSetOf<String>()
    private val bioRequested = mutableSetOf<String>()
    private var loopJob: Job? = null
    private var lastTick = 0L
    private var lastGc = 0L
    private var lastOrganic = System.currentTimeMillis()
    private var organicCarry = 0.0
    private var latePostCarry = 0.0
    private var dmCarry = 0.65

    private val _feedLoading = MutableStateFlow(false)
    val feedLoading: StateFlow<Boolean> = _feedLoading
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    private val _loadingThreads = MutableStateFlow<Set<String>>(emptySet())
    val loadingThreads: StateFlow<Set<String>> = _loadingThreads
    val typingChats: StateFlow<Set<String>> = chats.typingChats
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    companion object {
        const val CORE_PAGES = 1
        const val HOLDER_UI = "ui"
        const val HOLDER_SERVICE = "service"
        const val HOLDER_WORKER = "worker"
        private const val TAG = "SilkSocial"
    }

    @Synchronized
    fun acquire(holder: String) {
        holders += holder
        if (loopJob?.isActive == true) return
        loopJob = w.scope.launch {
            queue.resetRunning()
            queue.wakeKey("feed_page")
            queue.wakeKey("feed_prepend")
            queue.run(
                parallel = 3,
                handler = ::handle,
                onIdle = ::maybeTick,
                shouldStop = { synchronized(this@SimulationEngine) { holders.isEmpty() } },
                onError = ::onTaskError,
            )
        }
    }

    @Synchronized
    fun release(holder: String) {
        holders -= holder
        if (holders.isEmpty()) {
            loopJob?.cancel()
            loopJob = null
        }
    }

    fun isHeld(holder: String) = synchronized(this) { holder in holders }

    /** Cancels any active simulation loop and waits briefly for in-flight AI generation to stop before reset. */
    suspend fun pauseForReset() {
        val oldJob = synchronized(this) {
            val j = loopJob
            loopJob = null
            synchronized(bioRequested) { bioRequested.clear() }
            j
        }
        oldJob?.cancel()
        if (oldJob != null) {
            withTimeoutOrNull(2_000L) { oldJob.cancelAndJoin() }
        }
        _feedLoading.value = false
        _refreshing.value = false
        _loadingThreads.value = emptySet()
        _lastError.value = null
        w.ai.resetCooldown()
    }

    /** Restarts the loop after a reset if at least one holder (e.g. UI) is active. */
    @Synchronized
    fun resumeAfterReset() {
        if (holders.isEmpty() || loopJob?.isActive == true) return
        loopJob = w.scope.launch {
            queue.resetRunning()
            queue.run(
                parallel = 3,
                handler = ::handle,
                onIdle = ::maybeTick,
                shouldStop = { synchronized(this@SimulationEngine) { holders.isEmpty() } },
                onError = ::onTaskError,
            )
        }
    }

    private fun onTaskError(t: TaskEntity, e: Throwable) {
        val msg = "${t.kind}: ${e.message ?: e.javaClass.simpleName}".take(240)
        Log.w(TAG, "Task failed (attempt ${t.attempts}): $msg")
        if (t.dedupeKey == "feed_prepend" || t.dedupeKey == "following") {
            _refreshing.value = false
        }
        // Never flash noisy HTTP 429 error banners while automatic rate-limit retries remain;
        // free models recover cleanly in the background.
        if (e is LlmException && e.isRateLimit) {
            if (w.ai.isRateSensitive() || t.attempts < TaskQueue.MAX_RATE_LIMIT_ATTEMPTS) {
                return
            }
        }
        // Only surface persistent or hard HTTP/API errors; transient parse hiccups retry silently.
        val isHard = e is LlmException
        val isUserFacingTask = t.kind in setOf(TaskKind.FEED_PAGE, TaskKind.CORE_BOTS, TaskKind.THREAD_REPLIES, TaskKind.USER_POST_REPLIES, TaskKind.DM_REPLY)
        if (isHard || (isUserFacingTask && t.attempts >= 1)) {
            _lastError.value = msg
        }
    }

    /** Runs for up to [maxMs] for periodic background work, returning early when idle. */
    suspend fun runBatch(maxMs: Long) {
        acquire(HOLDER_WORKER)
        try {
            val deadline = System.currentTimeMillis() + maxMs
            var idleRounds = 0
            while (System.currentTimeMillis() < deadline) {
                delay(5_000)
                val pending = w.db.tasks().countKind(TaskKind.USER_POST_REPLIES) + w.db.tasks().countKind(TaskKind.REPLY_BACK) +
                    w.db.tasks().countKind(TaskKind.RATE_POST) + w.db.tasks().countKind(TaskKind.ORGANIC_POSTS)
                val active = w.db.promotions().active().isNotEmpty()
                idleRounds = if (pending == 0 && !active && w.ai.status.value.busy == 0) idleRounds + 1 else 0
                if (idleRounds >= 2) break
            }
        } finally {
            release(HOLDER_WORKER)
        }
    }

    private suspend fun maybeTick() {
        val now = System.currentTimeMillis()
        val prependActive = queue.exists("feed_prepend")
        _feedLoading.value = queue.exists("feed_page") || prependActive
        if (_refreshing.value && !prependActive && !queue.exists("following")) {
            _refreshing.value = false
        }
        if (now - lastTick < 5_000) return
        lastTick = now
        runCatching { tick(now) }.onFailure { Log.w(TAG, "tick failed: ${it.message}") }
    }

    private suspend fun tick(now: Long) {
        promotions.advance(now)
        val s = w.settings
        if (!s.onboardingDone || !w.ai.isConfigured()) return
        val profile = w.activeProfile() ?: return
        val pid = profile.id

        // Organic activity of saved personas. Only produced while someone can see it and the buffer of
        // unseen posts is low, so no tokens are spent on posts nobody will scroll to.
        val uiOpen = isHeld(HOLDER_UI) || (isHeld(HOLDER_SERVICE) && s.backgroundMode == BackgroundMode.REALTIME)
        val freeBusy = w.ai.isRateSensitive(s) && (queue.exists("feed_page") || queue.exists("feed_prepend") || w.ai.status.value.busy > 0)
        val hours = ((now - lastOrganic).coerceAtMost(3 * 3_600_000L)) / 3_600_000.0
        lastOrganic = now
        organicCarry = (organicCarry + hours * s.worldPostsPerHour).coerceAtMost(6.0)
        if (uiOpen && !freeBusy && organicCarry >= 3 && w.db.bots().countByLevel(pid, ai.silksocial.app.data.db.Persistence.SAVED) > 0 &&
            w.db.posts().bufferedUnseenBotRoots(pid, 6).size < 4
        ) {
            val n = organicCarry.toInt().coerceAtMost(3)
            if (queue.enqueue(TaskKind.ORGANIC_POSTS, "organic", priority = 20) { put("count", n) }) organicCarry -= n
        }

        // Occasional late organic engagement on older user posts (so older posts stay alive).
        if (s.worldPostsPerHour > 0 && uiOpen) {
            latePostCarry += hours * (s.worldPostsPerHour * 0.25).coerceIn(1.0, 6.0)
            if (latePostCarry >= 1.0) {
                latePostCarry -= 1.0
                val older = w.db.posts().olderUserPosts(pid, now - 90_000L, 5)
                    .filter { it.generatedReplies < s.maxAiRepliesPerPost.coerceAtLeast(15) }
                val pick = older.randomOrNull(w.rnd)
                if (pick != null) {
                    val replyCount = if (w.rnd.nextFloat() < 0.75f) 1 else 2
                    val lateLikes = w.rnd.nextInt(1, 5)
                    val lateViews = lateLikes * w.rnd.nextInt(8, 25)
                    w.db.posts().addCounters(pick.id, likes = lateLikes, replies = replyCount, views = lateViews)
                    val actor = w.db.bots().random(pid, 1).firstOrNull()
                    if (actor != null) {
                        w.db.bots().promote(actor.id, ai.silksocial.app.data.db.Persistence.REFERENCED, now)
                        w.notifications.push(
                            pick.profileId,
                            ai.silksocial.app.data.db.NotifKind.LIKE,
                            "like:${pick.id}",
                            pick.id,
                            null,
                            listOf(actor.id),
                            lateLikes,
                        )
                    }
                    queue.enqueue(TaskKind.USER_POST_REPLIES, "late:${pick.id}:${now / 60_000L}", priority = 35) {
                        put("postId", pick.id); put("count", replyCount)
                    }
                }
            }
        }

        // Spontaneous bot DMs in active chats + new grounded message requests based on dmIncomingRate setting.
        val dmPerHour = when (s.dmIncomingRate.coerceIn(0, 3)) {
            1 -> 2.5
            2 -> 6.0
            3 -> 14.0
            else -> 0.0
        }
        if (!freeBusy && dmPerHour > 0.0) {
            dmCarry += hours * dmPerHour
            if (dmCarry >= 1.0) {
                val hasActiveChats = w.db.chats().activeChats(pid).isNotEmpty()
                val hasBots = w.db.bots().recent(pid, 4).size >= 2
                val enqueued = if (hasActiveChats && (w.rnd.nextFloat() < 0.65f || !hasBots)) {
                    queue.enqueue(TaskKind.DM_PROACTIVE, "dm_pro:${pid}:${now / 60_000L}", priority = 26) { put("pid", pid.toInt()) }
                } else if (hasBots) {
                    queue.enqueue(TaskKind.DM_INCOMING, "dm_in:${pid}:${now / 90_000L}", priority = 25) { put("pid", pid.toInt()) }
                } else {
                    false
                }
                if (enqueued) dmCarry -= 1.0
            }
        }

        // Keep one page ready while the app is open or in real time mode.
        val keepBuffer = isHeld(HOLDER_UI) || (isHeld(HOLDER_SERVICE) && s.backgroundMode == BackgroundMode.REALTIME)
        val minBuffer = if (w.ai.isRateSensitive(s)) 2 else s.botsPerPage
        if (keepBuffer && w.db.posts().unseenFeedCount(pid) < minBuffer) requestFeedPage()

        if (now - lastGc > 10 * 60_000L) {
            lastGc = now
            gc.run(now)
        }
    }

    private fun markThreadLoading(postId: String, loading: Boolean) {
        _loadingThreads.value = if (loading) _loadingThreads.value + postId else _loadingThreads.value - postId
    }

    private suspend fun handle(task: TaskEntity, p: JsonObject) {
        val s = w.settings
        fun str(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull
        fun int(k: String) = (p[k] as? JsonPrimitive)?.intOrNull
        fun bool(k: String) = (p[k] as? JsonPrimitive)?.booleanOrNull ?: false
        fun list(k: String) = runCatching { p[k]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull() ?: emptyList()

        val postId = str("postId")
        val isThreadTask = task.kind == TaskKind.THREAD_REPLIES || task.kind == TaskKind.USER_POST_REPLIES
        if (isThreadTask && postId != null) markThreadLoading(postId, true)
        try {
            when (task.kind) {
                TaskKind.FEED_PAGE -> {
                    feed.generatePage(
                        count = int("count") ?: s.botsPerPage,
                        saved = bool("saved"),
                        prepend = bool("prepend"),
                        replaceFeed = bool("replaceFeed"),
                    )
                    if (bool("prepend")) _refreshing.value = false
                }
                TaskKind.CORE_BOTS -> feed.generatePage(int("count") ?: 6, saved = false, prepend = false)
                TaskKind.FOLLOWING_POSTS -> {
                    val profile = w.activeProfile() ?: return
                    val ids = w.db.follows().followedIds(profile.id)
                    val bots = w.db.bots().getMany(ids).sortedBy { it.lastActiveAt }.take(5)
                    feed.organicPosts(bots, intoFeed = false)
                    _refreshing.value = false
                }
                TaskKind.ORGANIC_POSTS -> {
                    val pid = w.activeProfile()?.id ?: return
                    val bots = w.db.bots().random(pid, int("count") ?: 3, ai.silksocial.app.data.db.Persistence.SAVED)
                    feed.organicPosts(bots, intoFeed = false)
                }
                TaskKind.THREAD_REPLIES -> conversations.threadReplies(postId ?: return, int("count") ?: 4)
                TaskKind.USER_POST_REPLIES -> conversations.userPostReplies(postId ?: return, int("count") ?: 3, list("mentions"))
                TaskKind.REPLY_BACK -> conversations.replyBack(str("replyId") ?: return, list("mentions"), bool("author"))
                TaskKind.RATE_POST -> promotions.ratePost(postId ?: return, task.attempts)
                TaskKind.DESCRIBE_IMAGE -> {
                    val id = postId ?: return
                    runCatching { promotions.describeImage(id) }.onFailure {
                        Log.w(TAG, "describeImage failed, falling back to rate_post: ${it.message}")
                        queue.enqueue(TaskKind.RATE_POST, "rate:$id", priority = 80) { put("postId", id) }
                    }
                }
                TaskKind.DM_REPLY -> chats.replyToChat(str("chatId") ?: return)
                TaskKind.DM_INCOMING -> {
                    val targetPid = w.activeProfile()?.id ?: return
                    if (!chats.sendIncomingDm(targetPid)) chats.sendProactiveFollowUp(targetPid)
                }
                TaskKind.DM_PROACTIVE -> {
                    val targetPid = w.activeProfile()?.id ?: return
                    if (!chats.sendProactiveFollowUp(targetPid)) chats.sendIncomingDm(targetPid)
                }
                TaskKind.QUOTE_USER_POST -> conversations.quoteUserPost(postId ?: return)
                TaskKind.GROUP_CHAT_BANTER -> {
                    val cid = str("chatId") ?: return
                    w.db.chats().get(cid)?.let { chats.replyToGroupChat(it, proactive = true) }
                }
                TaskKind.DM_OPENER -> {
                    val pid = (p["pid"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return
                    val reason = runCatching { ai.silksocial.app.ai.DmReason.valueOf(str("reason") ?: "") }
                        .getOrDefault(ai.silksocial.app.ai.DmReason.SAME_INTERESTS)
                    chats.sendOpener(pid, str("botId"), reason, str("context") ?: "", str("postId"))
                }
                TaskKind.BOT_BIO -> generateBotBio(str("botId") ?: return)
            }
            _lastError.value = null
        } finally {
            if (isThreadTask && postId != null) markThreadLoading(postId, false)
        }
    }

    // ---- Public hooks -------------------------------------------------------------------

    fun requestFeedPage(prepend: Boolean = false, saved: Boolean = false) {
        w.scope.launch {
            val key = if (prepend) "feed_prepend" else "feed_page"
            val added = queue.enqueue(TaskKind.FEED_PAGE, key, priority = if (prepend) 95 else 90) {
                put("count", w.settings.botsPerPage); put("prepend", prepend); put("saved", saved)
            }
            if (!added) queue.wakeKey(key)
            _feedLoading.value = true
        }
    }

    private suspend fun generateBotBio(botId: String) {
        val bot = w.db.bots().get(botId) ?: return
        if (bot.bio.isNotBlank()) return
        val profile = w.db.profiles().get(bot.ownerProfileId) ?: w.activeProfile()
        val ctx = w.promptContext(profile)
        val recent = w.db.posts().recentByBot(botId, 3).map { it.text }
        val raw = w.ai.text(
            Prompts.system(ctx),
            Prompts.botBio(ctx, w.existingPersona(bot, false), recent),
            json = true,
            maxTokens = 180,
        )
        val obj = JsonExtract.firstObject(raw)
        val bio = w.cleanText(obj?.str("bio") ?: "", 160)
        if (bio.isNotBlank()) w.db.bots().setBio(botId, bio)
    }

    /** Lazily generates a bot's profile bio only when the user actually opens their profile. */
    fun onBotProfileOpened(botId: String) {
        synchronized(bioRequested) {
            if (!bioRequested.add(botId)) return
        }
        w.scope.launch {
            val bot = w.db.bots().get(botId) ?: return@launch
            if (bot.bio.isNotBlank()) return@launch
            queue.enqueue(TaskKind.BOT_BIO, "bio:$botId", priority = 94) {
                put("botId", botId)
            }
        }
    }

    fun requestDmReply(chatId: String) {
        w.scope.launch {
            w.db.tasks().deleteByKeys(listOf("dm_reply:$chatId"))
            queue.enqueue(TaskKind.DM_REPLY, "dm_reply:$chatId", priority = 98) {
                put("chatId", chatId)
            }
        }
    }

    /**
     * Pull-to-refresh on "For you": replaces all current feed posts with buffered unseen posts
     * immediately if available, or generates a brand-new page and clears old slots once ready.
     */
    fun refreshForYou() {
        w.scope.launch {
            _refreshing.value = true
            w.ai.resetCooldown()
            val pid = w.activeProfile()?.id ?: w.settings.activeProfileId
            val buffered = w.db.posts().bufferedUnseenBotRoots(pid, w.settings.botsPerPage)
            if (buffered.size >= 2) {
                w.db.posts().clearFeedSlots(pid)
                feed.assignSlots(pid, buffered.map { it.id }, prepend = true)
                _refreshing.value = false
                requestFeedPage(prepend = false)
            } else {
                w.db.tasks().deleteByKeys(listOf("feed_prepend"))
                queue.enqueue(TaskKind.FEED_PAGE, "feed_prepend", priority = 96) {
                    put("count", w.settings.botsPerPage)
                    put("prepend", true)
                    put("replaceFeed", true)
                }
                _feedLoading.value = true
            }
        }
    }

    /** Clears pending feed tasks and requests a clean feed tailored to the newly selected profile. */
    fun onProfileSwitched(profileId: Long = w.settings.activeProfileId) {
        _lastError.value = null
        _refreshing.value = false
        w.invalidateTrends()
        w.scope.launch {
            val pid = if (profileId > 0) profileId else (w.activeProfile()?.id ?: return@launch)
            w.db.tasks().deleteByKeys(listOf("feed_page", "feed_prepend", "following", "organic"))
            w.db.posts().clearFeedSlots(pid)
            requestFeedPage(prepend = false, saved = false)
        }
    }

    fun refreshFollowing() {
        w.scope.launch {
            _refreshing.value = true
            val profile = w.activeProfile()
            val followed = profile?.let { w.db.follows().followedIds(it.id) } ?: emptyList()
            if (followed.isEmpty()) {
                _refreshing.value = false
                return@launch
            }
            val ok = queue.enqueue(TaskKind.FOLLOWING_POSTS, "following", priority = 90) {}
            if (!ok) queue.wake()
        }
    }

    fun requestFollowingPosts() {
        w.scope.launch { queue.enqueue(TaskKind.FOLLOWING_POSTS, "following", priority = 85) {} }
    }

    /**
     * Generates (more) replies when the user opens ANY thread (both bot posts and their own posts)
     * or taps "Show more replies". Immediately marks the thread as loading for crisp UI feedback.
     */
    fun onThreadOpened(post: PostEntity, more: Boolean = false) {
        w.scope.launch {
            // Counters can drift (replies cleaned up, tasks dropped on a profile switch): heal before deciding.
            w.db.posts().resyncGenerated(post.id)
            val fresh = w.db.posts().get(post.id) ?: return@launch
            val cap = if (more) fresh.replies.coerceAtMost(60) else fresh.replies.coerceAtMost(w.settings.maxAiRepliesPerPost)
            val missing = cap - fresh.generatedReplies
            if (missing <= 0) return@launch
            val count = missing.coerceAtMost(if (more) 6 else 5)
            val isUserRoot = fresh.authorKind == AuthorKind.USER && fresh.replyToId == null
            val kind = if (isUserRoot) TaskKind.USER_POST_REPLIES else TaskKind.THREAD_REPLIES
            val baseKey = "thread:${fresh.id}:${fresh.generatedReplies}"
            if (more) {
                w.ai.resetCooldown()
                w.db.tasks().deleteByKeys(listOf(baseKey))
            }
            val key = if (more) "thread:${fresh.id}:m:${System.currentTimeMillis() / 1000L}" else baseKey
            markThreadLoading(fresh.id, true)
            val added = queue.enqueue(kind, key, priority = if (more) 96 else 92) {
                put("postId", fresh.id); put("count", count)
            }
            if (added && isUserRoot) {
                val promo = w.db.promotions().get(fresh.id)
                if (promo != null) {
                    w.db.promotions().update(
                        promo.copy(aiRepliesRequested = (promo.aiRepliesRequested + count).coerceAtMost(promo.aiReplies.coerceAtLeast(promo.aiRepliesRequested + count)))
                    )
                }
            }
            if (!added) {
                queue.wakeKey(key)
                if (!queue.exists(key)) markThreadLoading(fresh.id, false)
            }
        }
    }

    suspend fun onUserPost(post: PostEntity) {
        if (post.imagePath != null) {
            queue.enqueue(TaskKind.DESCRIBE_IMAGE, "img:${post.id}", priority = 80) { put("postId", post.id) }
        } else {
            queue.enqueue(TaskKind.RATE_POST, "rate:${post.id}", priority = 80) { put("postId", post.id) }
        }
    }

    suspend fun onUserReply(reply: PostEntity, mentions: List<String>, followers: Int) {
        val authorAnswers = w.rnd.nextFloat() < w.settings.replyBackChance
        val delayMs = w.rnd.nextLong(2_000, 10_000)
        queue.enqueue(TaskKind.REPLY_BACK, "rb:${reply.id}", priority = 75, delayMs = delayMs) {
            put("replyId", reply.id); put("author", authorAnswers)
            putJsonArray("mentions") { mentions.forEach { add(JsonPrimitive(it)) } }
        }
        promotions.startReplyPromotion(reply, followers)
    }

    suspend fun startGenesis() {
        val batch = w.settings.botsPerPage.coerceIn(2, 6)
        repeat(CORE_PAGES) { i ->
            queue.enqueue(TaskKind.CORE_BOTS, "core_$i", priority = 100 - i) { put("count", batch) }
        }
        queue.enqueue(TaskKind.FEED_PAGE, "feed_page", priority = 90) {
            put("count", w.settings.botsPerPage.coerceIn(2, 12)); put("prepend", false)
        }
    }

    suspend fun genesisSnapshot(): GenesisSnapshot {
        val pid = w.activeProfile()?.id ?: w.settings.activeProfileId
        val batch = w.settings.botsPerPage.coerceIn(2, 6)
        val core = w.db.bots().countForProfile(pid)
        val feedCount = w.db.posts().feedCount(pid)
        val coreTarget = CORE_PAGES * batch
        return GenesisSnapshot(core, coreTarget, feedCount, coreTarget + w.settings.botsPerPage.coerceIn(2, 12), 0, 0)
    }

    fun clearError() { _lastError.value = null }

    fun retryNow() {
        _lastError.value = null
        w.ai.resetCooldown()
        w.scope.launch {
            queue.rescheduleAllNow()
            val pid = w.activeProfile()?.id ?: w.settings.activeProfileId
            if (w.db.posts().feedCount(pid) == 0) {
                startGenesis()
            } else {
                requestFeedPage()
            }
        }
    }
}
