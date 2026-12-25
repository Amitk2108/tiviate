package app.tiviate.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reports 333–335 (Groq, no model chosen) and 331 (a retired Gemini model): the model taken from the service's list. */
class PickModelTest {
    @Test
    fun aGeneralChatModelNotSpeechOrSafety() {
        val groq = listOf("distil-whisper-large-v3-en", "llama-3.1-8b-instant", "llama-3.3-70b-versatile", "meta-llama/llama-guard-4-12b", "whisper-large-v3")
        assertEquals("llama-3.3-70b-versatile", pickModel(groq))
    }

    @Test
    fun geminiTakesAFlashModel() {
        val gemini = listOf("models/embedding-001", "models/gemini-2.5-flash-lite", "models/gemini-3.5-flash", "models/gemini-3.5-pro", "models/imagen-4")
        assertEquals("models/gemini-3.5-flash", pickModel(gemini))
    }

    /** Reports 388-393: a computer-use preview came first in Gemini's list and was taken. */
    @Test
    fun specialPurposeAndPreviewModelsLose() {
        val gemini = listOf(
            "models/gemini-2.5-computer-use-preview-10-2025", "models/gemini-2.5-flash", "models/gemini-2.5-flash-preview-09-2025",
            "models/gemini-2.5-pro", "models/gemini-live-2.5-flash",
        )
        assertEquals("models/gemini-2.5-flash", pickModel(gemini))
        assertEquals("models/gemini-2.5-pro", pickModel(listOf("models/gemini-2.5-computer-use-preview-10-2025", "models/gemini-2.5-pro")))
    }

    @Test
    fun theOneThatFailedIsLeftOut() {
        assertEquals("models/gemini-3.5-pro", pickModel(listOf("models/gemini-3.5-flash", "models/gemini-3.5-pro"), avoid = "models/gemini-3.5-flash"))
    }

    /** Reports 417, 423-428: Google retired gemini-2.5-* for new users, and 2.5-flash outscored the 3.x models. */
    @Test
    fun aNewerGenerationOfTheSameKindWins() {
        val gemini = listOf("models/gemini-2.5-flash", "models/gemini-2.5-pro", "models/gemini-3.5-flash-lite", "models/gemini-3.5-flash", "models/gemini-3.8-flash")
        assertEquals("models/gemini-3.8-flash", pickModel(gemini))
        assertEquals("models/gemini-3.5-flash", pickModel(gemini - "models/gemini-3.8-flash"))
    }

    @Test
    fun aModelsVersion() {
        assertEquals(3.5, modelVersion("models/gemini-3.5-flash"), 0.0)
        assertEquals(4.1, modelVersion("gpt-4.1-mini"), 0.0)
        assertEquals(4.0, modelVersion("gpt-4o-mini"), 0.0)
        assertEquals(3.3, modelVersion("llama-3.3-70b-versatile"), 0.0)
        assertEquals(2.5, modelVersion("qwen2.5-72b-instruct"), 0.0)
        assertEquals(0.0, modelVersion("mistral-small-2506"), 0.0)
        assertEquals(0.0, modelVersion("deepseek-chat"), 0.0)
    }

    /** The answers of reports 417, 424, 425 and 428, word for word. */
    @Test
    fun theModelAnAnswerNames() {
        assertEquals(
            "models/gemini-3.5-flash-lite",
            suggestedModel("This model models/gemini-2.5-flash is no longer available to new users. Please update your code to use models/gemini-3.5-flash-lite for the latest features and improvements. We recommend you to use the Interactions API (https://aistudio.google.com/"),
        )
        assertEquals("models/gemini-3.8-flash", suggestedModel("This model models/gemini-2.5-pro is no longer available to new users. Please update your code to use models/gemini-3.8-flash for the latest features."))
        assertNull(suggestedModel("This model is currently experiencing high demand. Please try again later."))
        assertNull(suggestedModel("We recommend you to use the Interactions API"))
        assertEquals(true, sameModel("gemini-3.8-flash", "models/gemini-3.8-flash"))
    }

    @Test
    fun nothingToChooseFrom() {
        assertNull(pickModel(listOf("whisper-1", "tts-1")))
        assertNull(pickModel(emptyList()))
    }

    /** GitHub #192: words typed narrow OpenRouter's long list. */
    @Test
    fun theFilterKeepsModelsWithEveryWord() {
        val all = listOf("deepseek/deepseek-chat:free", "deepseek/deepseek-r1", "meta-llama/llama-3.3-70b:free", "openai/gpt-5-mini")
        assertEquals(all, app.tiviate.ui.settings.filterModels(all, " "))
        assertEquals(listOf("deepseek/deepseek-chat:free", "meta-llama/llama-3.3-70b:free"), app.tiviate.ui.settings.filterModels(all, "FREE"))
        assertEquals(listOf("deepseek/deepseek-chat:free"), app.tiviate.ui.settings.filterModels(all, "deepseek, free"))
    }
}
