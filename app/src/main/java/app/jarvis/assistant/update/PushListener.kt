package app.jarvis.assistant.update

import android.content.Context
import android.util.Log
import app.jarvis.assistant.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Instant updates: holds an open connection to a private ntfy.sh channel. Every time GitHub finishes
 * publishing a change, it sends a ping on that channel and Jarvis checks for updates within seconds.
 * The ping carries no code; Jarvis always downloads updates from GitHub itself.
 */
class PushListener(private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(60, TimeUnit.SECONDS)
        .build()

    fun start() {
        scope.launch {
            // Catch anything published while Jarvis was off.
            Updater.checkNow(ctx)
            var backoff = 5_000L
            while (isActive) {
                try {
                    val req = Request.Builder().url("https://ntfy.sh/${BuildConfig.PUSH_TOPIC}/json").build()
                    http.newCall(req).execute().use { r ->
                        val src = r.body?.source() ?: return@use
                        backoff = 5_000L
                        while (isActive && !src.exhausted()) {
                            val line = src.readUtf8Line() ?: break
                            val ev = runCatching { JSONObject(line) }.getOrNull() ?: continue
                            if (ev.optString("event") == "message") {
                                Log.i("JarvisUpdate", "push: ${ev.optString("message")}")
                                delay(3_000) // give GitHub a moment to finish publishing
                                Updater.checkNow(ctx)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("JarvisUpdate", "push connection dropped: ${e.message}")
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(300_000L)
            }
        }
    }

    fun stop() = scope.cancel()
}
