package ai.silksocial.app.ui.theme

import ai.silksocial.app.R
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Palette {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF0B0B0B)
    val Elevated = Color(0xFF141414)
    val Field = Color(0xFF101010)
    val Divider = Color(0xFF242424)
    val Outline = Color(0xFF3A3A3A)
    val White = Color(0xFFFFFFFF)
    val Secondary = Color(0xFF8B8B8B)
    val Tertiary = Color(0xFF5E5E5E)
    val Disabled = Color(0xFF3F3F3F)
}

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

object TextStyles {
    val body = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp, color = Palette.White, letterSpacing = 0.sp)
    val bodySecondary = body.copy(color = Palette.Secondary)
    val name = body.copy(fontWeight = FontWeight.SemiBold)
    val small = TextStyle(fontFamily = Inter, fontSize = 13.sp, lineHeight = 17.sp, color = Palette.Secondary)
    val title = TextStyle(fontFamily = Inter, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = Palette.White)
    val headline = TextStyle(fontFamily = Inter, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = Palette.White, letterSpacing = (-0.3).sp)
    val label = TextStyle(fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.White)
    val section = TextStyle(fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.Secondary, letterSpacing = 0.6.sp)
}

/** Disables any pressed-state highlighting across the app. */
object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        object : Modifier.Node(), DrawModifierNode {
            override fun ContentDrawScope.draw() = drawContent()
        }

    override fun equals(other: Any?) = other === this
    override fun hashCode() = 7
}

private val colors = darkColorScheme(
    primary = Palette.White,
    onPrimary = Palette.Black,
    primaryContainer = Palette.Elevated,
    onPrimaryContainer = Palette.White,
    secondary = Palette.Secondary,
    onSecondary = Palette.Black,
    background = Palette.Black,
    onBackground = Palette.White,
    surface = Palette.Black,
    onSurface = Palette.White,
    surfaceVariant = Palette.Elevated,
    onSurfaceVariant = Palette.Secondary,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.Elevated,
    surfaceContainerHighest = Palette.Elevated,
    surfaceContainerLow = Palette.Surface,
    surfaceContainerLowest = Palette.Black,
    outline = Palette.Outline,
    outlineVariant = Palette.Divider,
    error = Palette.White,
    onError = Palette.Black,
    inverseSurface = Palette.White,
    inverseOnSurface = Palette.Black,
    scrim = Color(0xCC000000),
    surfaceTint = Color.Transparent,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SilkTheme(content: @Composable () -> Unit) {
    val typography = Typography().run {
        copy(
            bodyLarge = bodyLarge.copy(fontFamily = Inter),
            bodyMedium = bodyMedium.copy(fontFamily = Inter),
            bodySmall = bodySmall.copy(fontFamily = Inter),
            labelLarge = labelLarge.copy(fontFamily = Inter),
            labelMedium = labelMedium.copy(fontFamily = Inter),
            titleLarge = titleLarge.copy(fontFamily = Inter),
            titleMedium = titleMedium.copy(fontFamily = Inter),
        )
    }
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(
            LocalIndication provides NoIndication,
            LocalRippleConfiguration provides null,
            content = content,
        )
    }
}
