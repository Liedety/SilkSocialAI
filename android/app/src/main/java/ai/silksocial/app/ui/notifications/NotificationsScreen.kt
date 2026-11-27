package ai.silksocial.app.ui.notifications

import ai.silksocial.app.R
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.repo.NotificationItem
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Format
import ai.silksocial.app.ui.components.HeartFilled
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.ProfileAvatar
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.AtSign
import com.composables.icons.lucide.ListChecks
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Mail
import com.composables.icons.lucide.MessageCircle
import com.composables.icons.lucide.Quote
import com.composables.icons.lucide.Repeat2
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.UserPlus

@Composable
fun NotificationsScreen(nav: Nav) {
    val app = LocalApp.current
    val profile by app.social.activeProfile.collectAsStateWithLifecycle(null)
    val items by remember { app.notifications.observe(app.social.activeProfileId) }.collectAsStateWithLifecycle(emptyList())

    LaunchedEffect(profile?.id, items.size) {
        profile?.id?.let { app.notifications.markAllRead(it) }
    }

    Column(Modifier.fillMaxSize().background(Palette.Black)) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.clickable { profile?.let { nav.go(Routes.profile(it.id)) } }) { ProfileAvatar(profile, 32.dp) }
                Text(stringResource(R.string.notifications_title), style = TextStyles.title, modifier = Modifier.weight(1f).padding(start = 16.dp))
                IconAction(Lucide.Settings, { nav.go(Routes.SETTINGS) })
            }
            Divider()
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (items.isEmpty()) {
                item { CenteredMessage(stringResource(R.string.notifications_empty), stringResource(R.string.notifications_empty_desc)) }
            }
            items(items, key = { it.entity.id }) { item ->
                NotificationRow(item, nav)
                Divider()
            }
            item { Spacer(Modifier.height(48.dp)) }
        }
    }
}

@Composable
private fun NotificationRow(item: NotificationItem, nav: Nav) {
    val context = LocalContext.current
    val n = item.entity
    val icon = when (n.kind) {
        NotifKind.LIKE -> HeartFilled
        NotifKind.REPLY -> Lucide.MessageCircle
        NotifKind.MENTION -> Lucide.AtSign
        NotifKind.FOLLOW -> Lucide.UserPlus
        NotifKind.REPOST -> Lucide.Repeat2
        NotifKind.QUOTE -> Lucide.Quote
        NotifKind.DM -> Lucide.Mail
        else -> Lucide.ListChecks
    }
    val primary = item.actors.firstOrNull()?.name ?: stringResource(R.string.someone)
    val others = (n.count - 1).coerceAtLeast(0)
    val summary = buildAnnotatedString {
        if (n.kind == NotifKind.POLL) {
            append(stringResource(R.string.notif_poll_ended))
        } else {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(primary) }
            if (others > 0) append(" " + stringResource(R.string.notif_and_others, Format.compact(context, others)))
            append(" ")
            append(
                when (n.kind) {
                    NotifKind.LIKE -> stringResource(R.string.notif_liked)
                    NotifKind.REPLY -> stringResource(R.string.notif_replied)
                    NotifKind.MENTION -> stringResource(R.string.notif_mentioned)
                    NotifKind.FOLLOW -> stringResource(R.string.notif_followed)
                    NotifKind.REPOST -> stringResource(R.string.notif_reposted)
                    NotifKind.QUOTE -> stringResource(R.string.notif_quoted)
                    NotifKind.DM -> stringResource(R.string.notif_dm)
                    else -> ""
                }
            )
        }
    }

    val openAction: () -> Unit = {
        when {
            n.kind == NotifKind.DM && n.groupKey.startsWith("dm:") -> nav.go(Routes.chat(n.groupKey.removePrefix("dm:")))
            n.refPostId != null -> nav.go(Routes.post(n.refPostId))
            n.postId != null -> nav.go(Routes.post(n.postId))
            item.actors.isNotEmpty() -> nav.go(Routes.bot(item.actors.first().id))
        }
    }

    Row(
        Modifier.fillMaxWidth().clickable(onClick = openAction).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(36.dp).padding(top = 2.dp), contentAlignment = Alignment.TopEnd) {
            Icon(icon, null, tint = Palette.White, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (item.actors.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    item.actors.take(3).forEach { bot ->
                        BotAvatar(bot, 30.dp, Modifier.clickable { nav.go(Routes.bot(bot.id)) })
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(summary, style = TextStyles.body, modifier = Modifier.weight(1f))
                if (!n.read) Box(Modifier.padding(start = 8.dp).size(6.dp).clip(CircleShape).background(Palette.White))
            }
            val snippet = item.ref?.text ?: item.post?.text
            if (!snippet.isNullOrBlank()) {
                Text(
                    snippet, style = TextStyles.bodySecondary, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(Format.relative(context, n.updatedAt), style = TextStyles.small, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
