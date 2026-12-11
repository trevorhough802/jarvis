package app.jarvis.assistant.chat

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import app.jarvis.assistant.JarvisApp
import app.jarvis.assistant.ListenerService
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.R
import app.jarvis.assistant.brain.Brain
import app.jarvis.assistant.brain.Parsers
import app.jarvis.assistant.speech.Speaker
import app.jarvis.assistant.ui.MainActivity
import app.jarvis.assistant.vision.Eyes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything said between you and Jarvis (spoken or typed), plus the reply mode:
 * hands-free voice (default) or text only, where Jarvis writes instead of talking.
 */
object Conversation {
    data class Msg(val fromYou: Boolean, val text: String, val at: Long)

    @Volatile var messages: List<Msg> = emptyList(); private set
    /** True while the chat screen is on show, so text replies don't also pop up as notifications. */
    @Volatile var chatVisible = false
    private var loaded = false
    private const val PREF_TEXT = "text_mode"
    private const val PREF_LOG = "chat_log"
    private const val MAX = 200
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var brain: Brain? = null
    private var speaker: Speaker? = null

    fun textMode(ctx: Context) = Prefs.getBool(ctx, PREF_TEXT, false)
    fun setTextMode(ctx: Context, on: Boolean) {
        Prefs.putBool(ctx, PREF_TEXT, on)
        if (on) { speaker?.stop(); ListenerService.instance?.stopSpeaking() }
    }

    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        messages = try {
            val arr = JSONArray(Prefs.getString(ctx, PREF_LOG, "[]"))
            (0 until arr.length()).map { arr.getJSONObject(it) }.map { Msg(it.getBoolean("y"), it.getString("t"), it.getLong("a")) }
        } catch (_: Exception) { emptyList() }
    }

    @Synchronized fun add(ctx: Context, fromYou: Boolean, text: String) {
        if (text.isBlank()) return
        load(ctx)
        messages = (messages + Msg(fromYou, text.trim(), System.currentTimeMillis())).takeLast(MAX)
        val arr = JSONArray()
        messages.forEach { arr.put(JSONObject().put("y", it.fromYou).put("t", it.text).put("a", it.at)) }
        Prefs.putString(ctx, PREF_LOG, arr.toString())
    }

    @Synchronized fun clear(ctx: Context) {
        messages = emptyList(); Prefs.putString(ctx, PREF_LOG, "[]")
    }

    /** A typed message from the chat screen. */
    fun send(ctx: Context, text: String) {
        val app = ctx.applicationContext
        add(app, true, text)
        val svc = ListenerService.instance
        if (svc != null) { svc.handleTyped(text); return }
        // Jarvis is switched off: answer here instead.
        scope.launch {
            val reply = process(app, text, brain ?: Brain(app).also { brain = it })
            if (reply.text.isNotBlank()) say(app, reply.text)
        }
    }

    /** The full pipeline for one command: reply-mode switches, then sight, then the brain. */
    suspend fun process(ctx: Context, text: String, brain: Brain): Brain.Reply {
        modeCommand(ctx, text)?.let { return Brain.Reply(it) }
        Eyes.answer(ctx, text)?.let { return it }
        return brain.handle(text)
    }

    /** Something Jarvis wants to say outside a normal command (camera descriptions, screen share news). */
    fun reply(ctx: Context, text: String) {
        if (text.isBlank()) return
        val app = ctx.applicationContext
        main.post {
            val svc = ListenerService.instance
            if (svc != null) svc.say(text) else say(app, text)
        }
    }

    private fun say(app: Context, text: String) {
        (speaker ?: Speaker(app).also { speaker = it }).speak(text)
    }

    /** "Text mode" / "voice mode" by voice or chat. */
    fun modeCommand(ctx: Context, raw: String): String? {
        val t = Parsers.clean(raw).lowercase()
        return when {
            ModeWords.textOn.matches(t) -> { setTextMode(ctx, true); "Text mode on, sir. I'll write my replies instead of speaking." }
            ModeWords.textOff.matches(t) -> { setTextMode(ctx, false); "Voice mode on, sir." }
            else -> null
        }
    }


    /** In text mode, show a reply as a notification when the chat isn't open. */
    fun notifyText(ctx: Context, text: String) {
        if (chatVisible) return
        val open = PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java)
            .putExtra(EXTRA_OPEN, "chat").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, JarvisApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(REPLY_NOTIFICATION, n) } catch (_: Exception) {}
    }

    private const val REPLY_NOTIFICATION = 11
    /** Intent extra for MainActivity: "chat" opens the chat screen. */
    const val EXTRA_OPEN = "open"
}

/** Spoken or typed phrases that switch between voice and text replies (pure, unit tested). */
object ModeWords {
    val textOn = Regex("^(?:(?:switch|go|change|turn) (?:to |on )?|(?:use |start |enable |turn on ))?(?:text(?:-| )only|text|silent|quiet|typing|chat) mode(?: on)?$|^(?:stop talking out loud|don'?t talk out loud|be quiet from now on|text only|reply in text|just text me)$")
    val textOff = Regex("^(?:(?:switch|go|change|turn) (?:back )?(?:to |on )?|(?:use |start |enable |turn on ))?(?:voice|hands[- ]free|talk(?:ing)?|speaking) mode(?: on)?$|^turn off (?:text|quiet|silent)(?: only)? mode$|^(?:talk to me|speak out loud|talk out loud|you can talk again|turn (?:your )?voice (?:back )?on|text mode off)$")
}
