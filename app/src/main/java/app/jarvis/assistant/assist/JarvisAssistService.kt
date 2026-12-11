package app.jarvis.assistant.assist

import android.service.voice.VoiceInteractionService

/**
 * Lets Jarvis be chosen as the phone's digital assistant (Settings > Apps > Default apps > Digital
 * assistant app), the same slot Gemini uses. Holding the side button or swiping up from a bottom
 * corner then opens a [JarvisSession].
 */
class JarvisAssistService : VoiceInteractionService()
