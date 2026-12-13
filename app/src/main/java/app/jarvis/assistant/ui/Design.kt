package app.jarvis.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jarvis.assistant.R

/*
 * The Jarvis design system: one typeface (Inter), one set of colors (see Hud), a type scale,
 * and the few building blocks every screen is made from. Change something here and every
 * screen follows.
 */

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

/** Type scale. Large sizes get slightly tighter letter spacing, small ones slightly looser. */
object Type {
    val LargeTitle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.8).sp)
    val Title = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.6).sp)
    val Title2 = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.4).sp)
    val Headline = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp)
    val Body = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = (-0.15).sp)
    val Callout = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = (-0.1).sp)
    val Subhead = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 19.sp)
    val Footnote = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val Caption = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.2.sp)
    /** Small spaced capitals: section headers and the wordmark. */
    val Eyebrow = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.4.sp)
    val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
}

private val JarvisTypography = Typography().let { t ->
    fun TextStyle.inter() = copy(fontFamily = Inter)
    Typography(
        displayLarge = t.displayLarge.inter(), displayMedium = t.displayMedium.inter(), displaySmall = t.displaySmall.inter(),
        headlineLarge = t.headlineLarge.inter(), headlineMedium = t.headlineMedium.inter(), headlineSmall = t.headlineSmall.inter(),
        titleLarge = t.titleLarge.inter(), titleMedium = t.titleMedium.inter(), titleSmall = t.titleSmall.inter(),
        bodyLarge = Type.Body, bodyMedium = Type.Callout, bodySmall = Type.Footnote,
        labelLarge = t.labelLarge.inter().copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.sp),
        labelMedium = t.labelMedium.inter(), labelSmall = t.labelSmall.inter(),
    )
}

/** Wrap every Jarvis screen in this. */
@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Hud.Cyan, onPrimary = Hud.Bg, secondary = Hud.Cyan, onSecondary = Hud.Bg,
            background = Hud.Bg, onBackground = Hud.Text, surface = Hud.Bg, onSurface = Hud.Text,
            surfaceVariant = Hud.Raised, onSurfaceVariant = Hud.Text2,
            surfaceContainer = Hud.Surface, surfaceContainerHigh = Hud.Raised, surfaceContainerHighest = Hud.Raised,
            outline = Hud.Text3, outlineVariant = Hud.Hairline, error = Hud.Red,
        ),
        typography = JarvisTypography,
    ) {
        CompositionLocalProvider(LocalTextStyle provides Type.Body, LocalContentColor provides Hud.Text, content = content)
    }
}

// ---------------------------------------------------------------- Grouped lists (Systems screen)

/** A titled, rounded group of rows, with an optional explanation underneath. */
@Composable
fun Section(
    title: String? = null, footer: String? = null, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (title != null) Text(title.uppercase(), style = Type.Eyebrow, color = Hud.Text2, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
        Column(
            Modifier.fillMaxWidth().clip(Shapes.Card).background(Hud.Surface).border(0.5.dp, Hud.Hairline, Shapes.Card)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            content = content,
        )
        if (footer != null) Text(footer, style = Type.Footnote, color = Hud.Text3, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

/** Hairline between rows. */
@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(0.5.dp).background(Hud.Hairline))

/** One row in a Section: title, optional subtitle, and something on the right. */
@Composable
fun ListRow(
    title: String, subtitle: String? = null, modifier: Modifier = Modifier,
    titleColor: Color = Hud.Text, leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Box(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.Body, color = titleColor)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = Type.Footnote, color = Hud.Text2, modifier = Modifier.padding(top = 2.dp))
        }
        if (trailing != null) { Box(Modifier.width(12.dp)); trailing() }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(title, subtitle, onClick = { onChange(!checked) }) { JSwitch(checked, onChange) }
}

/** A row you pick from a list (the check mark shows the chosen one). */
@Composable
fun ChoiceRow(title: String, selected: Boolean, detail: String? = null, detailColor: Color = Hud.Text3, onClick: () -> Unit) {
    ListRow(title, onClick = onClick, titleColor = Hud.Text) {
        if (detail != null) Text(detail, style = Type.Footnote, color = detailColor)
        Box(Modifier.width(10.dp))
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Check, null, tint = Hud.Cyan, modifier = Modifier.size(20.dp))
        }
    }
}

/** A small colored dot with a label, e.g. "● Online". */
@Composable
fun StatusDot(color: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(color))

