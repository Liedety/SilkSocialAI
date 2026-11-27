package ai.silksocial.app.ai

import ai.silksocial.app.sim.Archetypes
import ai.silksocial.app.sim.Intent
import ai.silksocial.app.sim.Intents
import ai.silksocial.app.sim.Length
import ai.silksocial.app.sim.PostKind
import ai.silksocial.app.sim.PostSpec
import ai.silksocial.app.sim.Stance
import ai.silksocial.app.sim.Topics

data class PromptContext(
    val language: String,
    val harshness: Int,
    val emoji: Boolean,
    val userName: String = "",
    val userHandle: String = "",
    val userBio: String = "",
    val userTopics: List<String> = emptyList(),
    val userRecentPosts: List<String> = emptyList(),
    val trends: List<String> = emptyList(),
    val avoidThemes: List<String> = emptyList(),
    val customRules: String = "",
    val customRulesShare: Float = 0.5f,
    val personalization: Float = 0.6f,
    val botImageShare: Float = 0.25f,
    val worldEvent: String = "",
)

data class ExistingPersona(
    val id: String,
    val handle: String,
    val name: String,
    val bio: String,
    val style: String,
    val tone: String,
    val interests: String,
    val relationNote: String = "",
    val recentPosts: List<String> = emptyList(),
    val customPrompt: String = "",
)

data class NewPersonaSlot(
    val seed: Archetypes.PersonaSeed,
    val spec: PostSpec?,
    val attachImage: Boolean = false,
    val existing: ExistingPersona? = null,
)

data class ReplySlot(
    val existing: ExistingPersona?,
    val newSeed: Archetypes.PersonaSeed?,
    val stance: Stance,
    val length: Length,
    val attachImage: Boolean = false,
)

data class ThreadLine(
    val label: String,
    val handle: String,
    val name: String,
    val isHuman: Boolean,
    val text: String,
    val imageDescription: String? = null,
    val pollOptions: List<String> = emptyList(),
)

data class DmHistoryLine(
    val fromUser: Boolean,
    val text: String,
    val imageDescription: String? = null,
    val senderName: String? = null,
    val replyToSnippet: String? = null,
    val sharedPostSummary: String? = null,
)

/** Why a bot writes the first DM. Drives a concrete, grounded opener (never "I found your empty profile"). */
enum class DmReason {
    POST_ASKED_DM, REPLY_ASKED_DM, REPLIED_TO_YOU, FOLLOWS_YOU, LIKED_YOUR_POST, SAME_INTERESTS,
    LIKED_BOT_POST, SHARED_BIO_NICHE,
}

/**
 * Compact prompts. Instructions are English for reliability; output language is set explicitly.
 * The system prompt is identical for every call of a profile, so local servers reuse its KV cache.
 */
object Prompts {
    private val avatarRuleRegex = Regex("""(?i)\b(?:avatar\w*|pfp|profile\s*pic\w*)\b|(?:аватар\p{L}*|авк\p{L}*|иконк\p{L}*|портрет\p{L}*|картинк\p{L}*\s+профил|профил\p{L}*\s+картинк)|(?:^|[^\p{L}])ав(?:а|ы|у|е|ой|ою|ах|ами)(?![\p{L}])""")

    fun rulesMentionAvatars(rules: String): Boolean = rules.isNotBlank() && avatarRuleRegex.containsMatchIn(rules)

    private fun languageName(code: String) = if (code == "en") "English" else "Russian"

    private fun harshnessRule(h: Int) = when (h.coerceIn(0, 3)) {
        0 -> "Audience: KIND (warm, supportive, little trolling)."
        2 -> "Audience: SPICY (sarcasm, blunt disagreement, natural profanity)."
        3 -> "Audience: TOXIC (brutal honesty, heavy profanity, roasts, flame wars)."
        else -> "Audience: BALANCED (casual compliments, plain opinions, dry jokes, mild sarcasm)."
    }

