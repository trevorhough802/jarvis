package app.jarvis.assistant.ai

import android.content.Context
import android.util.Log
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.brain.SkillRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Jarvis's brain. Talks to whichever AI model is selected, and falls back automatically to the next
 * model that has a key when one fails or runs out of free quota.
 */
class AiClient(private val context: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()
    private var cachedModels: JSONArray? = null
    private var cachedAt = 0L
    private val history = ArrayDeque<Pair<String, String>>() // (user, assistant) recent turns

    data class Answer(val text: String, val provider: String)

    suspend fun ask(question: String): Answer = withContext(Dispatchers.IO) {
        val cfg = SkillRegistry.config
        val order = buildList {
            add(Prefs.selectedProvider(context))
            val fb = cfg.optJSONArray("fallback_order") ?: JSONArray(Prefs.PROVIDERS)
            for (i in 0 until fb.length()) add(fb.getString(i))
        }.distinct().filter { Prefs.apiKey(context, it).isNotBlank() }

        if (order.isEmpty()) {
            lastProblem = "No AI key saved yet."
            return@withContext Answer("I need an AI key before I can answer that, sir. Open the Jarvis app and add a free Gemini key.", "none")
        }
        val system = cfg.optString("system_prompt", "You are Jarvis, a concise voice assistant. Reply in 1-3 short spoken sentences.") +
            " Current local time: " + java.text.SimpleDateFormat("EEEE, MMMM d yyyy, h:mm a", java.util.Locale.US).format(java.util.Date()) + "."
        var lastError = ""
        for (p in order) {
            try {
                val text = when (p) {
                    "gemini" -> gemini(system, question)
                    "groq" -> openAiCompatible("https://api.groq.com/openai/v1/chat/completions", p, system, question)
                    "openrouter" -> openAiCompatible("https://openrouter.ai/api/v1/chat/completions", p, system, question)
                    "openai" -> openAiCompatible("https://api.openai.com/v1/chat/completions", p, system, question)
                    "anthropic" -> anthropic(system, question)
                    else -> continue
                }.trim()
                if (text.isNotEmpty()) {
                    lastError = ""; lastProblem = ""; lastProvider = p
                    history.addLast(question to text)
                    while (history.size > 6) history.removeFirst()
                    return@withContext Answer(clean(text), p)
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.toString()
                lastProblem = "${Prefs.PROVIDER_LABELS[p] ?: p}: " + explain(lastError)
                Log.w("Jarvis", "AI provider $p failed: $lastError")
            }
        }
        Answer("Sorry sir, I couldn't reach any of my AI models just now.", "none")
    }

    /** Turn an HTTP error into something a person can act on. */
    private fun explain(err: String): String = when {
        err.contains("HTTP 401") || err.contains("HTTP 403") -> "the key was rejected. Check it was copied fully."
        err.contains("HTTP 400") && err.contains("credit", ignoreCase = true) -> "the account has no credit left."
        err.contains("HTTP 402") -> "the account has no credit left."
        err.contains("HTTP 404") -> "the model name wasn't found."
        err.contains("HTTP 429") -> "too many requests or out of free quota. Try again in a minute."
        err.contains("HTTP 5") -> "the service is having problems right now."
        err.contains("Unable to resolve host") || err.contains("timeout", true) -> "no internet connection."
        else -> err.take(160)
    }

    companion object {
        /** Last AI failure in plain words (blank after a success), shown in the app. */
        @Volatile var lastProblem = ""
        @Volatile var lastProvider = ""
    }

    private fun model(p: String, def: String) =
        SkillRegistry.config.optJSONObject("models")?.optString(p)?.ifBlank { null } ?: def

    private fun post(req: Request): JSONObject {
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}: ${body.take(200)}")
            return JSONObject(body)
        }
    }

    private fun gemini(system: String, q: String): String {
        val key = Prefs.apiKey(context, "gemini")
        val contents = JSONArray()
        for ((u, a) in history) {
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", u))))
            contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", q))))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val m = model("gemini", "gemini-flash-latest")
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(json))
            .build()
        val res = post(req)
        val parts = res.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
    }

    private fun messages(system: String?, q: String): JSONArray {
        val arr = JSONArray()
        if (system != null) arr.put(JSONObject().put("role", "system").put("content", system))
        for ((u, a) in history) {
            arr.put(JSONObject().put("role", "user").put("content", u))
            arr.put(JSONObject().put("role", "assistant").put("content", a))
        }
        arr.put(JSONObject().put("role", "user").put("content", q))
        return arr
    }

    private fun openAiCompatible(url: String, p: String, system: String, q: String): String {
        val defaults = mapOf("groq" to "llama-3.3-70b-versatile", "openrouter" to "meta-llama/llama-3.3-70b-instruct:free", "openai" to "gpt-5-mini")
        val m = if (p == "openrouter") openRouterModel() ?: model(p, defaults[p]!!) else model(p, defaults[p]!!)
        val body = JSONObject().put("model", m).put("messages", messages(system, q))
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer " + Prefs.apiKey(context, p))
            .post(body.toString().toRequestBody(json)).build()
        return post(req).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    private fun anthropic(system: String, q: String): String {
        val body = JSONObject()
            .put("model", model("anthropic", "claude-sonnet-5-5"))
            .put("max_tokens", 400)
            .put("system", system)
            .put("messages", messages(null, q))
        val req = Request.Builder().url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", Prefs.apiKey(context, "anthropic"))
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody(json)).build()
        val content = post(req).getJSONArray("content")
        return (0 until content.length()).map { content.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
    }

    /**
     * The OpenRouter model picked in settings. Choices come from the skills file as patterns
     * (e.g. "^anthropic/claude-sonnet"), resolved to the newest matching model OpenRouter offers.
     */
    private fun openRouterModel(): String? {
        val choices = SkillRegistry.config.optJSONArray("openrouter_choices") ?: return null
        val idx = Prefs.getString(context, "openrouter_choice", "0").toIntOrNull() ?: 0
        val choice = choices.optJSONObject(idx) ?: return null
        choice.optString("id").ifBlank { null }?.let { return it }
        val pattern = Regex(choice.optString("match").ifBlank { return null })
        val now = System.currentTimeMillis()
        if (cachedModels == null || now - cachedAt > 6 * 3600_000L) {
            http.newCall(Request.Builder().url("https://openrouter.ai/api/v1/models").build()).execute().use { r ->
                if (r.isSuccessful) { cachedModels = JSONObject(r.body?.string().orEmpty()).getJSONArray("data"); cachedAt = now }
            }
        }
        val data = cachedModels ?: return null
        return (0 until data.length()).map { data.getJSONObject(it) }
            .filter { pattern.containsMatchIn(it.optString("id")) }
            .maxByOrNull { it.optLong("created") }?.optString("id")
    }

    /** Strip markdown so it reads well aloud. */
    private fun clean(t: String) = t.replace(Regex("[*_#`]"), "").replace(Regex("\\[(.*?)\\]\\(.*?\\)"), "$1").trim()
}
