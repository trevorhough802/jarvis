package app.jarvis.assistant.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.Status
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Jarvis's own voice: Kokoro (an open, free text-to-speech model) running entirely on the phone,
 * so it works with no internet. The voice files (~130 MB download, ~160 MB on the phone) are
 * fetched once, then kept. Until they're in, Jarvis uses the phone's built-in voice.
 */
object NaturalVoice {
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
    private const val TOP = "kokoro-int8-multi-lang-v1_0/"
    private val KEEP = listOf("model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-gb-en.txt", "espeak-ng-data/")

    /** Voice choices: setting value, label, Kokoro speaker id. "android" = the phone's own voice. */
    val VOICES = listOf(
        Triple("george", "George (British, deep)", 26),
        Triple("lewis", "Lewis (British, calm)", 27),
        Triple("daniel", "Daniel (British, crisp)", 24),
        Triple("fable", "Fable (British, warm)", 25),
        Triple("android", "Phone's built-in voice", -1),
    )
    const val PREF_VOICE = "voice"
    const val PREF_RATE = "voice_rate"

    fun choice(ctx: Context) = Prefs.getString(ctx, PREF_VOICE, "george")
    fun speakerId(ctx: Context) = VOICES.firstOrNull { it.first == choice(ctx) }?.third ?: 26

    private fun dir(ctx: Context) = File(ctx.filesDir, "voice/kokoro-v1_0")
    fun ready(ctx: Context) = File(dir(ctx), ".complete").exists()

    /** Download progress 0..1, or -1 when not downloading. */
    @Volatile var progress = -1f; private set
    @Volatile var status = ""; private set
    @Volatile private var downloading = false

