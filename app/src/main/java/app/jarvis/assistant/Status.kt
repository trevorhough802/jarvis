package app.jarvis.assistant

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * What Jarvis is doing right now, shown live on the main screen so it's obvious whether the
 * microphone works, how close each wake word detector came, and why nothing happened.
 */
object Status {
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
