package ai.silksocial.app.ui.components

import ai.silksocial.app.R
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.PollEntity
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.ChartNoAxesColumn
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Ellipsis
import com.composables.icons.lucide.Heart
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageCircle
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Repeat2
import com.composables.icons.lucide.Trash2
import java.io.File

val HeartFilled: ImageVector by lazy {
    ImageVector.Builder("HeartFilled", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes("M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z"),
        fill = SolidColor(Color.White),
    ).build()
}

class PostActions(
    val open: (PostEntity) -> Unit,
    val openBot: (String) -> Unit,
    val openUser: (Long) -> Unit,
    val like: (PostEntity) -> Unit,
    val repost: (PostEntity) -> Unit,
    val reply: (PostEntity) -> Unit,
    val vote: (PostEntity, PollEntity, Int) -> Unit,
    val openImage: (String) -> Unit,
    val activeProfileId: Long = 0,
    val edit: (PostEntity) -> Unit = {},
    val delete: (PostEntity) -> Unit = {},
)

@Composable
fun PostOwnerMenu(post: PostEntity, actions: PostActions, onDeleted: (() -> Unit)? = null) {
    if (post.authorKind != AuthorKind.USER || post.profileId != actions.activeProfileId) return
    var expanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(28.dp).clickable { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Lucide.Ellipsis, null, tint = Palette.Secondary, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Palette.Elevated,
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.edit_post), style = TextStyles.body) },
                leadingIcon = { Icon(Lucide.Pencil, null, tint = Palette.White, modifier = Modifier.size(16.dp)) },
                onClick = { expanded = false; actions.edit(post) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete_post), style = TextStyles.body) },
                leadingIcon = { Icon(Lucide.Trash2, null, tint = Palette.White, modifier = Modifier.size(16.dp)) },
                onClick = { expanded = false; confirmDelete = true },
            )
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.delete_post), style = TextStyles.title) },
            text = { Text(stringResource(R.string.delete_post_confirm), style = TextStyles.bodySecondary) },
            confirmButton = {
                PillButton(stringResource(R.string.delete_action), height = 36.dp, onClick = {
                    confirmDelete = false
                    actions.delete(post)
                    onDeleted?.invoke()
                })
            },
            dismissButton = {
                PillButton(stringResource(R.string.cancel), style = ButtonStyle.TEXT, height = 36.dp, onClick = { confirmDelete = false })
            },
        )
    }
}

private val tokenRegex = Regex("(#[\\p{L}\\p{N}_]{2,40})|(@[A-Za-z0-9_]{3,15})|(https?://\\S+)")

fun richText(text: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    tokenRegex.findAll(text).forEach { m ->
        append(text.substring(last, m.range.first))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(m.value) }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

@Composable
fun PostText(text: String, large: Boolean = false, collapse: Boolean = true) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    val long = collapse && text.length > 420
    val shown = if (long && !expanded) text.take(300).trimEnd() + "..." else text
    Text(richText(shown), style = if (large) TextStyles.body.copy(fontSize = 17.sp, lineHeight = 24.sp) else TextStyles.body)
    if (long && !expanded) {
        Text(
            stringResource(R.string.show_more), style = TextStyles.label.copy(fontSize = 15.sp),
            modifier = Modifier.padding(top = 4.dp).clickable { expanded = true },
        )
    }
}

