package app.jarvis.assistant.speech

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.jarvis.assistant.Status
import java.util.Locale
import java.util.UUID

/** Jarvis's voice: Android's built-in text-to-speech. */
class Speaker(context: Context) {
    private var ready = false
    private val pending = ArrayList<Pair<String, () -> Unit>>()
    private val callbacks = HashMap<String, () -> Unit>()

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            tts.language = Locale.US
            tts.setSpeechRate(1.05f)
            pending.forEach { (t, cb) -> speak(t, cb) }
            pending.clear()
        }
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { Status.wordAt = SystemClock.elapsedRealtime() }
            // Fires as each word starts, so the talking animation pulses in time with the voice.
            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                Status.wordAt = SystemClock.elapsedRealtime()
                Status.wordsSupported = true
            }
            override fun onDone(id: String?) { finish(id) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { finish(id) }
            override fun onError(id: String?, errorCode: Int) { finish(id) }
        })
    }

    private fun finish(id: String?) {
        val cb = synchronized(callbacks) { callbacks.remove(id) }
        cb?.invoke()
    }

    /** Speak text; onDone runs (on a background thread) when speech finishes. */
    fun speak(text: String, onDone: () -> Unit = {}) {
        if (!ready) { pending.add(text to onDone); return }
        val id = UUID.randomUUID().toString()
        synchronized(callbacks) { callbacks[id] = onDone }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    fun stop() = tts.stop()
    fun shutdown() = tts.shutdown()
}
