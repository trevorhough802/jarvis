package app.jarvis.assistant.bench

import app.jarvis.assistant.brain.Parsers
import app.jarvis.assistant.brain.SkillRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Scores how well Jarvis understands commands, and how fast, using bench/commands.tsv.
 * Mirrors Brain.handle's routing: clean the text, match a skill (else the AI), then run the skill's parser.
 * Writes build/bench/commands.json for .github/workflows/benchmark.yml to compare against main.
 * It never fails on a low score (the workflow compares scores); it only fails if the corpus can't be read.
 */
class CommandBenchmark {
    private data class Case(val heard: String, val skill: String, val check: String?)

    private fun root(): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "bench/commands.tsv").exists() }

    @Test fun benchmark() {
        val root = root()
        assertTrue("skills file failed to load", SkillRegistry.apply(File(root, "remote/jarvis.json").readText()))
        val cases = File(root, "bench/commands.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { val p = it.split('\t'); Case(p[0], p[1], p.getOrNull(2)?.ifBlank { null }) }
        assertTrue("no benchmark cases", cases.isNotEmpty())

        var routeOk = 0; var valueTotal = 0; var valueOk = 0
        val misses = mutableListOf<String>()
        for (c in cases) {
            val (skill, value) = understand(c.heard, c.check)
            if (skill == c.skill) routeOk++ else misses += "route  \"${c.heard}\": wanted ${c.skill}, got $skill"
            if (c.check != null) {
                valueTotal++
                val want = c.check.substringAfter('=')
                if (value == want) valueOk++ else misses += "value  \"${c.heard}\": wanted ${c.check}, got ${c.check.substringBefore('=')}=$value"
            }
        }

        // Speed: average time to understand one command, after warm-up.
        repeat(200) { for (c in cases) understand(c.heard, c.check) }
        val rounds = 2000
        val start = System.nanoTime()
        repeat(rounds) { for (c in cases) understand(c.heard, c.check) }
        val microsPerCommand = (System.nanoTime() - start) / 1000.0 / (rounds * cases.size)

        val routeAcc = 100.0 * routeOk / cases.size
        val valueAcc = if (valueTotal == 0) 100.0 else 100.0 * valueOk / valueTotal
        val out = File(root, "app/build/bench").apply { mkdirs() }
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        File(out, "commands.json").writeText(
            """{"cases":${cases.size},"routing_accuracy":${"%.2f".format(routeAcc)},""" +
                """"value_accuracy":${"%.2f".format(valueAcc)},"micros_per_command":${"%.2f".format(microsPerCommand)},""" +
                """"misses":[${misses.joinToString(",") { "\"" + esc(it) + "\"" }}]}"""
        )
        println("Command benchmark: routing ${"%.1f".format(routeAcc)}%, values ${"%.1f".format(valueAcc)}%, " +
            "${"%.1f".format(microsPerCommand)} µs/command over ${cases.size} cases")
        misses.forEach { println("  miss: $it") }
    }

    /** Returns (skill id, parsed value for the check's kind). "none" = only the wake word; "ai" = no skill matched. */
    private fun understand(heard: String, check: String?): Pair<String, String?> {
        val text = Parsers.clean(heard)
        val skill = if (text.isEmpty()) "none" else SkillRegistry.match(text)?.id ?: "ai"
        val value = when (check?.substringBefore('=')) {
            "clean" -> text
            "timer" -> Parsers.timerSeconds(text)?.toString()
            "alarm" -> Parsers.alarmTime(text)?.let { (h, m) -> "$h:${m.toString().padStart(2, '0')}" }
            "app" -> Parsers.appName(text)?.lowercase()
            "percent" -> Parsers.percent(text)?.toString()
            else -> null
        }
        return skill to value
    }
}
