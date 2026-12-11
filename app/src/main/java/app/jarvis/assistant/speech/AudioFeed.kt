package app.jarvis.assistant.speech

import android.os.ParcelFileDescriptor
import java.io.FileOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Sends live microphone audio (16 kHz mono PCM16, little-endian) into a pipe that the speech
 * recognizer reads. Writing happens on its own thread with a small queue, so a recognizer that
 * stops reading can never stall the wake word loop: extra audio is simply dropped.
 */
class AudioFeed(private val out: ParcelFileDescriptor, preroll: Boolean) {
    @Volatile var wantsPreroll = preroll
    @Volatile private var open = true
    private val queue = ArrayBlockingQueue<ByteArray>(200)
    private val writer = thread(name = "jarvis-feed", isDaemon = true) {
        try {
            FileOutputStream(out.fileDescriptor).use { stream ->
                while (open || queue.isNotEmpty()) {
                    val b = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    stream.write(b)
                }
            }
        } catch (_: Exception) {
            // Recognizer closed its end: nothing more to send.
        } finally {
            open = false
            try { out.close() } catch (_: Exception) {}
        }
    }

    fun offer(chunk: ShortArray) {
        if (!open) return
        val b = ByteArray(chunk.size * 2)
        for (i in chunk.indices) {
            val v = chunk[i].toInt()
            b[2 * i] = (v and 0xff).toByte()
            b[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        queue.offer(b)
    }

    fun close() {
        open = false
        queue.clear()
    }
}
