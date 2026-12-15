package app.jarvis.assistant.brain

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Skill packs and remote settings. The source of truth is remote/jarvis.json in the GitHub repository.
 * A copy ships inside the app; newer copies are downloaded by the updater and take effect immediately.
 */
object SkillRegistry {
    data class Skill(
        val id: String,
        val name: String,
        val description: String,
        val patterns: List<Regex>,
        val action: String,
        val params: JSONObject,
        val followUp: Boolean,
        val category: String = "",
    )

    @Volatile var version = 0; private set
    @Volatile var skills: List<Skill> = emptyList(); private set
    @Volatile var config: JSONObject = JSONObject(); private set
    @Volatile var whatsNew: String = ""; private set

    private const val CACHE = "remote.json"

    fun load(context: Context) {
        val bundled = context.assets.open("jarvis.json").bufferedReader().use { it.readText() }
        val cached = File(context.filesDir, CACHE).takeIf { it.exists() }?.readText()
        val bundledVersion = JSONObject(bundled).optInt("version")
        val cachedVersion = cached?.let { runCatching { JSONObject(it).optInt("version") }.getOrNull() } ?: -1
        val ok = cached != null && cachedVersion >= bundledVersion && apply(cached)
        if (!ok) apply(bundled)
    }

    /** Install a newly downloaded skills file. Returns true if it was valid and newer. */
    fun install(context: Context, json: String): Boolean {
        val newVersion = runCatching { JSONObject(json).optInt("version") }.getOrNull() ?: return false
        if (newVersion <= version) return false
        val previous = File(context.filesDir, CACHE).takeIf { it.exists() }?.readText()
        if (!apply(json)) return false
        File(context.filesDir, CACHE).writeText(json)
        previous?.let { File(context.filesDir, "remote.previous.json").writeText(it) }
        return true
    }

    /** Safety net: go back to the previous skills file if the new one misbehaves. */
    fun rollback(context: Context) {
        val prev = File(context.filesDir, "remote.previous.json").takeIf { it.exists() }?.readText() ?: return
        if (apply(prev)) File(context.filesDir, CACHE).writeText(prev)
    }

    /** Parse and activate a skills file. Internal so the benchmark can load remote/jarvis.json on a plain JVM. */
    internal fun apply(json: String): Boolean = try {
        val root = JSONObject(json)
        val arr = root.getJSONArray("skills")
        val list = (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            val pats = s.getJSONArray("patterns")
            Skill(
                id = s.getString("id"),
                name = s.optString("name", s.getString("id")),
                description = s.optString("description"),
                patterns = (0 until pats.length()).map { Regex(pats.getString(it), RegexOption.IGNORE_CASE) },
                action = s.getString("action"),
                params = s.optJSONObject("params") ?: JSONObject(),
                followUp = s.optBoolean("follow_up", false),
                category = s.optString("category"),
            )
        }
        skills = list
        config = root.optJSONObject("config") ?: JSONObject()
        whatsNew = root.optString("whats_new")
        version = root.optInt("version")
        true
    } catch (e: Exception) {
        Log.e("Jarvis", "bad skills file", e); false
    }

    fun match(text: String): Skill? = route(text)?.first

    /**
     * The first skill whose pattern matches, plus the part of the command it acts on (see Parsers.query).
     * Polite wrapping is ignored first ("can you hang up please" -> "hang up"); if that finds nothing,
     * the command is tried exactly as said.
     */
    fun route(text: String): Pair<Skill, String>? {
        val bare = Parsers.unwrap(text)
        if (bare != text) firstMatch(bare)?.let { return it }
        return firstMatch(text)
    }

    private fun firstMatch(text: String): Pair<Skill, String>? {
        for (s in skills) {
            val p = s.patterns.firstOrNull { it.containsMatchIn(text) } ?: continue
            return s to Parsers.query(p, text)
        }
        return null
    }
}
