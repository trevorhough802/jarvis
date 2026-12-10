package app.jarvis.assistant.brain

/** Pure text helpers for understanding commands. No Android code here, so they are unit-tested. */
object Parsers {
    private val greetings = Regex("^(hey|hi|yo|sup|ok|okay|hello|so|um|uh|and)[,!. ]+", RegexOption.IGNORE_CASE)
    private val wake = Regex("^jarvis[,!. ]*", RegexOption.IGNORE_CASE)

    /** "Hey Jarvis, what time is it?" -> "what time is it" */
    fun clean(text: String): String {
        var t = text.trim()
        repeat(3) {
            t = t.replace(greetings, "").replace(wake, "").trim()
        }
        t = t.replace(Regex("[,.]?\\s*jarvis[?!.]*$", RegexOption.IGNORE_CASE), "")
        return t.trim().trimEnd('?', '.', '!').trim()
    }

    private val numberWords = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty five" to 45, "sixty" to 60,
        "ninety" to 90,
    )

    private fun num(s: String): Int? = s.toIntOrNull() ?: numberWords[s.lowercase()]

    /** "set a timer for 1 hour 10 minutes" -> 4200 seconds. "half an hour" -> 1800. */
    fun timerSeconds(text: String): Int? {
        val t = text.lowercase()
        if (Regex("half an? hour").containsMatchIn(t)) return 1800
        if (Regex("quarter of an? hour").containsMatchIn(t)) return 900
        var total = 0
        var found = false
        val re = Regex("(\\d+|forty five|an|a|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|sixty|ninety)\\s*(hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b")
        for (m in re.findAll(t)) {
            val n = num(m.groupValues[1]) ?: continue
            val unit = m.groupValues[2]
            total += when {
                unit.startsWith("h") -> n * 3600
                unit.startsWith("m") -> n * 60
                else -> n
            }
            found = true
        }
        return if (found && total > 0) total else null
    }

    /** "alarm for 7:30 pm" -> (19, 30). "6 in the morning" -> (6, 0). Returns null if no time found. */
    fun alarmTime(text: String): Pair<Int, Int>? {
        val t = text.lowercase().replace(".", "")
        val m = Regex("\\b(\\d{1,2})(?::(\\d{2})|\\s(\\d{2})\\b)?\\s*(am|pm|a m|p m)?").find(t.substringAfter(" for ", t)) ?: return null
        var h = m.groupValues[1].toInt()
        val min = (m.groupValues[2].ifEmpty { m.groupValues[3] }).ifEmpty { "0" }.toInt()
        val ampm = m.groupValues[4].replace(" ", "")
        val pm = ampm == "pm" || (ampm.isEmpty() && Regex("evening|tonight|afternoon|at night").containsMatchIn(t))
        val am = ampm == "am" || Regex("morning").containsMatchIn(t)
        if (pm && h < 12) h += 12
        if (am && h == 12) h = 0
        if (h > 23 || min > 59) return null
        return h to min
    }

    /** Words that follow "open"/"launch"/"start": "open spotify please" -> "spotify" */
    fun appName(text: String): String? {
        val m = Regex("^(?:please\\s+)?(?:open|launch|start|run|bring up)\\s+(?:the\\s+|my\\s+)?(.+?)(?:\\s+app)?(?:\\s+please)?$", RegexOption.IGNORE_CASE)
            .find(text.trim()) ?: return null
        return m.groupValues[1].trim().ifEmpty { null }
    }

    /** Similarity 0..1 between an app label and what was said. */
    fun similarity(a: String, b: String): Double {
        val x = a.lowercase().filter { it.isLetterOrDigit() }
        val y = b.lowercase().filter { it.isLetterOrDigit() }
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        if (x.startsWith(y) || y.startsWith(x)) return 0.9
        if (x.contains(y) || y.contains(x)) return 0.8
        val d = levenshtein(x, y)
        return 1.0 - d.toDouble() / maxOf(x.length, y.length)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** "set volume to 40 percent" -> 40 */
    fun percent(text: String): Int? =
        Regex("(\\d{1,3})\\s*(%|percent)").find(text.lowercase())?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)

    fun spokenDuration(seconds: Int): String {
        val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts += "$h hour${if (h > 1) "s" else ""}"
        if (m > 0) parts += "$m minute${if (m > 1) "s" else ""}"
        if (s > 0) parts += "$s second${if (s > 1) "s" else ""}"
        return parts.joinToString(" and ")
    }
}
