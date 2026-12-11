package app.jarvis.assistant.brain

import app.jarvis.assistant.ai.AiClient.ToolSpec
import org.json.JSONArray
import org.json.JSONObject

/** The phone tools the AI brain can use, and the instructions that tell it how. */
object Agent {
    private fun schema(vararg props: Triple<String, String, String>, required: List<String> = emptyList()): JSONObject {
        val p = JSONObject()
        for ((name, type, desc) in props) {
            val s = JSONObject().put("type", type).put("description", desc)
            if (type == "array") s.put("items", JSONObject().put("type", "string"))
            p.put(name, s)
        }
        val o = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }

    private fun s(name: String, desc: String) = Triple(name, "string", desc)

    val tools: List<ToolSpec> = listOf(
        ToolSpec("run_skill", "Run one of Jarvis's built-in skills (ids listed in the instructions).",
            schema(s("id", "Skill id"), s("input", "The command text for the skill, e.g. 'set a timer for 5 minutes'"), required = listOf("id", "input"))),
        ToolSpec("open_app", "Open an installed app by its name.", schema(s("name", "App name, e.g. Spotify"), required = listOf("name"))),
        ToolSpec("show_map", "Open Google Maps showing a place or a search, e.g. 'Indonesia' or 'best restaurants in Shanghai'. Set directions=true to start navigation there.",
            schema(s("query", "Place or Google Maps search"), Triple("directions", "boolean", "Start turn-by-turn directions"), required = listOf("query"))),
        ToolSpec("call", "Place a phone call to a contact name or a phone number. Optionally press keypad keys after it connects (menus like 'press 1 for English').",
            schema(s("who", "Contact name as spoken (e.g. 'Mom') or a phone number"),
                s("then_press", "Optional keys to press after the call connects, e.g. '1' or '1#'"),
                Triple("wait_seconds", "integer", "Seconds to wait before pressing (default 8)"), required = listOf("who"))),
        ToolSpec("press_keys", "Press keypad keys during the current call, e.g. '1' for 'press 1 for English'.",
            schema(s("keys", "Digits, * or #"), required = listOf("keys"))),
        ToolSpec("read_screen", "Read what's on the phone screen right now (texts and tappable buttons). Use it before tap/type to operate any app.", schema()),
        ToolSpec("tap", "Tap a button or item on screen by its words (from read_screen).", schema(s("target", "Words on the item"), required = listOf("target"))),
        ToolSpec("type_text", "Type into the text field on screen.", schema(s("text", "Text to type"), Triple("submit", "boolean", "Press enter/search after"), required = listOf("text"))),
        ToolSpec("scroll", "Scroll the screen.", schema(s("direction", "down or up"), required = listOf("direction"))),
        ToolSpec("phone_button", "Use a system button: back, home, recents, notifications, quick_settings, lock, screenshot, power_menu, split_screen.",
            schema(s("button", "Button name"), required = listOf("button"))),
        ToolSpec("hang_up", "End the current phone call.", schema()),
        ToolSpec("answer_call", "Answer the ringing phone call.", schema()),
        ToolSpec("send_text", "Send an SMS text message to a contact name or number. Jarvis reads it back for confirmation first.",
            schema(s("who", "Contact name or number"), s("message", "Message text"), required = listOf("who", "message"))),
        ToolSpec("set_alarm", "Set an alarm.", schema(Triple("hour", "integer", "0-23"), Triple("minute", "integer", "0-59"), s("label", "Optional label"), required = listOf("hour", "minute"))),
        ToolSpec("set_timer", "Start a countdown timer.", schema(Triple("seconds", "integer", "Length in seconds"), s("label", "Optional label"), required = listOf("seconds"))),
        ToolSpec("open_url", "Open a web page or app deep link (https://, tel:, geo:, spotify:, youtube links...).",
            schema(s("url", "The URL"), required = listOf("url"))),
        ToolSpec("android_intent", "Launch any Android intent, for screens and features no other tool covers (settings pages, app features).",
            schema(s("action", "Intent action, e.g. android.settings.WIFI_SETTINGS"), s("data", "Optional data URI"),
                s("type", "Optional MIME type"), s("package", "Optional package to target"),
                s("extras", "Optional extras as a JSON object string, e.g. {\"android.intent.extra.TEXT\":\"hi\"}"), required = listOf("action"))),
        ToolSpec("look", "See through the camera or the shared screen and answer a question about it.",
            schema(s("question", "What to look for"), s("prefer", "camera or screen, optional"), required = listOf("question"))),
        ToolSpec("web_search", "Search the internet for current information (news, prices, hours, reviews, scores). Returns a text summary.",
            schema(s("query", "Search query"), required = listOf("query"))),
        ToolSpec("remember_fact", "Save a lasting fact about Trevor or his preferences (e.g. 'Mom's number is the one saved as Mother').",
            schema(s("fact", "The fact, one sentence"), required = listOf("fact"))),
        ToolSpec("forget_fact", "Delete a saved fact.", schema(s("fact", "Words from the fact to delete"), required = listOf("fact"))),
        ToolSpec("learn_skill",
            "Teach Jarvis a new skill so the same kind of command runs instantly, on the phone, without AI (also offline). " +
                "patterns: Java regexes matched case-insensitively against the spoken command (lowercase, no wake word, no final punctuation). " +
                "Cover several phrasings, anchor with ^ and \$ where sensible, and capture the changing part in a named group (?<q>...). " +
                "tool: one of run_skill, open_app, show_map, call, hang_up, answer_call, send_text, set_alarm, set_timer, open_url, android_intent, web_search, ask_ai, say, press_keys, phone_button, tap. " +
                "args: that tool's arguments; use {input} where the captured part goes. ask_ai takes {prompt}, say takes {text}.",
            schema(s("name", "Short skill name"), Triple("patterns", "array", "Regex patterns"), s("tool", "Tool to run"),
                s("args", "The tool's arguments as a JSON object string, e.g. {\"query\":\"{input}\"}"), required = listOf("name", "patterns", "tool", "args"))),
        ToolSpec("forget_skill", "Delete a learned skill by name.", schema(s("name", "Skill name"), required = listOf("name"))),
        ToolSpec("list_learned_skills", "List the skills Jarvis has taught himself.", schema()),
    )

