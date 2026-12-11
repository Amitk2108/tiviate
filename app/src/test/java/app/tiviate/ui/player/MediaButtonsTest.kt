package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaButtonsTest {
    /** GitHub #76: Android Auto hands the steering wheel's Next/Previous only to a session with a title. */
    @Test
    fun theTitleIsTheChannelsName() {
        assertEquals("BBC One", mediaTitle("BBC One"))
    }

    /** Before a channel plays, or with a nameless one, the session still needs a title: the app's name. */
    @Test
    fun noOrABlankNameFallsBackToTheAppsName() {
        assertEquals(app.tiviate.APP_NAME, mediaTitle(null))
        assertEquals(app.tiviate.APP_NAME, mediaTitle(""))
        assertEquals(app.tiviate.APP_NAME, mediaTitle("   "))
    }
}
