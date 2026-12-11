package app.jarvis.assistant.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import app.jarvis.assistant.JarvisApp
import app.jarvis.assistant.R

/** Hears back from Android about an update install. If Android insists on asking, show a one-tap notification. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
            confirm ?: return
            Updater.note(context, "Update downloaded. Android wants you to confirm: tap the \"Jarvis update ready\" notification.")
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(context, 3, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, JarvisApp.CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_jarvis)
                .setContentTitle("Jarvis update ready")
                .setContentText("Tap to install the new version.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(43, n)
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            Log.w("JarvisUpdate", "install failed: $status $msg")
            Updater.note(context, when (status) {
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    "Update couldn't install: it was signed differently from the installed app. Uninstall Jarvis once and install the latest from GitHub."
                PackageInstaller.STATUS_FAILURE_STORAGE -> "Update couldn't install: phone storage is full."
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "Update was blocked by the phone. Allow Jarvis to install unknown apps."
                else -> "Update couldn't install (code $status). $msg"
            })
        }
    }
}
