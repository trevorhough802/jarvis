package app.jarvis.assistant.ai

/** Works out which AI service an API key belongs to from how it starts, so a pasted key always
 *  lands in the right place, whichever AI happens to be selected. */
object KeyKind {
    fun detect(key: String): String? {
        val k = key.trim()
        return when {
            k.startsWith("sk-ant-") -> "anthropic"
            k.startsWith("sk-or-") -> null // OpenRouter, no longer used
            k.startsWith("gsk_") -> "groq"
            k.startsWith("AIza") -> "gemini"
            k.startsWith("sk-") -> "openai"
            else -> null
        }
    }
}
