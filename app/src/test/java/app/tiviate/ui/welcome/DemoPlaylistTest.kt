package app.tiviate.ui.welcome

import app.tiviate.core.m3u.M3uEntry
import app.tiviate.core.m3u.M3uParser
import app.tiviate.data.PlaylistRepository
import java.io.File
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in demo playlist: the five Blender open movies, each over https, and openable from the app's assets. */
class DemoPlaylistTest {
    @Test
    fun theDemoHoldsTheOpenMoviesOverHttps() {
        val entries = ArrayList<M3uEntry>()
        val stats = File("src/main/assets/demo.m3u").source().buffer().use { M3uParser.parse(it) { e -> entries += e } }
        assertEquals(0, stats.skipped)
        assertEquals(listOf("Big Buck Bunny", "Elephants Dream", "Sintel", "Tears of Steel", "Cosmos Laundromat"), entries.map { it.name.substringBefore(" (") })
        entries.forEach {
            assertTrue(it.url, it.url.startsWith("https://"))
            assertTrue(it.name, it.groupTitle.orEmpty().contains("CC BY"))
        }
        assertEquals(PlaylistRepository.ASSET_PREFIX + "demo.m3u", PlaylistRepository.DEMO_URI)
    }
}
