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

/** Runs one tool call (name, arguments) and returns a short result for the AI to read. */
typealias ToolRunner = suspend (String, JSONObject) -> String

/**
 * Jarvis's brain. Talks to whichever AI model is selected, and falls back automatically to the next
 * model that has a key when one fails or runs out of free quota.
 */
class AiClient(private val context: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()
    private val history = ArrayDeque<Pair<String, String>>() // (user, assistant) recent turns

    data class Answer(val text: String, val provider: String, val toolsRan: Int = 0)

    /** A phone action the AI may use, described with a JSON schema for its arguments. */
    class ToolSpec(val name: String, val description: String, val parameters: JSONObject)


    /** Thrown when a provider fails after tools already ran, so we don't repeat them with the next provider. */
    private class PartlyDone(val summary: String, cause: Exception) : RuntimeException(cause)

    /**
     * The main brain: the AI reads the command, uses phone tools as many times as it needs
     * (open Maps, place a call, learn a skill, search the web...), then gives the spoken reply.
     */
    /**
     * @param note per-command context (like the offline matcher's guess). It's added to this command only,
     * so the long instructions + tool list stay identical between commands and the AI service can reuse
     * its cached copy of them (faster first word, lower cost).
     */
    suspend fun agent(question: String, extraSystem: String, tools: List<ToolSpec>, note: String? = null, runner: ToolRunner): Answer =
        withContext(Dispatchers.IO) {
            val order = providerOrder()
            if (order.isEmpty()) {
                lastProblem = "No AI key saved yet."
                return@withContext Answer("", "none")
            }
            val system = systemPrompt() + "\n\n" + extraSystem
            val q = withContextNote(question, note)
            for (p in order) {
                val ran = intArrayOf(0)
                val counting: ToolRunner = { n, a -> ran[0]++; runner(n, a) }
                try {
                    val text = when (p) {
                        "gemini" -> geminiAgent(system, q, tools, counting)
                        "groq" -> openAiAgent("https://api.groq.com/openai/v1/chat/completions", p, system, q, tools, counting)
                        "openai" -> openAiAgent("https://api.openai.com/v1/chat/completions", p, system, q, tools, counting)
                        "anthropic" -> anthropicAgent(system, q, tools, counting)
                        else -> continue
                    }.trim()
                    lastProblem = ""; lastProvider = p
                    val spoken = clean(text)
                    remember(question, spoken.ifBlank { "(done)" })
                    return@withContext Answer(spoken, p, ran[0])
                } catch (e: PartlyDone) {
                    lastProblem = "${Prefs.PROVIDER_LABELS[p] ?: p}: " + explain(e.cause?.message ?: "")
                    return@withContext Answer(e.summary, p, ran[0])
                } catch (e: Exception) {
                    val err = e.message ?: e.toString()
                    lastProblem = "${Prefs.PROVIDER_LABELS[p] ?: p}: " + explain(err)
                    Log.w("Jarvis", "AI agent $p failed: $err")
                    if (ran[0] > 0) return@withContext Answer("Done.", p, ran[0])
                }
            }
            Answer("", "none")
        }

    private fun remember(q: String, a: String) {
        history.addLast(q to a)
        while (history.size > 6) history.removeFirst()
    }

    private fun providerOrder(): List<String> {
        val fb = SkillRegistry.config.optJSONArray("fallback_order") ?: JSONArray(Prefs.PROVIDERS)
        return buildList {
            add(Prefs.selectedProvider(context))
            for (i in 0 until fb.length()) add(fb.getString(i))
        }.distinct().filter { it in Prefs.PROVIDERS && Prefs.apiKey(context, it).isNotBlank() }
    }

    fun hasKey() = providerOrder().isNotEmpty()

    private fun systemPrompt() =
        SkillRegistry.config.optString("system_prompt", "You are Jarvis, a concise voice assistant. Reply in 1-3 short spoken sentences.")

    /** The time changes every minute, so it rides along with the command instead of the (cacheable) instructions. */
    private fun withContextNote(question: String, note: String?): String {
        val time = java.text.SimpleDateFormat("EEEE, MMMM d yyyy, h:mm a", java.util.Locale.US).format(java.util.Date())
        return "$question\n\n(Context: current local time is $time." + (note?.let { " $it" } ?: "") + ")"
    }

    /**
     * Open the network connection (DNS + TLS handshake) to the AI service ahead of time, e.g. as soon as
     * the wake word is heard. The real request then reuses it and skips several hundred milliseconds on
     * mobile data. Harmless if offline: it just fails quietly.
     */
    fun warmUp() {
        val host = when (providerOrder().firstOrNull()) {
            "gemini" -> "https://generativelanguage.googleapis.com/"
            "anthropic" -> "https://api.anthropic.com/"
            "openai" -> "https://api.openai.com/"
            "groq" -> "https://api.groq.com/"
            else -> return
        }
        try {
            http.newCall(Request.Builder().url(host).head().build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        } catch (_: Exception) {}
    }

    private val maxRounds get() = SkillRegistry.config.optInt("agent_max_rounds", 6)

    private suspend fun geminiAgent(system: String, q: String, tools: List<ToolSpec>, runner: ToolRunner): String {
        val key = Prefs.apiKey(context, "gemini")
        val contents = JSONArray()
        for ((u, a) in history) {
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", u))))
            contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", q))))
        val decls = JSONArray()
        tools.forEach {
            val d = JSONObject().put("name", it.name).put("description", it.description)
            // Gemini rejects an object schema with no properties: leave parameters out for tools without arguments.
            if ((it.parameters.optJSONObject("properties")?.length() ?: 0) > 0) d.put("parameters", it.parameters)
            decls.put(d)
        }
        var lastText = ""
        var ran = 0
        repeat(maxRounds) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", contents)
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
            val res = try { geminiCall(key, body) } catch (e: Exception) { if (ran > 0) throw PartlyDone(lastText.ifBlank { "Done." }, e) else throw e }
            val content = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                ?: return lastText
            // Sent back exactly as received: newer Gemini models attach "thought signatures" they need to see again.
            contents.put(content)
            val parts = content.optJSONArray("parts") ?: JSONArray()
            val text = (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
            if (text.isNotBlank()) lastText = text
            val calls = (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("functionCall") }
            if (calls.isEmpty()) return lastText
            val replies = JSONArray()
            for (c in calls) {
                val result = runner(c.getString("name"), c.optJSONObject("args") ?: JSONObject())
                ran++
                val fr = JSONObject().put("name", c.getString("name")).put("response", JSONObject().put("result", result))
                c.optString("id").takeIf { it.isNotBlank() }?.let { fr.put("id", it) }
                replies.put(JSONObject().put("functionResponse", fr))
            }
            contents.put(JSONObject().put("role", "user").put("parts", replies))
        }
        return lastText
    }

    private suspend fun openAiAgent(url: String, p: String, system: String, q: String, tools: List<ToolSpec>, runner: ToolRunner): String {
        val defaults = mapOf("groq" to "llama-3.3-70b-versatile", "openai" to "gpt-5-mini")
        val m = model(p, defaults[p]!!)
        val msgs = messages(system, q)
        val defs = JSONArray()
        tools.forEach {
            defs.put(JSONObject().put("type", "function").put("function",
                JSONObject().put("name", it.name).put("description", it.description).put("parameters", it.parameters)))
        }
        var lastText = ""
        var ran = 0
        repeat(maxRounds) {
            val body = JSONObject().put("model", m).put("messages", msgs).put("tools", defs)
            val req = Request.Builder().url(url)
                .header("Authorization", "Bearer " + Prefs.apiKey(context, p))
                .post(body.toString().toRequestBody(json)).build()
            val res = try { post(req) } catch (e: Exception) { if (ran > 0) throw PartlyDone(lastText.ifBlank { "Done." }, e) else throw e }
            val msg = res.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val text = msg.optString("content").takeIf { it != "null" }.orEmpty()
            if (text.isNotBlank()) lastText = text
            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) return lastText
            msgs.put(JSONObject().put("role", "assistant").put("content", text).put("tool_calls", calls))
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val f = c.getJSONObject("function")
                val args = runCatching { JSONObject(f.optString("arguments").ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val result = runner(f.getString("name"), args)
                ran++
                msgs.put(JSONObject().put("role", "tool").put("tool_call_id", c.optString("id")).put("content", result))
            }
        }
        return lastText
    }

    private suspend fun anthropicAgent(system: String, q: String, tools: List<ToolSpec>, runner: ToolRunner): String {
        val msgs = messages(null, q)
        val defs = JSONArray()
        tools.forEach { defs.put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.parameters)) }
        var lastText = ""
        var ran = 0
        repeat(maxRounds) {
            val body = JSONObject()
                .put("model", model("anthropic", "claude-sonnet-5-5"))
                .put("max_tokens", 1024)
                .put("system", system)
                .put("tools", defs)
                .put("messages", msgs)
            val req = Request.Builder().url("https://api.anthropic.com/v1/messages")
                .header("x-api-key", Prefs.apiKey(context, "anthropic"))
                .header("anthropic-version", "2023-06-01")
                .post(body.toString().toRequestBody(json)).build()
            val res = try { post(req) } catch (e: Exception) { if (ran > 0) throw PartlyDone(lastText.ifBlank { "Done." }, e) else throw e }
            val content = res.getJSONArray("content")
            msgs.put(JSONObject().put("role", "assistant").put("content", content))
            val blocks = (0 until content.length()).map { content.getJSONObject(it) }
            val text = blocks.filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
            if (text.isNotBlank()) lastText = text
            val uses = blocks.filter { it.optString("type") == "tool_use" }
            if (uses.isEmpty()) return lastText
            val results = JSONArray()
            for (u in uses) {
                val result = runner(u.getString("name"), u.optJSONObject("input") ?: JSONObject())
                ran++
                results.put(JSONObject().put("type", "tool_result").put("tool_use_id", u.getString("id")).put("content", result))
            }
            msgs.put(JSONObject().put("role", "user").put("content", results))
        }
        return lastText
    }

    /** A web search answered by Gemini with Google Search grounding. Null when no Gemini key is saved. */
    suspend fun searchWeb(query: String): String? = withContext(Dispatchers.IO) {
        val key = Prefs.apiKey(context, "gemini").ifBlank { return@withContext null }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts",
                JSONArray().put(JSONObject().put("text", "Search the web and give a short factual answer with key details (names, numbers, addresses): $query")))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val parts = geminiCall(key, body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }.take(3000)
    }

    suspend fun ask(question: String): Answer = withContext(Dispatchers.IO) {
        val cfg = SkillRegistry.config
        val order = buildList {
            add(Prefs.selectedProvider(context))
            val fb = cfg.optJSONArray("fallback_order") ?: JSONArray(Prefs.PROVIDERS)
            for (i in 0 until fb.length()) add(fb.getString(i))
        }.distinct().filter { it in Prefs.PROVIDERS && Prefs.apiKey(context, it).isNotBlank() }

        if (order.isEmpty()) {
            lastProblem = "No AI key saved yet."
            return@withContext Answer("I need an AI key before I can answer that, sir. Open the Jarvis app and add a free Gemini key.", "none")
        }
        val system = systemPrompt()
        val q = withContextNote(question, null)
        var lastError = ""
        for (p in order) {
            try {
                val text = when (p) {
                    "gemini" -> gemini(system, q)
                    "groq" -> openAiCompatible("https://api.groq.com/openai/v1/chat/completions", p, system, q)
                    "openai" -> openAiCompatible("https://api.openai.com/v1/chat/completions", p, system, q)
                    "anthropic" -> anthropic(system, q)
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
        err.contains("Unable to resolve host") || err.contains("Failed to connect") -> "no internet connection."
        err.contains("timeout", true) || err.contains("timed out", true) || err.contains("Canceled") -> "it took too long to answer (slow connection or the AI is busy)."
        else -> err.take(160)
    }

    companion object {
        /** Last AI failure in plain words (blank after a success), shown in the app. */
        @Volatile var lastProblem = ""
        @Volatile var lastProvider = ""
        /** Fast, current Gemini Flash. The skills file's config.models.gemini overrides it without an app update. */
        const val DEFAULT_GEMINI = "gemini-3.8-flash"
        @Volatile private var geminiModelOverride: String? = null
        @Volatile private var geminiNoThinking = false
    }

    private fun model(p: String, def: String) =
        SkillRegistry.config.optJSONObject("models")?.optString(p)?.ifBlank { null } ?: def

    /**
     * One Gemini request. Uses a fast current Flash model with light thinking (quick spoken replies),
     * and heals itself: a retired model name falls back to Google's "latest Flash" alias, a model that
     * rejects the thinking setting is retried without it, and a busy server gets one quick retry.
     */
    private fun geminiCall(key: String, body: JSONObject): JSONObject {
        val level = SkillRegistry.config.optString("gemini_thinking_level", "low")
        var model = geminiModelOverride ?: model("gemini", DEFAULT_GEMINI)
        var thinking = level.isNotBlank() && level != "off" && !geminiNoThinking
        var busyRetried = false
        while (true) {
            val b = JSONObject(body.toString())
            if (thinking) b.put("generationConfig", (b.optJSONObject("generationConfig") ?: JSONObject())
                .put("thinkingConfig", JSONObject().put("thinkingLevel", level)))
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", key)
                .post(b.toString().toRequestBody(json)).build()
            try {
                return post(req)
            } catch (e: RuntimeException) {
                val m = e.message ?: ""
                when {
                    m.startsWith("HTTP 404") && model != "gemini-flash-latest" -> {
                        Log.w("Jarvis", "Gemini model $model not found, using gemini-flash-latest")
                        model = "gemini-flash-latest"; geminiModelOverride = model
                    }
                    m.startsWith("HTTP 400") && thinking && m.contains("thinking", ignoreCase = true) -> {
                        thinking = false; geminiNoThinking = true
                    }
                    (m.startsWith("HTTP 503") || m.startsWith("HTTP 500")) && !busyRetried -> {
                        busyRetried = true; Thread.sleep(800)
                    }
                    else -> throw e
                }
            }
        }
    }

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
        val res = geminiCall(key, body)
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
        val defaults = mapOf("groq" to "llama-3.3-70b-versatile", "openai" to "gpt-5-mini")
        val m = model(p, defaults[p]!!)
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

    /** Strip markdown so it reads well aloud. */
    private fun clean(t: String) = t.replace(Regex("[*_#`]"), "").replace(Regex("\\[(.*?)\\]\\(.*?\\)"), "$1").trim()
}
