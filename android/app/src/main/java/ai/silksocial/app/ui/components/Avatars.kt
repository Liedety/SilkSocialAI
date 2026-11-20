package ai.silksocial.app.ui.components

import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File
import kotlin.math.absoluteValue
import kotlin.random.Random

private fun grayFor(seed: Long, min: Int, max: Int): Color {
    val v = min + (seed.absoluteValue % (max - min + 1)).toInt()
    return Color(v, v, v)
}

/** Deterministic monochrome avatar: a symmetric 5x5 pattern or initials. */
@Composable
fun GeneratedAvatar(seed: Long, name: String, initials: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val bg = grayFor(seed, 26, 52)
    if (initials) {
        val letters = name.split(' ', '_', '.').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifBlank { "?" }
        Box(modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
            Text(letters, fontFamily = Inter, fontWeight = FontWeight.SemiBold, color = Palette.White, fontSize = (size.value * 0.38f).sp)
        }
        return
    }
    val cells = remember(seed) {
        val r = Random(seed)
        BooleanArray(15) { r.nextFloat() < 0.5f }
    }
    val fg = grayFor(seed / 7, 150, 235)
    Canvas(modifier.size(size).clip(CircleShape).background(bg)) {
        val pad = this.size.width * 0.2f
        val cell = (this.size.width - pad * 2) / 5f
        for (x in 0 until 3) for (y in 0 until 5) {
            if (!cells[x * 5 + y]) continue
            listOf(x, 4 - x).distinct().forEach { cx ->
                drawRect(fg, Offset(pad + cx * cell, pad + y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

@Composable
fun ImageOrFallback(model: Any?, size: Dp, fallback: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape)) {
        fallback()
        if (model != null) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(model).crossfade(150).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun BotAvatar(bot: BotEntity?, size: Dp, modifier: Modifier = Modifier) {
    if (bot == null) {
        Box(modifier.size(size).clip(CircleShape).background(Palette.Elevated))
        return
    }
    val model: Any? = bot.avatarLocal?.let { File(it) } ?: bot.avatarUrl
    ImageOrFallback(model, size, {
        GeneratedAvatar(bot.avatarSeed, bot.name, bot.avatarKind == AvatarKind.INITIALS, size)
    }, modifier)
}

@Composable
fun ProfileAvatar(profile: UserProfileEntity?, size: Dp, modifier: Modifier = Modifier) {
    val model: Any? = profile?.avatarPath?.let { File(it) }
    ImageOrFallback(model, size, {
        GeneratedAvatar((profile?.handle ?: "me").hashCode().toLong() * 31, profile?.name ?: "", true, size)
    }, modifier)
}
