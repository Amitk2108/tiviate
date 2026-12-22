package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Test

class NameEditorTest {

    @Test
    fun parseSplitsOnCommasAndPutsLongestFirst() {
        assertEquals(listOf("IN |", "UK:"), NameEditor.parse(" UK: , IN | ,, "))
        assertEquals(emptyList<String>(), NameEditor.parse(null))
        assertEquals(emptyList<String>(), NameEditor.parse("  ,  "))
    }

    @Test
    fun cleanRemovesOnePrefixAndOneSuffixIgnoringCase() {
        val prefixes = NameEditor.parse("UK:, IN |")
        val suffixes = NameEditor.parse("| FHD, HEVC")
        assertEquals("BBC One", NameEditor.clean("UK: BBC One | FHD", prefixes, suffixes))
        assertEquals("Star Plus", NameEditor.clean("in | Star Plus hevc", prefixes, suffixes))
        assertEquals("CNN", NameEditor.clean("CNN", prefixes, suffixes))
    }

    @Test
    fun longerPrefixWinsOverItsShorterStart() {
        val prefixes = NameEditor.parse("UK, UK:")
        assertEquals("Sky News", NameEditor.clean("UK: Sky News", prefixes, emptyList()))
    }

    @Test
    fun neverLeavesAChannelWithoutAName() {
        assertEquals("HEVC", NameEditor.clean("HEVC", emptyList(), listOf("HEVC")))
        assertEquals("UK:", NameEditor.clean(" UK: ", listOf("UK:"), emptyList()))
    }

    @Test
    fun noListsKeepsTheNameUntouched() {
        assertEquals("  Odd  Name ", NameEditor.clean("  Odd  Name ", emptyList(), emptyList()))
    }

    /** imd-tv idea (0.7.4): styled letters become plain ones, decorations go. */
    @Test
    fun plainLettersReplaceStyledOnes() {
        assertEquals("VIP Sky Sports RAW", NameEditor.plain("ⓋⒾⓅ Sky Sports ᴿᴬᵂ ◉"))
        assertEquals("HBO HD", NameEditor.plain("ＨＢＯ 𝐇𝐃"))
        assertEquals("BBC One", NameEditor.plain("BBC One"))
        assertEquals("Canal+ Sport 2", NameEditor.plain("★ Canal+ Sport 2 ★"))
    }

    @Test
    fun separatorRowsAreRecognised() {
        listOf("##### UK SPORTS #####", "★★★ NEWS ★★★", "------------", "=== VIP ===", "▬▬▬ 4K ▬▬▬").forEach {
            org.junit.Assert.assertTrue(it, NameEditor.isSeparator(it))
        }
        listOf("BBC One", "Sky Sports #1", "#1 Music", "E!", "News 24 -").forEach {
            org.junit.Assert.assertFalse(it, NameEditor.isSeparator(it))
        }
    }

    @Test
    fun prefixesAndSuffixesMatchWhateverTheSpacesAndWithTidierNames() {
        // Report 314: "it doesn't let you apply on prefix nor suffix".
        val pre = NameEditor.parse("UK:, IN |")
        val suf = NameEditor.parse("| FHD, HEVC")
        assertEquals("BBC One", NameEditor.clean("UK : BBC One | FHD", pre, suf))
        assertEquals("Star Plus", NameEditor.clean("IN|Star Plus HEVC", pre, suf))
        assertEquals("BBC One", NameEditor.clean("UK: BBC One | FHD", pre, suf, plain = true))
        assertEquals("Sky", NameEditor.clean("Sky", pre, suf, plain = true))
        assertEquals("only the prefix: the name stays", "UK:", NameEditor.clean("UK:", pre, suf))
    }
}
