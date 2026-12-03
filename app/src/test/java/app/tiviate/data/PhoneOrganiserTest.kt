package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Organise from your phone (Tevium idea, 0.7.4): the phone page's questions, answered from the TV's lists. */
@RunWith(AndroidJUnit4::class)
class PhoneOrganiserTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repo = ChannelRepository(db, clock = { 1_000L })
    private var backups = 0
    private var restored: String? = null

    @After
    fun tearDown() = db.close()

    private suspend fun organiser(): PhoneOrganiser {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("A" to "News", "B" to "Sports", "C" to "News", "D" to "Kids").mapIndexed { i, (n, g) ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = g, logoUrl = null, streamUrl = "s$n",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        return PhoneOrganiser(repo, pid, backup = { backups++; """{"app":"Tiviate"}""" }, restore = { restored = it })
    }

    private fun names(json: String, list: String, field: String = "name") =
        JSONObject(json).getJSONArray(list).let { a -> (0 until a.length()).map { a.getJSONObject(it).get(field).toString() } }

    @Test
    fun groupsCanBeHiddenRenamedAndMoved() = runBlocking {
        val o = organiser()
        assertEquals(listOf("News", "Sports", "Kids"), names(o.answer(mapOf("action" to "groups")), "groups"))
        o.answer(mapOf("action" to "hideGroup", "name" to "Sports", "hidden" to "1"))
        o.answer(mapOf("action" to "renameGroup", "name" to "Kids", "label" to "Children"))
        o.answer(mapOf("action" to "moveGroup", "name" to "Kids", "by" to "-1"))
        val groups = o.answer(mapOf("action" to "groups"))
        assertEquals(listOf("News", "Kids", "Sports"), names(groups, "groups"))
        assertEquals(listOf("false", "false", "true"), names(groups, "groups", "hidden"))
        assertEquals("Children", names(groups, "groups", "label")[1])
    }

    @Test
    fun channelsCanBeHiddenRenamedAndMadeFavourites() = runBlocking {
        val o = organiser()
        assertEquals(listOf("A", "C"), names(o.answer(mapOf("action" to "channels", "group" to "News")), "channels"))
        o.answer(mapOf("action" to "hideChannel", "key" to "C", "hidden" to "1"))
        o.answer(mapOf("action" to "renameChannel", "key" to "A", "name" to "Aurora"))
        o.answer(mapOf("action" to "favorite", "key" to "A"))
        val channels = o.answer(mapOf("action" to "channels", "group" to "News"))
        assertEquals("hidden ones stay listed, to show again", listOf("Aurora", "C"), names(channels, "channels"))
        assertEquals(listOf("false", "true"), names(channels, "channels", "hidden"))
        assertEquals(listOf("true", "false"), names(channels, "channels", "favorite"))
        assertEquals(setOf("A"), repo.favoriteKeys(1).first())
    }

    @Test
    fun aBackupGoesToThePhoneAndOneComesBack() = runBlocking {
        val o = organiser()
        assertEquals("Tiviate", JSONObject(o.answer(mapOf("action" to "backup"))).getString("app"))
        assertEquals(1, backups)
        assertTrue(JSONObject(o.answer(mapOf("action" to "restore", "json" to """{"app":"Tiviate","x":1}"""))).getBoolean("ok"))
        assertEquals("""{"app":"Tiviate","x":1}""", restored)
        assertTrue("anything else is refused", JSONObject(o.answer(mapOf("action" to "dropTables"))).has("error"))
    }

    /** imd-tv idea (0.7.4): a guide link typed on the phone is added; anything but a web link is refused. */
    @Test
    fun aGuideLinkFromThePhoneIsAdded() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        val added = ArrayList<String>()
        val o = PhoneOrganiser(repo, pid, backup = { "{}" }, restore = {}, addGuide = { added += it })
        assertTrue(JSONObject(o.answer(mapOf("action" to "addGuide", "url" to " https://epg.example/guide.xml.gz "))).getBoolean("ok"))
        assertTrue(JSONObject(o.answer(mapOf("action" to "addGuide", "url" to "file:///sdcard/x"))).has("error"))
        assertEquals(listOf("https://epg.example/guide.xml.gz"), added)
    }
}
