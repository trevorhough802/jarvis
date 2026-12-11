package app.jarvis.assistant

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * What Jarvis is doing right now, shown live on the main screen so it's obvious whether the
 * microphone works, how close each wake word detector came, and why nothing happened.
 */
object Status {
    /** Which animation the main screen shows. */
    enum class Phase { OFF, IDLE, LISTENING, THINKING, SPEAKING, ERROR }

    @Volatile var phase = Phase.OFF
    /** Loudness of your voice while Jarvis hears a command (0..1). */
    @Volatile var voiceLevel = 0f
    /** Words recognized so far while you're still talking. */
    @Volatile var partial = ""
    /** When the voice last started a word (elapsedRealtime), to pulse the talking animation. */
    @Volatile var wordAt = 0L
    @Volatile var wordsSupported = false
    @Volatile var state = "Off"
    @Volatile var problem = ""
    @Volatile var micLevel = 0f
    @Volatile var detectors: List<String> = emptyList()
    @Volatile var lastWakeAt = 0L
    @Volatile var lastWakeBy = ""
    val engineErrors = ConcurrentHashMap<String, String>()

    /** Best score per detector over the last 3 seconds (0..1), so a spoken "Jarvis" stays visible. */
    @Volatile var recentBest: FloatArray = FloatArray(0)
    private var window = ArrayDeque<Pair<Long, FloatArray>>()

    @Synchronized
    fun report(scores: FloatArray, keywordHit: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val row = scores.copyOf(scores.size + 1).also { it[scores.size] = if (keywordHit) 1f else 0f }
        window.addLast(now to row)
        while (window.isNotEmpty() && now - window.first().first > 3000) window.removeFirst()
        val best = FloatArray(row.size)
        for ((_, r) in window) for (i in r.indices) if (i < best.size && r[i] > best[i]) best[i] = r[i]
        recentBest = best
    }
}
