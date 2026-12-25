package app.tiviate.core.match

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Providers' event channels (Reddit, flchamp89: a "live events" toggle in Sports). */
class EventChannelsTest {

    @Test
    fun eventGroupsAreFoundInManyNamings() {
        listOf("LIVE EVENTS", "USA | PPV", "Pay Per View", "UK: Events", "Eventos en vivo", "Événements", "DAZN Event").forEach {
            assertTrue(it, EventChannels.isEventGroup(it))
        }
        listOf("Sports", "Entertainment", "Eventual Movies", null).forEach { assertFalse("$it", EventChannels.isEventGroup(it)) }
    }

    @Test
    fun aChannelNamedAfterItsEventCounts() {
        listOf(
            "NFL 01 | Bears vs Packers 20:20 ET",
            "PPV 3: UFC 300 Pereira v Hill",
            "EVENT 12 - WWE Raw 8PM",
            "Formula 1 Grand Prix Brazil",
            "Live Event 2 : Real Madrid - Barcelona",
            "ES: Evento 1 | 21:00 Sevilla x Betis",
        ).forEach { assertTrue(it, EventChannels.isEvent(it)) }
    }

    @Test
    fun emptyAndPlaceholderEventChannelsDont() {
        listOf("PPV 07", "NFL 01", "EVENT 05 -- NO EVENT", "US: Live Event 4 HD", "PPV 2 (Off Air)", "Event 9: TBA", "Event 3 ---").forEach {
            assertFalse(it, EventChannels.isEvent(it))
        }
    }

    /** Sports → Choose a channel: a pick of such a channel is kept for that game only, as tomorrow it carries another. */
    @Test
    fun channelsRenamedForEachEventAreKnown() {
        listOf(
            "NFL 05: Saints @ Bengals 13:00" to null, "Live Event 4" to null, "PPV 12" to null, "NBA 03 - 25/12 Lakers v Celtics" to null,
            "Sport 1" to "USA | LIVE EVENTS", "Peacock 01: Arsenal v Man City (26th Dec)" to null,
        ).forEach { (name, group) -> assertTrue(name, EventChannels.renamedDaily(name, group)) }
        listOf("TSN 1", "Sky Sports Main Event", "ESPN 2 HD", "FanDuel Sports Ohio", "BBC One").forEach {
            assertFalse(it, EventChannels.renamedDaily(it, "CA | SPORTS"))
        }
    }
}
