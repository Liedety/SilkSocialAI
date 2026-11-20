package ai.silksocial.app.ui.components

import ai.silksocial.app.R
import ai.silksocial.app.sim.MediaHit
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/** Monochrome bottom sheet for searching animated GIFs online or choosing a GIF from the gallery. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GifPickerSheet(
    onDismiss: () -> Unit,
    onSelectUrl: (String) -> Unit,
    onPickFromGallery: () -> Unit,
) {
    val app = LocalApp.current
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<MediaHit>>(emptyList()) }

    LaunchedEffect(query) {
        loading = true
        if (query.isNotBlank()) delay(380)
        results = runCatching { app.mediaSearch.searchGifs(query.ifBlank { "reaction meme" }, limit = 24) }.getOrDefault(emptyList())
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Palette.Surface,
        contentColor = Palette.White,
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.gif_picker_title), style = TextStyles.title, modifier = Modifier.weight(1f))
                PillButton(
                    stringResource(R.string.gif_from_gallery),
                    style = ButtonStyle.OUTLINED,
                    height = 32.dp,
                    onClick = { onDismiss(); onPickFromGallery() },
                )
            }
            Spacer(Modifier.height(12.dp))
            Field(
                value = query,
                onValueChange = { query = it },
                label = stringResource(R.string.search),
                placeholder = stringResource(R.string.gif_search_placeholder),
            )
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(340.dp)) {
                when {
                    loading -> Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                        PulseDots()
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.gif_loading), style = TextStyles.small)
                    }
                    results.isEmpty() -> CenteredMessage(stringResource(R.string.gif_empty))
                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(results, key = { it.url }) { hit ->
                            AsyncImage(
                                model = hit.previewUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1.35f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Palette.Elevated)
                                    .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(8.dp))
                                    .clickable { onSelectUrl(hit.url) },
                            )
                        }
                    }
                }
            }
        }
    }
}
