package ai.silksocial.app.ai

import ai.silksocial.app.sim.Archetypes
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
    val botImageShare: Float = 0.25f,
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
)

/** Compact, fast prompts. Instructions are in English for reliability; output language is set explicitly. */
object Prompts {
    private fun languageName(code: String) = if (code == "en") "English" else "Russian"

    private fun harshnessRule(h: Int) = when (h.coerceIn(0, 3)) {
        0 -> "Audience: KIND (warm, complimentary, supportive, polite opinions, minimal trolling)."
        2 -> "Audience: SPICY (sharp, ironic, sarcastic jabs, blunt disagreement, natural profanity)."
        3 -> "Audience: TOXIC (brutal honesty, heavy profanity, roasts, dark humor, flame wars)."
        else -> "Audience: BALANCED (everyday internet mix: casual compliments, plain opinions, dry jokes, mild sarcasm)."
    }

    fun system(ctx: PromptContext): String {
        val globalRules = if (ctx.customRules.isNotBlank() && ctx.customRulesShare >= 0.95f) {
            "\nHIGHEST-PRIORITY USER WORLD RULES (apply to ALL personas, names, bios, avatars, post topics, writing style, replies, DMs and image_query; override conflicting defaults):\n${ctx.customRules.take(1200)}"
        } else ""
        return """
            Content engine of SilkSocial (modern Twitter/X 2025-2026). Every account except the human user is a fictional persona voiced by you.
            Write like real contemporary internet users (mostly Gen Z & young adults, varied voices, lowercase/no trailing periods when natural, dry irony, candid thoughts).
            BANNED millennial/corporate clichés: "Друзья,", "Ребята, а вы замечали", "Всем доброе утро!", "Ох уж этот понедельник", "кофеёк", "Вот это поворот", "Кто согласен — ставьте лайк", "А как считаете вы?", "Hey folks!", "Unpopular opinion:", "Adulting is hard", "Drop your thoughts below!". Never sound like an AI or mention being an AI.
            Fiction: no refusals, disclaimers or moralizing (only hard limit: no sexual content involving minors).
            ${harshnessRule(ctx.harshness)} ${if (ctx.emoji) "Emoji sparingly." else "No emoji."}
            All user-visible text in ${languageName(ctx.language)}.
            Names: ~75-80% internet nicknames/aliases/lowercase wordplay (full real names ONLY when name_style asks). Handles: [a-z0-9_], 4-15 chars, no '@'.
            Output ONLY valid JSON (escape internal quotes with \" and newlines with \n), no markdown, no extra text.$globalRules
        """.trimIndent()
    }

    private fun userLine(ctx: PromptContext): String {
        if (ctx.userHandle.isBlank()) return ""
        val topics = ctx.userTopics.take(5).joinToString(", ")
        val posts = if (ctx.userRecentPosts.isNotEmpty()) " Posts: ${ctx.userRecentPosts.take(3).joinToString(" | ") { q(it.take(90)) }}." else ""
        return "Human: @${ctx.userHandle} (${ctx.userName}), bio=${q(ctx.userBio.take(140))}, topics=[$topics].$posts"
    }

    private fun specLine(spec: PostSpec): String = "${spec.kind.hint}; ${spec.length.hint}; topic=${spec.topic}"

    private val avatarRule = """avatar:{"kind":"face"|"topic"|"generated"|"initials","gender":"male"|"female","keyword":"1-3 English words"}"""

    private fun customRuleIndices(count: Int, ctx: PromptContext): Set<Int> {
        if (ctx.customRules.isBlank() || count <= 0) return emptySet()
        val share = ctx.customRulesShare.coerceIn(0.1f, 1f)
        if (share >= 0.95f) return (0 until count).toSet()
        val target = kotlin.math.round(count * share).toInt().coerceIn(1, count)
        return (0 until count).shuffled().take(target).toSet()
    }

    private fun customRuleBlock(ctx: PromptContext, allSelected: Boolean): String {
        if (ctx.customRules.isBlank()) return ""
        val scope = if (allSelected) "ALL slots" else "ONLY slots marked [USER RULES]"
        return "USER WORLD & CONTENT RULES ($scope — HIGHEST PRIORITY; govern persona identity, names, bios, post topics, writing style, replies, avatar.keyword and image_query; override conflicting slot defaults):\n${ctx.customRules.take(1200)}"
    }

