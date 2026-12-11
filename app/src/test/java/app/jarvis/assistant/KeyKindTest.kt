package app.jarvis.assistant

import app.jarvis.assistant.ai.KeyKind
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyKindTest {
    @Test fun detectsProviders() {
        assertEquals("anthropic", KeyKind.detect("sk-ant-api03-abc"))
        assertEquals("openrouter", KeyKind.detect(" sk-or-v1-abc "))
        assertEquals("groq", KeyKind.detect("gsk_abc"))
        assertEquals("gemini", KeyKind.detect("AIzaSyabc"))
        assertEquals("openai", KeyKind.detect("sk-proj-abc"))
        assertEquals(null, KeyKind.detect("hello"))
    }
}
