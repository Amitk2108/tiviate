package app.tiviate.data.ai

import app.tiviate.data.Labelled

/**
 * The AI services the assistant can use with the viewer's own key (owner, 21 Dec 2026: "all major ones"). Claude has
 * its own connector; every other one speaks the OpenAI chat format, at its own [address] (the viewer can change it, so
 * a moved or new service works without an update). Models come from the service's own list, except Claude's default.
 */
enum class AiService(override val english: String, val address: String?, val needsKey: Boolean = true, val keyPage: String? = null) : Labelled {
    OFF("Off", null, needsKey = false),
    CLAUDE("Claude (Anthropic)", "https://api.anthropic.com/v1", keyPage = "console.anthropic.com"),
    OPENAI("ChatGPT (OpenAI)", "https://api.openai.com/v1", keyPage = "platform.openai.com/api-keys"),
    GEMINI("Gemini (Google)", "https://generativelanguage.googleapis.com/v1beta/openai", keyPage = "aistudio.google.com/apikey"),
    GROK("Grok (xAI)", "https://api.x.ai/v1", keyPage = "console.x.ai"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", keyPage = "platform.deepseek.com"),
    QWEN("Qwen (Alibaba Cloud)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", keyPage = "modelstudio.console.alibabacloud.com"),
    KIMI("Kimi (Moonshot AI)", "https://api.moonshot.ai/v1", keyPage = "platform.moonshot.ai"),
    GLM("GLM (Z.ai)", "https://api.z.ai/api/paas/v4", keyPage = "z.ai"),
    MINIMAX("MiniMax", "https://api.minimax.io/v1", keyPage = "minimax.io"),
    MISTRAL("Mistral", "https://api.mistral.ai/v1", keyPage = "console.mistral.ai"),
    GROQ("Groq", "https://api.groq.com/openai/v1", keyPage = "console.groq.com/keys"),
    OPENROUTER("OpenRouter (many AIs, one key)", "https://openrouter.ai/api/v1", keyPage = "openrouter.ai/keys"),
    OLLAMA("Ollama on your computer", "http://192.168.1.2:11434/v1", needsKey = false),
    OTHER("Another service (OpenAI-compatible)", null, needsKey = false),
    ;

    val isClaude: Boolean get() = this == CLAUDE

    /** The model used until the viewer picks one from the service's list; Claude's is the current Opus. */
    val defaultModel: String? get() = if (this == CLAUDE) "claude-opus-5-5" else null

    companion object {
        /** Claude models offered without fetching the list, with what a question roughly costs. */
        val CLAUDE_MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")
    }
}

/** The model that turns speech into text for live subtitles: the viewer's choice, or the service's well-known one. */
fun speechModelFor(s: app.tiviate.data.AppSettings): String? = s.aiSpeechModel?.ifBlank { null } ?: when (s.aiService) {
    AiService.OPENAI -> "whisper-1"
    AiService.GROQ -> "whisper-large-v3-turbo"
    else -> null
}
