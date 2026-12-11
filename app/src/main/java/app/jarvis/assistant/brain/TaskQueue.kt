package app.jarvis.assistant.brain

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.jarvis.assistant.R
import app.jarvis.assistant.speech.Speaker
import app.jarvis.assistant.ui.MainActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Commands that needed the internet while the phone was offline. Android runs each one in the
 * background as soon as a connection is back (even after a restart); Jarvis then speaks the result
 * and leaves it in a notification. Jarvis keeps taking other commands meanwhile.
 */
object TaskQueue {
    private const val CHANNEL = "jarvis_tasks"

    fun add(context: Context, command: String) {
        val req = OneTimeWorkRequestBuilder<QueuedTaskWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("command" to command, "asked_at" to System.currentTimeMillis()))
            .addTag("jarvis_queued")
            .build()
        // Unique per command text, so saying the same thing twice offline doesn't run it twice.
        WorkManager.getInstance(context).enqueueUniqueWork("q:" + command.lowercase().take(200), ExistingWorkPolicy.KEEP, req)
    }

    internal fun notify(context: Context, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Finished tasks", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify((System.currentTimeMillis() % 100000).toInt(), n) } catch (_: SecurityException) {}
    }
}

class QueuedTaskWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val command = inputData.getString("command") ?: return Result.success()
        val askedAt = inputData.getLong("asked_at", 0)
        // Stale after a day: the moment has passed.
        if (System.currentTimeMillis() - askedAt > 24 * 3600_000L) return Result.success()
        if (!Phone(applicationContext).online()) return Result.retry()
        val reply = try {
            Brain(applicationContext, queued = true).handle(command)
        } catch (e: Exception) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        val text = reply.text.ifBlank { "Done." }
        TaskQueue.notify(applicationContext, "Jarvis: \"$command\"", text)
        speak("Back online, sir. You asked: $command. $text")
        return Result.success()
    }

    private suspend fun speak(text: String) {
        val speaker = Speaker(applicationContext)
        withTimeoutOrNull(90_000) {
            suspendCancellableCoroutine { cont -> speaker.speak(text) { if (cont.isActive) cont.resume(Unit) } }
        }
        speaker.shutdown()
    }
}
