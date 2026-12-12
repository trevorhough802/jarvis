package app.jarvis.assistant.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.jarvis.assistant.BuildConfig
import app.jarvis.assistant.ListenerService
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.Status
import app.jarvis.assistant.ai.AiClient
import app.jarvis.assistant.ai.KeyKind
import app.jarvis.assistant.brain.LearnedStore
import app.jarvis.assistant.brain.SkillRegistry
import app.jarvis.assistant.chat.Conversation
import app.jarvis.assistant.vision.Eyes
import app.jarvis.assistant.vision.ScreenService
import app.jarvis.assistant.overlay.Bubble
import app.jarvis.assistant.speech.Recognizers
import app.jarvis.assistant.update.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)
    private var openChat by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra("autostart", false) == true) ListenerService.tryStart(this)
        if (intent?.getStringExtra(Conversation.EXTRA_OPEN) == "chat") openChat = true
        handleTalk(intent)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Hud.Cyan, onPrimary = Hud.Bg, background = Hud.Bg, surface = Hud.Bg,
                    surfaceVariant = Hud.Panel, surfaceContainerHighest = Hud.Panel,
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Hud.Bg) { Screen(resumeTick) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(Conversation.EXTRA_OPEN) == "chat") openChat = true
        if (intent.getBooleanExtra("autostart", false)) ListenerService.tryStart(this)
        handleTalk(intent)
    }

    /** Opened by the phone's assistant button while Jarvis was off: start listening for a command right away. */
    private fun handleTalk(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_TALK, false) != true) return
        intent.removeExtra(EXTRA_TALK)
        window.decorView.postDelayed({
            if (ListenerService.isRunning) startService(Intent(this, ListenerService::class.java).setAction(ListenerService.ACTION_TEST))
        }, 900)
    }

    override fun onStart() {
        super.onStart()
        Bubble.appVisible = true
    }

    override fun onStop() {
        super.onStop()
        Bubble.appVisible = false
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
        if (Prefs.getBool(this, "enabled") && !ListenerService.isRunning) ListenerService.tryStart(this)
        // Check for updates whenever the app is opened (at most every 2 minutes).
        if (System.currentTimeMillis() - Updater.lastCheck > 120_000) {
            val app = applicationContext
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { Updater.checkNow(app) }
        }
    }

    @Composable
    private fun Screen(tick: Int) {
        val ctx = this
        val scope = rememberCoroutineScope()
        var showSystems by remember { mutableStateOf(false) }
        var running by remember { mutableStateOf(ListenerService.isRunning) }
        var heard by remember { mutableStateOf("") }
        var reply by remember { mutableStateOf("") }
        var state by remember { mutableStateOf("") }
        var phase by remember { mutableStateOf(Status.Phase.OFF) }
        var partial by remember { mutableStateOf("") }
        var voice by remember { mutableStateOf(0f) }
        var wordAt by remember { mutableStateOf(0L) }
        var wordsSupported by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf("") }
        var mic by remember { mutableStateOf(0f) }
        var best by remember { mutableStateOf(FloatArray(0)) }
        var detectors by remember { mutableStateOf(listOf<String>()) }
        var engineErrors by remember { mutableStateOf(mapOf<String, String>()) }
        var lastWakeAt by remember { mutableStateOf(0L) }
        var lastWakeBy by remember { mutableStateOf("") }
        var aiProblem by remember { mutableStateOf("") }
        var updateStatus by remember { mutableStateOf(Updater.lastStatus) }
        var sharing by remember { mutableStateOf(false) }
        var textMode by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            while (true) {
                running = ListenerService.isRunning
                sharing = ScreenService.sharing
                textMode = Conversation.textMode(ctx)
                heard = ListenerService.lastHeard
                reply = ListenerService.lastReply
                updateStatus = Updater.lastStatus
                state = Status.state
                phase = if (running) Status.phase else Status.Phase.OFF
                partial = Status.partial
                voice = Status.voiceLevel
                wordAt = Status.wordAt
                wordsSupported = Status.wordsSupported
                problem = Status.problem
                mic = Status.micLevel
                best = Status.recentBest
                detectors = Status.detectors
                engineErrors = HashMap(Status.engineErrors)
                lastWakeAt = Status.lastWakeAt
                lastWakeBy = Status.lastWakeBy
                aiProblem = AiClient.lastProblem
                delay(50)
            }
        }

        val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            resumeTick++
        }
        val togglePower = {
            if (running) {
                Prefs.putBool(ctx, "enabled", false); ListenerService.stop(ctx)
            } else {
                Prefs.putBool(ctx, "enabled", true)
                if (!ListenerService.tryStart(ctx)) permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
        }
        val talkNow = {
            startService(Intent(ctx, ListenerService::class.java).setAction(ListenerService.ACTION_TEST))
            Unit
        }

        BackHandler(enabled = showSystems) { showSystems = false }
        BackHandler(enabled = openChat) { openChat = false }

        if (openChat) {
            ChatScreen(phase) { openChat = false }
            return
        }

        if (!showSystems) {
            val needsSetup = remember(tick) { setupItems { }.any { !it.second } }
            Home(
                phase = phase, running = running, state = state, partial = partial, heard = heard, reply = reply,
                voice = voice, wordAt = wordAt, wordsSupported = wordsSupported,
                alert = when {
                    problem.isNotBlank() -> problem
                    aiProblem.isNotBlank() -> "AI problem: $aiProblem"
                    needsSetup -> "Setup isn't finished. Tap to finish."
                    else -> ""
                },
                onPower = togglePower, onTalk = talkNow, onSystems = { showSystems = true },
                textMode = textMode,
                screenOn = sharing,
                onCamera = { Eyes.openCamera(ctx, null) },
                onScreen = { if (ScreenService.sharing) ScreenService.stop(ctx) else Eyes.startScreenShare(ctx) },
                onChat = { openChat = true },
            )
            return
        }

        Column(
            Modifier.fillMaxSize().background(Hud.Bg).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showSystems = false }) { Text("‹ BACK", color = Hud.Cyan, fontFamily = FontFamily.Monospace) }
                Spacer(Modifier.weight(1f))
                Text("SYSTEMS", color = Hud.Cyan, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp, fontSize = 18.sp)
            }
            VersionCard(updateStatus)

            // ---- Diagnostics
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Diagnostics", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(if (running) state else "Jarvis is off", fontSize = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = togglePower) { Text(if (running) "Turn off" else "Turn on") }
                        if (running) OutlinedButton(onClick = talkNow) { Text("Talk now (skip wake word)") }
                    }
                    if (problem.isNotBlank()) Text(problem, color = Color(0xFFF87171), fontSize = 14.sp)
                    if (running) {
                        Text("Microphone", fontSize = 13.sp, color = Color.Gray)
                        LinearProgressIndicator(progress = { mic }, modifier = Modifier.fillMaxWidth().height(8.dp))
                        Text("Should jump when you talk. If it stays flat, Jarvis can't hear you.", fontSize = 12.sp, color = Color.Gray)
                        Text("Wake word detectors (best in the last 3 seconds)", fontSize = 13.sp, color = Color.Gray,
                            modifier = Modifier.padding(top = 6.dp))
                        detectors.forEachIndexed { i, name ->
                            val isKeyword = name == ListenerService.KEYWORD_LABEL
                            val v = if (isKeyword) best.lastOrNull() ?: 0f else best.getOrNull(i) ?: 0f
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, fontSize = 13.sp, modifier = Modifier.width(150.dp))
                                if (isKeyword) Text(if (v > 0f) "heard \"Jarvis\"" else "waiting", fontSize = 13.sp,
                                    color = if (v > 0f) Color(0xFF4ADE80) else Color.Gray)
                                else LinearProgressIndicator(progress = { v }, modifier = Modifier.weight(1f).height(8.dp))
                            }
                        }
                        engineErrors.forEach { (k, v) -> Text("$k failed to start: $v", color = Color(0xFFF87171), fontSize = 12.sp) }
                        Text(
                            if (lastWakeAt == 0L) "Hasn't woken up yet. Say \"Jarvis\" and watch the bars."
                            else "Last woke at " + java.text.SimpleDateFormat("h:mm:ss a", java.util.Locale.US).format(java.util.Date(lastWakeAt)) +
                                " (by $lastWakeBy)",
                            fontSize = 13.sp
                        )
                    }
                    if (heard.isNotBlank()) Text("You: $heard")
                    if (reply.isNotBlank()) Text("Jarvis: $reply", color = MaterialTheme.colorScheme.primary)
                    if (aiProblem.isNotBlank()) Text("AI problem: $aiProblem", color = Color(0xFFF87171), fontSize = 13.sp)
                }
            }

            // ---- Setup
            key(tick) { Setup(onPerms = { permLauncher.launch(it) }) }

            // ---- Phone assistant and floating bubble
            key(tick) { AssistantCard() }

            // ---- AI
            AiSettings()

            // ---- Voice, text mode, camera mode
            VoiceCard()

            // ---- Sensitivity
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    var s by remember { mutableStateOf(Prefs.sensitivity(ctx)) }
                    Text("Wake word sensitivity", fontWeight = FontWeight.SemiBold)
                    Text("Higher wakes more easily but may trigger by mistake.", color = Color.Gray, fontSize = 13.sp)
                    Slider(value = s, onValueChange = { s = it; Prefs.putFloat(ctx, "sensitivity", it) }, valueRange = 0.2f..0.9f)
                }
            }

            // ---- Updates
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Updates", fontWeight = FontWeight.SemiBold)
                    Text("Jarvis updates itself automatically.", color = Color.Gray, fontSize = 13.sp)
                    var token by remember { mutableStateOf(Prefs.updateToken(ctx)) }
                    OutlinedTextField(
                        value = token, onValueChange = { token = it },
                        label = { Text("Update key (GitHub, read-only)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { Prefs.setUpdateToken(ctx, token); scope.launch { Updater.checkNow(ctx) } }) { Text("Save") }
                        OutlinedButton(onClick = { scope.launch { updateStatus = "Checking..."; Updater.checkNow(ctx) } }) { Text("Check now") }
                    }
                    Text(updateStatus, fontSize = 13.sp)
                }
            }

            // ---- Skills Jarvis taught himself
            LearnedSkills(tick)

            // ---- Skills
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Skills (${SkillRegistry.skills.size})", fontWeight = FontWeight.SemiBold)
                    SkillRegistry.skills.groupBy { it.category.ifBlank { "Other" } }.toSortedMap().forEach { (category, list) ->
                        Text(category, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                        list.forEach { Text("• ${it.name}: \"${it.description}\"", fontSize = 14.sp) }
                    }
                    Text("Anything else goes to the AI.", color = Color.Gray, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    @Composable
    private fun LearnedSkills(tick: Int) {
        val store = remember { LearnedStore(this) }
        var list by remember(tick) { mutableStateOf(store.all()) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Learned skills (${list.size})", fontWeight = FontWeight.SemiBold)
                Text("Things Jarvis taught himself with the AI. They run instantly and work offline. " +
                    "Delete one if it does the wrong thing, or say \"Jarvis, forget the ... skill\".", color = Color.Gray, fontSize = 13.sp)
                if (list.isEmpty()) Text("None yet. Ask Jarvis for something new and he'll learn it.", fontSize = 14.sp)
                list.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("\"${s.example}\" · used ${s.uses}×", fontSize = 12.sp, color = Color.Gray)
                        }
                        TextButton(onClick = { store.remove(s.id); list = store.all() }) { Text("Delete") }
                    }
                }
            }
        }
    }

    @Composable
    private fun key(tick: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(tick) { content() }

    /** The accessibility service is switched on in Settings. */
    private fun handsOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains("$packageName/") && enabled.contains("HandsService")
    }

    private val phonePerms = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE)

    /** Everything Jarvis needs permission for: label, done?, and how to fix it. */
    private fun setupItems(onPerms: (Array<String>) -> Unit): List<Triple<String, Boolean, () -> Unit>> {
        val ctx = this
        fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        val pm = getSystemService(PowerManager::class.java)
        return listOf(
            Triple("Microphone", granted(Manifest.permission.RECORD_AUDIO)) { onPerms(arrayOf(Manifest.permission.RECORD_AUDIO)) },
            Triple("Notifications", granted(Manifest.permission.POST_NOTIFICATIONS)) { onPerms(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) },
            Triple("Location (for weather)", granted(Manifest.permission.ACCESS_COARSE_LOCATION)) { onPerms(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)) },
            Triple("Calls (place, answer and hang up)", phonePerms.all { granted(it) }) { onPerms(phonePerms) },
            Triple("Contacts (call and text by name)", granted(Manifest.permission.READ_CONTACTS)) { onPerms(arrayOf(Manifest.permission.READ_CONTACTS)) },
            Triple("Send texts", granted(Manifest.permission.SEND_SMS)) { onPerms(arrayOf(Manifest.permission.SEND_SMS)) },
            Triple("Jarvis Hands (press keys in calls, use other apps)", handsOn()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            Triple("Never put Jarvis to sleep", pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            },
            Triple("Open apps from the background", Settings.canDrawOverlays(ctx)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            Triple("Install its own updates", packageManager.canRequestPackageInstalls()) {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            },
        )
    }

    @Composable
    private fun Setup(onPerms: (Array<String>) -> Unit) {
        val items = setupItems(onPerms)
        if (items.all { it.second }) return
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Finish setup", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                items.forEach { (label, ok, fix) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(if (ok) "✓" else "○", color = if (ok) Color(0xFF4ADE80) else Color.Gray, modifier = Modifier.width(24.dp))
                        Text(label, modifier = Modifier.weight(1f))
                        if (!ok) TextButton(onClick = fix) { Text("Allow") }
                    }
                }
                Text("Jarvis Hands greyed out? Open Settings > Apps > Jarvis, tap ⋮ (top right) > Allow restricted settings, then try again.",
                    color = Color.Gray, fontSize = 13.sp)
                Text("Samsung: also go to Settings > Battery > Background usage limits > Never sleeping apps, and add Jarvis.",
                    color = Color.Gray, fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun AssistantCard() {
        val ctx = this
        val isAssistant = remember { Recognizers.isAssistant(ctx) }
        val canOverlay = remember { Settings.canDrawOverlays(ctx) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Phone assistant", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                if (isAssistant) {
                    Text("✓ Jarvis is your phone's assistant.", color = Color(0xFF4ADE80))
                    Text("Hold the side button (or swipe up from a bottom corner) to talk to Jarvis.", color = Color.Gray, fontSize = 13.sp)
                } else {
                    Text("Make Jarvis answer the side button and corner swipe, instead of Gemini or Bixby.", color = Color.Gray, fontSize = 13.sp)
                    Button(onClick = {
                        try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                        catch (_: Exception) { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                    }) { Text("Make Jarvis my assistant") }
                    Text("Tap Digital assistant app, then Device assistance app, and pick Jarvis.", color = Color.Gray, fontSize = 13.sp)
                }
                Text("Samsung side button: Settings > Advanced features > Side button > Press and hold > Digital assistant.",
                    color = Color.Gray, fontSize = 13.sp)

                Text("Floating bubble", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.padding(top = 10.dp))
                var on by remember { mutableStateOf(Bubble.enabled(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show Jarvis in a bubble over other apps", modifier = Modifier.weight(1f))
                    Switch(checked = on, onCheckedChange = { on = it; Prefs.putBool(ctx, Bubble.PREF_ENABLED, it) })
                }
                Text("Drag it anywhere. Drop it on the X at the bottom to close it; it comes back next time you wake Jarvis. Tap it to open Jarvis.",
                    color = Color.Gray, fontSize = 13.sp)
                if (!canOverlay) TextButton(onClick = {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }) { Text("Allow Jarvis to appear on top") }
            }
        }
    }

    /** "About this version": exactly which build is installed, what's in it, and whether a newer one exists. */
    @Composable
    private fun VersionCard(updateStatus: String) {
        val ctx = this
        val scope = rememberCoroutineScope()
        val changes = remember {
            try { ctx.assets.open("changelog.txt").bufferedReader().readLines().filter { it.isNotBlank() } } catch (_: Exception) { emptyList() }
        }
        var checking by remember { mutableStateOf(false) }
        val latest = Updater.latestCode
        val mine = BuildConfig.VERSION_CODE
        fun when_(iso: String): String = try {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(f.parse(iso)!!)
        } catch (_: Exception) { "" }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("About this version", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text("Version ${BuildConfig.VERSION_NAME}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Hud.Cyan)
                val built = when_(BuildConfig.BUILD_TIME)
                Text("Build $mine · code ${BuildConfig.GIT_SHA}" + (if (built.isNotBlank()) " · built $built" else "") +
                    " · skills v${SkillRegistry.version}", color = Color.Gray, fontSize = 13.sp)
                val (msg, color) = when {
                    checking -> "Checking GitHub for the newest version..." to Color.Gray
                    latest == 0 -> "Newest version not checked yet." to Color.Gray
                    latest <= mine -> "✓ You have the newest version (0.1.$latest)." to Color(0xFF4ADE80)
                    else -> "Newer version 0.1.$latest is out" + (when_(latestAt()).let { if (it.isNotBlank()) " ($it)" else "" }) +
                        ". It installs by itself; see Updates below if it doesn't." to Color(0xFFFBBF24)
                }
                Text(msg, color = color, fontSize = 14.sp)
                OutlinedButton(onClick = {
                    checking = true
                    scope.launch { Updater.checkNow(ctx); checking = false }
                }) { Text("Check for newer version") }
                if (changes.isNotEmpty()) {
                    Text("What's in this version (newest first)", fontWeight = FontWeight.Medium, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 6.dp))
                    changes.take(12).forEach { Text("• $it", fontSize = 13.sp) }
                }
            }
        }
    }

    private fun latestAt() = Updater.latestAt

    @Composable
    private fun AiSettings() {
        val ctx = this
        var selected by remember { mutableStateOf(Prefs.selectedProvider(ctx)) }
        var editing by remember { mutableStateOf(selected) }
        var keyText by remember { mutableStateOf(Prefs.apiKey(ctx, editing)) }
        var saved by remember { mutableStateOf(false) }
        var saveMsg by remember { mutableStateOf("") }
        val aiScope = rememberCoroutineScope()
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("AI brain", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text("Pick the model Jarvis uses. If it fails, Jarvis tries the others that have a key.", color = Color.Gray, fontSize = 13.sp)
                Prefs.PROVIDERS.forEach { p ->
                    val hasKey = Prefs.apiKey(ctx, p).isNotBlank()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected == p, onClick = {
                            selected = p; Prefs.setSelectedProvider(ctx, p)
                            editing = p; keyText = Prefs.apiKey(ctx, p); saved = false
                        })
                        Text(Prefs.PROVIDER_LABELS[p] ?: p, modifier = Modifier.weight(1f))
                        Text(if (hasKey) "key saved" else "no key", color = if (hasKey) Color(0xFF4ADE80) else Color.Gray, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                // "Connect": sign in on the provider's own site, copy the key it shows, come back and tap Paste.
                // Google, OpenAI and Anthropic don't let other apps use an account login directly.
                val keyPage = mapOf(
                    "gemini" to "https://aistudio.google.com/apikey",
                    "anthropic" to "https://console.anthropic.com/settings/keys",
                    "openai" to "https://platform.openai.com/api-keys",
                    "groq" to "https://console.groq.com/keys",
                )
                var connectMsg by remember { mutableStateOf("") }
                Button(onClick = {
                    keyPage[selected]?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
                    connectMsg = "Sign in, tap Create key, copy it, then come back and tap Paste my key."
                }, modifier = Modifier.fillMaxWidth()) { Text("Connect ${Prefs.PROVIDER_LABELS[selected] ?: selected}") }
                OutlinedButton(onClick = {
                    val clip = getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                    val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                    val target = KeyKind.detect(pasted)
                    connectMsg = if (pasted.isBlank() || target == null) {
                        "I didn't find a key on the clipboard. Copy the key on the website first."
                    } else {
                        Prefs.setApiKey(ctx, target, pasted)
                        Prefs.setSelectedProvider(ctx, target)
                        selected = target; editing = target; keyText = pasted
                        getSystemService(android.content.ClipboardManager::class.java)?.clearPrimaryClip()
                        "Connected to ${Prefs.PROVIDER_LABELS[target]}. Tap Test AI to check it."
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Paste my key") }
                if (connectMsg.isNotBlank()) Text(connectMsg, fontSize = 13.sp)
                Text("Or paste a key directly:", color = Color.Gray, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                OutlinedTextField(
                    value = keyText, onValueChange = { keyText = it; saved = false },
                    label = { Text("API key for ${Prefs.PROVIDER_LABELS[editing]}") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        // Put the key under the AI it actually belongs to, and switch to that AI.
                        val target = KeyKind.detect(keyText) ?: editing
                        Prefs.setApiKey(ctx, target, keyText)
                        if (target != editing) {
                            selected = target; Prefs.setSelectedProvider(ctx, target); editing = target
                            saveMsg = "Saved as a ${Prefs.PROVIDER_LABELS[target]} key and switched to it."
                        } else saveMsg = "Saved"
                        saved = true
                    }) { Text("Save key") }
                    val link = mapOf(
                        "gemini" to "https://aistudio.google.com/apikey",
                        "groq" to "https://console.groq.com/keys",
                        "anthropic" to "https://console.anthropic.com/settings/keys",
                        "openai" to "https://platform.openai.com/api-keys",
                    )[editing]
                    if (link != null) TextButton(onClick = { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }) { Text("Get a key") }
                }
                if (saved) Text(saveMsg, color = Color(0xFF4ADE80), fontSize = 13.sp)
                var testMsg by remember { mutableStateOf("") }
                OutlinedButton(onClick = {
                    testMsg = "Asking ${Prefs.PROVIDER_LABELS[Prefs.selectedProvider(ctx)]}..."
                    aiScope.launch {
                        val a = AiClient(ctx).ask("Reply with exactly: Jarvis online and ready.")
                        testMsg = if (a.provider == "none") "Didn't work. ${AiClient.lastProblem}"
                        else "Worked (${Prefs.PROVIDER_LABELS[a.provider]}): ${a.text}"
                    }
                }) { Text("Test AI") }
                if (testMsg.isNotBlank()) Text(testMsg, fontSize = 13.sp)
            }
        }
    }

    companion object {
        const val EXTRA_TALK = "talk"
    }
}