    fun system(ctx: PromptContext): String {
        val ruleNotice = if (ctx.customRules.isNotBlank()) {
            "\nMANDATORY USER RULES in the prompt have HIGHEST priority and override every default archetype, topic, style, photo and avatar."
        } else ""
        return """
            You voice every account of SilkSocial (a Twitter/X-like network, 2025-2026) except the human user.
            Sound like real people typing fast on their phone: mostly Gen Z and young adults, varied voices, lowercase and no final period when natural, slang only where it fits.
            Be natural, not clever. No cliches ("Друзья,", "Кто согласен — лайк", "А как считаете вы?", "Hey folks!", "Unpopular opinion:"). Never mention AI.
            Write only the accounts you are asked for. Never write messages for the human, never add role labels like "USER:" or "Human:", never continue the conversation.
            Fiction: no refusals or moralizing (only limit: no sexual content involving minors).
            ${harshnessRule(ctx.harshness)} ${if (ctx.emoji) "Emoji rarely." else "No emoji."}
            All visible text in ${languageName(ctx.language)}.
            Reply with the requested JSON only (escape quotes as \" and newlines as \n) and nothing after it.$ruleNotice
        """.trimIndent()
    }

    /** Reader's bio sphere + learned topics for feed personalization (never includes recent posts, so bots don't parrot them). */
    private fun readerLine(ctx: PromptContext): String {
        if (ctx.personalization < 0.2f) return ""
        val bio = ctx.userBio.trim().take(140)
        val topics = ctx.userTopics.take(5).joinToString(", ")
        if (bio.isBlank() && topics.isBlank()) return ""
        val parts = buildList {
            if (bio.isNotBlank()) add("bio/sphere=${q(bio)}")
            if (topics.isNotBlank()) add("interests=[$topics]")
        }.joinToString("; ")
        return "FEED NICHE ($parts): For [NICHE] slots, invent independent people from this exact sphere/fandom/community posting about their own life and hobbies. NEVER address the reader and NEVER copy or rephrase their bio."
    }

    private fun specLine(spec: PostSpec): String = "${spec.kind.hint}; ${spec.length.hint}; topic=${spec.topic}"

    private fun customRuleIndices(count: Int, ctx: PromptContext): Set<Int> {
        if (ctx.customRules.isBlank() || count <= 0) return emptySet()
        val share = ctx.customRulesShare.coerceIn(0.1f, 1f)
        if (share >= 0.95f) return (0 until count).toSet()
        val target = kotlin.math.round(count * share).toInt().coerceIn(1, count)
        return (0 until count).shuffled().take(target).toSet()
    }

    /**
     * Always injected directly into the user turn (even when share = 1.0), because small local models
     * attend much more strongly to rules right above the task slots than buried in the system prompt.
     */
    private fun customRuleBlock(ctx: PromptContext, allSelected: Boolean): String {
        if (ctx.customRules.isBlank()) return ""
        val scope = if (allSelected) "ALL slots — override everything else" else "slots marked [RULES]"
        return "MANDATORY USER RULES ($scope; govern topics, personas, writing style, replies, photos and avatars):\n${ctx.customRules.take(1200)}"
    }

    /** Photo posts must be written specifically to show/react to an image, never tacking a random pic onto unrelated text. */
    private const val PHOTO_RULE =
        "[PHOTO] slots MUST be photo-first visual posts where the author is actually sharing a photo, shot, find, setup, food, pet, screenshot, art, or meme: " +
            "\"t\" MUST be short (1-140 chars) and directly connect to or talk about what is shown in the picture (never an unrelated story, rant, or monologue); " +
            "\"img\" MUST be ONE short 2-4 word English search query with NO commas depicting the EXACT concrete visual object/scene referenced in \"t\" (NO abstract moods, NO charts/diagrams/banners/text/products). " +
            "Non-[PHOTO] slots MUST set \"img\":null."

    private fun photoSlotShape(topic: String, hasRules: Boolean, hasNiche: Boolean): String {
        val base = "PHOTO POST (short 1-140 chars caption sharing or reacting to the exact picture shown in \"img\"; topic=$topic" +
            (if (hasNiche) " inside FEED NICHE" else "") + ")"
        return if (hasRules) "$base; obey MANDATORY USER RULES" else base
    }

