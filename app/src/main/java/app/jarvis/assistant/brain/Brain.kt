package app.jarvis.assistant.brain

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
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
        val skill = SkillRegistry.match(text)
        if (skill == null) return Reply(ai.ask(text).text)
        return try {
            run(skill, text)
        } catch (e: Exception) {
            Reply("Sorry sir, the ${skill.name} skill ran into a problem.")
        }
    }

    private suspend fun run(skill: SkillRegistry.Skill, text: String): Reply = when (skill.action) {
        "stop" -> Reply("")
        "time" -> Reply("It's " + SimpleDateFormat("h:mm a", Locale.US).format(Date()) + ".")
        "date" -> Reply("Today is " + SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date()) + ".")
        "alarm" -> alarm(text)
        "timer" -> timer(text)
        "open_app" -> openApp(text)
        "weather" -> weather(text)
        "flashlight" -> flashlight(text)
        "volume" -> volume(text)
        "switch_model" -> switchModel(text)
        "list_skills" -> Reply("I can help with " + SkillRegistry.skills.filter { it.id != "stop" && it.id != "greeting" }
            .joinToString(", ") { it.name.lowercase() } + ". And you can ask me anything else.")
        "whats_new" -> Reply("I'm on version ${BuildConfig.VERSION_NAME}, skills version ${SkillRegistry.version}. " +
            SkillRegistry.whatsNew.ifBlank { "" })
        "say" -> Reply(skill.params.optString("text"), skill.followUp)
        "ask_ai" -> Reply(ai.ask(skill.params.optString("prompt", "{input}").replace("{input}", text)).text)
        "open_url" -> {
            val url = skill.params.optString("url").replace("{input}", Uri.encode(text))
            launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            Reply(skill.params.optString("reply", "Opening it now."))
        }
        else -> Reply(ai.ask(text).text) // unknown action from a newer skills file: let the AI handle it
    }

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun alarm(text: String): Reply {
        val (h, m) = Parsers.alarmTime(text) ?: return Reply("What time should I set the alarm for, sir?", followUp = true)
        launch(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }
        return Reply("Alarm set for " + SimpleDateFormat("h:mm a", Locale.US).format(cal.time) + ".")
    }

    private fun timer(text: String): Reply {
        val secs = Parsers.timerSeconds(text) ?: return Reply("For how long, sir?", followUp = true)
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