    /** Fetch the voice if it isn't on the phone yet. Automatic downloads wait for Wi-Fi. */
    fun ensure(ctx: Context, anyNetwork: Boolean) {
        val app = ctx.applicationContext
        if (ready(app) || downloading || choice(app) == "android") return
        if (!anyNetwork && !onWifi(app)) { status = "Waiting for Wi-Fi to download Jarvis's voice (130 MB)."; return }
        downloading = true
        thread(name = "jarvis-voice-download") {
            try { download(app); status = "Jarvis's voice is installed and works offline." }
            catch (e: Exception) {
                Log.w("Jarvis", "voice download failed", e)
                status = "Voice download failed (${e.message?.take(80)}). It will try again later."
            } finally { downloading = false; progress = -1f }
        }
    }

    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun download(ctx: Context) {
        status = "Downloading Jarvis's voice..."
        progress = 0f
        val tmp = File(ctx.filesDir, "voice/tmp").also { it.deleteRecursively(); it.mkdirs() }
        val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        http.newCall(Request.Builder().url(URL).build()).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
            val body = r.body ?: throw RuntimeException("empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: 132_353_410L
            var read = 0L
            val counting = object : FilterInputStream(body.byteStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) { read += it; progress = (read.toFloat() / total).coerceIn(0f, 1f) } }
            }
            TarArchiveInputStream(BZip2CompressorInputStream(counting.buffered(1 shl 16))).use { tar ->
                while (true) {
                    val e = tar.nextEntry ?: break
                    val name = e.name.removePrefix("./").removePrefix(TOP)
                    if (e.isDirectory || KEEP.none { name == it || (it.endsWith("/") && name.startsWith(it)) }) continue
                    val out = File(tmp, name)
                    if (!out.canonicalPath.startsWith(tmp.canonicalPath)) continue
                    out.parentFile?.mkdirs()
                    out.outputStream().use { tar.copyTo(it) }
                }
            }
        }
        if (!File(tmp, "model.int8.onnx").exists() || !File(tmp, "voices.bin").exists()) throw RuntimeException("voice files missing")
        val target = dir(ctx)
        target.deleteRecursively()
        target.parentFile?.mkdirs()
        if (!tmp.renameTo(target)) throw RuntimeException("couldn't save the voice")
        File(target, ".complete").writeText("ok")
    }

    // ---- Speaking

    private var engine: OfflineTts? = null
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "jarvis-voice") }
    private val generation = AtomicInteger(0)

    @Synchronized private fun engine(ctx: Context): OfflineTts {
        engine?.let { return it }
        val d = dir(ctx).absolutePath
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$d/model.int8.onnx", voices = "$d/voices.bin", tokens = "$d/tokens.txt",
                    dataDir = "$d/espeak-ng-data", lexicon = "$d/lexicon-gb-en.txt", lang = "en-gb-x-rp",
                ),
                numThreads = 4, debug = false, provider = "cpu",
            ),
            maxNumSentences = 1,
        )
        return OfflineTts(null, cfg).also { engine = it }
    }

    /** Load the voice ahead of time so the first reply isn't delayed. */
    fun warmUp(ctx: Context) {
        if (!ready(ctx) || choice(ctx) == "android") return
        val app = ctx.applicationContext
        worker.execute { try { engine(app) } catch (e: Throwable) { Log.w("Jarvis", "voice load failed", e) } }
    }

    /** Stop whatever is being said now, or only [id] (from [speak]) if it's still the one speaking. */
    fun stop(id: Int? = null) { if (id == null || generation.get() == id) generation.incrementAndGet() }

    /**
     * Speak [text]. Sentences are generated one by one and played as soon as each is ready.
     * [onDone] runs on a background thread when finished (true) or if the voice failed (false, so the caller
     * can fall back). It does not run when the speech was cut off by [stop] or a newer [speak].
     */
    fun speak(ctx: Context, text: String, onDone: (ok: Boolean) -> Unit): Int {
        val app = ctx.applicationContext
        val my = generation.incrementAndGet()
        val sid = speakerId(app)
        val speed = Prefs.getFloat(app, PREF_RATE, 1.0f)
        worker.execute {
            val tts = try { engine(app) } catch (e: Throwable) {
                Log.w("Jarvis", "voice load failed", e); status = "Jarvis's voice failed to load: ${e.message?.take(80)}"
                if (generation.get() == my) onDone(false)
                return@execute
            }
            val queue = LinkedBlockingQueue<FloatArray>()
            val end = FloatArray(0)
            val player = thread(name = "jarvis-voice-play") { play(queue, end, tts.sampleRate(), my) }
            try {
                tts.generateWithCallback(text, sid, speed) { chunk ->
                    if (generation.get() != my) 0 else { queue.put(chunk.copyOf()); 1 }
                }
            } catch (e: Throwable) {
                Log.w("Jarvis", "voice failed", e)
            }
            queue.put(end)
            player.join()
            if (generation.get() == my) onDone(true)
        }
        return my
    }

    private fun play(queue: LinkedBlockingQueue<FloatArray>, end: FloatArray, rate: Int, my: Int) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), rate / 5 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            track.play()
            Status.wordAt = SystemClock.elapsedRealtime()
            Status.wordsSupported = true
            val block = rate / 50 // 20 ms
            var prev = 0f
            var lastPulse = 0L
            var written = 0L
            while (true) {
                val chunk = queue.take()
                if (chunk === end || generation.get() != my) break
                var i = 0
                while (i < chunk.size && generation.get() == my) {
                    val n = minOf(block, chunk.size - i)
                    // A rise in loudness is (roughly) a new word: pulse the talking animation.
                    var sum = 0f
                    for (k in i until i + n) sum += chunk[k] * chunk[k]
                    val rms = sqrt(sum / n)
                    val now = SystemClock.elapsedRealtime()
                    if (rms > 0.04f && prev < 0.025f && now - lastPulse > 140) { Status.wordAt = now; lastPulse = now }
                    prev = rms
                    track.write(chunk, i, n, AudioTrack.WRITE_BLOCKING)
                    i += n; written += n
                }
            }
            if (generation.get() == my) {
                // Let the last bit of audio play out before saying we're done.
                val deadline = SystemClock.elapsedRealtime() + 1500
                while (track.playbackHeadPosition < written && SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
            }
        } catch (e: Exception) {
            Log.w("Jarvis", "voice playback", e)
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}
