package app.jarvis.assistant.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import app.jarvis.assistant.brain.Brain
import app.jarvis.assistant.brain.Parsers
import app.jarvis.assistant.brain.SkillRegistry
import app.jarvis.assistant.ui.CameraActivity

/**
 * What Jarvis can see right now: the live camera (while camera mode is open) and/or the phone
 * screen (while screen sharing is on). Spoken commands pass through [answer] first, so questions
 * about what's in view go to the vision AI and everything else carries on to the normal brain.
 */
object Eyes {
    /** Something Jarvis can look through. [frame] returns the newest picture, or null if there's none yet. */
    fun interface Source { fun frame(): Bitmap? }

    @Volatile var camera: Source? = null
    @Volatile var screen: Source? = null
    /** The last thing Jarvis said about what he saw, shown as a caption in camera mode. */
    @Volatile var lastSeen = ""
    @Volatile var looking = false

    /** A question waiting for the camera or screen to start (asked before they were on). */
    @Volatile var pendingCamera: String? = null
    @Volatile var pendingScreen: String? = null

    val active get() = camera != null || screen != null

    const val PROACTIVE = "Trevor just pointed his camera at something. Begin with \"I see you're looking at\" and name the main thing, " +
        "then describe the scene in one more short sentence. Mention anything notable, like readable text, a brand or a landmark."
    const val SCREEN_GLANCE = "Briefly say what's on Trevor's screen: the app and the main thing shown."

    /**
     * Look through the camera (preferred when open) or at the screen, and answer [question].
     * Returns null when neither is on.
     */
    suspend fun look(context: Context, question: String, prefer: String? = null): String? {
        val useScreen = when (prefer) {
            "screen" -> screen != null
            "camera" -> camera == null && screen != null
            else -> camera == null && screen != null
        }
        val src = (if (useScreen) screen else camera ?: screen) ?: return null
        val frame = try { src.frame() } catch (e: Exception) { Log.w("Jarvis", "frame", e); null }
            ?: return "I can't see anything yet, sir. Give me a second."
        looking = true
        return try {
            val what = if (useScreen) "a screenshot of Trevor's phone screen" else "the live view from Trevor's phone camera"
            VisionClient(context).see(frame, question, what).text.also { lastSeen = it }
        } finally { looking = false }
    }

    /** Handle a spoken or typed command if it's about seeing. Null means "not for me, ask the brain". */
    suspend fun answer(context: Context, raw: String): Brain.Reply? {
        val t = Parsers.clean(raw).lowercase()
        if (t.isEmpty()) return null
        return when (EyeRoutes.route(t, cameraOn = camera != null, screenOn = screen != null, localSkill = localSkill(t))) {
            EyeRoutes.Route.CAMERA_ON -> {
                if (camera != null) return Brain.Reply(look(context, PROACTIVE, "camera") ?: "")
                openCamera(context, null)
                return Brain.Reply("")
            }
            EyeRoutes.Route.CAMERA_ON_ASK -> {
                openCamera(context, t)
                return Brain.Reply("")
            }
            EyeRoutes.Route.CAMERA_OFF -> {
                CameraActivity.closeAll()
                return Brain.Reply("Camera off, sir.")
            }
            EyeRoutes.Route.SCREEN_ON -> {
                if (screen != null) return Brain.Reply(look(context, if (EyeRoutes.isBareShare(t)) SCREEN_GLANCE else t, "screen") ?: "")
                pendingScreen = if (EyeRoutes.isBareShare(t)) null else t
                return Brain.Reply(
                    if (startScreenShare(context)) "I'll need your permission to see the screen, sir. Tap start on the prompt."
                    else "Open the Jarvis app and tap Screen, sir. Android won't let me ask from the background."
                )
            }
            EyeRoutes.Route.SCREEN_OFF -> {
                ScreenService.stop(context)
                return Brain.Reply("I've stopped watching your screen, sir.")
            }
            EyeRoutes.Route.LOOK_CAMERA -> look(context, t, "camera")?.let { Brain.Reply(it) }
            EyeRoutes.Route.LOOK_SCREEN -> look(context, t, "screen")?.let { Brain.Reply(it) }
            EyeRoutes.Route.NONE -> null
        }
    }

    /** Whether a built-in phone action (not a general question) matches, so camera mode doesn't swallow it. */
    private fun localSkill(t: String): Boolean {
        val skill = SkillRegistry.match(t) ?: return false
        return skill.action != "ask_ai" && skill.id != "camera"
    }

