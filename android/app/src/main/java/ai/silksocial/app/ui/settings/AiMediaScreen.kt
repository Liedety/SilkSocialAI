package ai.silksocial.app.ui.settings

import ai.silksocial.app.R
import ai.silksocial.app.data.repo.AiMediaItem
import ai.silksocial.app.data.repo.AiMediaKind
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.components.UnderlineTabs
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.composables.icons.lucide.ArrowUpRight
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.CheckCheck
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.SquareCheck
import com.composables.icons.lucide.Trash2
import com.composables.icons.lucide.X
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AiMediaScreen(nav: Nav) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val allItems by remember { app.social.aiMediaItems() }.collectAsStateWithLifecycle(emptyList())

    var filterTab by rememberSaveable { mutableIntStateOf(0) }
    var selectMode by remember { mutableStateOf(false) }
    val selectedKeys = remember { mutableStateListOf<String>() }
    var previewItem by remember { mutableStateOf<AiMediaItem?>(null) }
    var confirmDeleteItems by remember { mutableStateOf<List<AiMediaItem>?>(null) }
    var deleting by remember { mutableStateOf(false) }

    val filtered = remember(allItems, filterTab) {
        when (filterTab) {
            1 -> allItems.filter { it.kind == AiMediaKind.POST }
            2 -> allItems.filter { it.kind == AiMediaKind.AVATAR }
            3 -> allItems.filter { it.kind == AiMediaKind.CHAT }
            else -> allItems
        }
    }

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding()) {
        if (selectMode) {
            TopBar(
                title = stringResource(R.string.ai_media_selected_fmt, selectedKeys.size),
                onBack = { selectMode = false; selectedKeys.clear() },
                actions = {
                    IconAction(
                        Lucide.CheckCheck,
                        onClick = {
                            val visible = filtered.map { it.key }
                            if (visible.isNotEmpty() && visible.all { it in selectedKeys }) {
                                selectedKeys.removeAll(visible.toSet())
                            } else {
                                selectedKeys.clear()
                                selectedKeys.addAll(visible)
                            }
                        },
                    )
                    IconAction(
                        Lucide.Trash2,
                        onClick = {
                            val targets = allItems.filter { it.key in selectedKeys }
                            if (targets.isNotEmpty()) confirmDeleteItems = targets
                        },
                        tint = if (selectedKeys.isNotEmpty()) Palette.White else Palette.Disabled,
                    )
                },
            )
        } else {
            TopBar(
                title = stringResource(R.string.ai_media_title),
                subtitle = stringResource(R.string.ai_media_count, filtered.size),
                onBack = nav::back,
                actions = {
                    if (filtered.isNotEmpty()) {
                        IconAction(Lucide.SquareCheck, onClick = { selectMode = true; selectedKeys.clear() })
                    }
                },
            )
        }

        UnderlineTabs(
            listOf(
                stringResource(R.string.ai_media_tab_all),
                stringResource(R.string.ai_media_tab_posts),
                stringResource(R.string.ai_media_tab_avatars),
                stringResource(R.string.ai_media_tab_chats),
            ),
            filterTab,
            { filterTab = it },
        )

        if (filtered.isEmpty()) {
            CenteredMessage(
                stringResource(R.string.ai_media_empty),
                stringResource(R.string.ai_media_empty_desc),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(filtered, key = { it.key }) { item ->
                    val selected = item.key in selectedKeys
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .background(Palette.Surface)
                            .combinedClickable(
                                onClick = {
                                    if (selectMode) {
                                        if (selected) selectedKeys.remove(item.key) else selectedKeys.add(item.key)
                                    } else {
                                        previewItem = item
                                    }
                                },
                                onLongClick = {
                                    if (!selectMode) {
                                        selectMode = true
                                        selectedKeys.clear()
                                        selectedKeys.add(item.key)
                                    } else {
                                        if (selected) selectedKeys.remove(item.key) else selectedKeys.add(item.key)
                                    }
                                },
                            ),
                    ) {
                        AsyncImage(
                            model = MediaStore.modelFor(item.imagePath),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (selected) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Palette.Black.copy(alpha = 0.28f))
                                    .border(BorderStroke(2.dp, Palette.White)),
                            )
                        }
                        val showKindBadge = filterTab == 0 || MediaStore.isGif(item.imagePath)
                        if (showKindBadge) {
                            val badgeText = buildString {
                                if (filterTab == 0) {
                                    append(
                                        when (item.kind) {
                                            AiMediaKind.POST -> stringResource(R.string.ai_media_tag_post)
                                            AiMediaKind.AVATAR -> stringResource(R.string.ai_media_tag_avatar)
                                            AiMediaKind.CHAT -> stringResource(R.string.ai_media_tag_chat)
                                        }
                                    )
                                }
                                if (MediaStore.isGif(item.imagePath)) {
                                    if (isNotEmpty()) append(" · ")
                                    append("GIF")
                                }
                            }
                            Text(
                                badgeText,
                                fontFamily = Inter,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.sp,
                                color = Palette.White,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Palette.Black.copy(alpha = 0.78f))
                                    .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                        if (selectMode) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) Palette.White else Palette.Black.copy(alpha = 0.65f))
                                    .border(BorderStroke(1.5.dp, Palette.White), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(Lucide.Check, null, tint = Palette.Black, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    previewItem?.let { item ->
        Dialog(
            onDismissRequest = { previewItem = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            var scale by remember(item.key) { mutableFloatStateOf(1f) }
            var offset by remember(item.key) { mutableStateOf(Offset.Zero) }
            val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                scale = (scale * zoomChange).coerceIn(1f, 4f)
                offset = if (scale > 1f) offset + panChange else Offset.Zero
            }

            Box(Modifier.fillMaxSize().background(Palette.Black)) {
                AsyncImage(
                    model = MediaStore.modelFor(item.imagePath),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(item.key) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.2f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .transformable(transformState)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )

                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconAction(Lucide.X, { previewItem = null })
                    Spacer(Modifier.weight(1f))
                    val hasSource = item.kind != AiMediaKind.CHAT || item.chatId != null
                    if (hasSource) {
                        IconAction(
                            Lucide.ArrowUpRight,
                            onClick = {
                                previewItem = null
                                when (item.kind) {
                                    AiMediaKind.POST -> nav.go(Routes.post(item.targetId))
                                    AiMediaKind.AVATAR -> nav.go(Routes.bot(item.targetId))
                                    AiMediaKind.CHAT -> item.chatId?.let { nav.go(Routes.chat(it)) }
                                }
                            },
                        )
                    }
                }

                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Palette.Black.copy(alpha = 0.85f))
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (item.kind) {
                                AiMediaKind.POST -> stringResource(R.string.ai_media_tag_post)
                                AiMediaKind.AVATAR -> stringResource(R.string.ai_media_tag_avatar)
                                AiMediaKind.CHAT -> stringResource(R.string.ai_media_tag_chat)
                            },
                            style = TextStyles.small,
                        )
                        if (item.caption.isNotBlank()) {
                            Text(
                                item.caption,
                                style = TextStyles.body,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    PillButton(
                        text = stringResource(R.string.delete_action),
                        style = ButtonStyle.OUTLINED,
                        height = 36.dp,
                        onClick = { confirmDeleteItems = listOf(item) },
                    )
                }
            }
        }
    }

    confirmDeleteItems?.let { list ->
        AlertDialog(
            onDismissRequest = { if (!deleting) confirmDeleteItems = null },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.ai_media_delete_title), style = TextStyles.title) },
            text = { Text(stringResource(R.string.ai_media_delete_confirm, list.size), style = TextStyles.bodySecondary) },
            confirmButton = {
                PillButton(
                    text = stringResource(R.string.delete_action),
                    height = 36.dp,
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            app.social.deleteAiMedia(list)
                            deleting = false
                            confirmDeleteItems = null
                            previewItem = null
                            selectMode = false
                            selectedKeys.clear()
                        }
                    },
                )
            },
            dismissButton = {
                PillButton(
                    text = stringResource(R.string.cancel),
                    style = ButtonStyle.TEXT,
                    height = 36.dp,
                    enabled = !deleting,
                    onClick = { confirmDeleteItems = null },
                )
            },
        )
    }
}
