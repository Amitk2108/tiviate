package app.tiviate.core.match

import app.tiviate.core.xmltv.XmltvChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NameNormalizerTest {

    @Test
    fun stripsCountryPrefixAndQualityTags() {
        assertEquals("cnn", NameNormalizer.normalize("US: CNN HD"))
        assertEquals("bbc one", NameNormalizer.normalize("UK | BBC One FHD"))
        assertEquals("sky sports 1", NameNormalizer.normalize("Sky Sports 1 (4K) HEVC"))
        assertEquals("espn", NameNormalizer.normalize("ESPN 50fps"))
        assertEquals("ca va", NameNormalizer.normalize("  Ça   Va! "))
        assertEquals("colors", NameNormalizer.normalize("Colors HD"))
        assertEquals("star sports 1 hindi", NameNormalizer.normalize("Star Sports 1 Hindi SD"))
    }

    /** GitHub issue #4: every Cyrillic "… HD" name became "hd". */
    @Test
    fun keepsLettersOfEveryAlphabet() {
        assertEquals("нтв", NameNormalizer.normalize("НТВ HD"))
        assertEquals("первыи канал", NameNormalizer.normalize("Первый канал HD"))
        assertEquals("ert world", NameNormalizer.normalize("ERT World"))
        assertEquals("ελληνικα", NameNormalizer.normalize("Ελληνικά"))
    }

    @Test
    fun keepsShortNamesThatLookLikePrefixes() {
        assertEquals("abc", NameNormalizer.normalize("ABC"))
        assertEquals("tv 5", NameNormalizer.normalize("TV-5"))
    }

    @Test
    fun wordsAndCountryKeepTheNameAsWritten() {
        assertEquals(listOf("BBC", "One"), NameNormalizer.words("UK: BBC One FHD"))
        assertEquals(listOf("Ça", "Va"), NameNormalizer.words("Ça Va HD"))
        assertEquals("nothing but a quality tag: keep it", listOf("HD"), NameNormalizer.words("HD"))
        assertEquals(emptyList<String>(), NameNormalizer.words("---"))
        assertEquals("uk", NameNormalizer.country("UK | BBC One"))
        assertEquals("usa", NameNormalizer.country("USA - CNN"))
        assertNull(NameNormalizer.country("BBC One"))
    }
}

class ChannelMatchTest {

    private fun ids(tvgId: String?, guideId: String?, name: String) = ChannelMatch.Ids(tvgId, guideId, name)

    @Test
    fun sameTvgIdThenGuideChannelThenName() {
        assertEquals(0, ChannelMatch.rank(ids("BBC1.uk", null, "BBC One"), ids(" bbc1.UK ", null, "BBC 1")))
        assertEquals(1, ChannelMatch.rank(ids(null, "bbc1.uk", "X"), ids("BBC1.UK", null, "Y")))
        assertEquals(2, ChannelMatch.rank(ids(null, null, "UK: BBC One FHD"), ids(null, null, "BBC One")))
    }

    @Test
    fun otherCountriesNumbersPlaceholdersAndVariantsAreNotTheSame() {
        assertNull(ChannelMatch.rank(ids(null, null, "UK: Eurosport 1"), ids(null, null, "DE: Eurosport 1")))
        assertNull("numeric ids repeat across providers", ChannelMatch.rank(ids("1346", null, "Alpha"), ids("1346", null, "Beta")))
        assertNull(ChannelMatch.rank(ids("none", null, "Alpha"), ids("none", null, "Beta")))
        assertNull(ChannelMatch.rank(ids("N/A", null, "Alpha"), ids("N/A", null, "Beta")))
        assertNull(ChannelMatch.rank(ids(null, null, "BBC One"), ids(null, null, "BBC One Scotland")))
        assertNull(ChannelMatch.rank(ids(null, null, "BBC One"), ids(null, null, "BBC One +1")))
        assertNull(ChannelMatch.usable("  "))
        assertEquals("bbc1.uk", ChannelMatch.usable(" BBC1.uk "))
    }
}

class EpgMatcherTest {

    private fun ch(id: String, vararg names: String) = XmltvChannel(id, names.toList(), null)

    @Test
    fun matchPrefersTvgIdCaseInsensitive() {
        val m = EpgMatcher()
        m.add(1, 0, ch("CNN.us", "Something Else"))
        m.add(1, 0, ch("other", "CNN"))
        assertEquals(EpgRef(1, "CNN.us"), m.match("cnn.US", listOf("CNN")))
    }

