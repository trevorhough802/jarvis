package app.jarvis.assistant.speech

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.jarvis.assistant.Status
import app.jarvis.assistant.chat.Conversation
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Jarvis's voice. Uses his own offline voice (Kokoro, see [NaturalVoice]) once it's downloaded,
 * otherwise the phone's built-in text-to-speech. In text mode he doesn't speak at all: the reply
 * goes to the chat (and a notification if the chat isn't open).
 */
class Speaker(context: Context) {
    private val app = context.applicationContext
    @Volatile private var ready = false
    @Volatile private var failed = false
    private val pending = ArrayList<Pair<String, () -> Unit>>()
    private val callbacks = HashMap<String, () -> Unit>()
    @Volatile private var myVoice = -1

    private val tts: TextToSpeech = TextToSpeech(app) { status ->
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.UK
            tts.setSpeechRate(1.05f)
        }
        val waiting = synchronized(pending) {
            ready = status == TextToSpeech.SUCCESS
            failed = !ready
            pending.toList().also { pending.clear() }
        }
        // If the phone's voice failed to start, still finish each waiting reply so Jarvis goes back to listening.
        waiting.forEach { (t, cb) -> if (ready) system(t, cb) else thread(name = "jarvis-quiet") { cb() } }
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
        NaturalVoice.ensure(app, anyNetwork = false)
        NaturalVoice.warmUp(app)
    }

    private fun finish(id: String?) {
        val cb = synchronized(callbacks) { callbacks.remove(id) }
        cb?.invoke()
    }

    /** Speak text; onDone runs (on a background thread) when speech finishes. */
    fun speak(text: String, onDone: () -> Unit = {}) {
        Conversation.add(app, false, text)
        if (Conversation.textMode(app)) {
            Conversation.notifyText(app, text)
            thread(name = "jarvis-quiet") { onDone() }
            return
        }
        val words = SpeechText.forSpeech(text).ifBlank { text }
        if (NaturalVoice.choice(app) != "android" && NaturalVoice.ready(app)) {
            tts.stop()
            myVoice = NaturalVoice.speak(app, words) { ok -> if (ok) onDone() else system(words, onDone) }
        } else {
            NaturalVoice.ensure(app, anyNetwork = false)
            system(words, onDone)
        }
    }

    /** The phone's built-in voice. */
    private fun system(text: String, onDone: () -> Unit) {
        // Checked under the same lock the startup callback uses, so a reply that arrives while the voice is
        // still starting is never dropped (which left Jarvis stuck "speaking" with no sound).
        synchronized(pending) {
            if (failed) { thread(name = "jarvis-quiet") { onDone() }; return }
            if (!ready) { pending.add(text to onDone); return }
        }
        val id = UUID.randomUUID().toString()
        synchronized(callbacks) { callbacks[id] = onDone }
        // A refused request never gets a "done" callback, so finish it here instead of waiting forever.
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) finish(id)
    }

    fun stop() { tts.stop(); NaturalVoice.stop(myVoice) }
    fun shutdown() { stop(); tts.shutdown() }
}