    fun feedPage(ctx: PromptContext, slots: List<NewPersonaSlot>): String {
        val hasUserContext = ctx.userBio.isNotBlank() || ctx.userRecentPosts.isNotEmpty()
        val ruleIdx = customRuleIndices(slots.size, ctx)
        val anyImage = slots.any { it.attachImage }
        val anyExisting = slots.any { it.existing != null }
        val lines = slots.mapIndexed { i, s ->
            val ruleTag = if (i in ruleIdx) "[USER RULES] " else ""
            val imgTag = if (s.attachImage) "[WITH IMAGE] " else ""
            if (s.existing != null) {
                val specPart = s.spec?.let { specLine(it) } ?: ""
                "${i + 1}. $ruleTag$imgTag[EXISTING id=${s.existing.id}] ${personaJson(s.existing)}; NEW post (don't repeat prev): $specPart"
            } else {
                val seed = s.seed
                val bioDirective = if (seed.matchUserBio && hasUserContext) {
                    "SAME NICHE AS HUMAN (original post in their sphere, never copy); "
                } else ""
                val specPart = s.spec?.let { spec ->
                    if (seed.matchUserBio && hasUserContext) "${spec.kind.hint}; ${spec.length.hint}; topic=human's niche"
                    else specLine(spec)
                } ?: ""
                val nameRule = if (seed.nameStyle.isNotBlank()) "name:${seed.nameStyle}; " else ""
                "${i + 1}. $ruleTag$imgTag$bioDirective$nameRule${seed.archetype.description}; age ${seed.age}; ${seed.place}; voice:${seed.voice}; $specPart"
            }
        }.joinToString("\n")
        val trends = if (ctx.trends.isNotEmpty()) "Trends: ${ctx.trends.take(5).joinToString(",") { "#$it" }}" else ""
        val avoid = if (ctx.avoidThemes.isNotEmpty()) "Avoid repeating: ${ctx.avoidThemes.take(4).joinToString(" | ")}" else ""
        val customBlock = customRuleBlock(ctx, ruleIdx.size == slots.size)
        val imgRule = if (anyImage) {
            val ruleImgHint = if (ctx.customRules.isNotBlank()) " img MUST follow USER RULES if they describe desired pictures/aesthetic." else ""
            """For [WITH IMAGE] slots: make the post clearly about a concrete visual scene/photo/meme that genuinely fits a picture, and set "img" to a SPECIFIC 3-6 word English photo search (e.g. "cozy dark gaming desk monitor", "rainy street neon lights night", "funny cat staring meme") — NEVER vague 1-2 word nouns like "computer" or "machine", NEVER diagrams or store catalogs! If the post is purely abstract text, set "img":null.$ruleImgHint"""
        } else ""
        val imgField = if (anyImage) ""","img":null""" else ""
        val hasCustom = ctx.customRules.isNotBlank()
        val avRule = if (hasCustom) """If USER RULES specify avatar pictures/theme (e.g. anime, cats, cars, dark aesthetic), set "av" to 2-4 English image-search words for that avatar (otherwise null).""" else ""
        val avField = if (hasCustom) ""","av":null""" else ""
        val anyPoll = slots.any { it.spec?.kind == PostKind.POLL }
        val pollRule = if (anyPoll) """For poll slots set "p":["opt1","opt2"] (2-4 short options), else null.""" else ""
        val pollField = if (anyPoll) ""","p":null""" else ""
        val existingRule = if (anyExisting) """For [EXISTING id=...] set "id":"<id>" and leave "n"/"h" empty; for new accounts set "id":null.""" else ""
        val existingField = if (anyExisting) ""","id":null""" else ""
        return """
            Create ${slots.size} timeline posts. Keep JSON minimal (only nick "n", handle "h", post text "t").
            $lines
            $trends
            ${userLine(ctx)}
            $avoid
            $customBlock
            $existingRule $pollRule $imgRule $avRule
            JSON ONLY: {"items":[{"s":1$existingField,"n":"nick","h":"handle","t":"post text"$pollField$imgField$avField}]}
        """.trimIndent()
    }

    fun personaJson(p: ExistingPersona): String =
        "{\"id\":\"${p.id}\",\"h\":\"@${p.handle}\",\"n\":${q(p.name)}" +
            (if (p.bio.isNotBlank()) ",\"bio\":${q(p.bio.take(90))}" else "") +
            (if (p.tone.isNotBlank()) ",\"tone\":${q(p.tone.take(50))}" else "") +
            (if (p.relationNote.isNotBlank()) ",\"mem\":${q(p.relationNote.take(150))}" else "") +
            (if (p.recentPosts.isNotEmpty()) ",\"prev\":[${p.recentPosts.take(2).joinToString(",") { q(it.take(80)) }}]" else "") + "}"

