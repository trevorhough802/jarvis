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

    private val units = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val teens = listOf("ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val spokenNumber = Regex(
        "\\b(?:(${tens.joinToString("|")})(?:[- ](${units.joinToString("|")}))?|(${teens.joinToString("|")})|(${units.joinToString("|")}))\\b"
    )

    /**
     * Spoken numbers to digits, so the parsers read them like typed ones:
     * "twenty five minutes" -> "25 minutes", "seven thirty" -> "7 30", "seven oh five" -> "7 05".
     * Leaves "a" and "an" alone ("an hour and a half" still works).
     */
    fun digits(text: String): String {
        val t = spokenNumber.replace(text.lowercase()) { m ->
            val (ten, unit, teen, single) = m.destructured
            when {
                ten.isNotEmpty() -> ((tens.indexOf(ten) + 2) * 10 + (units.indexOf(unit) + 1)).toString()
                teen.isNotEmpty() -> (teens.indexOf(teen) + 10).toString()
                else -> (units.indexOf(single) + 1).toString()
            }
        }
        return t.replace(Regex("\\b(\\d{1,2}) (?:oh|o) (\\d)\\b"), "$1 0$2")
    }

    private const val COUNT = "\\d+(?:\\.\\d+)?|forty five|an|a|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|sixty|ninety"
    private val durationRe = Regex("\\b($COUNT)(\\s+and\\s+a\\s+half)?\\s*(hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b(\\s+and\\s+a\\s+half\\b)?")

    /**
     * "set a timer for 1 hour 10 minutes" -> 4200 seconds. "half an hour" -> 1800.
     * Halves: "two and a half minutes" -> 150, "a minute and a half" -> 90, "1.5 hours" -> 5400.
     */
    fun timerSeconds(text: String): Int? {
        val t = digits(text)
        if (Regex("half an? hour").containsMatchIn(t)) return 1800
        if (Regex("quarter of an? hour").containsMatchIn(t)) return 900
        var total = 0.0
        for (m in durationRe.findAll(t)) {
            val c = m.groupValues[1]
            val n = (c.toDoubleOrNull() ?: num(c)?.toDouble() ?: continue) +
                if (m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()) 0.5 else 0.0
            val unit = m.groupValues[3]
            total += n * when {
                unit.startsWith("h") -> 3600
                unit.startsWith("m") -> 60
                else -> 1
            }
        }
        val seconds = Math.round(total).toInt()
        return if (seconds > 0) seconds else null
    }

    /** "alarm for 7:30 pm" -> (19, 30). "6 in the morning" -> (6, 0). Returns null if no time found. */
    fun alarmTime(text: String): Pair<Int, Int>? {
        val t = relativeTime(digits(text).replace(".", ""))
        if (!t.any { it.isDigit() }) {
            if (Regex("\\bnoon\\b").containsMatchIn(t)) return 12 to 0
            if (Regex("\\bmidnight\\b").containsMatchIn(t)) return 0 to 0
        }
        val re = Regex("\\b(\\d{1,2})(?::(\\d{2})|\\s(\\d{2})\\b)?\\s*(am|pm|a m|p m)?")
        val m = re.find(timePart(t)) ?: re.find(t) ?: return null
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

    private val pastRe = Regex("\\b(?:a )?(half|quarter|\\d{1,2})(?: minutes?)? (?:past|after) (\\d{1,2})\\b(?!:)")
    private val toRe = Regex("\\b(?:a )?(quarter|\\d{1,2})(?: minutes?)? (to|till|til|before|of) (\\d{1,2})\\b(?!:)")

    /**
     * Clock phrases people say out loud, rewritten as "H:MM" so the alarm parser reads them:
     * "half past 6" -> "6:30", "quarter to 7" -> "6:45", "10 after 5" -> "5:10", "20 to 8" -> "7:40".
     * Minutes must be 1..30 (with "to") or 1..59 (with "past") and the hour 1..12, so "2 pills at 9" is left alone. "of" only counts in "quarter of 7".
     */
    fun relativeTime(text: String): String {
        fun minutes(w: String) = when (w) { "half" -> 30; "quarter" -> 15; else -> w.toInt() }
        var t = pastRe.replace(text) { m ->
            val min = minutes(m.groupValues[1]); val h = m.groupValues[2].toInt()
            if (min in 1..59 && h in 1..12) "$h:${min.toString().padStart(2, '0')}" else m.value
        }
        t = toRe.replace(t) { m ->
            val min = minutes(m.groupValues[1]); val h = m.groupValues[3].toInt()
            val of = m.groupValues[2] == "of" && m.groupValues[1] != "quarter" // "2 of 3" is not a time
            if (!of && min in 1..30 && h in 1..12) "${if (h == 1) 12 else h - 1}:${(60 - min).toString().padStart(2, '0')}" else m.value
        }
        return t
    }

    /** The words after the last " for " or " at ": "remind me to take 2 pills at 9 pm" -> "9 pm". */
    private fun timePart(t: String): String {
        val cut = listOf(" for ", " at ").map { t.lastIndexOf(it) to it.length }.maxByOrNull { it.first } ?: return t
        return if (cut.first < 0) t else t.substring(cut.first + cut.second)
    }

    /** Words that follow "open"/"launch"/"start": "open spotify please" -> "spotify" */
    fun appName(text: String): String? {
        val m = Regex("^(?:(?:can|could|would|will)\\s+you\\s+|please\\s+)*(?:open|launch|start|run|bring up|pull up)\\s+(?:the\\s+|my\\s+)?(.+?)(?:\\s+app)?(?:\\s+please)?$", RegexOption.IGNORE_CASE)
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

    private val politeStart = Regex(
        "^(?:(?:can|could|will|would) you(?! rather\\b)|please|go ahead and|i need you to|i want you to)[,]?\\s+",
        RegexOption.IGNORE_CASE,
    )
    private val politeEnd = Regex("[,]?\\s+(?:please|for me|right now|now|thanks|thank you)$", RegexOption.IGNORE_CASE)

    /**
     * The command without polite wrapping, so skills that expect a bare command still match:
     * "can you hang up please" -> "hang up", "could you call mom for me" -> "call mom".
     * Used only for picking a skill; the AI still hears exactly what was said.
     */
    fun unwrap(text: String): String {
        var t = text.trim()
        repeat(3) {
            val next = t.replace(politeStart, "").replace(politeEnd, "").trim()
            if (next.isEmpty() || next == t) return t
            t = next
        }
        return t
    }

    /**
     * The part of a command a skill acts on. Skill patterns mark it with a named group "q":
     * "(?<q>.+) on youtube" turns "play lofi beats on youtube" into "lofi beats".
     * Falls back to the whole command when the pattern has no "q" group.
     */
    fun query(pattern: Regex, text: String): String {
        val m = pattern.toPattern().matcher(text)
        if (!m.find()) return text
        val q = runCatching { m.group("q") }.getOrNull()?.trim()?.trim(',', '.', '?', '!')?.trim()
        return if (q.isNullOrEmpty()) text else q
    }

    /** Coin flips, dice and random numbers: "roll two dice", "pick a number between 1 and 50". */
    fun random(text: String, rng: kotlin.random.Random = kotlin.random.Random): String {
        val t = text.lowercase()
        if (Regex("\\b(coin|heads|tails)\\b").containsMatchIn(t)) {
            return if (rng.nextBoolean()) "Heads." else "Tails."
        }
        val range = Regex("(?:between|from)\\s+(-?\\d+)\\s+(?:and|to)\\s+(-?\\d+)").find(t)
        if (range != null) {
            val a = range.groupValues[1].toInt(); val b = range.groupValues[2].toInt()
            return "${rng.nextInt(minOf(a, b), maxOf(a, b) + 1)}."
        }
        val sided = Regex("\\bd(\\d{1,3})\\b|(\\d{1,3})[- ]sided").find(t)
        val sides = sided?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull() }?.takeIf { it >= 2 } ?: 6
        if (Regex("\\b(dice|die|roll)\\b").containsMatchIn(t) || sided != null) {
            val countWord = Regex("\\b(\\d|one|two|three|four|five|six)\\s+(?:dice|die|d\\d)").find(t)?.groupValues?.get(1)
            val count = (countWord?.let { num(it) } ?: 1).coerceIn(1, 6)
            val rolls = List(count) { rng.nextInt(1, sides + 1) }
            return if (count == 1) "You rolled a ${rolls[0]}."
            else "You rolled ${rolls.joinToString(", ")}, for a total of ${rolls.sum()}."
        }
        return "${rng.nextInt(1, 101)}."
    }

    private val yes = Regex("^(yes|yeah|yep|yup|sure|ok|okay|do it|go ahead|send it|send|call|call them|confirm|affirmative|please do|correct|that's right|right)( please)?( sir)?$", RegexOption.IGNORE_CASE)
    private val no = Regex("^(no|nope|nah|don't|do not|cancel|stop|never ?mind|wait|hold on|negative)\\b.*", RegexOption.IGNORE_CASE)

    /** A spoken yes to "Shall I call?" / "Send it?". */
    fun isYes(text: String) = yes.matches(text.trim().trimEnd('.', '!'))
    fun isNo(text: String) = no.matches(text.trim())

    /** "5551234567" -> "5 5 5, 1 2 3, 4 5 6 7" so the voice reads digits, not a huge number. */
    fun spokenNumber(number: String): String {
        val d = number.filter { it.isDigit() }
        if (d.length != 10) return d.toCharArray().joinToString(" ")
        return listOf(d.substring(0, 3), d.substring(3, 6), d.substring(6)).joinToString(", ") { it.toCharArray().joinToString(" ") }
    }

    private val keyWords = mapOf(
        "zero" to "0", "oh" to "0", "one" to "1", "two" to "2", "to" to "2", "too" to "2", "three" to "3", "four" to "4",
        "for" to "4", "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
        "star" to "*", "asterisk" to "*", "pound" to "#", "hash" to "#", "hashtag" to "#", "number sign" to "#",
    )

    /** "press one for english" -> "1"; "1 2 3 pound" -> "123#". Only the keys part, stops at "for <word>". */
    fun keypadKeys(text: String): String {
        val t = text.lowercase().replace("number sign", "pound").replace(Regex("\\bfor (english|spanish|billing|support|.*)$"), "")
        val out = StringBuilder()
        for (w in t.split(Regex("[\\s,]+"))) {
            when {
                w.isEmpty() -> {}
                w.all { it.isDigit() || it == '*' || it == '#' } -> out.append(w)
                keyWords.containsKey(w) -> out.append(keyWords[w])
            }
        }
        return out.toString()
    }
}
