package app.jarvis.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.jarvis.assistant.brain.SkillRegistry
import app.jarvis.assistant.update.UpdateWorker

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LISTENING, "Jarvis listening", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Jarvis alerts", NotificationManager.IMPORTANCE_HIGH)
        )
        try { Prefs.fixMisplacedKeys(this) } catch (_: Exception) {}
        SkillRegistry.load(this)
        UpdateWorker.schedule(this)
        app.jarvis.assistant.overlay.Bubble.init(this)
    }

    companion object {
        const val CHANNEL_LISTENING = "listening"
        const val CHANNEL_ALERTS = "alerts"
    }
}
