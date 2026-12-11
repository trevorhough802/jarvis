package app.jarvis.assistant.hands

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.jarvis.assistant.brain.Parsers
import kotlinx.coroutines.delay

/**
 * "Jarvis Hands": an accessibility service that lets Jarvis use the phone like a person would.
 * It presses keys during calls ("press 1 for English"), reads what's on screen so the AI can decide
 * what to tap, taps, types, scrolls, and uses the system buttons. It only acts when a command asks it to.
 */
class HandsService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    private fun roots(): List<AccessibilityNodeInfo> {
        val list = windows.mapNotNull { it.root }.toMutableList()
        rootInActiveWindow?.let { r -> if (list.none { it == r }) list.add(0, r) }
        return list
    }

    private fun walk(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (node == null || depth > 40 || out.size > 1500) return
        out.add(node)
        for (i in 0 until node.childCount) walk(node.getChild(i), out, depth + 1)
    }

    private fun allNodes(): List<AccessibilityNodeInfo> = mutableListOf<AccessibilityNodeInfo>().also { out -> roots().forEach { walk(it, out) } }

    private fun label(n: AccessibilityNodeInfo) = (n.text?.toString() ?: "").ifBlank { n.contentDescription?.toString() ?: "" }.trim()

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        val r = Rect().also { n.getBoundsInScreen(it) }
        return tapAt(r.exactCenterX(), r.exactCenterY())
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        if (x < 0 || y < 0) return false
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }

    /** Press keys on the in-call keypad: digits, * and #. Returns how many keys were pressed. */
    @SuppressLint("MissingPermission")
    suspend fun pressKeys(keys: String): Int {
        try { getSystemService(TelecomManager::class.java).showInCallScreen(true) } catch (_: Exception) {}
        delay(900)
        var pressed = 0
        for (k in keys.filter { it.isDigit() || it == '*' || it == '#' }) {
            var node = findKey(k)
            if (node == null) {
                // Keypad hidden: open it, then look again.
                allNodes().firstOrNull { label(it).equals("keypad", true) || (it.viewIdResourceName ?: "").contains("dialpad_button") }?.let { click(it) }
                delay(600)
                node = findKey(k)
            }
            if (node != null && click(node)) pressed++
            delay(350)
        }
        return pressed
    }

    private fun findKey(k: Char): AccessibilityNodeInfo? {
        val word = KEY_IDS[k] ?: return null
        val nodes = allNodes()
        return nodes.firstOrNull { (it.viewIdResourceName ?: "").substringAfter("id/").let { id -> id == word || id.endsWith("_$word") || id.endsWith("key_$word") } }
            ?: nodes.firstOrNull { it.text?.toString()?.trim() == k.toString() && it.isVisibleToUser }
            ?: nodes.firstOrNull { val d = it.contentDescription?.toString()?.trim() ?: ""; (d == k.toString() || d.startsWith("$k,") || d.startsWith("$k ")) && it.isVisibleToUser }
    }

    /** What's on screen, as short lines the AI can read: app, then each visible label ("[tap]" if it can be tapped). */
    fun describeScreen(limit: Int = 3500): String {
        val nodes = allNodes()
        val pkg = rootInActiveWindow?.packageName ?: ""
        val sb = StringBuilder("App: $pkg\n")
        val seen = HashSet<String>()
        for (n in nodes) {
            if (!n.isVisibleToUser) continue
            val l = label(n).replace('\n', ' ').take(120)
            val tappable = n.isClickable || generateSequence(n.parent) { it.parent }.take(3).any { it.isClickable }
            val editable = n.isEditable
            if (l.isBlank() && !editable) continue
            val line = (if (editable) "[text field] " else if (tappable) "[tap] " else "") + l
            if (seen.add(line)) sb.append(line).append('\n')
            if (sb.length > limit) { sb.append("..."); break }
        }
        return sb.toString()
    }

    /** Tap the on-screen item whose words best match. */
    fun tap(target: String): String {
        val nodes = allNodes().filter { it.isVisibleToUser && label(it).isNotBlank() }
        val best = nodes.maxByOrNull { score(label(it), target) } ?: return "Nothing on screen to tap."
        if (score(label(best), target) < 0.55) return "I couldn't find \"$target\" on screen."
        return if (click(best)) "Tapped \"${label(best).take(60)}\"." else "Couldn't tap \"${label(best).take(60)}\"."
    }

    private fun score(label: String, target: String): Double {
        val a = label.lowercase(); val b = target.lowercase()
        if (a == b) return 1.0
        if (a.startsWith(b) || b.startsWith(a)) return 0.9
        if (a.contains(b)) return 0.8
        return Parsers.similarity(a.take(40), b)
    }

    fun type(text: String, submit: Boolean): String {
        val field = roots().firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }?.takeIf { it.isEditable }
            ?: allNodes().firstOrNull { it.isEditable && it.isVisibleToUser }
            ?: return "There's no text field on screen."
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Couldn't type there."
        if (submit) field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return "Typed."
    }

    fun scroll(down: Boolean): String {
        val s = allNodes().filter { it.isScrollable && it.isVisibleToUser }.maxByOrNull { Rect().also { r -> it.getBoundsInScreen(r) }.height() }
            ?: return "Nothing to scroll."
        val ok = s.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        return if (ok) "Scrolled." else "Can't scroll further."
    }

    fun button(name: String): String {
        val action = when (name.lowercase().trim()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent apps" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quick settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock", "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
            "screenshot" -> GLOBAL_ACTION_TAKE_SCREENSHOT
            "power", "power_menu" -> GLOBAL_ACTION_POWER_DIALOG
            "split_screen" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            else -> return "Unknown button $name."
        }
        return if (performGlobalAction(action)) "Done." else "That didn't work."
    }

    companion object {
        @Volatile var instance: HandsService? = null
            private set

        private val KEY_IDS = mapOf(
            '0' to "zero", '1' to "one", '2' to "two", '3' to "three", '4' to "four", '5' to "five",
            '6' to "six", '7' to "seven", '8' to "eight", '9' to "nine", '*' to "star", '#' to "pound",
        )
    }
}