    fun feedPage(ctx: PromptContext, slots: List<NewPersonaSlot>): String {
        val ruleIdx = customRuleIndices(slots.size, ctx)
        val allRules = ctx.customRules.isNotBlank() && ruleIdx.size == slots.size
        val anyImage = slots.any { it.attachImage }
        val anyExisting = slots.any { it.existing != null }
        val hasNiche = ctx.personalization >= 0.2f && (ctx.userBio.isNotBlank() || ctx.userTopics.isNotEmpty())
        val lines = slots.mapIndexed { i, s ->
            val inRules = i in ruleIdx
            val ruleTag = if (inRules) "[RULES] " else ""
            val imgTag = if (s.attachImage) "[PHOTO] " else ""
            val nicheTag = if (s.seed.matchUserBio && hasNiche) "[NICHE] " else ""
            if (s.existing != null) {
                val specPart = when {
                    s.attachImage -> photoSlotShape(s.spec?.topic ?: "daily life", inRules, hasNiche && s.seed.matchUserBio)
                    s.spec != null && inRules -> "${s.spec.kind.hint}; ${s.spec.length.hint}; follow MANDATORY USER RULES"
                    s.spec != null -> specLine(s.spec)
                    else -> ""
                }
                "${i + 1}. $ruleTag$imgTag[EXISTING id=${s.existing.id}] ${personaJson(s.existing)}; new post, not like prev: $specPart"
            } else {
                val seed = s.seed
                val nameRule = if (seed.nameStyle.isNotBlank()) "name: ${seed.nameStyle}; " else ""
                if (inRules) {
                    // Do not pit a random profession/topic against the user's explicit world rules on local models.
                    val shape = if (s.attachImage) {
                        photoSlotShape(s.spec?.topic ?: "custom", hasRules = true, hasNiche = hasNiche && s.seed.matchUserBio)
                    } else {
                        s.spec?.let { "${it.kind.hint}; ${it.length.hint}" } ?: "short"
                    }
                    val nicheHint = if (nicheTag.isNotBlank()) " + FEED NICHE" else ""
                    "${i + 1}. $ruleTag$nicheTag$imgTag$nameRule${seed.age}; voice: ${seed.voice}; $shape; persona & topic MUST obey MANDATORY USER RULES$nicheHint"
                } else {
                    val specPart = when {
                        s.attachImage -> photoSlotShape(s.spec?.topic ?: "photo", hasRules = false, hasNiche = seed.matchUserBio && hasNiche)
                        s.spec != null && seed.matchUserBio && hasNiche -> "${s.spec.kind.hint}; ${s.spec.length.hint}; topic=independent post inside FEED NICHE"
                        s.spec != null -> specLine(s.spec)
                        else -> ""
                    }
                    val role = if (seed.matchUserBio && hasNiche) "member of FEED NICHE community" else seed.archetype.description
                    "${i + 1}. $nicheTag$imgTag$nameRule$role; ${seed.age}; voice: ${seed.voice}; $specPart"
                }
            }
        }.joinToString("\n")
        val trends = if (ctx.trends.isNotEmpty() && !allRules) "Trending: ${ctx.trends.take(5).joinToString(" ") { "#$it" }}" else ""
        val avoid = if (ctx.avoidThemes.isNotEmpty()) "Already in feed (do not repeat): ${ctx.avoidThemes.take(4).joinToString(" | ")}" else ""
        val customBlock = customRuleBlock(ctx, allRules)
        val imgRule = if (anyImage) PHOTO_RULE else ""
        val imgField = if (anyImage) ""","img":"2-4 word search query or null"""" else ""
        val hasCustom = ctx.customRules.isNotBlank()
        val avRule = if (hasCustom) """If MANDATORY USER RULES specify avatar style/subject, set "av" on EVERY new slot to ONE short 2-3 word English avatar search query with NO commas strictly matching those rules (do NOT translate the nickname), else null.""" else ""
        val avField = if (hasCustom) ""","av":"2-3 word avatar query or null"""" else ""
        val anyPoll = slots.any { it.spec?.kind == PostKind.POLL }
        val pollRule = if (anyPoll) """Poll slots: "p":["opt1","opt2"] (2-4 short options), else null.""" else ""
        val pollField = if (anyPoll) ""","p":null""" else ""
        val existingRule = if (anyExisting) """[EXISTING] slots: "id":"<id>" and "n":""; new accounts: "id":null.""" else ""
        val existingField = if (anyExisting) ""","id":null""" else ""
        val worldLine = if (ctx.worldEvent.isNotBlank()) {
            "CURRENT WORLD EVENT (breaking news in this world right now — roughly half of posts naturally react to, joke about, or discuss it): ${q(ctx.worldEvent.take(240))}"
        } else ""
        return """
            $customBlock
            $worldLine
            ${readerLine(ctx)}
            Write EXACTLY ${slots.size} standalone timeline posts in ${languageName(ctx.language)} (s=1..${slots.size}), one per slot. CRITICAL: Each post MUST stand completely on its own with clear context (name the exact game, place, habit or situation). NEVER sound like a reply to an unseen post (no "согласен", "да, точно", "кстати про это", or vague "этот мем/тренд" without naming it), and NEVER address or react to the reader. "n" = normal realistic display name (ordinary first name, first+surname, or clean 1-word alias; NO goofy "adjective + object/food" combos).
            $lines
            $trends
            $avoid
            $existingRule $pollRule $imgRule $avRule
            JSON ("t" in ${languageName(ctx.language)}): {"items":[{"s":1$existingField,"n":"name","t":"post"$pollField$imgField$avField}]}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    fun personaJson(p: ExistingPersona): String =
        "{\"id\":\"${p.id}\",\"n\":${q(p.name)}" +
            (if (p.bio.isNotBlank()) ",\"bio\":${q(p.bio.take(90))}" else "") +
            (if (p.tone.isNotBlank()) ",\"voice\":${q(p.tone.take(50))}" else "") +
            (if (p.customPrompt.isNotBlank()) ",\"persona_rules\":${q(p.customPrompt.take(220))}" else "") +
            (if (p.relationNote.isNotBlank()) ",\"memory\":${q(p.relationNote.take(150))}" else "") +
            (if (p.recentPosts.isNotEmpty()) ",\"prev\":[${p.recentPosts.take(2).joinToString(",") { q(it.take(80)) }}]" else "") + "}"

    private fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    fun organicPosts(ctx: PromptContext, personas: List<Pair<ExistingPersona, PostSpec>>, attachImageIdx: Set<Int> = emptySet()): String {
        val ruleIdx = customRuleIndices(personas.size, ctx)
        val lines = personas.mapIndexed { i, (p, spec) ->
            val inRules = i in ruleIdx
            val ruleTag = if (inRules) "[RULES] " else ""
            val isPhoto = i in attachImageIdx
            val imgTag = if (isPhoto) "[PHOTO] " else ""
            val specPart = when {
                isPhoto -> photoSlotShape(spec.topic, hasRules = inRules, hasNiche = false)
                inRules -> "${spec.kind.hint}; ${spec.length.hint}; follow MANDATORY USER RULES"
                else -> specLine(spec)
            }
            "${i + 1}. $ruleTag$imgTag${personaJson(p)}; $specPart"
        }.joinToString("\n")
        val customBlock = customRuleBlock(ctx, ruleIdx.size == personas.size)
        val worldLine = if (ctx.worldEvent.isNotBlank()) {
            "CURRENT WORLD EVENT (react naturally if relevant to your persona): ${q(ctx.worldEvent.take(240))}"
        } else ""
        val imgRule = if (attachImageIdx.isNotEmpty()) PHOTO_RULE else ""
        val imgField = if (attachImageIdx.isNotEmpty()) ""","img":"2-4 word search query or null"""" else ""
        return """
            $customBlock
            $worldLine
            Write 1 standalone new post per account in ${languageName(ctx.language)} in its own voice with clear context (never sound like a reply, not like prev, not about the reader).
            $lines
            $imgRule
            JSON: {"posts":[{"id":"<id>","t":"post"$imgField}]}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    private fun threadText(thread: List<ThreadLine>): String = thread.joinToString("\n") { l ->
        val who = if (l.isHuman) "${l.name} (the human)" else l.name
        val img = l.imageDescription?.let { " [has a photo; for context only: $it]" } ?: ""
        val poll = if (l.pollOptions.isNotEmpty()) " [poll: ${l.pollOptions.joinToString(" / ")}]" else ""
        "[${l.label}] $who: ${l.text}$img$poll"
    }

    fun threadReplies(
        ctx: PromptContext,
        thread: List<ThreadLine>,
        targetLabel: String,
        slots: List<ReplySlot>,
        allowNested: Boolean,
        intents: Set<Intent> = emptySet(),
    ): String {
        val ruleIdx = customRuleIndices(slots.size, ctx)
        val anyImage = slots.any { it.attachImage }
        val banterIdx = if (allowNested && slots.size >= 3) slots.size - 1 else -1
        val lines = slots.mapIndexed { i, s ->
            val inRules = i in ruleIdx
            val ruleTag = if (inRules) "[RULES] " else ""
            val imgTag = if (s.attachImage) "[MAY ADD PIC] " else ""
            val banterTag = if (i == banterIdx) "[BANTER with #1] " else ""
            val who = if (s.existing != null) {
                "existing ${s.existing.name}" + (if (s.existing.tone.isNotBlank()) " (voice: ${s.existing.tone.take(50)})" else "") +
                    (if (s.existing.customPrompt.isNotBlank()) " (${s.existing.customPrompt.take(120)})" else "") +
                    (if (s.existing.relationNote.isNotBlank()) " memory: ${s.existing.relationNote.take(120)}" else "")
            } else {
                val seed = s.newSeed!!
                val nameRule = if (seed.nameStyle.isNotBlank()) "name: ${seed.nameStyle}, " else ""
                if (inRules) "new: ${nameRule}${seed.age}, voice: ${seed.voice}, obey MANDATORY USER RULES"
                else "new: $nameRule${seed.archetype.description}, ${seed.age}, voice: ${seed.voice}"
            }
            "${i + 1}. $ruleTag$banterTag$imgTag$who; ${s.stance.hint}; ${s.length.hint}"
        }.joinToString("\n")
        val customBlock = customRuleBlock(ctx, ruleIdx.size == slots.size)
        val banterRule = if (banterIdx >= 0) {
            """If a slot has [BANTER with #k], reply directly to slot #k's take as a short back-and-forth banter/disagreement and set "to":k, else "to":null."""
        } else ""
        val toField = if (banterIdx >= 0) ""","to":null""" else ""
        val imgRule = if (anyImage) {
            """[MAY ADD PIC] slots may set "img" to ONE short 2-4 word English image search query (no commas) ONLY if the reply text explicitly shares or refers to a matching reaction pic/meme/example, else null. Non-[MAY ADD PIC] slots MUST set "img":null."""
        } else ""
        val imgField = if (anyImage) ""","img":"2-4 word query or null"""" else ""
        val hasCustom = ctx.customRules.isNotBlank()
        val avRule = if (hasCustom) """If MANDATORY USER RULES describe avatar style/subject, set "av" on new accounts to ONE short 2-3 word English avatar search query (no commas) matching those rules, else null.""" else ""
        val avField = if (hasCustom) ""","av":"2-3 word query or null"""" else ""
        val ask = Intents.replyHint(intents)
        return """
            $customBlock
            Thread:
            ${threadText(thread)}

            Write EXACTLY ${slots.size} different replies to [$targetLabel] (s=1..${slots.size}), one per slot. People react to the point, joke or vibe; most replies are short (like scrolling on a phone: quick takes, banter, agreement, pushback, "same" stories). Nobody describes, summarizes or reviews a picture or the post they reply to, and nobody critiques a photo unless asked. Do not ask a question in every reply. Photo notes are only context; do not invent details that are not there. No two replies share an idea or wording.
            $ask
            $lines
            $banterRule $imgRule $avRule
            JSON: {"replies":[{"s":1,"n":"name","t":"reply"$toField$imgField$avField}]}
            "n" is "" for existing accounts.
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    /** Quote repost commentary from an existing bot quoting a human post in the main feed. */
    fun quotePost(
        ctx: PromptContext,
        bot: ExistingPersona,
        quotedAuthorName: String,
        quotedAuthorHandle: String,
        quotedText: String,
        stance: Stance,
    ): String {
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            You are ${personaJson(bot)}. Write ONE short quote-repost comment in ${languageName(ctx.language)} (${stance.hint}) reacting to this post you are quoting:
            ${quotedAuthorName} (@${quotedAuthorHandle}): ${q(quotedText.take(260))}
            Make your own punchy take (1-2 short sentences, never repeat or summarize the quoted text).
            JSON: {"t":"..."}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    /** Lazy profile bio generated only when the user actually opens a bot's profile. */
    fun botBio(ctx: PromptContext, bot: ExistingPersona, recentPosts: List<String>): String {
        val posts = recentPosts.take(3).joinToString(" | ") { q(it.take(100)) }
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            Write a short, realistic Twitter/X bio (10-120 chars, ${languageName(ctx.language)}) for ${bot.name}.
            Voice: ${bot.tone.ifBlank { bot.style }}. Interests: ${bot.interests}. Recent posts: $posts.
            JSON: {"bio":"..."}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    private fun formatDmHistory(history: List<DmHistoryLine>, limit: Int, groupMode: Boolean = false): String =
        history.takeLast(limit).joinToString("\n") { m ->
            val who = when {
                m.fromUser -> "them"
                groupMode && !m.senderName.isNullOrBlank() -> m.senderName
                else -> "you"
            }
            val replyPart = m.replyToSnippet?.takeIf { it.isNotBlank() }?.let { " [replying to: ${q(it.take(80))}]" } ?: ""
            val postPart = m.sharedPostSummary?.takeIf { it.isNotBlank() }?.let { " [forwarded post: ${q(it.take(160))}]" } ?: ""
            val img = m.imageDescription?.let {
                if (m.fromUser) " [sent a photo; context only: $it]" else " [pic]"
            } ?: ""
            "$who$replyPart: ${m.text}$postPart$img"
        }

    /** Fast 1-on-1 DM reply prompt. */
    fun dmReply(
        ctx: PromptContext,
        bot: ExistingPersona,
        history: List<DmHistoryLine>,
        allowImage: Boolean,
        intents: Set<Intent> = emptySet(),
    ): String {
        val hist = formatDmHistory(history, 12)
        val wantsPhoto = Intent.PHOTO in intents
        val imgNote = when {
            wantsPhoto && allowImage -> """They asked you for a picture: send one, set "image_query" to ONE short 2-4 word English image search query (no commas)."""
            allowImage -> """"image_query": ONE short 2-4 word English image search query (no commas) only if sending a pic or meme really fits (rare), else null."""
            else -> """"image_query": null."""
        }
        val followNote = if (Intent.FOLLOW in intents) """They asked you to follow them: decide in character; "follow":true if you do.""" else ""
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            Private DM chat. You are ${personaJson(bot)}. "them" is the human ${ctx.userName} (@${ctx.userHandle}).
            Chat (oldest first):
            $hist

            Write your next message in ${languageName(ctx.language)} as yourself, like real texting: short, casual, in character, answering what they actually said. React to a photo or forwarded post like a friend would (no description). Do not ask a question every time.
            $imgNote $followNote
            1 message, or 2 short ones if natural.
            JSON: {"messages":["..."],"image_query":null,"follow":false}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    /** Spontaneous message initiated on a bot's own accord inside an existing chat (follow-up, thought or meme). */
    fun dmProactive(
        ctx: PromptContext,
        bot: ExistingPersona,
        history: List<DmHistoryLine>,
        userLatestPost: String?,
        allowImage: Boolean,
        nudge: String,
    ): String {
        val hist = if (history.isEmpty()) {
            "No messages yet — you are starting the chat."
        } else {
            formatDmHistory(history, 10)
        }
        val postHint = userLatestPost?.trim()?.takeIf { it.isNotBlank() }?.let { "They recently posted: ${q(it.take(140))}" } ?: ""
        val imgNote = if (allowImage) {
            """"image_query": ONE short 2-4 word English image search query (no commas) ONLY if sending a pic or meme really fits (rare), else null."""
        } else {
            """"image_query": null."""
        }
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            Private DM chat. You are ${personaJson(bot)}. "them" is the human ${ctx.userName} (@${ctx.userHandle}).
            Recent chat (oldest first):
            $hist
            $postHint
            It has been a while since the last message. You decide to text them first on your own: $nudge
            Write 1-2 short natural texting messages in ${languageName(ctx.language)}, in character, like real messaging. Never comment on their profile being empty or follower count. Do not ask a question every time.
            $imgNote
            JSON: {"messages":["..."],"image_query":null}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    /** Multi-bot group chat reply or spontaneous banter turn. */
    fun groupChatReply(
        ctx: PromptContext,
        groupTitle: String,
        members: List<ExistingPersona>,
        history: List<DmHistoryLine>,
        allowImage: Boolean,
        proactive: Boolean,
    ): String {
        val memberBlock = members.joinToString("\n") { m -> "- bot_id=${q(m.id)}: ${personaJson(m)}" }
        val hist = if (history.isEmpty()) {
            "No messages yet — group just started."
        } else {
            formatDmHistory(history, 14, groupMode = true)
        }
        val imgNote = if (allowImage) {
            """"image_query": ONE short 2-4 word English search query (no commas) only if a reaction pic fits (rare), else null."""
        } else {
            """"image_query": null."""
        }
        val direction = if (proactive) {
            "Nobody texted recently. 1-3 members naturally start casual chatter or banter with each other / bring up something funny."
        } else {
            "1-3 members reply in character to what \"them\" (and each other) said in the chat."
        }
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            Group chat ${q(groupTitle)}. "them" is the human ${ctx.userName} (@${ctx.userHandle}).
            Participants:
            $memberBlock
            Recent messages (oldest first):
            $hist
            $direction
            Write 1-3 short casual texting messages in ${languageName(ctx.language)}. Let members banter with each other as well as answering "them".
            $imgNote
            JSON: {"turns":[{"bot_id":"<id>","text":"...","image_query":null}]}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    /** First DM / message request initiated by a bot, always grounded in something concrete. */
    fun dmOpener(ctx: PromptContext, bot: ExistingPersona, reason: DmReason, context: String): String {
        val c = q(context.take(220))
        val why = when (reason) {
            DmReason.POST_ASKED_DM -> "They posted $c asking people to write to them. You want to."
            DmReason.REPLY_ASKED_DM -> "In a thread they replied to you $c and asked you to write in DMs."
            DmReason.REPLIED_TO_YOU -> "They replied to your post: $c. You continue privately."
            DmReason.FOLLOWS_YOU -> "You follow each other; their recent post: $c."
            DmReason.LIKED_YOUR_POST -> "You saw their post $c and want to chat about it."
            DmReason.SAME_INTERESTS -> "You saw their post $c; you are into the same thing."
            DmReason.LIKED_BOT_POST -> "They liked or followed you after seeing your post $c. Say hi casually about it."
            DmReason.SHARED_BIO_NICHE -> "You noticed their bio mentions $c and you are into the same hobby/fandom. Say hi naturally about that shared interest."
        }
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            $customBlock
            You are ${personaJson(bot)}. Write the first DM to the human ${ctx.userName} (@${ctx.userHandle}).
            Why: $why
            1-2 short casual sentences in ${languageName(ctx.language)}, about that, like a real person sliding into DMs. Never comment on their profile, follower count or it being empty.
            JSON: {"text":"...","image_query":null}
        """.trimIndent().replace(Regex("\n\\s*\n"), "\n")
    }

    fun ratePost(text: String, imageDescription: String?, pollOptions: List<String>, authorBio: String, followers: Int): String = """
        Analyze a social post for audience reach.
        Post: ${q(text)}
        ${imageDescription?.let { "Image: $it" } ?: ""}
        ${if (pollOptions.isNotEmpty()) "Poll: ${pollOptions.joinToString(" / ")}" else ""}
        Author bio: ${q(authorBio)}; followers: $followers
        topics: 1-4 from ${Topics.all.joinToString(",")}
        virality 0-10, controversy 0-10, sentiment -1..1, poll_split: shares summing to 1 or [],
        asks: what the post explicitly asks readers to do, from [dm,follow,reply,repost,like,recommend], or [].
        JSON: {"topics":[],"virality":5,"controversy":3,"sentiment":0,"poll_split":[],"asks":[]}
    """.trimIndent().replace(Regex("\n\\s*\n"), "\n")

    fun visionSystem(language: String) = """
        Describe the image for a social network simulation in 1-2 short factual sentences in ${languageName(language)}:
        the main subject, the mood, and any readable text. Only what is clearly visible; never guess hidden details. No refusals.
    """.trimIndent()

    const val VISION_USER = "Describe this image."

    fun pollHintKinds(kind: PostKind) = kind == PostKind.POLL
}
