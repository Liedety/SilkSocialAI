package ai.silksocial.app.ui.compose

import ai.silksocial.app.R
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.GifPickerSheet
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.Segmented
import ai.silksocial.app.ui.components.richText
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.ListChecks
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.X
import kotlinx.coroutines.launch
import java.io.File

private const val MAX_CHARS = 1000

private val HighlightTransformation = VisualTransformation { text ->
    TransformedText(richText(text.text), OffsetMapping.Identity)
}

@Composable
fun ComposeScreen(nav: Nav, replyToId: String?, editId: String? = null, quoteId: String? = null) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val profile by app.social.activeProfile.collectAsStateWithLifecycle()
    val isEditing = !editId.isNullOrBlank()
    val replyTarget by remember(replyToId) {
        if (replyToId != null && !isEditing) app.social.post(replyToId) else kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val quoted by produceState<PostRow?>(null, quoteId, isEditing) {
        value = if (!quoteId.isNullOrBlank() && !isEditing) app.social.quotedPost(quoteId) else null
    }

    var text by remember { mutableStateOf("") }
    var imagePath by remember { mutableStateOf<String?>(null) }
    var showGifPicker by remember { mutableStateOf(false) }
    var pollActive by remember { mutableStateOf(false) }
    val pollOptions = remember { mutableStateListOf("", "") }
    val pollDurations = listOf(6, 24, 72, 168)
    var pollDurationIdx by remember { mutableStateOf(1) }
    var busy by remember { mutableStateOf(false) }
    var loadedForEdit by remember(editId) { mutableStateOf(false) }

    LaunchedEffect(editId) {
        if (!editId.isNullOrBlank() && !loadedForEdit) {
            app.db.posts().get(editId)?.let { p ->
                text = p.text
                imagePath = p.imagePath
            }
            loadedForEdit = true
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = app.media.importImage(uri, 1600)
                if (saved != null) {
                    if (!isEditing) imagePath?.let { app.media.delete(it) }
                    imagePath = saved
                    pollActive = false
                }
            }
        }
    }

    val validPoll = !pollActive || pollOptions.count { it.isNotBlank() } >= 2
    val canPublish = !busy && (text.isNotBlank() || imagePath != null || quoted != null) && validPoll

    Column(Modifier.fillMaxSize().background(Palette.Black).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(Lucide.X, {
                if (!isEditing) imagePath?.let { app.media.delete(it) }
                nav.back()
            })
            if (isEditing) {
                Text(stringResource(R.string.edit_post_title), style = TextStyles.title, modifier = Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.weight(1f))
            PillButton(
                stringResource(
                    when {
                        isEditing -> R.string.save
                        replyToId == null -> R.string.publish
                        else -> R.string.reply_action
                    }
                ),
                height = 36.dp,
                enabled = canPublish,
                onClick = {
                    busy = true
                    scope.launch {
                        if (editId != null) {
                            app.social.editPost(editId, text)
                        } else {
                            val opts = if (pollActive && replyToId == null && quoteId == null) pollOptions.toList() else emptyList()
                            app.social.publish(text, imagePath, opts, pollDurations[pollDurationIdx], replyTarget?.post, quotedPostId = quoteId)
                        }
                        nav.back()
                    }
                },
            )
        }
        Divider()
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (replyTarget != null) {
                val handle = replyTarget!!.bot?.handle ?: replyTarget!!.user?.handle ?: ""
                Text(stringResource(R.string.replying_to, handle), style = TextStyles.small)
                Text(
                    replyTarget!!.post.text.take(140), style = TextStyles.bodySecondary,
                    maxLines = 3, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                ProfileAvatar(profile, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp)) {
                        if (text.isEmpty()) {
                            Text(
                                stringResource(if (replyToId == null) R.string.compose_placeholder else R.string.reply_placeholder),
                                style = TextStyles.body.copy(fontSize = 18.sp, lineHeight = 25.sp, color = Palette.Tertiary),
                            )
                        }
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it.take(MAX_CHARS) },
                            textStyle = TextStyles.body.copy(fontSize = 18.sp, lineHeight = 25.sp),
                            visualTransformation = HighlightTransformation,
                            cursorBrush = SolidColor(Palette.White),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                        )
                    }
                    imagePath?.let { path ->
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth()) {
                            AsyncImage(
                                model = MediaStore.modelFor(path), contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(12.dp)),
                            )
                            if (!isEditing) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(30.dp)
                                        .clip(CircleShape).background(Palette.Black.copy(alpha = 0.8f))
                                        .clickable { app.media.delete(path); imagePath = null },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Lucide.X, null, tint = Palette.White, modifier = Modifier.size(16.dp)) }
                            }
                        }
                    }
                    quoted?.let { q ->
                        Spacer(Modifier.height(12.dp))
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.Surface)
                                .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (q.post.authorKind == AuthorKind.BOT) BotAvatar(q.bot, 18.dp) else ProfileAvatar(q.user, 18.dp)
                                Spacer(Modifier.width(6.dp))
                                val qName = q.bot?.name ?: q.user?.name ?: ""
                                val qHandle = q.bot?.handle ?: q.user?.handle ?: ""
                                Text(qName, style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(" @$qHandle", style = TextStyles.bodySecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (q.post.text.isNotBlank()) {
                                Text(q.post.text, style = TextStyles.bodySecondary, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                    if (pollActive && replyToId == null) {
                        Spacer(Modifier.height(12.dp))
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .border(BorderStroke(1.dp, Palette.Divider), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.poll_title), style = TextStyles.label, modifier = Modifier.weight(1f))
                                Text(
                                    stringResource(R.string.remove_poll), style = TextStyles.small.copy(color = Palette.White),
                                    modifier = Modifier.clickable { pollActive = false },
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            pollOptions.forEachIndexed { idx, opt ->
                                Field(
                                    opt, { pollOptions[idx] = it },
                                    stringResource(R.string.poll_option, idx + 1), maxLength = 40,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                            if (pollOptions.size < 4) {
                                Row(
                                    Modifier.clickable { pollOptions.add("") }.padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Lucide.Plus, null, tint = Palette.White, modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.poll_add_option), style = TextStyles.label, modifier = Modifier.padding(start = 6.dp))
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.poll_duration), style = TextStyles.small, modifier = Modifier.padding(bottom = 6.dp))
                            Segmented(
                                listOf(
                                    stringResource(R.string.dur_6h), stringResource(R.string.dur_1d),
                                    stringResource(R.string.dur_3d), stringResource(R.string.dur_7d),
                                ),
                                pollDurationIdx, { pollDurationIdx = it },
                            )
                        }
                    }
                }
            }
        }
        Divider()
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            if (!isEditing) {
                IconAction(
                    Lucide.Image,
                    { if (!pollActive) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    size = 20.dp,
                    tint = if (pollActive) Palette.Disabled else Palette.White,
                )
                Box(
                    Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(6.dp))
                        .border(BorderStroke(1.dp, if (pollActive) Palette.Disabled else Palette.Outline), RoundedCornerShape(6.dp))
                        .clickable(enabled = !pollActive) { showGifPicker = true }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "GIF",
                        fontFamily = Inter,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 11.sp,
                        color = if (pollActive) Palette.Disabled else Palette.White,
                    )
                }
                if (replyToId == null && quoteId == null) {
                    IconAction(
                        Lucide.ListChecks,
                        { if (imagePath == null) pollActive = !pollActive },
                        size = 20.dp,
                        tint = when {
                            imagePath != null -> Palette.Disabled
                            pollActive -> Palette.White
                            else -> Palette.Secondary
                        },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${text.length}/$MAX_CHARS",
                style = TextStyles.small.copy(color = if (text.length > MAX_CHARS - 50) Palette.White else Palette.Secondary),
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }

    if (showGifPicker) {
        GifPickerSheet(
            onDismiss = { showGifPicker = false },
            onSelectUrl = { url ->
                if (!isEditing) imagePath?.let { app.media.delete(it) }
                imagePath = url
                pollActive = false
                showGifPicker = false
            },
            onPickFromGallery = {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
    }
}
