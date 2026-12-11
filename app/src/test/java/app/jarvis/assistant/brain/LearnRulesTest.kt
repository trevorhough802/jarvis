package app.jarvis.assistant.brain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnRulesTest {
    private val args = JSONObject().put("query", "{input}")

    @Test fun acceptsAGoodSkill() {
        assertNull(LearnRules.problem("Coffee map", listOf("^where can i get coffee in (?<q>.+)$"), "show_map", args, "where can i get coffee in denver"))
    }

    @Test fun refusesPatternsThatDontMatchTheCommand() {
        assertNotNull(LearnRules.problem("x", listOf("^order pizza$"), "open_app", args, "play jazz"))
    }

    @Test fun refusesCatchAllAndProtectedPhrases() {
        assertNotNull(LearnRules.problem("x", listOf(".*"), "say", args, "anything"))
        assertNotNull(LearnRules.problem("x", listOf("^(yes|play jazz)$"), "say", args, "play jazz"))
        assertNotNull(LearnRules.problem("x", listOf("stop|play jazz"), "say", args, "play jazz"))
    }

    @Test fun refusesUnknownToolsAndBadRegex() {
        assertNotNull(LearnRules.problem("x", listOf("^play jazz$"), "learn_skill", args, "play jazz"))
        assertNotNull(LearnRules.problem("x", listOf("^play (jazz$"), "say", args, "play jazz"))
    }

    @Test fun learnedSkillCapturesInput() {
        val s = LearnedSkill("coffee", "Coffee", "where can i get coffee in denver",
            listOf(Regex("^where can i get coffee in (?<q>.+)$", RegexOption.IGNORE_CASE)), "show_map", args)
        assertEquals("Boston", s.matchInput("Where can I get coffee in Boston"))
        assertNull(s.matchInput("play jazz"))
        val back = LearnedSkill.fromJson(s.toJson())
        assertEquals("show_map", back.tool)
        assertEquals("boston", back.matchInput("where can i get coffee in boston"))
    }

    @Test fun internetNeeds() {
        assertTrue(LearnRules.needsInternet("web_search", JSONObject()))
        assertTrue(LearnRules.needsInternet("open_url", JSONObject().put("url", "https://x.com")))
        assertFalse(LearnRules.needsInternet("open_url", JSONObject().put("url", "spotify:playlist:1")))
        assertFalse(LearnRules.needsInternet("call", JSONObject()))
    }

    @Test fun yesNo() {
        assertTrue(Parsers.isYes("yes"))
        assertTrue(Parsers.isYes("send it"))
        assertTrue(Parsers.isYes("yeah go ahead".replace("yeah ", "")))
        assertFalse(Parsers.isYes("yes call my brother instead"))
        assertTrue(Parsers.isNo("no wait"))
        assertEquals("5 5 5, 1 2 3, 4 5 6 7", Parsers.spokenNumber("(555) 123-4567"))
    }

    @Test fun keypad() {
        assertEquals("1", Parsers.keypadKeys("1"))
        assertEquals("1", Parsers.keypadKeys("one"))
        assertEquals("1", Parsers.keypadKeys("one for english"))
        assertEquals("123#", Parsers.keypadKeys("1 2 3 pound"))
        assertEquals("0", Parsers.keypadKeys("zero"))
    }
}
