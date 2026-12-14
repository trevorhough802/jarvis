package app.jarvis.assistant.brain

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.net.Uri
import android.provider.AlarmClock
import android.util.Log
import app.jarvis.assistant.BuildConfig
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.ai.AiClient
import app.jarvis.assistant.hands.HandsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import app.jarvis.assistant.vision.Eyes
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Decides what a command means and carries it out.
 *
 * Online, the AI is the brain: it picks phone tools, and teaches itself new skills. A few instant
 * commands (time, timers, flashlight...) and every skill Jarvis has learned run straight on the
 * phone, so they are fast and also work offline. Offline, anything that needs the internet is queued
 * and finished in the background once the connection is back.
 */
class Brain(private val context: Context, private val queued: Boolean = false) {
    data class Reply(val text: String, val followUp: Boolean = false, val miss: Boolean = false)

    private val ai = AiClient(context)
    private val phone = Phone(context)
    private val learned = LearnedStore(context)
    private var torchOn = false

    /** An action waiting for a spoken yes ("Send 'running late' to Sarah?"). */
    private class Pending(val question: String, val action: () -> String)
    private var pending: Pending? = null
    private var lastCommand = ""

    /** Called the moment the wake word is heard: get the AI connection ready while the command is spoken. */
    fun warmUp() { kotlin.concurrent.thread(name = "jarvis-warmup", isDaemon = true) { try { ai.warmUp() } catch (_: Exception) {} } }

    suspend fun handle(raw: String): Reply {
        val text = Parsers.clean(raw)
        if (text.isEmpty()) return Reply("Yes, sir?", followUp = true)
        pending?.let { p ->
            pending = null
            when {
                Parsers.isYes(text) -> return safely("that") { Reply(p.action()) }
                Parsers.isNo(text) -> return Reply("Cancelled, sir.")
            }
        }
        lastCommand = text
        val route = SkillRegistry.route(text)

        // 1. Instant commands always run on the phone.
        if (route != null && route.first.id in fastSkills()) {
            val r = safely(route.first.name) { run(route.first, text, route.second) }
            if (!r.miss) return r
        }
        // 2. Skills Jarvis taught himself.
        learned.match(text)?.let { (skill, input) ->
            if (LearnRules.needsInternet(skill.tool, skill.args) && !phone.online()) return queue(text)
            learned.used(skill.id)
            val r = safely(skill.name) {
                val out = runTool(skill.tool, fillArgs(skill.args, text, input), text, fromLearned = true)
                Reply(out.removePrefix("Confirmation needed. Ask: "), followUp = pending != null)
            }
            if (!r.miss) return r
        }
        val online = phone.online()
        var aiFailed = false
        // 3. The AI brain.
        if (online && ai.hasKey()) {
            val hint = route?.let { "skill ${it.first.id} with input \"${it.second}\"" }
            val answer = ai.agent(text, Agent.instructions(SkillRegistry.skills, learned.all(), facts(), null), Agent.tools,
                note = hint?.let { "The offline matcher guessed: $it. Use it only if it fits the request." }) { name, args ->
                withContext(Dispatchers.Main) {
                    try { runTool(name, args, text) } catch (e: Exception) { "Error: ${e.message ?: e.javaClass.simpleName}" }
                }
            }
            if (answer.provider != "none") {
                val spoken = answer.text.ifBlank { if (answer.toolsRan > 0) "Done." else "" }
                return Reply(spoken, followUp = pending != null || spoken.trimEnd().endsWith("?"))
            }
            // Every AI failed (quota, outage): fall back to the phone's own skills below.
            aiFailed = true
        }
        // 4. Built-in skills on the phone.
        if (route != null) {
            val (skill, query) = route
            if (!online && needsInternet(skill)) return queue(text)
            val r = safely(skill.name) { run(skill, text, query) }
            if (!r.miss || !online) return r
        }
        if (!online) return queue(text)
        // Don't make Trevor wait for the same failing AI twice: say what went wrong instead.
        if (aiFailed) return Reply("I couldn't reach my AI just now, sir. " +
            AiClient.lastProblem.substringAfter(": ").replaceFirstChar { it.uppercase() }.ifBlank { "Please try again in a moment." })
        return Reply(ai.ask(text).text)
    }

