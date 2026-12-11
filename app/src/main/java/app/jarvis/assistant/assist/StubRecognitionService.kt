package app.jarvis.assistant.assist

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Android requires every digital assistant to name a speech recognizer. Jarvis uses the phone's own
 * recognizer (see [app.jarvis.assistant.speech.Recognizers]), so this one just says it's unavailable.
 */
class StubRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        try { listener?.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) } catch (_: Exception) {}
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
