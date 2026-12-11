package app.jarvis.assistant.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import app.jarvis.assistant.BuildConfig
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.brain.SkillRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Keeps Jarvis current with the GitHub repository:
 *  1. Skill packs (remote/jarvis.json) are downloaded and applied instantly, no reinstall.
 *  2. New app versions (GitHub Releases named build-<number>) are downloaded and installed in the background.
 */
object Updater {
    private const val TAG = "JarvisUpdate"
    private val lock = Mutex()
    private val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

    @Volatile var lastStatus = "Not checked yet"; private set
    /** Newest app version published on GitHub (e.g. 128), 0 if not known yet, and when it was published. */
    @Volatile var latestCode = 0; private set
    @Volatile var latestAt = ""; private set
    @Volatile var latestNotes = ""; private set

    /** Result of the last install attempt, kept across restarts so a failure is visible in the app. */
    fun note(ctx: Context, msg: String) {
        Prefs.putString(ctx, "install_note", msg)
        lastStatus = msg
    }
    @Volatile var lastCheck = 0L; private set

    private fun api(ctx: Context, path: String, accept: String = "application/vnd.github+json"): Request {
        val b = Request.Builder().url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/$path")
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28")
        val token = Prefs.updateToken(ctx)
        if (token.isNotBlank()) b.header("Authorization", "Bearer $token")
        return b.build()
    }

    suspend fun checkNow(ctx: Context): String = withContext(Dispatchers.IO) {
        lock.withLock {
            lastCheck = System.currentTimeMillis()
            val parts = mutableListOf<String>()
            try {
                parts += checkSkills(ctx)
                parts += checkApp(ctx)
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
                parts += "Update check failed: ${e.message}"
            }
            val installNote = Prefs.getString(ctx, "install_note")
            lastStatus = (parts + listOfNotNull(installNote.ifBlank { null }?.let { "Last install: $it" })).joinToString(" ")
            lastStatus
        }
    }

    private fun checkSkills(ctx: Context): String {
        http.newCall(api(ctx, "contents/remote/jarvis.json?ref=main", "application/vnd.github.raw")).execute().use { r ->
            if (r.code == 404) return "Can't see the update repository (is the update key set?)."
            if (!r.isSuccessful) return "Skills check failed (${r.code})."
            val json = r.body?.string().orEmpty()
            return if (SkillRegistry.install(ctx, json)) "Skills updated to version ${SkillRegistry.version}."
            else "Skills up to date (v${SkillRegistry.version})."
        }
    }

    private fun checkApp(ctx: Context): String {
        val release = http.newCall(api(ctx, "releases/latest")).execute().use { r ->
            if (r.code == 404 || r.code == 401) return "Can't see app updates: the update key is missing or wrong (${r.code})."
            if (!r.isSuccessful) return "No app release found (${r.code})."
            JSONObject(r.body?.string().orEmpty())
        }
        val tag = release.optString("tag_name")
        val code = tag.removePrefix("build-").toIntOrNull() ?: return "Unrecognized release $tag."
        latestCode = code
        latestAt = release.optString("published_at")
        latestNotes = release.optString("body")
        if (code <= BuildConfig.VERSION_CODE) {
            Prefs.putString(ctx, "install_note", "")
            return "App up to date (${BuildConfig.VERSION_NAME})."
        }
        if (!ctx.packageManager.canRequestPackageInstalls())
            return "Version 0.1.$code is ready, but Jarvis isn't allowed to install updates. Tap Allow next to \"Install its own updates\"."
        val assets = release.getJSONArray("assets")
        val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
            ?: return "Release $tag has no APK."
        val apk = File(ctx.cacheDir, "jarvis-update.apk")
        http.newCall(api(ctx, "releases/assets/${asset.getLong("id")}", "application/octet-stream")).execute().use { r ->
            if (!r.isSuccessful) return "Download failed (${r.code})."
            apk.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
        Prefs.putString(ctx, "pending_notes", release.optString("body"))
        install(ctx, apk)
        return "Installing app version 0.1.$code."
    }

    /** Silent install: Android 12+ lets an app update itself without a prompt once "Install unknown apps" is allowed. */
    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("jarvis.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val pi = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, InstallResultReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            session.commit(pi.intentSender)
        }
    }
}
