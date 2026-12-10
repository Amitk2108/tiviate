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
}
