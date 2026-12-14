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
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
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
            JarvisTheme {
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
            Modifier.fillMaxSize().background(Hud.Bg).systemBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp)
        ) {
            Column {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircleButton(Icons.Back, { showSystems = false }, size = 40.dp, description = "Back")
                }
                Text("Systems", style = Type.LargeTitle, color = Hud.Text, modifier = Modifier.padding(start = 4.dp, top = 14.dp))
            }

            VersionCard(updateStatus)

            // ---- Status and diagnostics
            Section("Status") {
                ToggleRow("Jarvis", if (running) state.ifBlank { "Running" } else "Off", running) { togglePower() }
                if (running) {
                    Hairline()
                    ListRow("Talk now", "Skip the wake word", onClick = talkNow) { Icon(Icons.Mic, null, tint = Hud.Cyan, modifier = Modifier.size(20.dp)) }
                }
                if (problem.isNotBlank()) { Hairline(); ListRow("Problem", problem, leading = { Icon(Icons.Alert, null, tint = Hud.Red, modifier = Modifier.size(20.dp)) }) }
                if (aiProblem.isNotBlank()) { Hairline(); ListRow("AI problem", aiProblem, leading = { Icon(Icons.Alert, null, tint = Hud.Red, modifier = Modifier.size(20.dp)) }) }
                if (running) {
                    Hairline()
                    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Microphone", style = Type.Body, modifier = Modifier.weight(1f))
                            Text("live", style = Type.Caption, color = Hud.Text3)
                        }
                        Meter(mic, Modifier.fillMaxWidth())
                        Text("Should jump when you talk. If it stays flat, Jarvis can’t hear you.", style = Type.Footnote, color = Hud.Text3)
                    }
                    Hairline()
                    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Wake word detectors", style = Type.Body)
                        detectors.forEachIndexed { i, name ->
                            val isKeyword = name == ListenerService.KEYWORD_LABEL
                            val v = if (isKeyword) best.lastOrNull() ?: 0f else best.getOrNull(i) ?: 0f
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, style = Type.Footnote, color = Hud.Text2, modifier = Modifier.width(130.dp))
                                if (isKeyword) {
                                    StatusDot(if (v > 0f) Hud.Green else Hud.Text3, 7.dp)
                                    Text(if (v > 0f) "Heard “Jarvis”" else "Waiting", style = Type.Footnote,
                                        color = if (v > 0f) Hud.Green else Hud.Text3, modifier = Modifier.padding(start = 6.dp))
                                } else Meter(v, Modifier.weight(1f))
                            }
                        }
                        engineErrors.forEach { (k, v) -> Text("$k failed to start: $v", style = Type.Footnote, color = Hud.Red) }
                        Text(
                            if (lastWakeAt == 0L) "Hasn’t woken up yet. Say “Jarvis” and watch the bars."
                            else "Last woke at " + java.text.SimpleDateFormat("h:mm:ss a", java.util.Locale.US).format(java.util.Date(lastWakeAt)) +
                                " (by $lastWakeBy)",
                            style = Type.Footnote, color = Hud.Text3
                        )
                    }
                }
                if (heard.isNotBlank() || reply.isNotBlank()) {
                    Hairline()
                    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (heard.isNotBlank()) Text("You: $heard", style = Type.Subhead, color = Hud.Text2)
                        if (reply.isNotBlank()) Text("Jarvis: $reply", style = Type.Subhead, color = Hud.Cyan)
                    }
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
            Section("Wake word", footer = "Higher wakes more easily but may trigger by mistake.") {
                var s by remember { mutableStateOf(Prefs.sensitivity(ctx)) }
                Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Sensitivity", style = Type.Body, modifier = Modifier.weight(1f))
                        Text("${(s * 100).toInt()}%", style = Type.Subhead, color = Hud.Text2)
                    }
                    JSlider(s, { s = it; Prefs.putFloat(ctx, "sensitivity", it) }, 0.2f..0.9f)
                    Row {
                        Text("Fewer false wakes", style = Type.Caption, color = Hud.Text3, modifier = Modifier.weight(1f))
                        Text("Wakes more easily", style = Type.Caption, color = Hud.Text3)
                    }
                }
            }

            // ---- Updates
            Section("Updates", footer = "Jarvis updates itself automatically. The key lets it download new versions from your private repository.") {
                var token by remember { mutableStateOf(Prefs.updateToken(ctx)) }
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    JTextField(token, { token = it }, "Update key (GitHub, read-only)", secret = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SecondaryButton("Save", { Prefs.setUpdateToken(ctx, token); scope.launch { Updater.checkNow(ctx) } })
                        SecondaryButton("Check now", { scope.launch { updateStatus = "Checking..."; Updater.checkNow(ctx) } })
                    }
                    if (updateStatus.isNotBlank()) Text(updateStatus, style = Type.Footnote, color = Hud.Text2)
                }
            }

            // ---- Skills Jarvis taught himself
            LearnedSkills(tick)

            // ---- Skills
            var showSkills by remember { mutableStateOf(false) }
            Section("Built-in skills", footer = "Anything else goes to the AI.") {
                ListRow("${SkillRegistry.skills.size} skills", if (showSkills) null else "See everything Jarvis can do offline",
                    onClick = { showSkills = !showSkills }) {
                    Text(if (showSkills) "Hide" else "Show", style = Type.Callout, color = Hud.Cyan)
                }
                if (showSkills) {
                    SkillRegistry.skills.groupBy { it.category.ifBlank { "Other" } }.toSortedMap().forEach { (category, list) ->
                        Hairline()
                        Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(category, style = Type.Headline, modifier = Modifier.padding(bottom = 2.dp))
                            list.forEach { Text("${it.name}  ·  “${it.description}”", style = Type.Footnote, color = Hud.Text2) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    @Composable
    private fun LearnedSkills(tick: Int) {
        val store = remember { LearnedStore(this) }
        var list by remember(tick) { mutableStateOf(store.all()) }
        Section(
            "Learned skills",
            footer = "Things Jarvis taught himself with the AI. They run instantly and work offline. " +
                "Delete one if it does the wrong thing, or say “Jarvis, forget the … skill”."
        ) {
            if (list.isEmpty()) ListRow("None yet", "Ask Jarvis for something new and he’ll learn it.")
            list.forEachIndexed { i, s ->
                if (i > 0) Hairline()
                ListRow(s.name, "“${s.example}” · used ${s.uses}×") {
                    TextAction("Delete", { store.remove(s.id); list = store.all() }, color = Hud.Red)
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
            Triple("Calendar (good morning briefing)", granted(Manifest.permission.READ_CALENDAR)) { onPerms(arrayOf(Manifest.permission.READ_CALENDAR)) },
            Triple("Call history (missed calls in the briefing)", granted(Manifest.permission.READ_CALL_LOG)) { onPerms(arrayOf(Manifest.permission.READ_CALL_LOG)) },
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
        val done = items.count { it.second }
        Section(
            "Finish setup · $done of ${items.size}",
            footer = "Jarvis Hands greyed out? Open Settings > Apps > Jarvis, tap ⋮ (top right) > Allow restricted settings, then try again.\n\n" +
                "Samsung: also go to Settings > Battery > Background usage limits > Never sleeping apps, and add Jarvis."
        ) {
            items.forEachIndexed { i, (label, ok, fix) ->
                if (i > 0) Hairline()
                ListRow(label, leading = { CheckBadge(ok) }, titleColor = if (ok) Hud.Text2 else Hud.Text, onClick = if (ok) null else fix) {
                    if (!ok) TextAction("Allow", fix)
                }
            }
        }
    }

    @Composable
    private fun AssistantCard() {
        val ctx = this
        val isAssistant = remember { Recognizers.isAssistant(ctx) }
        val canOverlay = remember { Settings.canDrawOverlays(ctx) }
        Section(
            "Phone assistant",
            footer = if (isAssistant) "Hold the side button (or swipe up from a bottom corner) to talk to Jarvis. " +
                "Samsung side button: Settings > Advanced features > Side button > Press and hold > Digital assistant."
            else "Tap Digital assistant app, then Device assistance app, and pick Jarvis. " +
                "Samsung side button: Settings > Advanced features > Side button > Press and hold > Digital assistant."
        ) {
            if (isAssistant) ListRow("Jarvis is your phone’s assistant", leading = { CheckBadge(true) })
            else {
                ListRow("Use Jarvis as the assistant", "Answer the side button and corner swipe instead of Gemini or Bixby")
                Row(Modifier.padding(bottom = 14.dp)) {
                    PrimaryButton("Make Jarvis my assistant", {
                        try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                        catch (_: Exception) { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                    }, Modifier.fillMaxWidth())
                }
            }
        }
        var on by remember { mutableStateOf(Bubble.enabled(ctx)) }
        Section(
            "Floating bubble",
            footer = "Drag it anywhere. Drop it on the X at the bottom to close it; it comes back next time you wake Jarvis. Tap it to open Jarvis."
        ) {
            ToggleRow("Show over other apps", null, on) { on = it; Prefs.putBool(ctx, Bubble.PREF_ENABLED, it) }
            if (!canOverlay) {
                Hairline()
                ListRow("Allow Jarvis to appear on top", onClick = {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }) { Icon(Icons.Forward, null, tint = Hud.Text3, modifier = Modifier.size(16.dp)) }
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
        var showChanges by remember { mutableStateOf(false) }
        val latest = Updater.latestCode
        val mine = BuildConfig.VERSION_CODE
        fun when_(iso: String): String = try {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(f.parse(iso)!!)
        } catch (_: Exception) { "" }
        Section("This version") {
            Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Jarvis ${BuildConfig.VERSION_NAME}", style = Type.Title2, color = Hud.Text)
                val built = when_(BuildConfig.BUILD_TIME)
                Text("Build $mine · ${BuildConfig.GIT_SHA}" + (if (built.isNotBlank()) " · $built" else "") +
                    " · skills v${SkillRegistry.version}", style = Type.Footnote, color = Hud.Text3)
            }
            Hairline()
            val (msg, color) = when {
                checking -> "Checking for the newest version…" to Hud.Text2
                latest == 0 -> "Newest version not checked yet" to Hud.Text2
                latest <= mine -> "You’re up to date" to Hud.Green
                else -> "Version 0.1.$latest is available" + (when_(latestAt()).let { if (it.isNotBlank()) " ($it)" else "" }) to Hud.Yellow
            }
            ListRow(msg, if (latest > mine && !checking) "It installs by itself. See Updates below if it doesn’t." else null, titleColor = color,
                leading = { StatusDot(color) }) {
                TextAction("Check", {
                    checking = true
                    scope.launch { Updater.checkNow(ctx); checking = false }
                }, enabled = !checking)
            }
            if (changes.isNotEmpty()) {
                Hairline()
                ListRow("What’s new", onClick = { showChanges = !showChanges }) {
                    Text(if (showChanges) "Hide" else "Show", style = Type.Callout, color = Hud.Cyan)
                }
                if (showChanges) Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    changes.take(12).forEach {
                        Row {
                            Box(Modifier.padding(top = 7.dp, end = 10.dp)) { StatusDot(Hud.Cyan.copy(alpha = 0.7f), 5.dp) }
                            Text(it, style = Type.Subhead, color = Hud.Text2)
                        }
                    }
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
        // "Connect": sign in on the provider's own site, copy the key it shows, come back and tap Paste.
        // Google, OpenAI and Anthropic don't let other apps use an account login directly.
        val keyPage = mapOf(
            "gemini" to "https://aistudio.google.com/apikey",
            "anthropic" to "https://console.anthropic.com/settings/keys",
            "openai" to "https://platform.openai.com/api-keys",
            "groq" to "https://console.groq.com/keys",
        )
        Section("AI brain", footer = "If the chosen AI fails, Jarvis tries the others that have a key.") {
            Prefs.PROVIDERS.forEachIndexed { i, p ->
                if (i > 0) Hairline()
                val hasKey = Prefs.apiKey(ctx, p).isNotBlank()
                ChoiceRow(Prefs.PROVIDER_LABELS[p] ?: p, selected == p, if (hasKey) "Connected" else "No key",
                    if (hasKey) Hud.Green else Hud.Text3) {
                    selected = p; Prefs.setSelectedProvider(ctx, p)
                    editing = p; keyText = Prefs.apiKey(ctx, p); saved = false
                }
            }
        }
        var connectMsg by remember { mutableStateOf("") }
        Section(
            "Connect ${Prefs.PROVIDER_LABELS[selected] ?: selected}",
            footer = "Connect opens the sign-in page. Create a key, copy it, then come back and tap Paste key."
        ) {
            Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Connect", {
                        keyPage[selected]?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
                        connectMsg = "Sign in, tap Create key, copy it, then come back and tap Paste key."
                    }, Modifier.weight(1f))
                    PrimaryButton("Paste key", {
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
                            "Connected to ${Prefs.PROVIDER_LABELS[target]}. Tap Test to check it."
                        }
                    }, Modifier.weight(1f), color = Hud.Text)
                }
                if (connectMsg.isNotBlank()) Text(connectMsg, style = Type.Footnote, color = Hud.Text2)
            }
            Hairline()
            Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                JTextField(keyText, { keyText = it; saved = false }, "Or paste a key for ${Prefs.PROVIDER_LABELS[editing]}", secret = true)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    SecondaryButton("Save key", {
                        // Put the key under the AI it actually belongs to, and switch to that AI.
                        val target = KeyKind.detect(keyText) ?: editing
                        Prefs.setApiKey(ctx, target, keyText)
                        if (target != editing) {
                            selected = target; Prefs.setSelectedProvider(ctx, target); editing = target
                            saveMsg = "Saved as a ${Prefs.PROVIDER_LABELS[target]} key and switched to it."
                        } else saveMsg = "Saved"
                        saved = true
                    })
                    val link = keyPage[editing]
                    if (link != null) TextAction("Get a key", { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) })
                }
                if (saved) Text(saveMsg, style = Type.Footnote, color = Hud.Green)
            }
            Hairline()
            var testMsg by remember { mutableStateOf("") }
            ListRow("Test the AI", testMsg.ifBlank { null }, onClick = {
                testMsg = "Asking ${Prefs.PROVIDER_LABELS[Prefs.selectedProvider(ctx)]}…"
                aiScope.launch {
                    val a = AiClient(ctx).ask("Reply with exactly: Jarvis online and ready.")
                    testMsg = if (a.provider == "none") "Didn't work. ${AiClient.lastProblem}"
                    else "Worked (${Prefs.PROVIDER_LABELS[a.provider]}): ${a.text}"
                }
            }) { Icon(Icons.Sparkle, null, tint = Hud.Cyan, modifier = Modifier.size(20.dp)) }
        }
    }
    companion object {
        const val EXTRA_TALK = "talk"
    }
}
