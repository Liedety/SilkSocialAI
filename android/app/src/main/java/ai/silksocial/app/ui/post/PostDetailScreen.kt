package ai.silksocial.app.ui.post

import ai.silksocial.app.R
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.ui.components.AuthorAvatar
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Format
import ai.silksocial.app.ui.components.HeartFilled
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.LoadingRow
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.PollView
import ai.silksocial.app.ui.components.PostActions
import ai.silksocial.app.ui.components.PostCard
import ai.silksocial.app.ui.components.PostImage
import ai.silksocial.app.ui.components.PostMenu
import ai.silksocial.app.ui.components.PostText
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.QuotedPostBox
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.home.rememberPostActions
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.BookmarkCheck
import com.composables.icons.lucide.Heart
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageCircle
import com.composables.icons.lucide.Quote
import com.composables.icons.lucide.Repeat2
import com.composables.icons.lucide.Send
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date

@Composable
fun PostDetailScreen(nav: Nav, postId: String) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val postFlow = remember(postId) { app.social.post(postId) }
    val repliesFlow = remember(postId) { app.social.replies(postId) }
    val row by postFlow.collectAsStateWithLifecycle(remember(postId) { app.social.cachedPost(postId) })
    val replies by repliesFlow.collectAsStateWithLifecycle(remember(postId) { app.social.cachedReplies(postId) })
    val replyIds = remember(replies) { replies.map { it.post.id } }
    val nestedReplies by remember(replyIds) { app.social.nestedReplies(replyIds) }.collectAsStateWithLifecycle(emptyList())
    val nestedByParent = remember(nestedReplies) { nestedReplies.groupBy { it.post.replyToId } }
    val activeProfile by app.social.activeProfile.collectAsStateWithLifecycle()
    val loadingThreads by app.engine.loadingThreads.collectAsStateWithLifecycle()
    val isLoadingReplies = postId in loadingThreads
    val actions = rememberPostActions(nav)
    val listState = rememberLazyListState()
    var ancestors by remember(postId) { mutableStateOf(app.social.cachedAncestors(postId)) }
    var quickReply by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    var autoRequested by remember(postId) { mutableStateOf(false) }

    LaunchedEffect(row?.post?.id) {
        val current = row?.post ?: return@LaunchedEffect
        ancestors = app.social.ancestors(current)
    }
    LaunchedEffect(row?.post?.id, row?.post?.replies, replies.size) {
        val current = row?.post ?: return@LaunchedEffect
        // Once per opening: load whatever is missing (also heals threads whose replies stopped loading).
        val wanted = current.replies.coerceAtMost(app.settings.current.maxAiRepliesPerPost)
        if (!autoRequested && replies.size < wanted) {
            autoRequested = true
            app.engine.onThreadOpened(current)
        }
    }

    val authorHandle = row?.bot?.handle ?: row?.user?.handle ?: ""

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.post_title), onBack = nav::back)
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(ancestors, key = { "anc_${it.post.id}" }) { anc ->
                PostCard(anc, actions, threadLineBelow = true, showDivider = false)
            }
            if (row != null) {
                item(key = "focus_${row!!.post.id}") {
                    FocusedPost(row!!, actions, onDeleted = nav::back)
                }
            }
            replies.forEach { reply ->
                val children = nestedByParent[reply.post.id].orEmpty()
                item(key = reply.post.id) {
                    PostCard(
                        reply,
                        actions,
                        replyingTo = authorHandle.takeIf { it.isNotBlank() },
                        threadLineBelow = children.isNotEmpty(),
                        showDivider = children.isEmpty(),
                    )
                }
                if (children.isNotEmpty()) {
                    val replyHandle = reply.bot?.handle ?: reply.user?.handle
                    itemsIndexed(children, key = { _, ch -> "nested_${ch.post.id}" }) { idx, child ->
                        Box(
                            Modifier.fillMaxWidth().drawBehind {
                                val x = 37.dp.toPx()
                                val endY = if (idx == children.lastIndex) size.height * 0.55f else size.height
                                drawLine(Palette.Divider, Offset(x, 0f), Offset(x, endY), strokeWidth = 2.dp.toPx())
                            }.padding(start = 26.dp),
                        ) {
                            PostCard(
                                child,
                                actions,
                                replyingTo = replyHandle,
                                showDivider = false,
                            )
                        }
                        if (idx == children.lastIndex) Divider()
                    }
                }
            }
            val current = row?.post
            if (current != null) {
                val hasMore = replies.size < current.replies.coerceAtMost(60)
                if (isLoadingReplies) {
                    item { LoadingRow(stringResource(R.string.loading_replies)) }
                } else if (hasMore) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().clickable { app.engine.onThreadOpened(current, more = true) }
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                        ) {
                            Text(
                                stringResource(R.string.show_more_replies, (current.replies - replies.size).coerceAtLeast(1)),
                                style = TextStyles.label,
                            )
                        }
                        Divider()
                    }
                }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
        if (row != null) {
            Divider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(activeProfile, 34.dp)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (quickReply.isEmpty()) {
                        Text(stringResource(R.string.reply_placeholder), style = TextStyles.body.copy(color = Palette.Tertiary))
                    }
                    BasicTextField(
                        value = quickReply,
                        onValueChange = { quickReply = it.take(1000) },
                        textStyle = TextStyles.body,
                        maxLines = 4,
                        cursorBrush = SolidColor(Palette.White),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                IconAction(Lucide.Image, { nav.go(Routes.compose(row!!.post.id)) }, size = 20.dp, tint = Palette.Secondary)
                Spacer(Modifier.width(4.dp))
                PillButton(
                    stringResource(R.string.reply_action),
                    height = 34.dp,
                    enabled = quickReply.isNotBlank() && !sending,
                    onClick = {
                        val target = row?.post ?: return@PillButton
                        val text = quickReply
                        sending = true
                        quickReply = ""
                        scope.launch {
                            app.social.publish(text, null, emptyList(), 24, target)
                            sending = false
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FocusedPost(row: PostRow, actions: PostActions, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val name = row.bot?.name ?: row.user?.name ?: ""
    val handle = row.bot?.handle ?: row.user?.handle ?: ""
    val fullDate = remember(row.post.createdAt) {
        SimpleDateFormat("HH:mm · d MMM yyyy", context.resources.configuration.locales[0]).format(Date(row.post.createdAt))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f).clickable {
                    if (row.post.authorKind == AuthorKind.BOT) actions.openBot(row.post.authorId) else actions.openUser(row.post.profileId)
                },
            ) {
                AuthorAvatar(row, 44.dp, actions)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (row.bot?.verified == true) {
                            Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 4.dp).size(16.dp))
                        }
                    }
                    Text("@$handle", style = TextStyles.bodySecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            PostMenu(row, actions, onDeleted = onDeleted)
        }
        Spacer(Modifier.height(14.dp))
        PostText(
            row.post.text,
            large = true,
            collapse = false,
            onHashtag = actions.onHashtag,
            onMention = actions.onMention,
        )
        row.post.imagePath?.let { PostImage(it, actions) }
        PollView(row, actions)
        row.post.quotedPostId?.let { QuotedPostBox(it, actions) }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(fullDate, style = TextStyles.small)
            if (row.post.views > 0) {
                Text(" · ", style = TextStyles.small)
                Text(Format.compact(context, row.post.views), style = TextStyles.small.copy(color = Palette.White, fontWeight = FontWeight.SemiBold))
                Text(" " + stringResource(R.string.views_label), style = TextStyles.small)
            }
        }
    }
    Divider()
    if (row.post.replies > 0 || row.post.reposts > 0 || row.post.likes > 0) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (row.post.replies > 0) StatPair(Format.compact(context, row.post.replies), stringResource(R.string.stat_replies))
            if (row.post.reposts > 0) StatPair(Format.compact(context, row.post.reposts), stringResource(R.string.stat_reposts))
            if (row.post.likes > 0) StatPair(Format.compact(context, row.post.likes), stringResource(R.string.stat_likes))
        }
        Divider()
    }
    var repostMenu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(46.dp),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(Lucide.MessageCircle, { actions.reply(row.post) }, size = 20.dp, tint = Palette.Secondary)
        Box {
            IconAction(
                Lucide.Repeat2,
                { haptic.performHapticFeedback(HapticFeedbackType.LongPress); repostMenu = true },
                size = 20.dp, tint = if (row.reposted) Palette.White else Palette.Secondary,
            )
            DropdownMenu(
                expanded = repostMenu,
                onDismissRequest = { repostMenu = false },
                containerColor = Palette.Elevated,
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (row.reposted) R.string.undo_repost else R.string.repost_action), style = TextStyles.body) },
                    leadingIcon = { Icon(Lucide.Repeat2, null, tint = Palette.White, modifier = Modifier.size(16.dp)) },
                    onClick = { repostMenu = false; actions.repost(row.post) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.quote_post), style = TextStyles.body) },
                    leadingIcon = { Icon(Lucide.Quote, null, tint = Palette.White, modifier = Modifier.size(16.dp)) },
                    onClick = { repostMenu = false; actions.quote(row.post) },
                )
            }
        }
        IconAction(
            if (row.liked) HeartFilled else Lucide.Heart,
            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); actions.like(row.post) },
            size = 20.dp, tint = if (row.liked) Palette.White else Palette.Secondary,
        )
        IconAction(
            if (row.bookmarked) Lucide.BookmarkCheck else Lucide.Bookmark,
            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); actions.bookmark(row.post) },
            size = 20.dp, tint = if (row.bookmarked) Palette.White else Palette.Secondary,
        )
        IconAction(
            Lucide.Send,
            { actions.forwardToDm(row.post) },
            size = 19.dp, tint = Palette.Secondary,
        )
    }
    Divider()
}

@Composable
private fun StatPair(value: String, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, style = TextStyles.body.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp), maxLines = 1, softWrap = false)
        Text(" $label", style = TextStyles.small.copy(fontSize = 14.sp), maxLines = 1, softWrap = false)
    }
}
