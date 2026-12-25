package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** GitHub #202 (Romerski): quality copies of one channel with different Xtream stream ids. */
class QualityFamilyTest {
    @Test
    fun theCopiesOfOneChannelShareAFamily() {
        val family = setOf("DAZN F1 4K", "DAZN F1 FHD", "DAZN F1 HD", "DAZN F1 SD", "DAZN F1", "DAZN F1 (1080p)", "DAZN F1 HEVC").map { QualityFamily.of(it) }.toSet()
        assertEquals(setOf("dazn f1"), family)
        assertEquals(QualityFamily.of("UK: Sky Sports Main Event UHD"), QualityFamily.of("UK: Sky Sports Main Event FHD"))
    }

    @Test
    fun otherChannelsStayApart() {
        assertNotEquals(QualityFamily.of("DE: Sport1 HD"), QualityFamily.of("TR: Sport1 HD"))
        assertNotEquals(QualityFamily.of("Sky Sport 1 HD"), QualityFamily.of("Sky Sport 2 HD"))
        assertNotEquals(QualityFamily.of("Canal+ HD"), QualityFamily.of("Canal HD"))
        assertNotEquals(QualityFamily.of("RTL HD"), QualityFamily.of("Super RTL HD"))
        assertNotEquals(QualityFamily.of("HDTV Info"), QualityFamily.of("TV Info"))
    }

    @Test
    fun theBetterPictureRanksHigher() {
        val names = listOf("DAZN F1 SD", "DAZN F1", "DAZN F1 HD", "DAZN F1 FHD", "DAZN F1 4K", "DAZN F1 8K")
        assertEquals(names, names.shuffled().sortedBy(QualityFamily::rank))
        assertEquals(QualityFamily.rank("Arte 1080i"), QualityFamily.rank("Arte FHD"))
        assertEquals(2, QualityFamily.rank("HDTV Info"))
    }
}