@Composable
fun AuthorLine(row: PostRow, modifier: Modifier = Modifier, showTime: Boolean = true) {
    val context = LocalContext.current
    val name = row.bot?.name ?: row.user?.name ?: ""
    val handle = row.bot?.handle ?: row.user?.handle ?: ""
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.bot?.verified == true) {
            Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 3.dp).size(15.dp))
        }
        Text(
            " @$handle" + if (showTime) " · " + Format.relative(context, row.post.createdAt) else "",
            style = TextStyles.bodySecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
fun AuthorAvatar(row: PostRow, size: androidx.compose.ui.unit.Dp, actions: PostActions) {
    val mod = Modifier.clickable {
        if (row.post.authorKind == AuthorKind.BOT) actions.openBot(row.post.authorId) else actions.openUser(row.post.profileId)
    }
    if (row.post.authorKind == AuthorKind.BOT) BotAvatar(row.bot, size, mod) else ProfileAvatar(row.user, size, mod)
}

@Composable
fun PostImage(path: String, actions: PostActions) {
    Box(
        Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 120.dp, max = 320.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Surface)
            .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(12.dp))
            .clickable { actions.openImage(path) },
    ) {
        AsyncImage(
            model = MediaStore.modelFor(path),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
        )
        if (MediaStore.isGif(path)) {
            Text(
                "GIF",
                fontFamily = Inter,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = Palette.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Palette.Black.copy(alpha = 0.78f))
                    .border(BorderStroke(0.5.dp, Palette.Outline), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
fun PollView(row: PostRow, actions: PostActions) {
    val poll = row.poll ?: return
    val context = LocalContext.current
    val options = poll.optionList()
    val votes = poll.voteList()
    val total = votes.sum().coerceAtLeast(0)
    val ended = System.currentTimeMillis() > poll.endsAt
    val showResults = poll.userVote >= 0 || ended || row.post.authorKind == AuthorKind.USER
    Column(Modifier.padding(top = 10.dp)) {
        options.forEachIndexed { i, option ->
            val share = if (total > 0) (votes.getOrElse(i) { 0 }.toFloat() / total) else 0f
            if (showResults) {
                Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(34.dp).clip(RoundedCornerShape(6.dp))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(share.coerceAtLeast(0.01f)).background(if (i == poll.userVote) Palette.Outline else Palette.Elevated))
                    Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(option, style = TextStyles.body.copy(fontWeight = if (i == poll.userVote) FontWeight.SemiBold else FontWeight.Normal), modifier = Modifier.weight(1f), maxLines = 1)
                        if (i == poll.userVote) Icon(Lucide.Check, null, tint = Palette.White, modifier = Modifier.padding(end = 6.dp).size(15.dp))
                        Text("${(share * 100).toInt()}%", style = TextStyles.body)
                    }
                }
            } else {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).height(34.dp).clip(RoundedCornerShape(50))
                        .border(BorderStroke(1.dp, Palette.Outline), RoundedCornerShape(50))
                        .clickable { actions.vote(row.post, poll, i) },
                    contentAlignment = Alignment.Center,
                ) { Text(option, style = TextStyles.label) }
            }
        }
        val left = poll.endsAt - System.currentTimeMillis()
        val status = if (ended) stringResource(R.string.poll_final) else stringResource(R.string.poll_left, Format.duration(context, left))
        Text(
            context.resources.getQuantityString(R.plurals.n_votes, total, Format.compact(context, total)) + " · " + status,
            style = TextStyles.small, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ActionItem(icon: ImageVector, count: Int, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(
        modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Palette.Secondary.takeIf { icon != HeartFilled } ?: Palette.White, modifier = Modifier.size(18.dp))
        if (count > 0) Text(
            Format.compact(context, count),
            style = TextStyles.small.copy(fontSize = 12.sp),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
fun ActionRow(row: PostRow, actions: PostActions, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionItem(Lucide.MessageCircle, row.post.replies, { actions.reply(row.post) }, Modifier.weight(1f))
        Box(Modifier.weight(1f)) {
            Row(Modifier.clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); actions.repost(row.post) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Lucide.Repeat2, null, tint = if (row.reposted) Palette.White else Palette.Secondary, modifier = Modifier.size(18.dp))
                if (row.post.reposts > 0) Text(
                    Format.compact(LocalContext.current, row.post.reposts),
                    style = TextStyles.small.copy(fontSize = 12.sp, color = if (row.reposted) Palette.White else Palette.Secondary, fontWeight = if (row.reposted) FontWeight.SemiBold else FontWeight.Normal),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        Box(Modifier.weight(1f)) {
            Row(Modifier.clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); actions.like(row.post) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (row.liked) HeartFilled else Lucide.Heart, null, tint = if (row.liked) Palette.White else Palette.Secondary, modifier = Modifier.size(18.dp))
                if (row.post.likes > 0) Text(
                    Format.compact(LocalContext.current, row.post.likes),
                    style = TextStyles.small.copy(fontSize = 12.sp, color = if (row.liked) Palette.White else Palette.Secondary, fontWeight = if (row.liked) FontWeight.SemiBold else FontWeight.Normal),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        ActionItem(Lucide.ChartNoAxesColumn, row.post.views, null, Modifier.weight(1f))
    }
}

/** A post in a list (feed, profile tabs, replies). */
@Composable
fun PostCard(
    row: PostRow,
    actions: PostActions,
    modifier: Modifier = Modifier,
    replyingTo: String? = null,
    threadLineBelow: Boolean = false,
    showDivider: Boolean = true,
) {
    Column(modifier.fillMaxWidth().clickable { actions.open(row.post) }) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AuthorAvatar(row, 42.dp, actions)
                if (threadLineBelow) Box(Modifier.padding(top = 4.dp).width(2.dp).height(48.dp).background(Palette.Divider))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(bottom = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AuthorLine(row, Modifier.weight(1f))
                    PostOwnerMenu(row.post, actions)
                }
                if (replyingTo != null) {
                    Text(stringResource(R.string.replying_to, replyingTo), style = TextStyles.small, modifier = Modifier.padding(top = 1.dp))
                }
                Spacer(Modifier.height(2.dp))
                PostText(row.post.text)
                row.post.imagePath?.let { PostImage(it, actions) }
                PollView(row, actions)
                ActionRow(row, actions)
            }
        }
        if (showDivider) Divider()
    }
}

@Composable
fun LoadingRow(text: String) {
    Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
        PulseDots()
        Text(text, style = TextStyles.small, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
fun PulseDots() {
    val transition = rememberInfiniteTransition(label = "dots")
    val alpha by transition.animateFloat(
        initialValue = 0.25f, targetValue = 1f, label = "a",
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
    )
    Row {
        repeat(3) { i ->
            Box(
                Modifier.padding(end = 4.dp).size(6.dp).clip(RoundedCornerShape(50))
                    .background(Palette.White.copy(alpha = if (i == 1) alpha else 1.25f - alpha))
            )
        }
    }
}

@Composable
fun Badge(count: Int) {
    if (count <= 0) return
    Box(
        Modifier.size(width = if (count > 9) 22.dp else 16.dp, height = 16.dp).clip(RoundedCornerShape(50)).background(Palette.White),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (count > 99) "99+" else count.toString(), fontFamily = Inter, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Palette.Black)
    }
}
