package app.jarvis.assistant.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import app.jarvis.assistant.Prefs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * "Sign in with OpenRouter": one login gives Jarvis access to Claude, GPT, Gemini and free models,
 * with no API key to copy. Uses OpenRouter's OAuth PKCE flow with a localhost callback.
 */
object OpenRouterLogin {
    fun start(context: Context, onDone: (Boolean, String) -> Unit) {
        val verifier = Base64.encodeToString(ByteArray(48).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 10 * 60 * 1000
        val callback = "http://localhost:${server.localPort}/callback"
        val url = "https://openrouter.ai/auth?callback_url=" + Uri.encode(callback) +
            "&code_challenge=$challenge&code_challenge_method=S256&key_label=Jarvis"

        thread(name = "openrouter-login") {
            var result = false to "Sign-in was cancelled."
            try {
                server.accept().use { sock ->
                    val line = sock.getInputStream().bufferedReader().readLine().orEmpty() // GET /callback?code=... HTTP/1.1
                    val query = line.split(" ").getOrNull(1)?.substringAfter("?", "").orEmpty()
                    val code = query.split("&").map { it.split("=", limit = 2) }
                        .firstOrNull { it[0] == "code" }?.getOrNull(1)?.let { URLDecoder.decode(it, "UTF-8") }
                    result = if (code == null) false to "OpenRouter didn't send a sign-in code." else exchange(context, code, verifier)
                    val page = if (result.first) "<h2>Jarvis is signed in.</h2><p>You can go back to the Jarvis app.</p>"
                    else "<h2>Sign-in failed</h2><p>${result.second}</p>"
                    val body = "<html><body style='font-family:sans-serif;padding:24px'>$page</body></html>".toByteArray()
                    sock.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body); flush()
                    }
                }
            } catch (e: Exception) {
                Log.w("Jarvis", "OpenRouter login", e)
            } finally {
                server.close()
            }
            onDone(result.first, result.second)
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun exchange(context: Context, code: String, verifier: String): Pair<Boolean, String> {
        val body = JSONObject().put("code", code).put("code_verifier", verifier).put("code_challenge_method", "S256")
        val req = Request.Builder().url("https://openrouter.ai/api/v1/auth/keys")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        OkHttpClient().newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) return false to "OpenRouter said ${r.code}."
            val key = JSONObject(text).optString("key")
            if (key.isBlank()) return false to "No key came back from OpenRouter."
            Prefs.setApiKey(context, "openrouter", key)
            Prefs.setSelectedProvider(context, "openrouter")
            return true to "Signed in."
        }
    }
}
