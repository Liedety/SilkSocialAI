package ai.silksocial.app.sim

import ai.silksocial.app.ai.DmHistoryLine
import ai.silksocial.app.ai.DmReason
import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.str
import ai.silksocial.app.ai.strList
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.BotFollowerEntity
import ai.silksocial.app.data.db.ChatEntity
import ai.silksocial.app.data.db.ChatMessageEntity
import ai.silksocial.app.data.db.ChatStatus
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.data.settings.AiPurpose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/** Handles 1-on-1 & group DM replies (with Vision + optional reaction images), proactive follow-ups, and grounded message requests. */
class ChatEngine(private val w: World) {
    private val _typingChats = MutableStateFlow<Set<String>>(emptySet())
    val typingChats: StateFlow<Set<String>> = _typingChats

    @Volatile var openChatId: String? = null

    private fun setTyping(chatId: String, typing: Boolean) {
        _typingChats.value = if (typing) _typingChats.value + chatId else _typingChats.value - chatId
    }

    private fun newMsgId() = "m_" + UUID.randomUUID().toString().replace("-", "").take(18)

    private suspend fun historyLines(
        recent: List<ChatMessageEntity>,
        botNames: Map<String, String> = emptyMap(),
    ): List<DmHistoryLine> {
        val byId = recent.associateBy { it.id }
        val sharedCache = mutableMapOf<String, String>()
        val botHandleCache = mutableMapOf<String, String>()
        return recent.map { m ->
            val imgDesc = when {
                !m.imageDescription.isNullOrBlank() -> m.imageDescription
                m.imagePath != null -> "contents unknown, do not guess"
                else -> null
            }
            val replySnippet = m.replyToMsgId?.let { rid ->
                val target = byId[rid] ?: w.db.chatMessages().get(rid)
                target?.text?.ifBlank { "[image]" }?.take(70)
            }
            val sharedSummary = m.sharedPostId?.let { pid ->
                sharedCache.getOrPut(pid) {
                    val p = w.db.posts().get(pid)
                    if (p == null) "" else {
                        val handle = if (p.authorKind == AuthorKind.USER) {
                            w.db.profiles().get(p.profileId)?.handle ?: "user"
                        } else {
                            botHandleCache.getOrPut(p.authorId) {
                                w.db.bots().get(p.authorId)?.handle ?: "bot"
                            }
                        }
                        "@$handle: ${p.text.take(90)}"
                    }
                }.ifBlank { null }
            }
            val senderName = if (!m.fromUser && m.senderBotId != null) botNames[m.senderBotId] else null
            DmHistoryLine(
                fromUser = m.fromUser,
                text = m.text,
                imageDescription = imgDesc,
                senderName = senderName,
                replyToSnippet = replySnippet,
                sharedPostSummary = sharedSummary,
            )
        }
    }

    private suspend fun describeUserImages(recent: MutableList<ChatMessageEntity>, botLanguage: String) {
        if (!w.ai.visionAvailable()) return
        for (idx in recent.indices) {
            val m = recent[idx]
            if (m.fromUser && m.imagePath != null && m.imageDescription.isNullOrBlank()) {
                runCatching {
                    val b64 = w.media.base64ForVision(m.imagePath)
                    if (b64 != null) {
                        val desc = w.ai.vision(Prompts.visionSystem(botLanguage), Prompts.VISION_USER, b64)
                        val clean = JsonExtract.clean(desc).take(600)
                        if (clean.isNotBlank()) {
                            w.db.chatMessages().setImageDescription(m.id, clean)
                            recent[idx] = m.copy(imageDescription = clean)
                        }
                    }
                }
            }
        }
    }

    private fun extractDmTexts(raw: String, obj: JsonObject?, bot: BotEntity): List<String> {
        val ownNames = listOf(bot.name, bot.handle)
        return buildList {
            obj?.strList("messages")?.forEach { add(w.cleanText(it, 800, ownNames)) }
            if (isEmpty()) {
                val single = obj?.str("text") ?: obj?.str("message") ?: obj?.str("reply")
                    ?: if (obj == null) w.cleanText(raw, 600, ownNames) else ""
                if (single.isNotBlank() && !single.trimStart().startsWith("{")) add(single)
            }
        }.filter { TextGuard.isValidDm(it) }.distinct().take(2)
    }

