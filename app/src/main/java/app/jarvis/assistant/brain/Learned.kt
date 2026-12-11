package app.jarvis.assistant.brain

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Skills Jarvis taught himself. When the AI works out how to do something new, it saves the recipe
 * here: trigger patterns plus the tool call that did the job. Next time the same kind of command runs
 * instantly on the phone, with no AI call, so learned skills also work offline.
 */
data class LearnedSkill(
    val id: String,
    val name: String,
    val example: String,
    val patterns: List<Regex>,
    val tool: String,
    val args: JSONObject,
    val uses: Int = 0,
    val created: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("example", example)
        .put("patterns", JSONArray(patterns.map { it.pattern }))
        .put("tool", tool).put("args", args).put("uses", uses).put("created", created)

    /** The part of the command the skill acts on, from the (?<q>...) group, or the whole command. */
    fun matchInput(text: String): String? {
        val p = patterns.firstOrNull { it.containsMatchIn(text) } ?: return null
        return Parsers.query(p, text)
    }

    companion object {
        fun fromJson(o: JSONObject): LearnedSkill {
            val pats = o.getJSONArray("patterns")
            return LearnedSkill(
                id = o.getString("id"), name = o.optString("name"), example = o.optString("example"),
                patterns = (0 until pats.length()).map { Regex(pats.getString(it), RegexOption.IGNORE_CASE) },
                tool = o.getString("tool"), args = o.optJSONObject("args") ?: JSONObject(),
                uses = o.optInt("uses"), created = o.optLong("created"),
            )
        }
    }
}

/** Safety rules for self-taught skills. Pure logic (no Android), so it is unit-tested. */
object LearnRules {
    const val MAX_SKILLS = 300

    /** Tools a learned skill may use. Learning tools themselves are excluded so skills can't rewrite skills. */
    val LEARNABLE = setOf(
        "run_skill", "open_app", "show_map", "call", "hang_up", "answer_call", "send_text", "set_alarm",
        "set_timer", "open_url", "android_intent", "web_search", "ask_ai", "say", "press_keys", "phone_button", "tap",
    )

    /** Short replies that must never be captured by a learned skill. */
    private val PROTECTED = listOf("yes", "no", "stop", "cancel", "never mind", "ok", "thanks", "what time is it", "hello")

    /**
     * Checks a skill the AI wants to save. Returns null if it is fine, else the reason it was refused
     * (the reason goes back to the AI so it can fix the skill and try again).
     */
    fun problem(name: String, patterns: List<String>, tool: String, args: JSONObject, command: String): String? {
        if (name.isBlank() || name.length > 60) return "name must be 1-60 characters"
        if (patterns.isEmpty() || patterns.size > 6) return "give 1-6 patterns"
        if (tool !in LEARNABLE) return "tool $tool can't be used in a learned skill"
        val compiled = patterns.map { p ->
            if (p.isBlank() || p.length > 300) return "each pattern must be 1-300 characters"
            try { Regex(p, RegexOption.IGNORE_CASE) } catch (e: Exception) { return "pattern $p is not a valid regex" }
        }
        if (compiled.none { it.containsMatchIn(command) }) return "no pattern matches the command \"$command\""
        for (r in compiled) {
            if (r.containsMatchIn("")) return "pattern ${r.pattern} matches everything"
            PROTECTED.firstOrNull { r.containsMatchIn(it) }?.let { return "pattern ${r.pattern} would catch \"$it\"" }
        }
        if (args.toString().length > 2000) return "args too long"
        return null
    }

    /** "Call Mom on speaker!" -> "call-mom-on-speaker" */
    fun slug(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "skill" }

    /** True if running this skill needs the internet. */
    fun needsInternet(tool: String, args: JSONObject): Boolean = when (tool) {
        "web_search", "ask_ai" -> true
        "open_url" -> args.optString("url").startsWith("http")
        else -> false
    }
}

/** Stores learned skills in the app's private files. */
class LearnedStore(context: Context) {
    private val file = File(context.filesDir, "learned_skills.json")

    @Synchronized fun all(): List<LearnedSkill> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { runCatching { LearnedSkill.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        }
    } catch (e: Exception) {
        Log.e("Jarvis", "learned skills unreadable", e); emptyList()
    }

    @Synchronized private fun save(list: List<LearnedSkill>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JSONArray(list.map { it.toJson() }).toString())
        tmp.renameTo(file)
    }

    /** Most-used first, so the commands Trevor says most are found fastest. */
    fun match(text: String): Pair<LearnedSkill, String>? {
        for (s in all().sortedByDescending { it.uses }) {
            val input = s.matchInput(text) ?: continue
            return s to input
        }
        return null
    }

    @Synchronized fun add(skill: LearnedSkill): LearnedSkill {
        val list = all().filter { it.id != skill.id }.toMutableList()
        var id = skill.id
        var n = 2
        while (list.any { it.id == id }) id = skill.id + "-" + n++
        val s = skill.copy(id = id)
        list.add(0, s)
        // Over the limit: drop the least used, oldest skills.
        val kept = if (list.size > LearnRules.MAX_SKILLS) list.sortedWith(compareByDescending<LearnedSkill> { it.uses }.thenByDescending { it.created })
            .take(LearnRules.MAX_SKILLS) else list
        save(kept)
        return s
    }

    @Synchronized fun remove(id: String): Boolean {
        val list = all()
        val kept = list.filter { it.id != id && LearnRules.slug(it.name) != LearnRules.slug(id) }
        if (kept.size == list.size) return false
        save(kept); return true
    }

    @Synchronized fun used(id: String) {
        save(all().map { if (it.id == id) it.copy(uses = it.uses + 1) else it })
    }
}
