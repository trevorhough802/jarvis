package app.jarvis.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.jarvis.assistant.Status
import app.jarvis.assistant.chat.Conversation
import kotlinx.coroutines.delay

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
        TopBar("Chat", onBack)
        // Reply mode: voice (default) or text only.
        Segmented(
            listOf("Voice replies", "Text only"), if (textMode) 1 else 0,
            Modifier.fillMaxWidth().padding(top = 4.dp)
        ) { i -> val t = i == 1; Conversation.setTextMode(ctx, t); textMode = t }
        Text(
            if (textMode) "Jarvis writes his replies here and stays quiet, even when you talk to him."
            else "Jarvis answers out loud. Switch to Text only when you don’t want to hear him.",
            style = Type.Footnote, color = Hud.Text3, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, start = 8.dp, end = 8.dp)
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), state = list,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (messages.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(56.dp).clip(CircleShape).background(Hud.Glass), contentAlignment = Alignment.Center) {
                        Icon(Icons.Chat, null, tint = Hud.Cyan, modifier = Modifier.size(26.dp))
                    }
                    Text("No messages yet", style = Type.Headline, color = Hud.Text, modifier = Modifier.padding(top = 14.dp))
                    Text("Type below, or say “Jarvis” as usual.\nEverything you and Jarvis say shows up here.",
                        style = Type.Subhead, color = Hud.Text2, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                }
            }
            items(messages) { m -> ChatBubble(m) }
            if (phase == Status.Phase.THINKING) item { TypingDots() }
        }
        // Composer: a capsule field with a round send button inside it.
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                .background(Hud.Raised).border(0.5.dp, Hud.Hairline, RoundedCornerShape(24.dp))
                .padding(start = 18.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                if (input.isEmpty()) Text("Message Jarvis", style = Type.Body, color = Hud.Text3)
                BasicTextField(
                    value = input, onValueChange = { input = it }, maxLines = 5,
                    textStyle = Type.Body.copy(color = Hud.Text), cursorBrush = SolidColor(Hud.Cyan),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            val canSend = input.isNotBlank()
            val bg by animateColorAsState(if (canSend) Hud.Cyan else Hud.Track, tween(200), label = "send")
            Box(
                Modifier.padding(start = 8.dp).size(38.dp).clip(CircleShape).background(bg).clickable(enabled = canSend, onClick = send),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Send, "Send", tint = if (canSend) Hud.Bg else Hud.Text3, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun ChatBubble(m: Conversation.Msg) {
    // iMessage-style: yours on the right in the accent color, Jarvis's on the left in grey.
    val shape = if (m.fromYou) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (m.fromYou) Alignment.CenterEnd else Alignment.CenterStart) {
        Text(
            m.text, style = Type.Body, color = if (m.fromYou) Hud.Bg else Hud.Text,
            modifier = Modifier.widthIn(max = 290.dp).clip(shape)
                .background(if (m.fromYou) Hud.Cyan else Hud.Raised)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

/** Three softly pulsing dots while Jarvis is thinking. */
@Composable
private fun TypingDots() {
    val t = rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(1200)), label = "p")
    Row(
        Modifier.clip(RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)).background(Hud.Raised).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        for (i in 0 until 3) {
            val d = ((phase - i + 3f) % 3f)
            val a = if (d < 1f) 1f - d * 0.6f else 0.4f
            Box(Modifier.size(7.dp).alpha(a).clip(CircleShape).background(Hud.Text2))
        }
    }
}

/** iOS-style segmented control: a sliding light pill behind the chosen option. */
@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    BoxWithConstraints(modifier.height(36.dp).clip(RoundedCornerShape(10.dp)).background(Hud.Raised).padding(2.dp)) {
        val w = maxWidth / options.size
        val x by animateFloatAsState(selected.toFloat(), tween(260), label = "seg")
        Box(Modifier.offset(x = w * x).width(w).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Hud.Track))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                    Text(label, style = Type.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                        color = if (i == selected) Hud.Text else Hud.Text2)
                }
            }
        }
    }
}