    private suspend fun safely(name: String, block: suspend () -> Reply): Reply = try {
        block()
    } catch (e: ActivityNotFoundException) {
        Reply("I couldn't find an app on this phone that can do that, sir.")
    } catch (e: Exception) {
        Log.e("Jarvis", "skill $name failed", e)
        Reply("Sorry sir, the $name skill ran into a problem.")
    }

    /** Offline and the command needs the internet: say so, and finish it in the background later. */
    private fun queue(text: String): Reply {
        if (queued) return Reply("I still can't reach the internet, sir.")
        TaskQueue.add(context, text)
        return Reply(SkillRegistry.config.optString("offline_reply",
            "I'll need the internet for that, sir, and we're offline. I'll take care of it as soon as we're back online."))
    }

    private fun needsInternet(skill: SkillRegistry.Skill) = when (skill.action) {
        "ask_ai", "weather" -> true
        "open_url" -> skill.params.optString("url").startsWith("http")
        else -> false
    }

    private fun fastSkills(): Set<String> {
        val arr = SkillRegistry.config.optJSONArray("fast_skills") ?: return DEFAULT_FAST
        return (0 until arr.length()).map { arr.getString(it) }.toSet()
    }

    // ---------------------------------------------------------------- facts Trevor asked Jarvis to remember

    private fun facts(): List<String> = try {
        val a = JSONArray(Prefs.getString(context, "facts", "[]"))
        (0 until a.length()).map { a.getString(it) }
    } catch (e: Exception) { emptyList() }

    private fun saveFacts(list: List<String>) = Prefs.putString(context, "facts", JSONArray(list.takeLast(100)).toString())

    // ---------------------------------------------------------------- tools (used by the AI and by learned skills)

    /** Replace {input} and {text} in a learned skill's arguments. */
    private fun fillArgs(args: JSONObject, text: String, input: String): JSONObject {
        val s = args.toString().replace("{input}", JSONObject.quote(input).trim('"')).replace("{text}", JSONObject.quote(text).trim('"'))
        return JSONObject(s)
    }

