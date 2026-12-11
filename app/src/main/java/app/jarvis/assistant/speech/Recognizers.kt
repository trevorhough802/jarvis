package app.jarvis.assistant.speech

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Creates speech recognizers. When Jarvis is the phone's assistant, Android may make Jarvis's own
 * placeholder recognizer the default, so for the "default" recognizer we pick the phone's real one
 * (Google's if present) instead.
 */
object Recognizers {
    fun create(context: Context, onDevice: Boolean): SpeechRecognizer {
        if (onDevice) return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        // Only pick one ourselves when Jarvis is the assistant; otherwise keep the phone's normal default.
        val pick = if (isAssistant(context)) systemRecognizer(context) else null
        return if (pick != null) SpeechRecognizer.createSpeechRecognizer(context, pick) else SpeechRecognizer.createSpeechRecognizer(context)
    }

    fun isAssistant(context: Context): Boolean = try {
        context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    } catch (_: Exception) { false }

    /** The best recognizer that isn't Jarvis's own, or null to let Android choose. */
    fun systemRecognizer(context: Context): ComponentName? {
        val services = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName }
        if (services.isEmpty()) return null
        return services.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
            ?: services.firstOrNull { it.packageName == "com.google.android.tts" }
            ?: services.firstOrNull { it.packageName.startsWith("com.google") }
            ?: services.first()
    }
}
