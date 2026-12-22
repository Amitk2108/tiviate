package app.tiviate

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Discussion #133: wide home-screen cards, the logo fitted inside (a wide logo no longer cut off by a square card). */
@RunWith(AndroidJUnit4::class)
class HomeCardsTest {
    @Test
    fun aCardIsWideWithOrWithoutALogo() {
        val wideLogo = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)
        listOf(HomeCards.card(wideLogo, "RTLZWEI"), HomeCards.card(null, "A channel without a logo")).forEach {
            assertEquals(640, it.width)
            assertEquals(360, it.height)
        }
    }

    @Test
    fun theAddressNamesOnlyAPlaylistAndAChannel() {
        val uri = HomeCards.uri("app.tiviate", 3, "k:12/ab")
        assertEquals("app.tiviate.cards", uri.authority)
        assertEquals(listOf("3", "k:12/ab"), uri.pathSegments)
    }
}