    fun openCamera(context: Context, question: String?) {
        pendingCamera = question
        try {
            context.startActivity(Intent(context, CameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { Log.w("Jarvis", "camera", e) }
    }

    fun startScreenShare(context: Context): Boolean = try {
        context.startActivity(Intent(context, ScreenShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { Log.w("Jarvis", "screen share", e); false }
}

/** Pure text rules for [Eyes.answer], kept separate so they can be unit tested. */
object EyeRoutes {
    enum class Route { NONE, CAMERA_ON, CAMERA_ON_ASK, CAMERA_OFF, SCREEN_ON, SCREEN_OFF, LOOK_CAMERA, LOOK_SCREEN }

    private fun r(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val cameraOn = r("^(?:(?:can you |please |go ahead and )*(?:open|start|turn on|switch on|activate|use|launch) (?:up )?(?:your|the jarvis|jarvis|my jarvis) (?:camera|eyes|vision)|(?:open |start |turn on )?(?:camera|vision|lens) mode(?: on)?|(?:open|turn on|start) (?:jarvis )?lens|(?:open|use) your eyes|look through (?:my|the) camera|camera on)$")
    private val cameraOff = r("^(?:(?:please )?(?:close|stop|turn off|exit|end|quit|leave|switch off) (?:the |your |jarvis |my )?(?:camera(?: mode)?|vision(?: mode)?|lens(?: mode)?|eyes)|camera off|stop looking)$")
    private val screenOff = r("\\b(?:stop|end|quit|turn off|finish) (?:sharing|watching|looking at|seeing|the screen ?share|screen ?sharing)(?: (?:my|the) screen)?\\b|\\bscreen ?share off\\b")
    private val screenOn = r("\\b(?:(?:look at|see|watch|check|share|read|scan) (?:my|the|this) screen|screen ?share|share (?:my |the )?screen|on (?:my|the) screen|(?:my|the) screen (?:say|show)s?)\\b")
    private val bareShare = r("^(?:(?:can you |please |go ahead and )*(?:look at|see|watch|share|start sharing|check) (?:my|the) screen|(?:start )?screen ?shar(?:e|ing)(?: on)?|share (?:my |the )?screen(?: with you)?)$")
    /** Questions that only make sense with eyes. */
    private val seeing = r("\\b(?:what (?:am i|i'?m) (?:looking at|holding|seeing|pointing at)|what(?:'s| is| are) (?:this|that|these|those|in front of me|here)\\b|what do you see|can you see|do you see|look at (?:this|that|these|it)|describe (?:this|that|it|what|the (?:scene|room|picture|image|view))|read (?:this|that|it|the (?:sign|label|text|menu))|identify|what (?:does|do) (?:this|that|it|the sign) say|translate (?:this|that|it)|tell me about (?:this|that)|who(?:'s| is) (?:this|that)|how (?:much|many|old) .*\\b(?:this|that|these|those|here)\\b|what (?:kind|type|breed|brand|model|color|colour|species) of .+ is (?:this|that|it)|is (?:this|that) (?:a|an|real|safe|ripe|edible)|what(?:'s| is) wrong with (?:this|that|it))")
    /** Things that look like "this" questions but aren't about sight. */
    private val notSeeing = r("\\b(?:song|music|playing|weather|time is it|day is (?:it|today)|this (?:week|weekend|month|year|morning|afternoon|evening))\\b")

    fun isBareShare(t: String) = bareShare.matches(t.trim())

    fun route(t: String, cameraOn: Boolean, screenOn: Boolean, localSkill: Boolean): Route {
        val s = t.trim()
        if (cameraOff.matches(s)) return if (cameraOn) Route.CAMERA_OFF else Route.NONE
        if (this.cameraOn.matches(s)) return Route.CAMERA_ON
        if (screenOff.containsMatchIn(s)) return if (screenOn) Route.SCREEN_OFF else Route.NONE
        if (this.screenOn.containsMatchIn(s)) return Route.SCREEN_ON
        val asksToSee = seeing.containsMatchIn(s) && !notSeeing.containsMatchIn(s)
        return when {
            cameraOn && (asksToSee || !localSkill) -> Route.LOOK_CAMERA
            screenOn && asksToSee -> Route.LOOK_SCREEN
            asksToSee -> Route.CAMERA_ON_ASK
            else -> Route.NONE
        }
    }
}
