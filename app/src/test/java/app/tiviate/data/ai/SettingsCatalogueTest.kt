package app.tiviate.data.ai

import app.tiviate.data.AppSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The assistant's settings list stays complete and every change it can make really changes the setting. */
@RunWith(RobolectricTestRunner::class)
class SettingsCatalogueTest {
    private val ids = SETTINGS_CATALOGUE.map { it.id }

    @Test
    fun everySettingsRowIsInTheList() {
        val screen = File("src/main/java/app/tiviate/ui/settings/SettingsScreen.kt").readText()
        val tags = Regex("""(?:ToggleRow|ValueRow|NavRow)\(\s*t\("[^\n]*?"(setting_\w+)"""").findAll(screen).map { it.groupValues[1] }.toSet()
        val missing = tags - ids.toSet()
        assertTrue("Run python tools/ai/settings_catalogue.py — missing: $missing", missing.isEmpty())
        assertEquals("one row per id", ids.size, ids.toSet().size)
    }

    @Test
    fun everyChangeWorksBothWays() {
        val base = AppSettings()
        CATALOGUE.forEach { info ->
            when (val c = info.change) {
                is Change.Switch -> {
                    assertTrue(info.id, c.get(c.set(base, true)))
                    assertTrue(info.id, !c.get(c.set(base, false)))
                }
                is Change.Choice -> {
                    assertTrue("${info.id} lists its value", c.choices.any { it.first == c.get(base) })
                    c.choices.forEach { (value, _) -> assertEquals(info.id, value, c.get(c.set(base, value))) }
                }
                null -> Unit
            }
        }
        assertTrue("most rows can be changed", CATALOGUE.count { it.change != null } > 125)
        // Rows with more to them, made changeable by hand (SettingsExtras.kt).
        listOf("setting_language", "setting_buffer", "setting_banner_timeout", "setting_guide_font_size", "setting_update_interval", "setting_loose_guide")
            .forEach { id -> assertTrue(id, CATALOGUE.first { it.id == id }.change != null) }
    }

    @Test
    fun thePinProfilesKeysAndTheAssistantItselfAreOpenOnly() {
        CATALOGUE.filter { it.section in setOf("Parental control", "Profiles", "API keys", "Sync", "AI assistant") }
            .forEach { assertNull("${it.id} must not be changed by the assistant", it.change) }
        assertNull(CATALOGUE.first { it.id == "setting_ai_changes" }.change)
        assertNull("subtitles by AI are the viewer's own switch", CATALOGUE.first { it.id == "setting_ai_subtitles" }.change)
    }

    @Test
    fun valuesCanBeGivenByTheirShownNames() {
        val size = SETTINGS_CATALOGUE.first { it.id == "setting_subtitle_size" }
        val larger = Assistant.apply(size, AppSettings(), "Large")!!
        assertEquals(app.tiviate.data.SubtitleSize.LARGE, larger.subtitleSize)
        assertEquals(app.tiviate.data.SubtitleSize.EXTRA_LARGE, Assistant.apply(size, AppSettings(), "extra_large")!!.subtitleSize)
        assertNull(Assistant.apply(size, AppSettings(), "huge"))
        val radar = SETTINGS_CATALOGUE.first { it.id == "setting_show_radar" }
        assertEquals(false, Assistant.apply(radar, AppSettings(), "off")!!.showRadar)
    }

    @Test
    fun theSystemPromptListsEverySettingOnce() {
        val prompt = Assistant.systemPrompt("a TV")
        CATALOGUE.forEach { assertTrue(it.id, prompt.contains("\n${it.id} | ")) }
        assertTrue(prompt.contains("open only"))
    }

    /** Report 321: Groq's free plan takes 8000 tokens a minute; asked again, the short list leaves room for the tools and the question. */
    @Test
    fun theShortPromptNamesEverySettingInLessSpace() {
        val full = Assistant.systemPrompt("a TV")
        val short = Assistant.systemPrompt("a TV", compact = true)
        CATALOGUE.forEach { assertTrue(it.id, short.contains("\n${it.id} | ${it.label}\n")) }
        assertTrue("${short.length} of ${full.length}", short.length < full.length * 0.75)
        assertTrue(full.contains("\nSettings (id | name | where | values):\n"))
        assertTrue(Assistant.tooLarge(AiException(AiException.Kind.CREDIT, "Request too large for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Requested 8473, please reduce your message size and try again.")))
        assertTrue(!Assistant.tooLarge(AiException(AiException.Kind.CREDIT, "Insufficient credits. This account never purchased credits.")))
    }

    @Test
    fun logLinesLoseTheirServers() {
        val line = "12-21 09:04 Player: http://mns4k.xyz:8080/live.php?x=1 failed; 213.137.84.198:8087 and portal.example.com:8080 too"
        val clean = Assistant.withoutServers(line)
        assertTrue(clean, "mns4k" !in clean && "213.137" !in clean && "portal.example" !in clean)
        assertTrue(clean, clean.contains("Player:"))
    }

    @Test
    fun everyToolHasAValidSchema() {
        Assistant.TOOLS.forEach { tool ->
            assertEquals(tool.name, "object", tool.schema.getString("type"))
            val props = tool.schema.getJSONObject("properties")
            val required = tool.schema.getJSONArray("required")
            (0 until required.length()).forEach { assertTrue("${tool.name}: ${required.getString(it)}", props.has(required.getString(it))) }
        }
        assertEquals(Assistant.TOOLS.size, Assistant.TOOLS.map { it.name }.toSet().size)
    }

    @Test
    fun subtitleSyncToolSchemaIsOptionalWithScopeEnum() {
        val sync = Assistant.TOOLS.first { it.name == "subtitle_sync" }
        val props = sync.schema.getJSONObject("properties")
        val required = sync.schema.getJSONArray("required")
        assertEquals(0, required.length())
        assertEquals("integer", props.getJSONObject("offset_ms").getString("type"))
        assertEquals("integer", props.getJSONObject("delta_ms").getString("type"))
        val scope = props.getJSONObject("scope")
        assertEquals("string", scope.getString("type"))
        val values = scope.getJSONArray("enum")
        assertEquals(listOf("current", "all"), (0 until values.length()).map { values.getString(it) })
    }
}
