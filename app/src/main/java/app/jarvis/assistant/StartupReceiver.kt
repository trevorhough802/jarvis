package app.jarvis.assistant

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.jarvis.assistant.ui.MainActivity

/** After a reboot or a self-update, try to bring Jarvis back. Android may refuse to start the
 *  microphone from the background; in that case we post a one-tap notification instead. */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Prefs.getBool(context, "enabled", false)) return
        val started = ListenerService.tryStart(context)
        if (!started) notifyTapToStart(context)
    }

    companion object {
        fun notifyTapToStart(context: Context) {
            val pi = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).putExtra("autostart", true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(context, JarvisApp.CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_jarvis)
                .setContentTitle("Tap to wake Jarvis")
                .setContentText("Android needs one tap to turn the microphone back on.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(42, n)
        }
    }
}
