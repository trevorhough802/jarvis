package app.jarvis.assistant.vision

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.ai.AiClient
import app.jarvis.assistant.brain.SkillRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Jarvis's eyes: sends one picture (camera frame or screenshot) plus a question to an AI model that
 * can see, using the same keys and fallback order as the main brain. Vision model names can be
 * changed remotely in remote/jarvis.json under config.vision_models.
 */
class VisionClient(private val context: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    data class Answer(val text: String, val provider: String)

    private val defaults = mapOf(
        "gemini" to "gemini-flash-latest",
        "groq" to "meta-llama/llama-4-scout-17b-16e-instruct",
        "openrouter" to "google/gemma-3-27b-it:free",
        "openai" to "gpt-5-mini",
        "anthropic" to "claude-sonnet-5-5",
    )

    private fun model(p: String) =
        SkillRegistry.config.optJSONObject("vision_models")?.optString(p)?.ifBlank { null } ?: defaults[p] ?: ""

    private fun order(): List<String> {
        val fb = SkillRegistry.config.optJSONArray("fallback_order") ?: JSONArray(Prefs.PROVIDERS)
        return buildList {
            add(Prefs.selectedProvider(context))
            for (i in 0 until fb.length()) add(fb.getString(i))
        }.distinct().filter { Prefs.apiKey(context, it).isNotBlank() && defaults.containsKey(it) }
    }

    suspend fun see(image: Bitmap, question: String, what: String): Answer = withContext(Dispatchers.IO) {
        val providers = order()
        if (providers.isEmpty()) return@withContext Answer("I need an AI key before I can see anything, sir. Add a free Gemini key in Systems.", "none")
        val jpeg = encode(image)
        val system = SkillRegistry.config.optString("vision_prompt",
            "You are Jarvis, Trevor's witty, loyal British AI assistant, looking through his phone. " +
                "Your words are spoken aloud: 1 to 3 short sentences, plain words, no lists, no markdown, no URLs. " +
                "Be specific: name objects, brands, landmarks, plants, animals, and read out any important text. " +
                "If you are unsure, say your best guess and that you're not certain.") +
            " You are looking at $what."
        var last = ""
        for (p in providers) {
            try {
                val text = when (p) {
                    "gemini" -> gemini(system, question, jpeg)
                    "groq" -> openAi("https://api.groq.com/openai/v1/chat/completions", p, system, question, jpeg)
                    "openrouter" -> openAi("https://openrouter.ai/api/v1/chat/completions", p, system, question, jpeg)
                    "openai" -> openAi("https://api.openai.com/v1/chat/completions", p, system, question, jpeg)
                    "anthropic" -> anthropic(system, question, jpeg)
                    else -> continue
                }.trim()
                if (text.isNotEmpty()) {
                    remember(question, text)
                    AiClient.lastProblem = ""
                    return@withContext Answer(clean(text), p)
                }
            } catch (e: Exception) {
                last = e.message ?: e.toString()
                AiClient.lastProblem = "${Prefs.PROVIDER_LABELS[p] ?: p} (vision): ${last.take(160)}"
                Log.w("Jarvis", "vision $p failed: $last")
            }
        }
        Answer("Sorry sir, I couldn't get a good look just now. " +
            if (last.contains("Unable to resolve host") || last.contains("timeout", true)) "I need the internet to see." else "", "none")
    }

    private fun encode(b: Bitmap): String {
        val max = 1024
        val scaled = if (b.width > max || b.height > max) {
            val s = max.toFloat() / maxOf(b.width, b.height)
            Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
        } else b
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun post(req: Request): JSONObject {
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}: ${body.take(200)}")
            return JSONObject(body)
        }
    }

    private fun gemini(system: String, q: String, jpeg: String): String {
        val contents = JSONArray()
        for ((u, a) in history) {
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", u))))
            contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray()
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", jpeg)))
            .put(JSONObject().put("text", q))))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/${model("gemini")}:generateContent")
            .header("x-goog-api-key", Prefs.apiKey(context, "gemini"))
            .post(body.toString().toRequestBody(json)).build()
        val parts = post(req).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
    }

    private fun openAi(url: String, p: String, system: String, q: String, jpeg: String): String {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        for ((u, a) in history) {
            msgs.put(JSONObject().put("role", "user").put("content", u))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "text").put("text", q))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpeg")))))
        val body = JSONObject().put("model", model(p)).put("messages", msgs)
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer " + Prefs.apiKey(context, p))
            .post(body.toString().toRequestBody(json)).build()
        return post(req).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    private fun anthropic(system: String, q: String, jpeg: String): String {
        val msgs = JSONArray()
        for ((u, a) in history) {
            msgs.put(JSONObject().put("role", "user").put("content", u))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "image").put("source",
                JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", jpeg)))
            .put(JSONObject().put("type", "text").put("text", q))))
        val body = JSONObject().put("model", model("anthropic")).put("max_tokens", 400)
            .put("system", system).put("messages", msgs)
        val req = Request.Builder().url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", Prefs.apiKey(context, "anthropic"))
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody(json)).build()
        val content = post(req).getJSONArray("content")
        return (0 until content.length()).map { content.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
    }

    private fun clean(t: String) = t.replace(Regex("[*_#`]"), "").replace(Regex("\\[(.*?)\\]\\(.*?\\)"), "$1").trim()

    companion object {
        /** Recent questions and answers about what Jarvis saw, so follow-ups like "what colour is it?" work. */
        private val history = ArrayDeque<Pair<String, String>>()
        @Synchronized private fun remember(q: String, a: String) {
            history.addLast(q to a); while (history.size > 4) history.removeFirst()
        }
        @Synchronized fun forget() = history.clear()
    }
}