    fun instructions(skills: List<SkillRegistry.Skill>, learned: List<LearnedSkill>, facts: List<String>, hint: String?): String = buildString {
        append(
            """
            You are the brain of Jarvis and control Trevor's Android phone (Samsung Galaxy) through tools.
            - When asked to do something, do it with tools, then reply with one short spoken confirmation. Don't describe the steps.
            - Places: for "where is X", "show me X", "good places to eat in Y" and similar, call show_map with a good Google Maps search AND give a brief spoken answer (one fact, or two or three named recommendations).
            - Prefer run_skill when a built-in skill fits. For anything else an app can do, use android_intent or open_url. If something truly can't be done with these tools, say so plainly in one sentence.
            - Learning: when you had to work out how to handle a request that will likely be asked again (a new app action, a settings page, a routine), call learn_skill afterwards so it runs instantly next time. Don't learn one-off questions, chit-chat, or things a built-in skill already covers. If learn_skill reports a problem, fix it and try once more.
            - If a tool result says to ask the user to confirm, ask exactly that question and nothing else.
            - To do something inside another app: open it, then read_screen, tap, type_text and scroll step by step, reading the screen again after each change. Stop and ask before buying, paying, deleting or posting anything.
            - "Press 1" or similar during a call: use press_keys. If asked to call somewhere and pick a menu option, use call with then_press.
            - Never claim something happened unless a tool result says it did.
            - Your reply is spoken aloud: plain sentences, no markdown, lists or URLs.
            """.trimIndent()
        )
        append("\n\nBuilt-in skills (id: example):\n")
        skills.filter { it.id != "stop" }.forEach { append(it.id).append(": ").append(it.description).append('\n') }
        if (learned.isNotEmpty()) {
            append("\nSkills you already learned (name: example): ")
            append(learned.take(60).joinToString("; ") { "${it.name}: ${it.example}" })
            append('\n')
        }
        if (facts.isNotEmpty()) append("\nThings Trevor asked you to remember:\n").append(facts.joinToString("\n") { "- $it" }).append('\n')
        if (hint != null) append("\nThe offline matcher guessed: $hint. Use it only if it fits the request.\n")
    }
}
