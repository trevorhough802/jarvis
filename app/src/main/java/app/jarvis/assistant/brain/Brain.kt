package app.jarvis.assistant.brain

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
import app.jarvis.assistant.BuildConfig
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.ai.AiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Decides what a command means and carries it out. Simple commands never touch the AI. */
class Brain(private val context: Context) {
    data class Reply(val text: String, val followUp: Boolean = false)

    private val ai = AiClient(context)
    private var torchOn = false

    suspend fun handle(raw: String): Reply {
        val text = Parsers.clean(raw)
        if (text.isEmpty()) return Reply("Yes, sir?", followUp = true)
        val (skill, query) = SkillRegistry.route(text) ?: return Reply(ai.ask(text).text)
        return try {
            run(skill, text, query)
        } catch (e: ActivityNotFoundException) {
            Reply("I couldn't find an app on this phone that can do that, sir.")
        } catch (e: Exception) {
            Reply("Sorry sir, the ${skill.name} skill ran into a problem.")
        }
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
            return Reply("I couldn't find an app called $name.")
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
            "openrouter" in t -> "openrouter"
            else -> "gemini"
        }
        val label = Prefs.PROVIDER_LABELS[p] ?: p
        if (Prefs.apiKey(context, p).isBlank()) return Reply("I don't have a key for $label yet. Add one in the Jarvis app first.")
        Prefs.setSelectedProvider(context, p)
        return Reply("Done. I'm now using $label.")
    }

    @SuppressLint("MissingPermission")
    private suspend fun weather(text: String): Reply = withContext(Dispatchers.IO) {
        val lm = context.getSystemService(LocationManager::class.java)
        val loc = try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) { null }
            ?: return@withContext Reply(ai.ask(text).text)
        val unit = if (SkillRegistry.config.optString("temperature_unit", "fahrenheit") == "celsius") "celsius" else "fahrenheit"
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,weather_code,precipitation_probability_max" +
            "&temperature_unit=$unit&timezone=auto&forecast_days=2"
        val body = OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }
        val j = JSONObject(body)
        val daily = j.getJSONObject("daily")
        val tomorrow = Regex("\\btomorrow\\b").containsMatchIn(text.lowercase())
        val d = if (tomorrow) 1 else 0
        val hi = Math.round(daily.getJSONArray("temperature_2m_max").getDouble(d))
        val lo = Math.round(daily.getJSONArray("temperature_2m_min").getDouble(d))
        val rain = daily.getJSONArray("precipitation_probability_max").optInt(d, 0)
        val sky = describe(daily.getJSONArray("weather_code").getInt(d))
        if (tomorrow) {
            Reply("Tomorrow: $sky, high of $hi and low of $lo, with a $rain percent chance of rain.")
        } else {
            val cur = j.getJSONObject("current")
            val now = Math.round(cur.getDouble("temperature_2m"))
            Reply("It's $now degrees and ${describe(cur.getInt("weather_code"))}. Today's high is $hi, low $lo, with a $rain percent chance of rain.")
        }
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
}
