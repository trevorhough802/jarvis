package app.jarvis.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.chat.Conversation
import app.jarvis.assistant.speech.NaturalVoice
import app.jarvis.assistant.speech.Speaker
import kotlinx.coroutines.delay

/** Systems card: voice or text replies, which offline voice Jarvis uses, and camera mode behaviour. */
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
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Voice", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Text only (Jarvis writes instead of talking)", modifier = Modifier.weight(1f))
                Switch(checked = textMode, onCheckedChange = { textMode = it; Conversation.setTextMode(ctx, it) })
            }
            Text("You can also say \"Jarvis, text mode\" or \"Jarvis, voice mode\".", color = Color.Gray, fontSize = 13.sp)

            Text("Jarvis's voice", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            Text("These voices run on the phone, so Jarvis can talk with no internet.", color = Color.Gray, fontSize = 13.sp)
            NaturalVoice.VOICES.forEach { (id, label, _) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = voice == id, onClick = {
                        voice = id; Prefs.putString(ctx, NaturalVoice.PREF_VOICE, id)
                        NaturalVoice.warmUp(ctx)
                    })
                    Text(label)
                }
            }
            when {
                voice == "android" -> {}
                ready -> Text("✓ Installed. Works offline.", color = Color(0xFF4ADE80), fontSize = 13.sp)
                progress >= 0f -> {
                    Text("Downloading voice... ${(progress * 100).toInt()}%", fontSize = 13.sp)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(6.dp))
                }
                else -> {
                    Text(status.ifBlank { "Not downloaded yet (130 MB, one time). Until then Jarvis uses the phone's voice." }, fontSize = 13.sp)
                    OutlinedButton(onClick = { NaturalVoice.ensure(ctx, anyNetwork = true) }) { Text("Download now") }
                }
            }
            Text("Speed", fontSize = 13.sp, color = Color.Gray, modifier = Modifier.padding(top = 6.dp))
            Slider(value = rate, onValueChange = { rate = it; Prefs.putFloat(ctx, NaturalVoice.PREF_RATE, it) }, valueRange = 0.8f..1.3f)
            OutlinedButton(onClick = {
                val was = Conversation.textMode(ctx)
                if (was) Conversation.setTextMode(ctx, false)
                tester.value.speak("Good evening, sir. All systems are online, and I'm at your service.")
                if (was) Conversation.setTextMode(ctx, true)
            }) { Text("Test voice") }

            Text("Camera mode", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Describe what I point at automatically", modifier = Modifier.weight(1f))
                Switch(checked = auto, onCheckedChange = { auto = it; Prefs.putBool(ctx, CameraActivity.PREF_AUTO, it) })
            }
            Text("Off: Jarvis waits until you ask, like \"Jarvis, what's this?\"", color = Color.Gray, fontSize = 13.sp)
        }
    }
}
