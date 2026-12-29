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

    /** GitHub #202, Romerski's playlist after 0.9.28: bare heights, "HD 1080" and copy letters. */
    @Test
    fun heightsAndCopyLettersJoinTheFamily() {
        val dazn = listOf("Dazn F1 HD 1080", "Dazn F1 HD 1080 (B)", "Dazn F1 HD 1080 (C)", "Dazn F1 HD")
        assertEquals(setOf("dazn f1"), dazn.map { QualityFamily.of(it) }.toSet())
        assertEquals(listOf(4, 4, 4, 3), dazn.map(QualityFamily::rank))
        val laLiga = listOf("M. La Liga TV HD 1080 (B)", "M. La Liga TV HD 1080 (C)", "M. La Liga TV HD 1080 (D)", "M. La Liga TV HD")
        assertEquals(1, laLiga.map { QualityFamily.of(it) }.toSet().size)
        // A longer tag may mean another channel at another provider: it stays.
        assertNotEquals(QualityFamily.of("M. La Liga TV HD"), QualityFamily.of("M. La Liga TV HD 1080 (OR)"))
        // A number with no quality word beside it is the channel's own.
        assertNotEquals(QualityFamily.of("Channel 720"), QualityFamily.of("Channel 1080"))
        assertEquals(2, QualityFamily.rank("Channel 720"))
        assertEquals(5, QualityFamily.rank("Movies UHD 2160"))
    }

    @Test
    fun theChosenQualityFitsBestThenTheBestBelowThenTheNearestAbove() {
        fun pick(preferred: Int, vararg ranks: Int) = ranks.maxBy { QualityFamily.fit(it, preferred) }
        assertEquals(4, pick(4, 6, 5, 4, 3, 1))
        assertEquals(1, pick(3, 5, 4, 1))
        assertEquals(4, pick(3, 6, 5, 4))
        assertEquals(6, pick(6, 2, 6, 5))
    }
}