/** Green check / empty ring, for setup items. */
@Composable
fun CheckBadge(ok: Boolean) {
    Box(
        Modifier.size(22.dp).clip(CircleShape)
            .background(if (ok) Hud.Green else Color.Transparent)
            .border(1.5.dp, if (ok) Hud.Green else Hud.Text3, CircleShape),
        contentAlignment = Alignment.Center,
    ) { if (ok) Icon(Icons.Check, null, tint = Hud.Bg, modifier = Modifier.size(14.dp)) }
}

/** A slim capsule meter (0..1). */
@Composable
fun Meter(value: Float, modifier: Modifier = Modifier, color: Color = Hud.Cyan) {
    val v by animateFloatAsState(value.coerceIn(0f, 1f), tween(120), label = "meter")
    Box(modifier.height(6.dp).clip(CircleShape).background(Hud.Track)) {
        Box(Modifier.fillMaxWidth(v).height(6.dp).clip(CircleShape).background(color))
    }
}

// ---------------------------------------------------------------- Controls

object Shapes {
    val Card = RoundedCornerShape(22.dp)
    val Field = RoundedCornerShape(14.dp)
    val Pill = RoundedCornerShape(50)
}

/** Buttons shrink a touch while pressed, like on iOS. */
@Composable
private fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.6f, stiffness = 900f), label = "press")
    return s
}

/** Filled capsule button for the main action on a screen. */
@Composable
fun PrimaryButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    color: Color = Hud.Cyan, icon: ImageVector? = null,
) {
    val src = remember { MutableInteractionSource() }
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.height(50.dp).scale(pressScale(src)), shape = Shapes.Pill,
        interactionSource = src, contentPadding = PaddingValues(horizontal = 22.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color, contentColor = Hud.Bg,
            disabledContainerColor = Hud.Raised, disabledContentColor = Hud.Text3,
        ),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Box(Modifier.width(8.dp)) }
        Text(label, style = Type.Headline, maxLines = 1)
    }
}

/** Tinted glass capsule for secondary actions. */
@Composable
fun SecondaryButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    color: Color = Hud.Cyan, icon: ImageVector? = null, height: Dp = 44.dp,
) {
    val src = remember { MutableInteractionSource() }
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.height(height).scale(pressScale(src)), shape = Shapes.Pill,
        interactionSource = src, contentPadding = PaddingValues(horizontal = 18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color.copy(alpha = 0.14f), contentColor = color,
            disabledContainerColor = Hud.Raised, disabledContentColor = Hud.Text3,
        ),
        elevation = null,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(17.dp)); Box(Modifier.width(7.dp)) }
        Text(label, style = Type.Callout.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

/** Plain colored text that acts as a button. */
@Composable
fun TextAction(label: String, onClick: () -> Unit, color: Color = Hud.Cyan, enabled: Boolean = true) {
    Text(
        label, style = Type.Callout.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) color else Hud.Text3,
        modifier = Modifier.clip(Shapes.Pill).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/** Round glass button with an icon (and optional label underneath). */
@Composable
fun CircleButton(
    icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 52.dp,
    tint: Color = Hud.Text, active: Boolean = false, activeColor: Color = Hud.Cyan, enabled: Boolean = true,
    label: String? = null, description: String? = label,
) {
    val src = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (active) activeColor.copy(alpha = 0.2f) else Hud.Glass, tween(250), label = "bg")
    val fg = when { !enabled -> Hud.Text3; active -> activeColor; else -> tint }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size).scale(pressScale(src)).clip(CircleShape).background(bg)
                .border(0.5.dp, if (active) activeColor.copy(alpha = 0.45f) else Hud.GlassEdge, CircleShape)
                .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, description, tint = fg, modifier = Modifier.size(size * 0.42f)) }
        if (label != null) Text(label, style = Type.Caption, color = if (active) activeColor else Hud.Text2, modifier = Modifier.padding(top = 7.dp))
    }
}

@Composable
fun JSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked = checked, onCheckedChange = onChange,
    colors = SwitchDefaults.colors(
        checkedThumbColor = Color.White, checkedTrackColor = Hud.Cyan, checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color(0xFFD5DBE2), uncheckedTrackColor = Hud.Track, uncheckedBorderColor = Color.Transparent,
    ),
)

@Composable
fun JSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier) = Slider(
    value = value, onValueChange = onChange, valueRange = range, modifier = modifier,
    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Hud.Cyan, inactiveTrackColor = Hud.Track),
)

