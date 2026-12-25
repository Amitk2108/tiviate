package app.tiviate.data.update

import app.tiviate.data.SettingsStore
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "What's new": once after an update, never on a fresh install or when turned off; the asset reads. */
@RunWith(RobolectricTestRunner::class)
class WhatsNewTest {
    @Test
    fun shownOnceAfterAnUpdateOnly() {
        assertTrue("an update", WhatsNew.due(seen = 78, current = 79, updated = true, enabled = true))
        assertTrue("the first version with it, over an older install", WhatsNew.due(seen = 0, current = 79, updated = true, enabled = true))
        assertFalse("a fresh install", WhatsNew.due(seen = 0, current = 79, updated = false, enabled = true))
        assertFalse("seen already", WhatsNew.due(seen = 79, current = 79, updated = true, enabled = true))
        assertFalse("a downgrade", WhatsNew.due(seen = 80, current = 79, updated = true, enabled = true))
        assertFalse("turned off", WhatsNew.due(seen = 78, current = 79, updated = true, enabled = false))
        assertTrue("which version was seen stays on each device", SettingsStore.deviceOnly("seen_version_code"))
    }

    @Test
    fun itemsComeForTheVersionAsked() {
        val json = """{"1.0": [{"title": "A", "text": "one"}, {"title": "B"}], "0.9": [{"title": "Old"}]}"""
        assertEquals(listOf(WhatsNew.Item("A", "one"), WhatsNew.Item("B", "")), WhatsNew.items(json, "1.0"))
        assertTrue(WhatsNew.items(json, "2.0").isEmpty())
        assertTrue("broken file", WhatsNew.items("{", "1.0").isEmpty())
        assertEquals("the Play build's own numbers: the newest", "A", WhatsNew.items(json, "1.4.0", newestIfMissing = true).first().title)
    }

    @Test
    fun theAssetReadsAndEachItemHasATitle() {
        val json = File("src/main/assets/${WhatsNew.ASSET}").readText()
        val root = JSONObject(json)
        assertTrue(root.length() > 0)
        root.keys().forEach { version -> assertTrue(version, WhatsNew.items(json, version).all { it.title.isNotBlank() }) }
    }
}