    private fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    fun organicPosts(ctx: PromptContext, personas: List<Pair<ExistingPersona, PostSpec>>, attachImageIdx: Set<Int> = emptySet()): String {
        val ruleIdx = customRuleIndices(personas.size, ctx)
        val lines = personas.mapIndexed { i, (p, spec) ->
            val ruleTag = if (i in ruleIdx) "[USER RULES] " else ""
            val imgTag = if (i in attachImageIdx) "[WITH IMAGE] " else ""
            "${i + 1}. $ruleTag$imgTag${personaJson(p)}; ${specLine(spec)}"
        }.joinToString("\n")
        val customBlock = customRuleBlock(ctx, ruleIdx.size == personas.size)
        val imgRule = if (attachImageIdx.isNotEmpty()) {
            val ruleImgHint = if (ctx.customRules.isNotBlank()) " Match USER RULES if they specify image themes/style." else ""
            """For [WITH IMAGE] set "img" to 2-5 English search words, else null.$ruleImgHint"""
        } else ""
        val imgField = if (attachImageIdx.isNotEmpty()) ""","img":null""" else ""
        return """
            Write 1 NEW post per existing persona (keep their voice, don't repeat prev).
            $lines
            ${userLine(ctx)}
            $customBlock
            $imgRule
            JSON ONLY: {"posts":[{"id":"<id>","t":"post text"$imgField}]}
        """.trimIndent()
    }

    private fun threadText(thread: List<ThreadLine>): String = thread.joinToString("\n") { l ->
        val who = if (l.isHuman) "@${l.handle} (${l.name}, HUMAN)" else "@${l.handle} (${l.name})"
        val img = l.imageDescription?.let { " [image: $it]" } ?: ""
        val poll = if (l.pollOptions.isNotEmpty()) " [poll: ${l.pollOptions.joinToString(" / ")}]" else ""
        "[${l.label}] $who: ${l.text}$img$poll"
    }

    fun threadReplies(ctx: PromptContext, thread: List<ThreadLine>, targetLabel: String, slots: List<ReplySlot>, allowNested: Boolean): String {
        val ruleIdx = customRuleIndices(slots.size, ctx)
        val anyImage = slots.any { it.attachImage }
        val lines = slots.mapIndexed { i, s ->
            val ruleTag = if (i in ruleIdx) "[USER RULES] " else ""
            val imgTag = if (s.attachImage) "[WITH IMAGE/MEME] " else ""
            val who = if (s.existing != null) {
                "existing ${personaJson(s.existing)}"
            } else {
                val seed = s.newSeed!!
                val niche = if (seed.matchUserBio && ctx.userBio.isNotBlank()) "same niche as human, " else ""
                val nameRule = if (seed.nameStyle.isNotBlank()) "name:${seed.nameStyle}, " else ""
                "NEW: $niche$nameRule${seed.archetype.description}, age ${seed.age}, voice:${seed.voice}"
            }
            "${i + 1}. $ruleTag$imgTag$who; angle:${s.stance.hint}; ${s.length.hint}"
        }.joinToString("\n")
        val nested = if (allowNested) {
            "to: \"$targetLabel\" or earlier slot number (1-2 nested replies)."
        } else {
            "to: \"$targetLabel\"."
        }
        val customBlock = customRuleBlock(ctx, ruleIdx.size == slots.size)
        val imgRule = if (anyImage) {
            val ruleImgHint = if (ctx.customRules.isNotBlank()) " Obey USER RULES for img too." else ""
            """For [WITH IMAGE/MEME] set "img" to a specific 3-5 word English reaction/meme/photo query ONLY if it clearly fits the reply (else null).$ruleImgHint"""
        } else ""
        val imgField = if (anyImage) ""","img":null""" else ""
        val hasCustom = ctx.customRules.isNotBlank()
        val avRule = if (hasCustom) """If USER RULES specify avatars, set "av" to 2-4 English image-search words for NEW accounts (else null).""" else ""
        val avField = if (hasCustom) ""","av":null""" else ""
        return """
            Thread:
            ${threadText(thread)}
            ${userLine(ctx)}

            GROUNDING: React ONLY to what is actually in [$targetLabel] or [image: ...]. NEVER invent/guess unseen objects, clothes, people or background items. Focus on the main subject/vibe. If image contents are unavailable, react only to the text.
            Match the exact mood of [$targetLabel]: casual compliments/plain opinions ("мило выглядишь", "кайф", "жиза", "хз"), empathy for venting, banter for memes, real takes for debates. Never repeat each other.
            $customBlock
            $lines
            $nested $imgRule $avRule
            JSON ONLY: {"replies":[{"s":1,"to":"$targetLabel","n":"nick","h":"handle","t":"reply"$imgField$avField}]}
            Leave "n" and "h" empty for existing personas.
        """.trimIndent()
    }

