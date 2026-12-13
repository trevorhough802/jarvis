package app.jarvis.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jarvis.assistant.Status.Phase

/** The main screen: the animated core, what Jarvis is doing, the last exchange, and a dock of controls. */
@Composable
fun Home(
    phase: Phase, running: Boolean, state: String, partial: String, heard: String, reply: String,
    voice: Float, wordAt: Long, wordsSupported: Boolean, alert: String,
    onPower: () -> Unit, onTalk: () -> Unit, onSystems: () -> Unit,
    textMode: Boolean = false, screenOn: Boolean = false,
    onCamera: () -> Unit = {}, onScreen: () -> Unit = {}, onChat: () -> Unit = {},
) {
    val accent by animateColorAsState(Hud.color(phase), tween(600), label = "accent")
    Column(
        Modifier.fillMaxSize().background(Hud.Bg).drawBehind { ambient(accent) }.systemBarsPadding().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header: wordmark and status on the left, settings on the right.
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("J.A.R.V.I.S.", style = Type.Eyebrow.copy(letterSpacing = 3.2.sp), color = Hud.Text)
                Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (running) Hud.Green else Hud.Text3, 7.dp)
                    Text(if (running) "Online" else "Off", style = Type.Footnote, color = Hud.Text2, modifier = Modifier.padding(start = 6.dp))
                }
            }
            CircleButton(Icons.Sliders, onSystems, size = 44.dp, description = "Systems")
        }

        AnimatedVisibility(alert.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Row(
                Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(Hud.Red.copy(alpha = 0.12f)).border(0.5.dp, Hud.Red.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .clickable(onClick = onSystems).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Alert, null, tint = Hud.Red, modifier = Modifier.size(18.dp))
                Text(alert, style = Type.Subhead, color = Hud.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                Icon(Icons.Forward, null, tint = Hud.Text3, modifier = Modifier.size(16.dp))
            }
        }

        Spacer(Modifier.weight(0.5f))
        HudCore(phase, voice, wordAt, wordsSupported, Modifier.widthIn(max = 360.dp).fillMaxWidth(0.92f).aspectRatio(1f))

        // What Jarvis is doing
        AnimatedContent(
            phase,
            transitionSpec = {
                (fadeIn(tween(320)) + slideInVertically(tween(320)) { it / 4 }) togetherWith
                    (fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 4 })
            },
            label = "label"
        ) { p ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(title(p), style = Type.Title, color = Hud.Text, textAlign = TextAlign.Center)
                val sub = subtitle(p, state)
                Text(
                    sub.ifBlank { " " }, style = Type.Callout, color = Hud.Text2, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 12.dp, end = 12.dp)
                )
            }
        }

        Spacer(Modifier.weight(0.35f))

        // Last exchange
        val you = if (phase == Phase.LISTENING) partial else heard
        val showReply = reply.isNotBlank() && phase != Phase.LISTENING
        AnimatedVisibility(you.isNotBlank() || showReply, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(
                Modifier.fillMaxWidth().clip(Shapes.Card).background(Hud.Surface.copy(alpha = 0.85f))
                    .border(0.5.dp, Hud.Hairline, Shapes.Card).padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (you.isNotBlank()) Line("You", you, Hud.Text2, Hud.Text)
                if (showReply) Line("Jarvis", reply, accent, Hud.Text)
            }
        }

        // Dock
        Row(
            Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom
        ) {
            CircleButton(Icons.Camera, onCamera, label = "Camera")
            CircleButton(if (screenOn) Icons.Stop else Icons.Screen, onScreen, label = if (screenOn) "Stop" else "Screen",
                active = screenOn, activeColor = Hud.Amber)
            TalkButton(enabled = running, listening = phase == Phase.LISTENING, accent = accent, onClick = onTalk)
            CircleButton(Icons.Chat, onChat, label = if (textMode) "Text" else "Chat", active = textMode, activeColor = Hud.Amber)
            CircleButton(Icons.Power, onPower, label = if (running) "On" else "Off", active = running, activeColor = Hud.Green,
                tint = if (running) Hud.Text else Hud.Cyan)
        }
    }
}

/** The big round mic button in the middle of the dock. */
@Composable
private fun TalkButton(enabled: Boolean, listening: Boolean, accent: Color, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val glow by animateFloatAsState(if (listening) 1f else 0f, tween(400), label = "glow")
    val fill = if (enabled) Hud.Cyan else Hud.Raised
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(70.dp).drawBehind {
                drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.25f + 0.35f * glow), Color.Transparent)), radius = size.minDimension * (0.75f + 0.15f * glow))
            }.scale(if (listening) 1.04f else 1f).clip(CircleShape)
                .background(fill)
                .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = if (enabled) 0.28f else 0f), Color.Transparent)))
                .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Mic, "Talk", tint = if (enabled) Hud.Bg else Hud.Text3, modifier = Modifier.size(30.dp))
        }
        Text("Talk", style = Type.Caption, color = if (enabled) Hud.Text else Hud.Text3, modifier = Modifier.padding(top = 7.dp))
    }
}

private fun title(p: Phase) = when (p) {
    Phase.OFF -> "Off"
    Phase.IDLE -> "Standing by"
    Phase.LISTENING -> "Listening"
    Phase.THINKING -> "Thinking"
    Phase.SPEAKING -> "Speaking"
    Phase.ERROR -> "Needs attention"
}

private fun subtitle(p: Phase, state: String) = when (p) {
    Phase.OFF -> "Tap the power button to wake me up."
    Phase.IDLE -> "Say “Jarvis” whenever you need me."
    Phase.LISTENING -> "Go ahead, I’m listening."
    Phase.THINKING -> "Working on it…"
    Phase.SPEAKING -> ""
    Phase.ERROR -> state
}

@Composable
private fun Line(who: String, text: String, labelColor: Color, color: Color) {
    Column {
        Text(who.uppercase(), style = Type.Eyebrow.copy(fontSize = Type.Caption.fontSize), color = labelColor)
        Text(text, style = Type.Body.copy(fontSize = Type.Headline.fontSize, lineHeight = Type.Headline.lineHeight), color = color,
            maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A soft pool of the accent color behind the core, fading to black. */
private fun DrawScope.ambient(color: Color) {
    val c = Offset(size.width / 2f, size.height * 0.42f)
    drawRect(Brush.radialGradient(listOf(color.copy(alpha = 0.16f), color.copy(alpha = 0.04f), Color.Transparent), center = c, radius = size.width * 1.1f))
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Hud.Bg.copy(alpha = 0.7f)), startY = size.height * 0.6f))
}