@Composable
fun JTextField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    secret: Boolean = false,
) = OutlinedTextField(
    value = value, onValueChange = onChange, singleLine = true, modifier = modifier.fillMaxWidth(),
    label = { Text(label, style = Type.Footnote) }, shape = Shapes.Field, textStyle = Type.Body,
    visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else VisualTransformation.None,
    colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Hud.Raised, unfocusedContainerColor = Hud.Raised,
        focusedBorderColor = Hud.Cyan.copy(alpha = 0.7f), unfocusedBorderColor = Color.Transparent,
        focusedLabelColor = Hud.Cyan, unfocusedLabelColor = Hud.Text2, cursorColor = Hud.Cyan,
        focusedTextColor = Hud.Text, unfocusedTextColor = Hud.Text,
    ),
)

/** Top bar for inner screens: round back button and a centered title. */
@Composable
fun TopBar(title: String, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleButton(Icons.Back, onBack, size = 40.dp, description = "Back")
        Text(title, style = Type.Headline, color = Hud.Text, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Row(Modifier.width(40.dp), horizontalArrangement = Arrangement.End, content = trailing)
    }
}

// ---------------------------------------------------------------- Icons

/** Line icons drawn on a 24x24 grid. The same paths are used in the design preview. */
object Icons {
    private fun icon(name: String, d: String, stroke: Float = 1.7f, filled: Boolean = false) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(d),
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = if (filled) null else SolidColor(Color.Black),
            strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()

    val Mic = icon("mic", "M12 3.5a3 3 0 0 0-3 3v5.5a3 3 0 0 0 6 0V6.5a3 3 0 0 0-3-3z M5.5 11.5a6.5 6.5 0 0 0 13 0 M12 18v2.5")
    val Camera = icon("camera", "M3.5 8.5A2 2 0 0 1 5.5 6.5h2l1.5-2h6l1.5 2h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z M15.25 13a3.25 3.25 0 1 1-6.5 0a3.25 3.25 0 1 1 6.5 0z")
    val Screen = icon("screen", "M7.5 3.5h9a1.5 1.5 0 0 1 1.5 1.5v14a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5a1.5 1.5 0 0 1 1.5-1.5z M10.5 17.5h3")
    val Chat = icon("chat", "M20 11.5c0 4.1-3.6 7.5-8 7.5c-1.2 0-2.3-.2-3.3-.7L4 19.5l1.2-3.7A7.2 7.2 0 0 1 4 11.5C4 7.4 7.6 4 12 4s8 3.4 8 7.5z")
    val Power = icon("power", "M12 3.5v7.5 M7.2 6.3a7.2 7.2 0 1 0 9.6 0")
    val Sliders = icon("sliders", "M4 7.5h8.5 M19.5 7.5H20 M4 16.5h.5 M11.5 16.5H20 M18.5 7.5a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0z M10.5 16.5a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0z")
    val Back = icon("back", "M14.5 5.5L8 12l6.5 6.5", stroke = 2f)
    val Forward = icon("forward", "M9.5 5.5L16 12l-6.5 6.5", stroke = 2f)
    val Close = icon("close", "M6.5 6.5l11 11 M17.5 6.5l-11 11", stroke = 2f)
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7.5", stroke = 2.4f)
    val Send = icon("send", "M12 19V5.5 M6 11l6-6 6 6", stroke = 2.2f)
    val Flip = icon("flip", "M4.5 12a7.5 7.5 0 0 1 13-5.1L19.5 9 M19.5 4.5V9H15 M19.5 12a7.5 7.5 0 0 1-13 5.1L4.5 15 M4.5 19.5V15H9")
    val Sparkle = icon("sparkle", "M12 3.5l1.9 5.1L19 10.5l-5.1 1.9L12 17.5l-1.9-5.1L5 10.5l5.1-1.9z M18.5 16v4 M16.5 18h4")
    val Speaker = icon("speaker", "M4.5 9.5v5h3.3l4.7 4V5.5l-4.7 4z M15.5 9a4.2 4.2 0 0 1 0 6 M18 6.5a7.8 7.8 0 0 1 0 11")
    val Stop = icon("stop", "M7 8.5A1.5 1.5 0 0 1 8.5 7h7A1.5 1.5 0 0 1 17 8.5v7a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 15.5z", filled = true)
    val Alert = icon("alert", "M12 8v5 M12 16.3v.2 M10.3 4.3L3 17a2 2 0 0 0 1.7 3h14.6a2 2 0 0 0 1.7-3L13.7 4.3a2 2 0 0 0-3.4 0z")
    val Auto = icon("auto", "M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12s-3.5 6.5-9.5 6.5S2.5 12 2.5 12z M14.75 12a2.75 2.75 0 1 1-5.5 0a2.75 2.75 0 1 1 5.5 0z")
}
