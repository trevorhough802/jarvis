package app.jarvis.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.chat.Conversation
import app.jarvis.assistant.speech.NaturalVoice
import app.jarvis.assistant.speech.Speaker
import kotlinx.coroutines.delay

/** Systems sections: voice or text replies, which offline voice Jarvis uses, and camera mode behaviour. */
@Composable
fun VoiceCard() {
    val ctx = LocalContext.current
    var textMode by remember { mutableStateOf(Conversation.textMode(ctx)) }
    var voice by remember { mutableStateOf(NaturalVoice.choice(ctx)) }
    var rate by remember { mutableStateOf(Prefs.getFloat(ctx, NaturalVoice.PREF_RATE, 1.0f)) }
    var ready by remember { mutableStateOf(NaturalVoice.ready(ctx)) }
    var progress by remember { mutableStateOf(NaturalVoice.progress) }
    var status by remember { mutableStateOf(NaturalVoice.status) }
    var auto by remember { mutableStateOf(Prefs.getBool(ctx, CameraActivity.PREF_AUTO, true)) }
    val tester = remember { lazy { Speaker(ctx) } }
    LaunchedEffect(Unit) {
        while (true) {
            ready = NaturalVoice.ready(ctx); progress = NaturalVoice.progress; status = NaturalVoice.status
            textMode = Conversation.textMode(ctx)
            delay(300)
        }
    }
    Section("Replies", footer = "You can also say \u201cJarvis, text mode\u201d or \u201cJarvis, voice mode\u201d.") {
        ToggleRow("Text only", "Jarvis writes instead of talking", textMode) { textMode = it; Conversation.setTextMode(ctx, it) }
    }
    Section("Jarvis\u2019s voice", footer = "These voices run on the phone, so Jarvis can talk with no internet.") {
        NaturalVoice.VOICES.forEachIndexed { i, (id, label, _) ->
            if (i > 0) Hairline()
            ChoiceRow(label, voice == id) {
                voice = id; Prefs.putString(ctx, NaturalVoice.PREF_VOICE, id)
                NaturalVoice.warmUp(ctx)
            }
        }
        when {
            voice == "android" -> {}
            ready -> { Hairline(); ListRow("Installed", "Works offline.", leading = { CheckBadge(true) }) }
            progress >= 0f -> {
                Hairline()
                Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Downloading voice\u2026 ${(progress * 100).toInt()}%", style = Type.Subhead, color = Hud.Text2)
                    Meter(progress, Modifier.fillMaxWidth())
                }
            }
            else -> {
                Hairline()
                ListRow("Not downloaded yet", status.ifBlank { "130 MB, one time. Until then Jarvis uses the phone\u2019s voice." }) {
                    TextAction("Download", { NaturalVoice.ensure(ctx, anyNetwork = true) })
                }
            }
        }
        Hairline()
        Column(Modifier.padding(top = 12.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Speed", style = Type.Body, modifier = Modifier.weight(1f))
                Text("%.1f\u00d7".format(rate), style = Type.Subhead, color = Hud.Text2)
            }
            JSlider(rate, { rate = it; Prefs.putFloat(ctx, NaturalVoice.PREF_RATE, it) }, 0.8f..1.3f)
        }
        Hairline()
        Row(Modifier.padding(vertical = 12.dp)) {
            SecondaryButton("Play a sample", {
                val was = Conversation.textMode(ctx)
                if (was) Conversation.setTextMode(ctx, false)
                tester.value.speak("Good evening, sir. All systems are online, and I'm at your service.")
                if (was) Conversation.setTextMode(ctx, true)
            }, icon = Icons.Speaker)
        }
    }
    Section("Camera", footer = "Off: Jarvis waits until you ask, like \u201cJarvis, what\u2019s this?\u201d") {
        ToggleRow("Describe automatically", "Talks about what you point at", auto) { auto = it; Prefs.putBool(ctx, CameraActivity.PREF_AUTO, it) }
    }
}
