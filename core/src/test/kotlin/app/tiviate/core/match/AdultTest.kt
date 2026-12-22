package app.tiviate.core.match

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Discussion #177: titles and groups for adults, by the markers IPTV lists use. */
class AdultTest {
    @Test
    fun titlesMarkedForAdults() {
        listOf("XXX Hot Night", "[18+] Some Film", "Film +18", "Porno Party", "Erotic Tales", "Эротика", "Порно фильм").forEach {
            assertTrue(it, Adult.title(it))
        }
        listOf("Sex Education", "The Adult Years", "1918", "Maxxxine Plus", "Adulting", "Expo 18", "Sexy Beast").forEach {
            assertFalse(it, Adult.title(it))
        }
    }

    @Test
    fun groupsForAdults() {
        listOf("XXX", "Adult", "For Adults", "ADULTS 18+", "Для взрослых", "Erwachsene", "VOD | Adulti").forEach { assertTrue(it, Adult.group(it)) }
        listOf("Adult Swim", "Young Adult", "Comedy", "Kids", null).forEach { assertFalse(it.toString(), Adult.group(it)) }
    }
}