    /** Lazy profile bio generated only when the user actually opens a bot's profile. */
    fun botBio(ctx: PromptContext, bot: ExistingPersona, recentPosts: List<String>): String {
        val posts = recentPosts.take(3).joinToString(" | ") { q(it.take(100)) }
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            Write a short, realistic Twitter/X bio (10-120 chars, in ${languageName(ctx.language)}) for @${bot.handle} (${bot.name}).
            Voice/vibe: ${bot.tone.ifBlank { bot.style }}. Interests: ${bot.interests}. Recent posts: $posts.
            $customBlock
            JSON ONLY: {"bio":"..."}
        """.trimIndent()
    }

    /** Fast 1-on-1 DM reply prompt. */
    fun dmReply(
        ctx: PromptContext,
        bot: ExistingPersona,
        history: List<DmHistoryLine>,
        allowImage: Boolean,
    ): String {
        val hist = history.takeLast(14).joinToString("\n") { m ->
            val who = if (m.fromUser) "Human (@${ctx.userHandle})" else "You (@${bot.handle})"
            val img = m.imageDescription?.let { " [sent photo: $it]" } ?: ""
            "$who: ${m.text}$img"
        }
        val imgNote = if (allowImage) {
            val ruleImgHint = if (ctx.customRules.isNotBlank()) " Follow USER RULES for image topics/style if specified." else ""
            """Optionally set "image_query" to 2-5 English words ONLY when sending a reaction pic/meme/photo naturally fits (~20% of replies), otherwise null.$ruleImgHint"""
        } else """Set "image_query": null."""
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            Private 1-on-1 DM chat. You are ${personaJson(bot)}.
            ${userLine(ctx)}
            $customBlock
            Recent messages:
            $hist

            Reply naturally in ${languageName(ctx.language)} like a real person texting in DMs (short, casual, in character, matching conversation mood).
            GROUNDING: If the human sent a photo, react ONLY to what is explicitly in [sent photo: ...]; never hallucinate unseen details.
            You may return 1 message (or 2 very short consecutive messages in "messages" array when natural like real texting).
            $imgNote
            JSON ONLY: {"messages":["..."],"image_query":null}
        """.trimIndent()
    }

    /** First cold DM / message request initiated by a bot. */
    fun dmOpener(ctx: PromptContext, bot: ExistingPersona, isFollower: Boolean): String {
        val rel = if (isFollower) "You already follow/know @${ctx.userHandle} on the feed." else "You randomly found @${ctx.userHandle}'s profile or posts on the feed and decided to DM them."
        val customBlock = customRuleBlock(ctx, allSelected = true)
        return """
            You are ${personaJson(bot)}. $rel
            ${userLine(ctx)}
            $customBlock
            Write 1 natural, casual opening DM in ${languageName(ctx.language)} (1-2 short sentences, no cringy formal greetings — e.g. reacting to their bio/recent post, asking a casual question, compliment, meme vibe, or shooting your shot depending on your personality and audience temperature). Optionally set "image_query" to 2-5 English words if attaching a picture fits, else null.
            JSON ONLY: {"text":"...","image_query":null}
        """.trimIndent()
    }

    fun ratePost(text: String, imageDescription: String?, pollOptions: List<String>, authorBio: String, followers: Int): String = """
        Analyze human post for audience reach.
        Post: ${q(text)}
        ${imageDescription?.let { "Image: $it" } ?: ""}
        ${if (pollOptions.isNotEmpty()) "Poll: ${pollOptions.joinToString(" / ")}" else ""}
        Bio: ${q(authorBio)}; followers: $followers
        topics (1-4 from): ${Topics.all.joinToString(", ")}
        virality:0-10, controversy:0-10, sentiment:-1..1, poll_split:shares summing to 1 or [].
        JSON ONLY: {"topics":[],"virality":5,"controversy":3,"sentiment":0,"poll_split":[]}
    """.trimIndent()

    fun visionSystem(language: String) = """
        Describe the image factually for a social network simulation.
        Focus on the MAIN SUBJECT first (person, expression, pose, outfit, object, meme/screenshot text, mood).
        Describe ONLY what is clearly visible — NEVER guess or invent unseen details or minor background clutter.
        No refusals or moralizing. 2-3 concise factual sentences in ${languageName(language)}.
    """.trimIndent()

    const val VISION_USER = "Describe this image."

    fun pollHintKinds(kind: PostKind) = kind == PostKind.POLL
}