    /** Carries out one tool call. Returns a short result in words (read by the AI, or spoken for learned skills). */
    private suspend fun runTool(name: String, a: JSONObject, command: String, fromLearned: Boolean = false): String {
        return when (name) {
            "run_skill" -> {
                val skill = SkillRegistry.skills.firstOrNull { it.id == a.optString("id") } ?: return "No built-in skill with id ${a.optString("id")}."
                val input = a.optString("input").ifBlank { command }
                val q = skill.patterns.firstOrNull { it.containsMatchIn(input) }?.let { Parsers.query(it, input) } ?: input
                run(skill, input, q).text.ifBlank { "Done." }
            }
            "open_app" -> openApp("open " + a.optString("name")).text
            "show_map" -> {
                val q = a.optString("query").ifBlank { return "No place given." }
                phone.showMap(q, a.optBoolean("directions"))
                if (a.optBoolean("directions")) "Starting directions to $q." else "Google Maps is showing $q."
            }
            "call" -> {
                val keys = a.optString("then_press").filter { it.isDigit() || it == '*' || it == '#' }
                val r = call(a.optString("who"), keys, a.optInt("wait_seconds", 8))
                if (keys.isNotEmpty() && hands() == null) "$r (I can't press keys until Jarvis Hands is switched on.)" else r
            }
            "press_keys" -> {
                val h = hands() ?: return handsOff()
                val keys = Parsers.keypadKeys(a.optString("keys")).ifBlank { return "Which keys?" }
                val n = h.pressKeys(keys)
                if (n > 0) "Pressed ${keys.toCharArray().joinToString(" ")}." else "I couldn't find the keypad on screen."
            }
            "read_screen" -> (hands() ?: return handsOff()).describeScreen()
            "tap" -> (hands() ?: return handsOff()).tap(a.optString("target"))
            "type_text" -> (hands() ?: return handsOff()).type(a.optString("text"), a.optBoolean("submit"))
            "scroll" -> (hands() ?: return handsOff()).scroll(!a.optString("direction").startsWith("up", true))
            "phone_button" -> (hands() ?: return handsOff()).button(a.optString("button"))
            "hang_up" -> when {
                !phone.granted(Manifest.permission.ANSWER_PHONE_CALLS) -> needPermission("manage calls")
                phone.hangUp() -> "Call ended."
                else -> "There's no call to hang up."
            }
            "answer_call" -> if (phone.answer()) "Answering." else needPermission("manage calls")
            "send_text" -> text(a.optString("who"), a.optString("message"))
            "set_alarm" -> {
                val h = a.optInt("hour", -1); val m = a.optInt("minute", 0)
                if (h !in 0..23 || m !in 0..59) return "Invalid time."
                setAlarm(h, m, a.optString("label").ifBlank { "Jarvis" }).text
            }
            "set_timer" -> {
                val secs = a.optInt("seconds")
                if (secs <= 0) return "Invalid length."
                launch(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, secs)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label").ifBlank { "Jarvis timer" }).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                "Timer set for ${Parsers.spokenDuration(secs)}."
            }
            "open_url" -> {
                val url = a.optString("url").ifBlank { return "No URL given." }
                if (url.startsWith("http") && !phone.online()) return offlineNote()
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(url))); "Opened."
            }
            "android_intent" -> {
                val i = Intent(a.optString("action").ifBlank { Intent.ACTION_VIEW })
                val data = a.optString("data").takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                val type = a.optString("type").takeIf { it.isNotBlank() }
                when {
                    data != null && type != null -> i.setDataAndType(data, type)
                    data != null -> i.data = data
                    type != null -> i.type = type
                }
                a.optString("package").takeIf { it.isNotBlank() }?.let { i.setPackage(it) }
                jsonArg(a, "extras")?.let { ex -> ex.keys().forEach { k -> i.putExtra(k, ex.get(k).toString()) } }
                launch(i); "Opened."
            }
            "look" -> Eyes.look(context, a.optString("question").ifBlank { command }, a.optString("prefer").ifBlank { null })
                ?: "Camera and screen sharing are both off. Tell the user to open camera mode or share the screen."
            "web_search" -> {
                val q = a.optString("query").ifBlank { command }
                if (!phone.online()) return offlineNote()
                ai.searchWeb(q) ?: "Web search needs a Gemini key; answer from your own knowledge."
            }
            "ask_ai" -> {
                if (!phone.online()) return offlineNote()
                ai.ask(a.optString("prompt").ifBlank { command }).text
            }
            "say" -> a.optString("text")
            "remember_fact" -> {
                val f = a.optString("fact").trim().ifBlank { return "Nothing to remember." }
                saveFacts(facts().filter { it != f } + f); "Saved."
            }
            "forget_fact" -> {
                val words = a.optString("fact").lowercase()
                val before = facts()
                val after = before.filterNot { it.lowercase().contains(words) || words.contains(it.lowercase()) }
                saveFacts(after); if (after.size < before.size) "Forgotten." else "No saved fact matched."
            }
            "learn_skill" -> learn(a, command)
            "forget_skill" -> if (learned.remove(LearnRules.slug(a.optString("name")))) "Skill deleted." else "No learned skill with that name."
            "list_learned_skills" -> learned.all().joinToString("; ") { "${it.name} (e.g. \"${it.example}\", used ${it.uses} times)" }
                .ifBlank { "No learned skills yet." }
            else -> "Unknown tool $name."
        }.also { if (fromLearned && it.startsWith("Unknown tool")) Log.w("Jarvis", "learned skill used $name") }
    }

    /** An argument that is a JSON object, sent either as an object or as a JSON string. */
    private fun jsonArg(a: JSONObject, key: String): JSONObject? =
        a.optJSONObject(key) ?: a.optString(key).takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun hands() = HandsService.instance

    /** Jarvis Hands (the accessibility service) is off: open the screen where Trevor switches it on. */
    private fun handsOff(): String {
        try { launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {}
        return "I need Jarvis Hands switched on for that, sir. In the screen I opened, tap Installed apps, then Jarvis Hands, and turn it on."
    }

    private fun offlineNote() = "Offline: this needs the internet. Tell the user it will be done once back online."

    private fun needPermission(what: String): String {
        try { launch(Intent(context, app.jarvis.assistant.ui.MainActivity::class.java)) } catch (_: Exception) {}
        return "I need permission to $what first, sir. Tap Allow in the Jarvis app's setup list, then ask again."
    }

    private fun learn(a: JSONObject, command: String): String {
        val name = a.optString("name").trim()
        val pats = a.optJSONArray("patterns")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        val tool = a.optString("tool")
        val args = jsonArg(a, "args") ?: JSONObject()
        LearnRules.problem(name, pats, tool, args, command)?.let { return "Not saved: $it." }
        val s = learned.add(LearnedSkill(LearnRules.slug(name), name, command,
            pats.map { Regex(it, RegexOption.IGNORE_CASE) }, tool, args))
        Log.i("Jarvis", "learned skill ${s.id}: $pats -> $tool $args")
        return "Learned skill '${s.name}'. It will now run instantly, offline too."
    }

    /** "who" is a number or a contact name. Saved contacts with a clear name match are called right away. */
    private fun call(who: String, thenPress: String = "", waitSeconds: Int = 8): String {
        val place: (String) -> Unit = { number ->
            phone.placeCall(number)
            if (thenPress.isNotEmpty()) background.launch {
                delay(waitSeconds.coerceIn(2, 60) * 1000L)
                hands()?.pressKeys(thenPress)
            }
        }
        val w = who.trim().ifBlank { return "Who should I call?" }
        val digits = w.filter { it.isDigit() }
        if (digits.length >= 3 && digits.length >= w.count { it.isLetter() }) {
            val ask = !phone.isKnown(w)
            if (ask && !queued) {
                pending = Pending("Call $w?") { place(w); "Calling $w." }
                return "Confirmation needed. Ask: Call ${Parsers.spokenNumber(w)}?"
            }
            place(w); return "Calling ${Parsers.spokenNumber(w)}."
        }
        if (!phone.granted(Manifest.permission.READ_CONTACTS)) return needPermission("read your contacts")
        val c = phone.findContact(w) ?: return "I couldn't find $w in your contacts."
        if (!phone.granted(Manifest.permission.CALL_PHONE)) return needPermission("make calls")
        if (c.score < 0.9 && !phone.isKnown(c.number)) {
            pending = Pending("Call ${c.name}?") { place(c.number); "Calling ${c.name}." }
            return "Confirmation needed. Ask: Did you mean ${c.name}? Shall I call?"
        }
        place(c.number)
        return "Calling ${c.name}."
    }

    /** Texts are always read back first, so a misheard word never goes out. */
    private fun text(who: String, message: String): String {
        if (message.isBlank()) return "What should the message say?"
        if (!phone.granted(Manifest.permission.SEND_SMS)) return needPermission("send texts")
        val digits = who.filter { it.isDigit() }
        val (name, number) = if (digits.length >= 3) who to who else {
            if (!phone.granted(Manifest.permission.READ_CONTACTS)) return needPermission("read your contacts")
            val c = phone.findContact(who) ?: return "I couldn't find $who in your contacts."
            c.name to c.number
        }
        pending = Pending("Send it?") { phone.sendText(number, message); "Sent to $name." }
        return "Confirmation needed. Ask: Text $name: \"$message\". Send it?"
    }

    /** Offline texting: "text sarah i'm running late" -> the longest leading words that are a contact, then the message. */
    private fun textCommand(query: String): Reply {
        val words = query.split(' ').filter { it.isNotBlank() }
        for (n in minOf(3, words.size - 1) downTo 1) {
            val who = words.take(n).joinToString(" ")
            val c = phone.findContact(who) ?: continue
            if (c.score < 0.85) continue
            val msg = words.drop(n).joinToString(" ").replace(Regex("^(saying|that|to say)\\s+", RegexOption.IGNORE_CASE), "")
            return Reply(text(c.name, msg).removePrefix("Confirmation needed. Ask: "), followUp = pending != null)
        }
        return Reply("", miss = true)
    }

    /** Fills {input} (the part of the command the skill acts on), {text} (the whole command) and {now}. */
    private fun fill(template: String, text: String, query: String, encode: Boolean = false): String {
        val now = SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a zzzz", Locale.US).format(Date())
        fun e(v: String) = if (encode) Uri.encode(v) else v
        return template.replace("{input}", e(query)).replace("{text}", e(text)).replace("{now}", e(now))
    }

    private suspend fun run(skill: SkillRegistry.Skill, text: String, query: String): Reply = when (skill.action) {
        "stop" -> Reply("")
        "time" -> Reply("It's " + SimpleDateFormat("h:mm a", Locale.US).format(Date()) + ".")
        "date" -> Reply("Today is " + SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date()) + ".")
        "alarm" -> alarm(text, fill(skill.params.optString("label", "Jarvis"), text, query))
        "timer" -> timer(text, skill.params.optInt("seconds", 0))
        "open_app" -> openApp(text)
        "weather" -> weather(text)
        "briefing" -> briefing()
        "flashlight" -> flashlight(text)
        "volume" -> volume(text)
        "switch_model" -> switchModel(text)
        "list_skills" -> listSkills()
        "whats_new" -> Reply("I'm on version ${BuildConfig.VERSION_NAME}, skills version ${SkillRegistry.version}. " +
            SkillRegistry.whatsNew.ifBlank { "" })
        "say" -> {
            val options = skill.params.optJSONArray("texts")
            val line = if (options != null && options.length() > 0) options.getString((0 until options.length()).random())
            else skill.params.optString("text")
            Reply(fill(line, text, query), skill.followUp)
        }
        "ask_ai" -> Reply(ai.ask(fill(skill.params.optString("prompt", "{input}"), text, query)).text, skill.followUp)
        "open_url" -> {
            val url = fill(skill.params.optString("url"), text, query, encode = true)
            try {
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: ActivityNotFoundException) {
                val backup = skill.params.optString("fallback_url").ifBlank { throw e }
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(fill(backup, text, query, encode = true))))
            }
            Reply(fill(skill.params.optString("reply", "Opening it now."), text, query))
        }
        "intent" -> intent(skill, text, query)
        "media" -> media(skill.params.optString("key", "play_pause"))
        "battery" -> battery()
        "random" -> Reply(Parsers.random(text))
        "ringer" -> ringer(skill.params.optString("mode", "normal"))
        "call" -> {
            val r = call(query)
            Reply(r.removePrefix("Confirmation needed. Ask: "), followUp = pending != null,
                miss = r.startsWith("I couldn't find"))
        }
        "text" -> if (!phone.granted(Manifest.permission.READ_CONTACTS)) Reply(needPermission("read your contacts"))
            else textCommand(query).let { if (it.miss && !phone.online()) Reply("Who is that message for, sir? Say text, the name, then the message.") else it }
        "hang_up" -> Reply(runTool("hang_up", JSONObject(), text))
        "answer_call" -> Reply(runTool("answer_call", JSONObject(), text))
        "show_map" -> Reply(runTool("show_map", JSONObject().put("query", query), text))
        "hands" -> Reply(runTool(skill.params.optString("tool"), fillArgs(skill.params.optJSONObject("args") ?: JSONObject(), text, query), text))
        else -> Reply(ai.ask(text).text) // unknown action from a newer skills file: let the AI handle it
    }

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun listSkills(): Reply {
        val visible = SkillRegistry.skills.filter { it.id != "stop" && it.id != "greeting" }
        val categories = visible.map { it.category }.filter { it.isNotBlank() }.distinct()
        if (categories.isEmpty()) {
            return Reply("I can help with " + visible.joinToString(", ") { it.name.lowercase() } + ". And you can ask me anything else.")
        }
        val examples = visible.shuffled().take(3).joinToString(", or ") { "\"${it.description.trimEnd('.', '?', '!')}\"" }
        return Reply("I know ${visible.size} skills, covering " + categories.joinToString(", ") { it.lowercase() } +
            ". For example, try $examples. The full list is in the Jarvis app, and you can ask me anything else.")
    }

    /**
     * Opens any Android screen or app feature described in the skills file: settings pages, camera,
     * notes, calendar events, messages and so on. Params: action, data, type, package, extras, reply.
     */
    private fun intent(skill: SkillRegistry.Skill, text: String, query: String): Reply {
        val p = skill.params
        val i = Intent(p.optString("action", Intent.ACTION_VIEW))
        val data = p.optString("data").takeIf { it.isNotBlank() }?.let { Uri.parse(fill(it, text, query, encode = true)) }
        val type = p.optString("type").takeIf { it.isNotBlank() }
        when {
            data != null && type != null -> i.setDataAndType(data, type)
            data != null -> i.data = data
            type != null -> i.type = type
        }
        p.optString("package").takeIf { it.isNotBlank() }?.let { i.setPackage(it) }
        p.optJSONObject("extras")?.let { ex ->
            ex.keys().forEach { k ->
                when (val v = ex.get(k)) {
                    is Boolean -> i.putExtra(k, v)
                    is Int -> i.putExtra(k, v)
                    else -> i.putExtra(k, fill(v.toString(), text, query))
                }
            }
        }
        try {
            launch(i)
        } catch (e: ActivityNotFoundException) {
            // e.g. a Samsung phone without a stock Android settings page: try the broader screen instead
            val backup = p.optString("fallback_action").ifBlank { throw e }
            i.action = backup
            i.setPackage(null)
            launch(i)
        }
        return Reply(fill(p.optString("reply", "Done."), text, query))
    }

    private fun media(key: String): Reply {
        val code = when (key) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = context.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        return Reply("") // the music itself is the answer
    }

    private fun battery(): Reply {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return Reply("Battery is at $pct percent" + (if (charging) " and charging." else "."))
    }

    private fun ringer(mode: String): Reply {
        val nm = context.getSystemService(NotificationManager::class.java)
        val am = context.getSystemService(AudioManager::class.java)
        val needsAccess = mode.startsWith("dnd") || mode == "silent"
        if (needsAccess && !nm.isNotificationPolicyAccessGranted) {
            launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return Reply("I need Do Not Disturb access first, sir. Please switch Jarvis on in the screen I just opened, then ask again.")
        }
        return when (mode) {
            "dnd_on" -> { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY); Reply("Do Not Disturb is on.") }
            "dnd_off" -> { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL); Reply("Do Not Disturb is off.") }
            "silent" -> { am.ringerMode = AudioManager.RINGER_MODE_SILENT; Reply("Phone silenced.") }
            "vibrate" -> { am.ringerMode = AudioManager.RINGER_MODE_VIBRATE; Reply("Phone set to vibrate.") }
            else -> {
                if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                Reply("Ringer is back on.")
            }
        }
    }

    private fun alarm(text: String, label: String): Reply {
        val (h, m) = Parsers.alarmTime(text) ?: return Reply("What time should I set the alarm for, sir?", followUp = true)
        return setAlarm(h, m, label)
    }

    private fun setAlarm(h: Int, m: Int, label: String): Reply {
        launch(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Jarvis" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }
        return Reply("Alarm set for " + SimpleDateFormat("h:mm a", Locale.US).format(cal.time) + ".")
    }

    private fun timer(text: String, defaultSeconds: Int): Reply {
        val secs = Parsers.timerSeconds(text) ?: defaultSeconds.takeIf { it > 0 } ?: return Reply("For how long, sir?", followUp = true)
        launch(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis timer")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return Reply("Timer set for ${Parsers.spokenDuration(secs)}.")
    }

    private fun openApp(text: String): Reply {
        val name = Parsers.appName(text) ?: return Reply("Which app, sir?", followUp = true)
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, PackageManager.MATCH_ALL)
        val best = apps.maxByOrNull { Parsers.similarity(it.loadLabel(pm).toString(), name) }
        if (best == null || Parsers.similarity(best.loadLabel(pm).toString(), name) < 0.6) {
            return Reply("I couldn't find an app called $name.", miss = true)
        }
        val intent = pm.getLaunchIntentForPackage(best.activityInfo.packageName) ?: return Reply("I couldn't open that app.")
        launch(intent)
        return Reply("Opening ${best.loadLabel(pm)}.")
    }

    private fun flashlight(text: String): Reply {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return Reply("This phone has no flashlight I can control.")
        val t = text.lowercase()
        val on = when {
            Regex("\\boff\\b|\\bkill\\b").containsMatchIn(t) -> false
            Regex("\\bon\\b").containsMatchIn(t) -> true
            else -> !torchOn
        }
        cm.setTorchMode(id, on)
        torchOn = on
        return Reply(if (on) "Flashlight on." else "Flashlight off.")
    }

    private fun volume(text: String): Reply {
        val am = context.getSystemService(AudioManager::class.java)
        val s = AudioManager.STREAM_MUSIC
        val t = text.lowercase()
        val pct = Parsers.percent(t)
        when {
            pct != null -> am.setStreamVolume(s, am.getStreamMaxVolume(s) * pct / 100, 0)
            Regex("\\bunmute\\b").containsMatchIn(t) -> am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0)
            Regex("\\bmute\\b").containsMatchIn(t) -> { am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0); return Reply("") }
            Regex("\\b(down|lower|quieter|decrease)\\b").containsMatchIn(t) -> repeat(2) { am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, 0) }
            Regex("\\b(max|maximum|full)\\b").containsMatchIn(t) -> am.setStreamVolume(s, am.getStreamMaxVolume(s), 0)
            else -> repeat(2) { am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, 0) }
        }
        val now = am.getStreamVolume(s) * 100 / am.getStreamMaxVolume(s)
        return Reply("Volume at $now percent.")
    }

    private fun switchModel(text: String): Reply {
        val t = text.lowercase()
        val p = when {
            "claude" in t || "anthropic" in t -> "anthropic"
            "gpt" in t || "openai" in t -> "openai"
            "groq" in t || "llama" in t -> "groq"
            else -> "gemini"
        }
        val label = Prefs.PROVIDER_LABELS[p] ?: p
        if (Prefs.apiKey(context, p).isBlank()) return Reply("I don't have a key for $label yet. Add one in the Jarvis app first.")
        Prefs.setSelectedProvider(context, p)
        return Reply("Done. I'm now using $label.")
    }

    /** Today's and tomorrow's forecast from Open-Meteo for the last known location, or null if there's no location. */
    @SuppressLint("MissingPermission")
    private suspend fun forecast(): JSONObject? = withContext(Dispatchers.IO) {
        val lm = context.getSystemService(LocationManager::class.java)
        val loc = try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) { null } ?: return@withContext null
        val unit = if (SkillRegistry.config.optString("temperature_unit", "fahrenheit") == "celsius") "celsius" else "fahrenheit"
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,weather_code,precipitation_probability_max" +
            "&temperature_unit=$unit&timezone=auto&forecast_days=2"
        val body = http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }
        JSONObject(body)
    }

    private suspend fun weather(text: String): Reply {
        val j = forecast() ?: return Reply(ai.ask(text).text)
        val daily = j.getJSONObject("daily")
        val tomorrow = Regex("\\btomorrow\\b").containsMatchIn(text.lowercase())
        val d = if (tomorrow) 1 else 0
        val hi = Math.round(daily.getJSONArray("temperature_2m_max").getDouble(d))
        val lo = Math.round(daily.getJSONArray("temperature_2m_min").getDouble(d))
        val rain = daily.getJSONArray("precipitation_probability_max").optInt(d, 0)
        val sky = describe(daily.getJSONArray("weather_code").getInt(d))
        return if (tomorrow) {
            Reply("Tomorrow: $sky, high of $hi and low of $lo, with a $rain percent chance of rain.")
        } else {
            val cur = j.getJSONObject("current")
            val now = Math.round(cur.getDouble("temperature_2m"))
            Reply("It's $now degrees and ${describe(cur.getInt("weather_code"))}. Today's high is $hi, low $lo, with a $rain percent chance of rain.")
        }
    }

    /** "Good morning": weather, today's calendar, battery, missed calls and the next alarm in one reply. */
    private suspend fun briefing(): Reply = coroutineScope {
        val reader = Briefing.Reader(context, phone)
        val weather = async {
            if (!phone.online()) return@async "I can't check the weather while we're offline."
            try {
                withTimeoutOrNull(5000) {
                    val j = forecast() ?: return@withTimeoutOrNull null
                    val cur = j.getJSONObject("current")
                    val daily = j.getJSONObject("daily")
                    Briefing.weatherLine(Math.round(cur.getDouble("temperature_2m")), describe(cur.getInt("weather_code")),
                        Math.round(daily.getJSONArray("temperature_2m_max").getDouble(0)),
                        daily.getJSONArray("precipitation_probability_max").optInt(0, 0))
                }
            } catch (e: Exception) { Log.w("Jarvis", "briefing weather failed", e); null }
        }
        val events = async(Dispatchers.IO) { runCatching { reader.todaysEvents() }.getOrElse { Log.w("Jarvis", "calendar read failed", it); emptyList() } }
        val missed = async(Dispatchers.IO) { runCatching { reader.missedCalls() }.getOrElse { Log.w("Jarvis", "call log read failed", it); emptyList() } }
        val (pct, charging) = reader.battery()
        Reply(Briefing.compose(Briefing.Facts(System.currentTimeMillis(), weather.await(), events.await(), pct, charging,
            missed.await(), runCatching { reader.nextAlarm() }.getOrNull())))
    }

    private fun describe(code: Int) = when (code) {
        0 -> "clear"
        1, 2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "foggy"
        in 51..57 -> "drizzly"
        in 61..67, in 80..82 -> "rainy"
        in 71..77, 85, 86 -> "snowy"
        in 95..99 -> "stormy"
        else -> "mixed"
    }

    companion object {
        /** For work that outlives one command, like pressing keys a few seconds into a call. */
        private val http = OkHttpClient()

        private val background = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /** Commands that never need the AI: they run instantly on the phone even when online. */
        val DEFAULT_FAST = setOf(
            "stop", "time", "date", "alarm", "timer", "pomodoro", "break_timer", "tea_timer", "egg_timer", "nap_timer",
            "plank_timer", "show_alarms", "show_timers", "snooze", "media_pause", "media_resume", "media_next", "media_previous",
            "flashlight", "volume", "battery", "status_report", "good_morning", "dnd_on", "dnd_off", "ringer_on", "silent", "vibrate",
            "coin", "dice", "random_number", "open_app", "switch_model", "camera", "selfie", "call_number", "call_contact",
            "hang_up", "answer_call", "press_keys", "screenshot", "lock_phone", "go_back", "go_home", "wifi", "bluetooth", "settings", "whats_new",
        )
    }
}