    private suspend fun resolveDmImage(obj: JsonObject?, allowImg: Boolean, chance: Float): Pair<String, String>? {
        if (!allowImg || obj == null) return null
        val raw = obj.str("image_query") ?: return null
        val imgQuery = MediaSearch.cleanQuery(raw, maxWords = 4)
        if (imgQuery.isBlank() || w.rnd.nextFloat() >= chance) return null
        val s = w.settings
        val preferGif = imgQuery.contains("gif", true) || imgQuery.contains("meme", true)
        val url = w.mediaSearch.findTopicImage(
            imgQuery,
            s.imageSourceMode,
            s.customImageSites,
            w.rnd,
            preferGif = preferGif,
            localFolderUri = s.localImageFolderUri,
        ) ?: return null
        return url to imgQuery
    }

    private suspend fun deliverBotMessages(
        chatId: String,
        bot: BotEntity,
        texts: List<String>,
        image: Pair<String, String>?,
        startedAt: Long,
        targetDelayMs: Long,
    ): String {
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed < targetDelayMs) delay(targetDelayMs - elapsed)

        val imageUrl = image?.first
        val imgQuery = image?.second
        val isCurrentlyOpen = openChatId == chatId
        var lastPreview = ""
        var lastTime = System.currentTimeMillis()
        texts.forEachIndexed { idx, msgText ->
            if (idx > 0) delay(w.rnd.nextLong(900L, 1_900L))
            val now = System.currentTimeMillis()
            val attachUrl = if (idx == texts.lastIndex) imageUrl else null
            w.db.chatMessages().insert(
                ChatMessageEntity(
                    id = newMsgId(),
                    chatId = chatId,
                    fromUser = false,
                    text = msgText,
                    imagePath = attachUrl,
                    imageDescription = if (attachUrl != null) imgQuery else null,
                    createdAt = now,
                )
            )
            lastPreview = msgText
            lastTime = now
        }

