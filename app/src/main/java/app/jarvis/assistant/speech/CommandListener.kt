package app.jarvis.assistant.speech

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.jarvis.assistant.Status

/**
 * Hears the command after the wake word, using Android's speech recognizer. Must be used on the main thread.
 *
 * Two ways to get the audio to the recognizer:
 *  - STREAM: Jarvis keeps its own microphone open and pipes the sound to the recognizer (Android 13+).
 *    No hand-over of the microphone, and the second before the beep is included, so
 *    "Jarvis, turn on the flashlight" said in one breath works.
 *  - MIC: Jarvis releases its microphone and the recognizer opens it itself (the classic way).
 * The service picks one and switches automatically if it keeps hearing nothing.
 */
class CommandListener(private val context: Context) {
    enum class Source { STREAM, MIC }

    /** Outcome of one attempt. error is a SpeechRecognizer.ERROR_* code, or null on success. */
    data class Outcome(val text: String, val error: Int?, val recognizer: String)

    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var endpointCheck: Runnable? = null

    /**
     * @param audio read end of a pipe carrying 16 kHz mono PCM16 (STREAM), or null (MIC).
     * Tries the on-device recognizer first, then the default one if the on-device one can't run.
     */
    fun listen(audio: ParcelFileDescriptor?, onEndOfAudio: () -> Unit = {}, onResult: (Outcome) -> Unit) {
        this.onEndOfAudio = onEndOfAudio
        listenInner(audio, onResult)
    }

    private var onEndOfAudio: () -> Unit = {}

    private fun listenInner(audio: ParcelFileDescriptor?, onResult: (Outcome) -> Unit) {
        cancel()
        val order = buildList {
            if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) add(true)
            if (SpeechRecognizer.isRecognitionAvailable(context)) add(false)
        }
        if (order.isEmpty()) {
            onResult(Outcome("", SpeechRecognizer.ERROR_CLIENT, "none")); return
        }
        attempt(order, 0, audio, onResult)
    }

    private fun attempt(order: List<Boolean>, i: Int, audio: ParcelFileDescriptor?, onResult: (Outcome) -> Unit) {
        val onDevice = order[i]
        val name = if (onDevice) "on-device" else "default"
        val r = try {
            if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            if (i + 1 < order.size) attempt(order, i + 1, audio, onResult)
            else onResult(Outcome("", SpeechRecognizer.ERROR_CLIENT, name))
            return
        }
        recognizer = r
        var done = false
        var gotSpeech = false
        var partial = ""
        var partialAt = 0L
        val startedAt = SystemClock.elapsedRealtime()
        var stopping = false
        fun finish(o: Outcome) {
            if (done) return
            done = true
            endpointCheck?.let { main.removeCallbacks(it) }; endpointCheck = null
            Status.voiceLevel = 0f
            try { r.destroy() } catch (_: Exception) {}
            if (recognizer === r) recognizer = null
            onResult(o)
        }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                finish(Outcome(text.ifBlank { partial }, null, name))
            }
            override fun onError(error: Int) {
                // This recognizer can't run at all (missing language pack, busy, not allowed): try the next one.
                val cantRun = error in setOf(
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                    SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
                )
                // Already have words from partial results: use them rather than losing the command.
                if (partial.isNotBlank()) { finish(Outcome(partial, null, name)); return }
                if (cantRun && !gotSpeech && i + 1 < order.size && !done) {
                    done = true
                    try { r.destroy() } catch (_: Exception) {}
                    attempt(order, i + 1, audio, onResult)
                    return
                }
                finish(Outcome("", error, name))
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { gotSpeech = true }
            override fun onRmsChanged(rmsdB: Float) { Status.voiceLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { Status.voiceLevel = 0f }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let {
                        if (it != partial) { partial = it; partialAt = SystemClock.elapsedRealtime() }
                        Status.partial = it; gotSpeech = true
                    }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        // Our own end-of-speech check. Some recognizers, especially when fed audio, keep listening
        // and never send a final result: once the words stop changing for a moment, stop them and
        // use what they heard.
        val check = object : Runnable {
            override fun run() {
                if (done) return
                val now = SystemClock.elapsedRealtime()
                val quiet = partial.isNotBlank() && now - partialAt > END_SILENCE_MS
                val tooLong = now - startedAt > MAX_COMMAND_MS
                if (!stopping && (quiet || tooLong)) {
                    stopping = true
                    onEndOfAudio()
                    try { r.stopListening() } catch (_: Exception) {}
                    main.postDelayed({
                        if (partial.isNotBlank()) finish(Outcome(partial, null, name))
                        else finish(Outcome("", SpeechRecognizer.ERROR_SPEECH_TIMEOUT, name))
                    }, FINAL_WAIT_MS)
                    return
                }
                main.postDelayed(this, 200)
            }
        }
        endpointCheck = check
        main.postDelayed(check, 200)
        try {
            r.startListening(intent(audio))
        } catch (e: Exception) {
            finish(Outcome("", SpeechRecognizer.ERROR_CLIENT, name))
        }
    }

    private fun intent(audio: ParcelFileDescriptor?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        if (audio != null) {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
        }
    }

    fun cancel() {
        endpointCheck?.let { main.removeCallbacks(it) }; endpointCheck = null
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    companion object {
        /** Words unchanged this long = you've finished talking. */
        private const val END_SILENCE_MS = 1300L
        /** Longest command before Jarvis stops listening anyway. */
        private const val MAX_COMMAND_MS = 12_000L
        /** After stopping, how long to wait for the recognizer's final text before using the partial one. */
        private const val FINAL_WAIT_MS = 1200L

        /** Plain-words reason for a recognizer error, shown in the app. */
        fun describe(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> "didn't recognize any words"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "heard no speech"
            SpeechRecognizer.ERROR_AUDIO -> "couldn't get audio"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "isn't allowed to use the microphone"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "was busy"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "had no internet"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "doesn't have English downloaded"
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "disconnected"
            else -> "failed (error $error)"
        }
    }
}
