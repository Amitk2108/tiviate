package app.tiviate.core.meta

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntroDbTest {

    @Test
    fun segmentsAreReadInMsElseSecondsAndEmptyOnesAreNull() {
        val body = """{"imdb_id":"tt0903747","media_type":"tv","season":1,"episode":1,
            "intro":{"start_sec":30,"end_sec":95,"start_ms":30500,"end_ms":95250,"confidence":1},
            "recap":{"start_sec":0,"end_sec":28},
            "outro":null,"post_credits":null,"no_intro":false}"""
        val s = IntroDbJson.segments(Buffer().writeUtf8(body))
        assertEquals(Segment(30_500, 95_250), s.intro)
        assertEquals(Segment(0, 28_000), s.recap)
        assertNull(s.outro)
    }

    @Test
    fun aSegmentEndingBeforeItStartsIsIgnored() {
        val s = IntroDbJson.segments(Buffer().writeUtf8("""{"intro":{"start_ms":9000,"end_ms":4000},"outro":{"start_ms":"100"}}"""))
        assertNull(s.intro)
        assertNull(s.outro)
    }

    private val db = EpisodeSegments(intro = Segment(60_000, 120_000), recap = Segment(0, 40_000), outro = Segment(2_500_000, 2_580_000))

    @Test
    fun eachPartIsOfferedWhileItPlays() {
        assertEquals(SkipOffer(SkipKind.RECAP, 40_000), skipOffer(5_000, null, db))
        assertNull(skipOffer(50_000, null, db))
        assertEquals(SkipOffer(SkipKind.INTRO, 120_000), skipOffer(60_000, null, db))
        assertNull(skipOffer(119_500, null, db)) // a second before the end it goes away
        assertNull(skipOffer(2_499_999, null, db))
        assertEquals(SkipOffer(SkipKind.CREDITS, 2_580_000), skipOffer(2_500_000, null, db))
        assertNull(skipOffer(2_580_000, null, db))
    }

    @Test
    fun theViewersOwnIntroEndWinsOverIntroDb() {
        assertEquals(SkipOffer(SkipKind.INTRO, 90_000), skipOffer(5_000, 90_000, db))
        assertNull(skipOffer(100_000, 90_000, db)) // IntroDB's intro is not offered after the viewer's
        assertEquals(SkipOffer(SkipKind.INTRO, 90_000), skipOffer(1_000, 90_000, null))
        assertNull(skipOffer(1_000, null, null))
    }
}
