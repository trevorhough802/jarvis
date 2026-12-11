package app.jarvis.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jarvis.assistant.Status.Phase

private val Mono = FontFamily.Monospace

/** The main screen: the animated core, what Jarvis is doing, the last exchange, and two buttons. */
@Composable
fun Home(
    phase: Phase, running: Boolean, state: String, partial: String, heard: String, reply: String,
    voice: Float, wordAt: Long, wordsSupported: Boolean, alert: String,
    onPower: () -> Unit, onTalk: () -> Unit, onSystems: () -> Unit,
    textMode: Boolean = false, screenOn: Boolean = false,
    onCamera: () -> Unit = {}, onScreen: () -> Unit = {}, onChat: () -> Unit = {},
) {
    val accent by animateColorAsState(Hud.color(phase), tween(500), label = "accent")
    Column(
        Modifier.fillMaxSize().background(Hud.Bg).drawBehind { grid(accent) }.systemBarsPadding().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("J.A.R.V.I.S.", color = Hud.Cyan, fontFamily = Mono, fontSize = 22.sp, letterSpacing = 6.sp, fontWeight = FontWeight.Bold)
                Text(if (running) "ONLINE" else "OFFLINE", color = accent.copy(alpha = 0.7f), fontFamily = Mono, fontSize = 11.sp, letterSpacing = 3.sp)
            }
            TextButton(onClick = onSystems) {
                Text("SYSTEMS ⚙", color = Hud.Cyan, fontFamily = Mono, fontSize = 12.sp, letterSpacing = 2.sp)
            }
        }

        if (alert.isNotBlank()) {
            Text(
                alert, color = Hud.Red, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth()
                    .border(1.dp, Hud.Red.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                    .clickable(onClick = onSystems).padding(10.dp)
            )
        }

        Spacer(Modifier.weight(0.6f))
        HudCore(phase, voice, wordAt, wordsSupported, Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(1f))

        // What Jarvis is doing
        AnimatedContent(phase, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(250)) }, label = "label") { p ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title(p), color = Hud.color(p), fontFamily = Mono, fontSize = 20.sp, letterSpacing = 6.sp, fontWeight = FontWeight.Bold)
                Text(
                    subtitle(p, state), color = Hud.Dim, fontSize = 13.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        Spacer(Modifier.weight(0.4f))

        // Last exchange
        val you = if (phase == Phase.LISTENING) partial else heard
        if (you.isNotBlank() || reply.isNotBlank()) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 72.dp).bracketFrame(accent).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (you.isNotBlank()) Line("YOU", you, Hud.Ice)
                if (reply.isNotBlank() && phase != Phase.LISTENING) Line("JARVIS", reply, Hud.Cyan)
            }
        }

        // Eyes and chat
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("◉ CAMERA", Hud.Cyan, Modifier.weight(1f), onCamera)
            SmallButton(if (screenOn) "■ STOP SCREEN" else "▣ SCREEN", if (screenOn) Hud.Amber else Hud.Cyan, Modifier.weight(1f), onScreen)
            SmallButton(if (textMode) "💬 TEXT" else "💬 CHAT", if (textMode) Hud.Amber else Hud.Cyan, Modifier.weight(1f), onChat)
        }

        // Buttons
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HudButton(if (running) "POWER OFF" else "POWER ON", if (running) Hud.Dim else Hud.Cyan, Modifier.weight(1f), onPower)
            HudButton("TALK", Hud.Cyan, Modifier.weight(1f), onTalk, enabled = running)
        }
    }
}

private fun title(p: Phase) = when (p) {
    Phase.OFF -> "OFFLINE"
    Phase.IDLE -> "STANDING BY"
    Phase.LISTENING -> "LISTENING"
    Phase.THINKING -> "THINKING"
    Phase.SPEAKING -> "SPEAKING"
    Phase.ERROR -> "ATTENTION"
}

private fun subtitle(p: Phase, state: String) = when (p) {
    Phase.OFF -> "Tap Power on to wake me up."
    Phase.IDLE -> "Say \"Jarvis\" whenever you need me."
    Phase.LISTENING -> "Go ahead, I'm listening."
    Phase.THINKING -> "Working on it..."
    Phase.SPEAKING -> ""
    Phase.ERROR -> state
}

@Composable
private fun Line(who: String, text: String, color: Color) {
    Row {
        Text(who, color = color.copy(alpha = 0.6f), fontFamily = Mono, fontSize = 11.sp, letterSpacing = 2.sp,
            modifier = Modifier.padding(top = 2.dp, end = 10.dp).widthIn(min = 54.dp))
        Text(text, color = color, fontSize = 15.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HudButton(label: String, color: Color, modifier: Modifier, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, color.copy(alpha = if (enabled) 0.8f else 0.25f)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = color.copy(alpha = 0.08f), contentColor = color),
    ) { Text(label, fontFamily = Mono, letterSpacing = 3.sp, fontSize = 14.sp) }
}

@Composable
private fun SmallButton(label: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = color.copy(alpha = 0.05f), contentColor = color),
    ) { Text(label, fontFamily = Mono, letterSpacing = 1.sp, fontSize = 11.sp, maxLines = 1) }
}

/** A thin panel with bright corner brackets, like a heads-up display. */
private fun Modifier.bracketFrame(color: Color) = this.drawBehind {
    val k = 14.dp.toPx(); val w = 1.5.dp.toPx()
    drawRect(color.copy(alpha = 0.05f))
    drawRect(color.copy(alpha = 0.18f), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
    val c = color.copy(alpha = 0.9f)
    val (x1, y1, x2, y2) = listOf(0f, 0f, size.width, size.height)
    drawLine(c, Offset(x1, y1), Offset(x1 + k, y1), w); drawLine(c, Offset(x1, y1), Offset(x1, y1 + k), w)
    drawLine(c, Offset(x2, y1), Offset(x2 - k, y1), w); drawLine(c, Offset(x2, y1), Offset(x2, y1 + k), w)
    drawLine(c, Offset(x1, y2), Offset(x1 + k, y2), w); drawLine(c, Offset(x1, y2), Offset(x1, y2 - k), w)
    drawLine(c, Offset(x2, y2), Offset(x2 - k, y2), w); drawLine(c, Offset(x2, y2), Offset(x2, y2 - k), w)
}

/** Faint background grid and vignette. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.grid(color: Color) {
    val step = 32.dp.toPx()
    val line = color.copy(alpha = 0.04f)
    var x = 0f
    while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
    var y = 0f
    while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += step }
    drawRect(Brush.radialGradient(listOf(Color.Transparent, Hud.Bg.copy(alpha = 0.85f)), center = center, radius = size.maxDimension * 0.7f))
}
