package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sports "Best quality first": a channel's quality as its name tells it. */
class QualityTagTest {

    @Test
    fun namesRankFrom4kDownToSd() {
        val names = listOf("UK: Sky Sports Main Event SD", "Sky Sports Main Event", "UK | Sky Sports Main Event HD", "Sky Sports Main Event FHD", "UK: Sky Sports Main Event 4K")
        assertEquals(
            listOf("UK: Sky Sports Main Event 4K", "Sky Sports Main Event FHD", "UK | Sky Sports Main Event HD", "Sky Sports Main Event", "UK: Sky Sports Main Event SD"),
            names.sortedByDescending(QualityTag::rank),
        )
    }

    @Test
    fun theUsualSpellingsCount() {
        assertEquals(QualityTag.rank("X 4K"), QualityTag.rank("X UHD"))
        assertEquals(QualityTag.rank("X 4K"), QualityTag.rank("X 2160p"))
        assertEquals(QualityTag.rank("X FHD"), QualityTag.rank("X 1080p"))
        assertEquals(QualityTag.rank("X FHD"), QualityTag.rank("X (FULL HD)"))
        assertEquals(QualityTag.rank("X HD"), QualityTag.rank("X 720p"))
        assertEquals(QualityTag.rank("X HD"), QualityTag.rank("X ᴴᴰ"))
        assertEquals(QualityTag.rank("X SD"), QualityTag.rank("X 576p"))
    }

    @Test
    fun onlyWholeTagsCount() {
        // "HD" inside a word, or "SD" inside "TSD", isn't a tag.
        assertEquals(QualityTag.rank("Plain"), QualityTag.rank("HDTV News"))
        assertEquals(QualityTag.rank("Plain"), QualityTag.rank("TSD Sport"))
        assertEquals(QualityTag.rank("Plain"), QualityTag.rank("Channel 4 Kids"))
    }
}
