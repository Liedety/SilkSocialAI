package ai.silksocial.app.ui.components

import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.Lucide

@Composable
fun Divider(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 0.5.dp, color = Palette.Divider)

@Composable
fun Clickable(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Box(modifier.clickable(enabled = enabled, onClick = onClick)) { content() }
}

@Composable
fun IconAction(icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 22.dp, tint: Color = Palette.White, contentDescription: String? = null) {
    Box(modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size))
    }
}

@Composable
fun TopBar(
    title: String?,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(Modifier.background(Palette.Black).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconAction(Lucide.ArrowLeft, onBack) else Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                if (title != null) Text(title, style = TextStyles.title.copy(fontSize = 18.sp), maxLines = 1)
                if (subtitle != null) Text(subtitle, style = TextStyles.small, maxLines = 1)
            }
            actions()
        }
        Divider()
    }
}

enum class ButtonStyle { FILLED, OUTLINED, TEXT }

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.FILLED,
    enabled: Boolean = true,
    height: Dp = 40.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp),
) {
    val bg = when {
        style != ButtonStyle.FILLED -> Color.Transparent
        enabled -> Palette.White
        else -> Palette.Disabled
    }
    val fg = when {
        style == ButtonStyle.FILLED -> Palette.Black
        enabled -> Palette.White
        else -> Palette.Tertiary
    }
    Box(
        modifier
            .height(height)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .then(if (style == ButtonStyle.OUTLINED) Modifier.border(BorderStroke(1.dp, Palette.Outline), RoundedCornerShape(50)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = fg, maxLines = 1)
    }
}

@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLength: Int = 500,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    supporting: String? = null,
) {
    Column(modifier) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .border(BorderStroke(1.dp, Palette.Outline), RoundedCornerShape(6.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = TextStyles.small, modifier = Modifier.weight(1f))
                if (maxLength < 500) Text("${value.length}/$maxLength", style = TextStyles.small)
            }
            Spacer(Modifier.height(2.dp))
            Box {
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = TextStyles.body.copy(color = Palette.Tertiary, fontSize = 16.sp))
                BasicTextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(maxLength)) },
                    textStyle = TextStyles.body.copy(fontSize = 16.sp),
                    singleLine = singleLine,
                    minLines = minLines,
                    cursorBrush = SolidColor(Palette.White),
                    visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (supporting != null) Text(supporting, style = TextStyles.small, modifier = Modifier.padding(top = 4.dp, start = 2.dp))
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = TextStyles.section, modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp))
}

@Composable
fun SettingRow(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TextStyles.body)
            if (subtitle != null) Text(subtitle, style = TextStyles.small, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

@Composable
fun MonoSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked, onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Palette.Black, checkedTrackColor = Palette.White, checkedBorderColor = Palette.White,
            uncheckedThumbColor = Palette.Secondary, uncheckedTrackColor = Palette.Black, uncheckedBorderColor = Palette.Outline,
        ),
    )
}

@Composable
fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(title, subtitle, onClick = { onChange(!checked) }) { MonoSwitch(checked, onChange) }

@Composable
fun SliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    subtitle: String? = null,
    onChange: (Float) -> Unit,
    onChangeFinished: () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = TextStyles.body, modifier = Modifier.weight(1f))
            Text(valueLabel, style = TextStyles.body.copy(color = Palette.Secondary))
        }
        if (subtitle != null) Text(subtitle, style = TextStyles.small, modifier = Modifier.padding(top = 2.dp))
        Slider(
            value = value, onValueChange = onChange, valueRange = range, steps = steps,
            onValueChangeFinished = onChangeFinished,
            colors = SliderDefaults.colors(
                thumbColor = Palette.White, activeTrackColor = Palette.White, inactiveTrackColor = Palette.Divider,
                activeTickColor = Palette.Black, inactiveTickColor = Palette.Outline,
            ),
        )
    }
}

/** Segmented choice: text options, selected one is white text with underline, others secondary. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).border(BorderStroke(1.dp, Palette.Divider), RoundedCornerShape(6.dp)),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).height(38.dp)
                    .background(if (i == selected) Palette.White else Color.Transparent)
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, maxLines = 1, fontFamily = Inter, fontSize = 13.sp,
                    fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (i == selected) Palette.Black else Palette.Secondary,
                )
            }
        }
    }
}

/** Tabs with a smooth animated white indicator under the active label. */
@Composable
fun UnderlineTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, label ->
                val active = i == selected
                val textColor = animateColorAsState(if (active) Palette.White else Palette.Secondary, tween(180), label = "tabText").value
                val barWidth = animateDpAsState(if (active) 56.dp else 0.dp, tween(200), label = "tabBar").value
                Column(
                    Modifier.weight(1f).clickable { onSelect(i) }.padding(top = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        maxLines = 1,
                        style = TextStyle(
                            fontFamily = Inter, fontSize = 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                        ),
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.width(barWidth).height(3.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (active) Palette.White else Color.Transparent)
                    )
                }
            }
        }
        Divider()
    }
}

@Composable
fun CenteredMessage(title: String, body: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.Start) {
        Text(title, style = TextStyles.title)
        if (body != null) Text(body, style = TextStyles.bodySecondary, modifier = Modifier.padding(top = 8.dp))
    }
}
