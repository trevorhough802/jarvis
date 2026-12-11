package app.jarvis.assistant.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jarvis.assistant.Status
import app.jarvis.assistant.chat.Conversation
import kotlinx.coroutines.delay

private val Mono = FontFamily.Monospace

/** Chat with Jarvis by typing. The switch at the top picks whether he answers out loud or in text only. */
@Composable
fun ChatScreen(phase: Status.Phase, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var messages by remember { mutableStateOf(Conversation.messages) }
    var textMode by remember { mutableStateOf(Conversation.textMode(ctx)) }
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    DisposableEffect(Unit) {
        Conversation.chatVisible = true
        onDispose { Conversation.chatVisible = false }
    }
    LaunchedEffect(Unit) {
        Conversation.load(ctx)
        while (true) {
            if (Conversation.messages !== messages) messages = Conversation.messages
            textMode = Conversation.textMode(ctx)
            delay(150)
        }
    }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }
    val send = {
        val t = input.trim()
        if (t.isNotEmpty()) { Conversation.send(ctx, t); input = "" }
    }

    Column(Modifier.fillMaxSize().background(Hud.Bg).systemBarsPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ BACK", color = Hud.Cyan, fontFamily = Mono) }
            Spacer(Modifier.weight(1f))
            Text("CHAT", color = Hud.Cyan, fontFamily = Mono, letterSpacing = 4.sp, fontSize = 18.sp)
        }
        // Reply mode: voice (default) or text only.
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ModeButton("🔊 VOICE", !textMode, Modifier.weight(1f)) { Conversation.setTextMode(ctx, false); textMode = false }
            ModeButton("💬 TEXT ONLY", textMode, Modifier.weight(1f)) { Conversation.setTextMode(ctx, true); textMode = true }
        }
        Text(
            if (textMode) "Jarvis writes his replies here and stays quiet, even when you talk to him."
            else "Jarvis answers out loud. Switch to Text only when you don't want to hear him.",
            color = Hud.Dim, fontSize = 12.sp
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (messages.isEmpty()) item {
                Text("Type a message, or say \"Jarvis\" as usual. Everything you and Jarvis say shows up here.",
                    color = Hud.Dim, fontSize = 14.sp, modifier = Modifier.padding(top = 24.dp))
            }
            items(messages) { m -> ChatBubble(m) }
            if (phase == Status.Phase.THINKING) item { Text("Jarvis is thinking...", color = Hud.Amber, fontFamily = Mono, fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                placeholder = { Text("Message Jarvis", color = Hud.Dim) },
                modifier = Modifier.weight(1f), maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Hud.Cyan, unfocusedBorderColor = Hud.Cyan.copy(alpha = 0.35f),
                    focusedTextColor = Hud.Ice, unfocusedTextColor = Hud.Ice, cursorColor = Hud.Cyan,
                ),
            )
            TextButton(onClick = send, enabled = input.isNotBlank()) { Text("SEND", color = Hud.Cyan, fontFamily = Mono) }
        }
    }
}

@Composable
private fun ChatBubble(m: Conversation.Msg) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (m.fromYou) Alignment.CenterEnd else Alignment.CenterStart) {
        val color = if (m.fromYou) Hud.Ice else Hud.Cyan
        Text(
            m.text, color = color, fontSize = 15.sp,
            modifier = Modifier.widthIn(max = 300.dp)
                .background(color.copy(alpha = if (m.fromYou) 0.08f else 0.06f), RoundedCornerShape(8.dp))
                .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun ModeButton(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (on) Hud.Cyan else Hud.Dim
    OutlinedButton(
        onClick = onClick, modifier = modifier.height(44.dp), shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, color.copy(alpha = if (on) 0.9f else 0.4f)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (on) color.copy(alpha = 0.12f) else Color.Transparent, contentColor = color),
    ) { Text(label, fontFamily = Mono, fontSize = 12.sp, letterSpacing = 2.sp) }
}
