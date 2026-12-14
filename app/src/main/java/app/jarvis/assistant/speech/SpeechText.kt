package app.jarvis.assistant.speech

/**
 * Turns a written reply into words that sound right out loud. The chat keeps the original text;
 * only the voice gets this version. Without it, phone voices read emoji names ("grinning face"),
 * spell out web links letter by letter, say "asterisk", and run list items together.
 */
object SpeechText {
    private val url = Regex("""\b(?:https?://|www\.)[^\s)>\]]*[^\s)>\].,!?;:'"]""", RegexOption.IGNORE_CASE)
    private val mdLink = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val bullet = Regex("""^\s*(?:[-*•·]|\d{1,2}[.)])\s+""")
    private val heading = Regex("""^\s*#{1,6}\s*""")
    private val emphasis = Regex("""[*_`~]+""")
    private val degrees = Regex("""(\d)\s*°\s*([FC])\b""")
    private val bareDegree = Regex("""(\d)\s*°""")
    private val spaces = Regex("""[ \t]+""")
    private val endPunct = Regex("""[.!?:;,]$""")

    fun forSpeech(text: String): String {
        val lines = text.replace("\r", "").lines().map { line ->
            var l = mdLink.replace(line) { it.groupValues[1] }
            l = url.replace(l) { m -> site(m.value)?.let { "the $it link" } ?: "the link" }
            l = heading.replace(l, "")
            l = bullet.replace(l, "")
            l = emphasis.replace(l, "")
            l = degrees.replace(l) { m -> "${m.groupValues[1]} degrees " + if (m.groupValues[2] == "F") "Fahrenheit" else "Celsius" }
            l = bareDegree.replace(l, "$1 degrees")
            l = l.replace(" & ", " and ")
            l = stripEmoji(l)
            spaces.replace(l, " ").trim()
        }.filter { it.isNotEmpty() }
        // Join lines into sentences so the voice pauses between list items instead of running them together.
        if (lines.size == 1) return lines[0]
        return lines.joinToString(" ") { if (endPunct.containsMatchIn(it)) it else "$it." }
    }

    /** "https://www.nytimes.com/2026/..." -> "nytimes". Null when there's nothing sayable. */
    private fun site(link: String): String? {
        val host = link.substringAfter("://").removePrefix("www.").removePrefix("WWW.").substringBefore('/').substringBefore('?')
        val name = host.split('.').let { if (it.size >= 2) it[it.size - 2] else it.firstOrNull() }
        return name?.takeIf { it.length in 2..20 && it.all { c -> c.isLetterOrDigit() || c == '-' } }
    }

    /** Removes emoji and pictographs (and the joiners/variation marks that glue them), keeps all normal text. */
    private fun stripEmoji(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!isEmoji(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun isEmoji(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF || // pictographs, emoticons, transport, flags, symbols
            cp in 0x2600..0x27BF || // misc symbols and dingbats (☀ ✅ ❤)
            cp in 0x2B00..0x2BFF || // arrows and stars (⭐)
            cp == 0x200D || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF || cp == 0x20E3
}