        val latestChat = w.db.chats().get(chatId) ?: return lastPreview
        w.db.chats().update(
            latestChat.copy(
                lastMessageText = lastPreview.ifBlank { if (imageUrl != null) "Фото" else "" }.take(120),
                lastMessageAt = lastTime,
                unreadCount = if (isCurrentlyOpen) 0 else latestChat.unreadCount + texts.size,
            )
        )
        w.db.bots().promote(bot.id, Persistence.SAVED, lastTime)
        if (!isCurrentlyOpen) {
            w.notifications.push(latestChat.profileId, NotifKind.DM, "dm:$chatId", null, null, listOf(bot.id))
        }
        return lastPreview
    }

    /** Generates a realistic bot response in [chatId], overlapping LLM latency with human-like typing delay. */
    suspend fun replyToChat(chatId: String) {
        val chat = w.db.chats().get(chatId) ?: return
        if (chat.isGroup) {
            replyToGroupChat(chat, proactive = false)
            return
        }
        val bot = w.db.bots().get(chat.botId) ?: return
        val profile = w.db.profiles().get(chat.profileId) ?: w.activeProfile()
        val s = w.settings

        setTyping(chatId, true)
        val startedAt = System.currentTimeMillis()
        val targetDelay = if (s.dmInstantReply) 250L else w.rnd.nextLong(2_200L, 6_500L)

        try {
            val recent = w.db.chatMessages().recent(chatId, 16).asReversed().toMutableList()
            describeUserImages(recent, s.botLanguage)

            // What the human asked in their latest messages (send a photo, follow me, ...).
            val lastUserText = recent.takeLastWhile { it.fromUser }.joinToString(" ") { it.text }
            val intents = Intents.detect(lastUserText)

            val ctx = w.promptContext(profile)
            val persona = w.existingPersona(bot, withRecent = false)
            val allowImg = s.botImageShare > 0.01f || Intent.PHOTO in intents
            val raw = w.ai.text(
                Prompts.system(ctx),
                Prompts.dmReply(ctx, persona, historyLines(recent), allowImg, intents),
                json = true,
                maxTokens = 300,
                purpose = AiPurpose.DM,
            )
            val obj = JsonExtract.firstObject(raw)
            val texts = extractDmTexts(raw, obj, bot)
            if (texts.isEmpty()) throw IllegalStateException("Model returned an empty DM")

            val picChance = if (Intent.PHOTO in intents) 1.0f else (s.botImageShare * 1.1f).coerceAtMost(0.55f)
            val image = resolveDmImage(obj, allowImg, picChance)

            val lastPreview = deliverBotMessages(chatId, bot, texts, image, startedAt, targetDelay)

            // "follow me" in DMs: the bot really follows when it agreed.
            val agreedFollow = (obj?.get("follow") as? JsonPrimitive)?.booleanOrNull == true
            if (Intent.FOLLOW in intents && agreedFollow && profile != null) {
                if (w.db.botFollowers().insert(BotFollowerEntity(profile.id, bot.id)) > 0) {
                    w.db.profiles().addFollowers(profile.id, 1)
                    w.notifications.push(profile.id, NotifKind.FOLLOW, "follow:${System.currentTimeMillis() / 3_600_000L}", actorIds = listOf(bot.id))
                }
            }

            // Keep brief DM memory on the bot.
            val lastUserMsg = recent.lastOrNull { it.fromUser }?.text?.take(60) ?: ""
            if (lastUserMsg.isNotBlank()) {
                val note = "DM with user: they wrote \"$lastUserMsg\"; you replied \"${lastPreview.take(60)}\". " + bot.relationNote
                w.db.bots().setRelationNote(bot.id, note.take(400))
            }
        } finally {
            setTyping(chatId, false)
        }
    }

    /** Generates 1-3 characterful turns from participants of a group chat, or proactive group banter. */
    suspend fun replyToGroupChat(chat: ChatEntity, proactive: Boolean = false): Boolean {
        val memberIds = chat.memberIds.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val members = w.db.bots().getMany(memberIds).filter { !it.muted }
        if (members.isEmpty()) return false
        val profile = w.db.profiles().get(chat.profileId) ?: w.activeProfile()
        val s = w.settings

        setTyping(chat.id, true)
        val startedAt = System.currentTimeMillis()
        val targetDelay = when {
            proactive -> if (openChatId == chat.id && !s.dmInstantReply) w.rnd.nextLong(1_800L, 4_200L) else 0L
            s.dmInstantReply -> 250L
            else -> w.rnd.nextLong(1_800L, 4_500L)
        }

        try {
            val recent = w.db.chatMessages().recent(chat.id, 16).asReversed().toMutableList()
            describeUserImages(recent, s.botLanguage)

            val botById = members.associateBy { it.id }
            val botNames = members.associate { it.id to it.name }
            val ctx = w.promptContext(profile)
            val personas = members.map { w.existingPersona(it, withRecent = false) }
            val allowImg = s.botImageShare > 0.01f
            val raw = w.ai.text(
                Prompts.system(ctx),
                Prompts.groupChatReply(
                    ctx = ctx,
                    groupTitle = chat.title.ifBlank { "Group" },
                    members = personas,
                    history = historyLines(recent, botNames),
                    allowImage = allowImg,
                    proactive = proactive,
                ),
                json = true,
                maxTokens = 420,
                purpose = AiPurpose.DM,
            )
            val obj = JsonExtract.firstObject(raw)

            data class Turn(val bot: BotEntity, val text: String, val imgQuery: String?)
            val turns = mutableListOf<Turn>()
            val turnsArr = obj?.get("turns") as? JsonArray
            if (turnsArr != null) {
                for (el in turnsArr) {
                    if (turns.size >= 3) break
                    val item = runCatching { el.jsonObject }.getOrNull() ?: continue
                    val bid = item.str("bot_id")?.trim() ?: ""
                    val speaker = botById[bid]
                        ?: members.firstOrNull {
                            it.name.equals(bid, true) || it.handle.equals(bid.removePrefix("@"), true)
                        }
                        ?: members.random(w.rnd)
                    val clean = w.cleanText(
                        item.str("text") ?: item.str("message") ?: "",
                        500,
                        listOf(speaker.name, speaker.handle),
                    )
                    if (!TextGuard.isValidDm(clean)) continue
                    val iq = if (allowImg) item.str("image_query")?.let { MediaSearch.cleanQuery(it, maxWords = 4) } else null
                    turns += Turn(speaker, clean, iq)
                }
            }
            if (turns.isEmpty() && !proactive) {
                val fallbackSpeaker = members.random(w.rnd)
                extractDmTexts(raw, obj, fallbackSpeaker).take(2).forEach { txt ->
                    turns += Turn(fallbackSpeaker, txt, null)
                }
            }
            if (turns.isEmpty()) {
                if (!proactive) throw IllegalStateException("Model returned empty group reply")
                return false
            }

            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < targetDelay) delay(targetDelay - elapsed)

            val isCurrentlyOpen = openChatId == chat.id
            var lastPreview = ""
            var lastTime = System.currentTimeMillis()
            val speakers = mutableListOf<String>()
            turns.forEachIndexed { idx, turn ->
                if (idx > 0) delay(w.rnd.nextLong(800L, 1_700L))
                val now = System.currentTimeMillis()
                val imageUrl = if (!turn.imgQuery.isNullOrBlank() && w.rnd.nextFloat() < (s.botImageShare * 0.9f).coerceAtMost(0.45f)) {
                    val preferGif = turn.imgQuery.contains("gif", true) || turn.imgQuery.contains("meme", true)
                    w.mediaSearch.findTopicImage(
                        turn.imgQuery,
                        s.imageSourceMode,
                        s.customImageSites,
                        w.rnd,
                        preferGif = preferGif,
                        localFolderUri = s.localImageFolderUri,
                    )
                } else null
                w.db.chatMessages().insert(
                    ChatMessageEntity(
                        id = newMsgId(),
                        chatId = chat.id,
                        fromUser = false,
                        senderBotId = turn.bot.id,
                        text = turn.text,
                        imagePath = imageUrl,
                        imageDescription = if (imageUrl != null) turn.imgQuery else null,
                        createdAt = now,
                    )
                )
                w.db.bots().promote(turn.bot.id, Persistence.SAVED, now)
                speakers += turn.bot.id
                lastPreview = "${turn.bot.name}: ${turn.text}"
                lastTime = now
            }

            val latestChat = w.db.chats().get(chat.id) ?: return true
            w.db.chats().update(
                latestChat.copy(
                    lastMessageText = lastPreview.take(120),
                    lastMessageAt = lastTime,
                    unreadCount = if (isCurrentlyOpen) 0 else latestChat.unreadCount + turns.size,
                )
            )
            if (!isCurrentlyOpen && speakers.isNotEmpty()) {
                w.notifications.push(latestChat.profileId, NotifKind.DM, "dm:${chat.id}", null, null, speakers.distinct())
            }
            return true
        } finally {
            setTyping(chat.id, false)
        }
    }

    /** Picks who writes for a "write me" post: repliers under it first, then bots into the topic. */
    private suspend fun pickOpenerBot(profileId: Long, postId: String?, taken: Set<String>): BotEntity? {
        if (postId != null) {
            val repliers = w.db.bots().getMany(w.db.bots().repliedUnder(postId)).filter { it.id !in taken }
            repliers.shuffled(w.rnd).firstOrNull()?.let { return it }
            val post = w.db.posts().get(postId)
            val topics = post?.topic?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
            val pool = w.db.bots().random(profileId, 40).filter { it.id !in taken }
            pool.firstOrNull { b -> b.interests.split(',').any { it in topics } }?.let { return it }
            return pool.firstOrNull()
        }
        return w.db.bots().random(profileId, 30).firstOrNull { it.id !in taken }
    }

    /**
     * Writes a grounded first DM. Bots that the human follows land in chats, strangers arrive as requests.
     * Returns false when nothing was sent (no suitable bot, or it already has a chat).
     */
    suspend fun sendOpener(profileId: Long, botId: String?, reason: DmReason, context: String, postId: String? = null): Boolean {
        val profile = w.db.profiles().get(profileId) ?: return false
        val s = w.settings
        val taken = w.db.chats().chatBotIds(profileId).toSet()
        val bot = (botId?.let { w.db.bots().get(it) }?.takeIf { it.id !in taken })
            ?: if (botId == null) pickOpenerBot(profileId, postId, taken) else null
        if (bot == null) return false
        val followed = w.db.follows().followedIds(profileId).toSet()
        val isFollowed = bot.id in followed

        val ctx = w.promptContext(profile)
        val persona = w.existingPersona(bot, withRecent = false)
        val raw = w.ai.text(
            Prompts.system(ctx),
            Prompts.dmOpener(ctx, persona, reason, context),
            json = true,
            maxTokens = 200,
            purpose = AiPurpose.DM,
        )
        val obj = JsonExtract.firstObject(raw)
        val text = w.cleanText(obj?.str("text") ?: obj?.str("message") ?: "", 500, listOf(bot.name, bot.handle))
        if (!TextGuard.isValidDm(text)) throw IllegalStateException("Model returned an empty DM opener")

        val now = System.currentTimeMillis()
        val chatId = "c_${profileId}_${bot.id}"
        val status = if (isFollowed || reason == DmReason.REPLY_ASKED_DM) ChatStatus.ACTIVE else ChatStatus.REQUEST
        val chat = ChatEntity(
            id = chatId,
            profileId = profileId,
            botId = bot.id,
            status = status,
            lastMessageText = text.take(120),
            lastMessageAt = now,
            unreadCount = 1,
            createdAt = now,
        )
        if (w.db.chats().insert(chat) <= 0L) return false

        val imgQuery = if (s.botImageShare > 0.01f) obj?.str("image_query")?.let { MediaSearch.cleanQuery(it, maxWords = 4) } else null
        val imageUrl = if (!imgQuery.isNullOrBlank() && w.rnd.nextFloat() < s.botImageShare) {
            w.mediaSearch.findTopicImage(
                imgQuery,
                s.imageSourceMode,
                s.customImageSites,
                w.rnd,
                localFolderUri = s.localImageFolderUri,
            )
        } else null

        w.db.chatMessages().insert(
            ChatMessageEntity(
                id = newMsgId(),
                chatId = chatId,
                fromUser = false,
                text = text,
                imagePath = imageUrl,
                imageDescription = if (imageUrl != null) imgQuery else null,
                createdAt = now,
            )
        )
        w.db.bots().promote(bot.id, Persistence.SAVED, now)
        w.notifications.push(profileId, NotifKind.DM, "dm:$chatId", null, null, listOf(bot.id))
        return true
    }

    /**
     * Lets a bot from an active chat text the user spontaneously on its own (follow-up, thought, meme or
     * reaction to a recent post) without waiting for the human to message first.
     */
    suspend fun sendProactiveFollowUp(profileId: Long): Boolean {
        val profile = w.db.profiles().get(profileId) ?: return false
        val s = w.settings
        val minQuietMs = when (s.dmIncomingRate.coerceIn(0, 3)) {
            3 -> 2 * 60_000L
            2 -> 6 * 60_000L
            1 -> 15 * 60_000L
            else -> return false
        }
        val active = w.db.chats().activeChats(profileId)
        if (active.isEmpty()) return false

        val now = System.currentTimeMillis()
        data class Candidate(val chat: ChatEntity, val bot: BotEntity?, val recent: List<ChatMessageEntity>)
        val candidates = active.mapNotNull { c ->
            val quietOk = if (c.lastMessageText.isBlank()) (now - c.createdAt >= 45_000L) else (now - c.lastMessageAt >= minQuietMs)
            if (!quietOk) return@mapNotNull null
            val recent = w.db.chatMessages().recent(c.id, 12).asReversed()
            val consecutiveBot = recent.takeLastWhile { !it.fromUser }.size
            if (c.isGroup) {
                if (consecutiveBot >= 3 || c.memberIds.isBlank()) return@mapNotNull null
                Candidate(c, null, recent)
            } else {
                if (consecutiveBot >= 2) return@mapNotNull null
                val bot = w.db.bots().get(c.botId)?.takeIf { !it.muted } ?: return@mapNotNull null
                Candidate(c, bot, recent)
            }
        }
        if (candidates.isEmpty()) return false

        val pick = candidates.take(4).random(w.rnd)
        if (pick.chat.isGroup) {
            return replyToGroupChat(pick.chat, proactive = true)
        }
        val pickBot = pick.bot ?: return false
        val latestPost = w.db.posts().recentByUser(profileId, 1).firstOrNull()?.takeIf { now - it.createdAt < 48 * 3_600_000L }
        val nudges = buildList {
            if (pick.recent.isNotEmpty()) {
                add("continue or playfully follow up on something you two talked about earlier")
            }
            add("share a random relatable thought or short moment from your day or your interests")
            add("send a casual spontaneous remark or meme-style thought to start chatting")
            if (latestPost != null) add("casually bring up or react to their latest post like a friend texting")
            add("check in casually with a natural short message")
        }
        val nudge = nudges.random(w.rnd)

        setTyping(pick.chat.id, true)
        val startedAt = System.currentTimeMillis()
        try {
            val ctx = w.promptContext(profile)
            val persona = w.existingPersona(pickBot, withRecent = false)
            val allowImg = s.botImageShare > 0.01f
            val raw = w.ai.text(
                Prompts.system(ctx),
                Prompts.dmProactive(ctx, persona, historyLines(pick.recent), latestPost?.text, allowImg, nudge),
                json = true,
                maxTokens = 260,
                purpose = AiPurpose.DM,
            )
            val obj = JsonExtract.firstObject(raw)
            val texts = extractDmTexts(raw, obj, pickBot)
            if (texts.isEmpty()) return false

            val image = resolveDmImage(obj, allowImg, (s.botImageShare * 0.9f).coerceAtMost(0.45f))
            val delayMs = if (openChatId == pick.chat.id && !s.dmInstantReply) w.rnd.nextLong(1_800L, 4_200L) else 0L
            val sentPreview = deliverBotMessages(pick.chat.id, pickBot, texts, image, startedAt, delayMs)

            if (sentPreview.isNotBlank()) {
                val note = "You texted them first: \"${sentPreview.take(80)}\". " + pickBot.relationNote
                w.db.bots().setRelationNote(pickBot.id, note.take(400))
            }
            return true
        } finally {
            setTyping(pick.chat.id, false)
        }
    }

    /**
     * Initiates a grounded first DM. Covers interactions (replies, likes/follows, followers, posts)
     * plus a non-empty profile bio so bots write naturally without ever messaging an empty account.
     */
    suspend fun sendIncomingDm(profileId: Long): Boolean {
        val profile = w.db.profiles().get(profileId) ?: return false
        val hasBio = profile.bio.trim().length >= 6
        val taken = w.db.chats().chatBotIds(profileId).toSet()
        val latestPost = w.db.posts().recentByUser(profileId, 3).firstOrNull()

        // 1. A bot whose post the human replied to continues privately.
        val replyTargets = w.db.posts().userReplyTargets(profileId, 20).filter { it.botId !in taken }
        if (replyTargets.isNotEmpty() && w.rnd.nextFloat() < 0.55f) {
            val t = replyTargets.random(w.rnd)
            if (sendOpener(profileId, t.botId, DmReason.REPLIED_TO_YOU, t.text)) return true
        }

        // 2. A bot the human liked, reposted or followed.
        val likedTargets = w.db.posts().userLikedBotPosts(profileId, 20).filter { it.botId !in taken }
        if (likedTargets.isNotEmpty() && w.rnd.nextFloat() < 0.5f) {
            val t = likedTargets.random(w.rnd)
            if (sendOpener(profileId, t.botId, DmReason.LIKED_BOT_POST, t.text)) return true
        }

        // 3. A bot following the human, reacting to their latest post.
        if (latestPost != null) {
            val followers = w.db.botFollowers().followerIds(profileId).filter { it !in taken }
            if (followers.isNotEmpty() && w.rnd.nextFloat() < 0.6f) {
                if (sendOpener(profileId, followers.random(w.rnd), DmReason.FOLLOWS_YOU, latestPost.text)) return true
            }
            // 4. Someone into the same topic (or a pool member) seeing the human's post.
            val topics = latestPost.topic.split(',').filter { it.isNotBlank() }
            val pool = w.db.bots().random(profileId, 40).filter { it.id !in taken }
            val fan = pool.firstOrNull { b -> b.interests.split(',').any { it in topics } } ?: pool.firstOrNull()
            if (fan != null && sendOpener(profileId, fan.id, DmReason.SAME_INTERESTS, latestPost.text)) return true
        }

        // 5. Fallback to any concrete reply target or liked post if skipped by random roll above.
        replyTargets.firstOrNull()?.let {
            if (sendOpener(profileId, it.botId, DmReason.REPLIED_TO_YOU, it.text)) return true
        }
        likedTargets.firstOrNull()?.let {
            if (sendOpener(profileId, it.botId, DmReason.LIKED_BOT_POST, it.text)) return true
        }

        // 6. If the human wrote a bio describing their interests, someone from a similar sphere says hi.
        if (hasBio) {
            val pool = w.db.bots().random(profileId, 40).filter { it.id !in taken }
            val topics = w.userTopics(profile)
            val peer = pool.firstOrNull { b -> b.interests.split(',').any { it in topics } } ?: pool.firstOrNull()
            if (peer != null && sendOpener(profileId, peer.id, DmReason.SHARED_BIO_NICHE, profile.bio.take(120))) {
                return true
            }
        }
        return false
    }
}