    /** GitHub #114: iptv-org's playlists add the feed to the id ("arte.de@SD"); guides write "ARTE.de". */
    @Test
    fun aTvgIdWithAFeedFindsTheGuideWithout() {
        val m = EpgMatcher()
        m.add(1, 0, ch("ARTE.de", "DE - ARTE"))
        m.add(2, 0, ch("zdf.de@HD", "ZDF"))
        m.add(2, 0, ch("zdf.de", "ZDF"))
        assertEquals(EpgRef(1, "ARTE.de"), m.match("arte.de@SD", listOf("arte (Germany) (720p) [Geo-blocked]")))
        assertEquals("the exact id first", EpgRef(2, "zdf.de"), m.match("zdf.de", emptyList()))
        assertEquals(EpgRef(2, "zdf.de@HD"), m.match("ZDF.de@HD", emptyList()))
        m.add(3, 0, ch("kika.de@SD", "KiKA"))
        assertEquals(EpgRef(3, "kika.de@SD"), m.match("kika.de", emptyList()))
        assertEquals(null, m.match("@SD", emptyList()))
    }

    @Test
    fun matchFallsBackToNormalizedDisplayName() {
        val m = EpgMatcher()
        m.add(2, 0, ch("1346", "Sonic Marathi"))
        assertEquals(EpgRef(2, "1346"), m.match("unknown-id", listOf("IN: Sonic Marathi HD")))
        assertEquals(EpgRef(2, "1346"), m.match(null, listOf("sonic marathi")))
    }

    @Test
    fun cyrillicNamesFindTheirOwnChannel() {
        val m = EpgMatcher()
        m.add(1, 0, ch("perviy", "Первый канал HD"))
        m.add(1, 0, ch("ntv", "НТВ"))
        assertEquals(EpgRef(1, "ntv"), m.match(null, listOf("НТВ HD")))
        assertNull(m.match(null, listOf("Россия 1 HD")))
    }

    @Test
    fun lowerPriorityNumberWins() {
        val m = EpgMatcher()
        m.add(7, 1, ch("x", "News"))
        m.add(3, 0, ch("x", "News"))
        assertEquals(EpgRef(3, "x"), m.match("x", emptyList()))
        assertEquals(EpgRef(3, "x"), m.match(null, listOf("News")))
    }

    @Test
    fun noMatchReturnsNull() {
        val m = EpgMatcher()
        m.add(1, 0, ch("a", "Alpha"))
        assertNull(m.match("zzz", listOf("Beta")))
        assertNull(m.match(null, emptyList()))
    }

    /** GitHub issue #9: the playlist's "HBO 2" and the guide's "HBO2" are the same channel (and not "HBO2 (hr)"). */
    @Test
    fun aNumberWrittenWithOrWithoutASpaceStillMatches() {
        val m = EpgMatcher()
        m.add(1, 0, ch("54-hbo2", "HBO2"))
        m.add(1, 0, ch("1508-hbo2-hr", "HBO2 (hr)"))
        m.add(1, 0, ch("arena", "Arena Sport1"))
        assertEquals(EpgRef(1, "54-hbo2"), m.match(null, listOf("HBO 2")))
        assertEquals(EpgRef(1, "54-hbo2"), m.match(null, listOf("HBO 2 HD")))
        assertEquals(EpgRef(1, "arena"), m.match(null, listOf("Arena Sport 1")))
        assertNull("another channel", m.match(null, listOf("HBO 3")))
        assertEquals(NameNormalizer.guideKey("Sky Sports 1"), NameNormalizer.guideKey("Sky Sports1"))
        assertEquals("sky sports1", NameNormalizer.guideKey("UK: Sky Sports 1 HD"))
    }
}

class StableKeyAssignerTest {

    @Test
    fun stableKeyIgnoresUrlAndDisambiguatesDuplicates() {
        val a = StableKeyAssigner()
        assertEquals("x:12", a.keyFor(12, "ignored", "Name", "G"))
        val first = a.keyFor(null, "cnn.us", "CNN HD", "News")
        val second = a.keyFor(null, "cnn.us", "CNN HD", "News")
        assertEquals("t:cnn.us|cnn", first)
        assertEquals("t:cnn.us|cnn#2", second)
        assertEquals("n:bbc one|uk", a.keyFor(null, null, "BBC One", "UK"))
        assertNotEquals(a.keyFor(null, "same", "Alpha", null), a.keyFor(null, "same", "Beta", null))

        // Deterministic across runs fed the same sequence (resync)
        val b = StableKeyAssigner()
        b.keyFor(12, "ignored", "Name", "G")
        assertEquals(first, b.keyFor(null, "cnn.us", "CNN HD", "News"))
        assertEquals(second, b.keyFor(null, "cnn.us", "CNN HD", "News"))
    }

    /** Favourites hang on these keys: matching guide names better must not change them. */
    @Test
    fun keysOfNonLatinNamesStayAsTheyWere() {
        val k = StableKeyAssigner()
        assertEquals("n:hd|россия", k.keyFor(null, null, "НТВ HD", "Россия"))
        assertEquals("n:hd|россия#2", k.keyFor(null, null, "Первый канал HD", "Россия"))
        assertEquals("t:ntv|bbc one", k.keyFor(null, "ntv", "UK | BBC One FHD", null))
    }

    @Test
    fun repeatedXtreamIdsAreDisambiguated() {
        val a = StableKeyAssigner()
        assertEquals("x:5", a.keyFor(5, null, "A", null))
        assertEquals("x:5#2", a.keyFor(5, null, "A", null))
    }
}
