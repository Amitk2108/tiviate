package app.tiviate.data.backup

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.ChannelSort
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.CustomGroupEntity
import app.tiviate.data.db.CustomGroupMemberEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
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
import java.io.File

@RunWith(AndroidJUnit4::class)
class BackupTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun newDb() = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private fun newSettings() = SettingsStore.forFile(File(context.filesDir, "backup-test-${System.nanoTime()}.preferences_pb"))
    private val source = newDb()
    private val target = newDb()

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    /** What the provider's playlist holds: the same two channels on every load. */
    private fun channels(pid: Long) = listOf("A", "B").mapIndexed { i, k ->
        ChannelEntity(
            playlistId = pid, stableKey = k, number = i + 1, name = "Channel $k", groupName = "News", logoUrl = null,
            streamUrl = "http://h/$k.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = i, syncStamp = 1, originalName = "Channel $k",
        )
    }

    @Test
    fun everythingTheViewerSetUpComesBackOnAnEmptyTv() = runBlocking {
        // A TV with a playlist (and its login), favourites, an own group, a hidden and a renamed channel,
        // a manual guide link and some settings.
        val pid = source.playlists().insert(
            PlaylistEntity(name = "My IPTV", type = PlaylistType.XTREAM, url = null, xtreamServer = "http://s", xtreamUser = "u", xtreamPass = "p"),
        )
        source.channels().insertAll(channels(pid))
        val b = source.channels().byKey(pid, "B")!!
        source.channels().setHidden(pid, listOf("A"), true)
        source.channels().setName(b.id, "My B", renamed = true)
        source.channels().setEpgOverride(b.id, "9:b.in", null)
        source.favorites().toggle(pid, "B", nowMs = 5)
        val gid = source.organise().insertCustomGroup(CustomGroupEntity(playlistId = pid, name = "Kids", position = 0))
        source.organise().addMembers(listOf(CustomGroupMemberEntity(gid, "A", 0)))
        source.epg().insertSource(EpgSourceEntity(url = "http://g/guide.xml", name = "Extra guide", origin = EpgOrigin.MANUAL, priority = 0))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, channelSort = ChannelSort.NAME, zoomPercent = 120, hiddenOptionCards = setOf("option_stats")) }

        val json = Backup(source, settings, "0.1.0").toJson(nowMs = 42)
        assertEquals("Tiviate", JSONObject(json).getString("app"))

        val restored = newSettings()
        var reloaded = emptyList<Long>()
        Backup(target, restored, "0.1.0").restore(json) { id ->
            reloaded = reloaded + id
            target.channels().insertAll(channels(id)) // what the real sync does: channels come back from the provider
        }

        assertEquals(listOf(pid), reloaded)
        val p = target.playlists().get(pid)!!
        assertEquals("My IPTV" to "p", p.name to p.xtreamPass)
        assertTrue("hidden channel stays hidden", target.channels().byKey(pid, "A")!!.hidden)
        val rb = target.channels().byKey(pid, "B")!!
        assertEquals("My B", rb.name)
        assertEquals("9:b.in", rb.epgOverride)
        assertEquals(setOf("B"), target.favorites().observeKeys(pid).first().toSet())
        assertEquals("Kids", target.organise().customGroups(pid).first().single().name)
        assertEquals(listOf("A"), target.organise().memberKeys(gid))
        assertEquals(listOf("Extra guide"), target.epg().observeSources().first().map { it.name })
        val s = restored.settings.first()
        assertEquals(pid, s.activePlaylistId)
        assertEquals(ChannelSort.NAME, s.channelSort)
        assertEquals(120, s.zoomPercent)
        assertEquals(setOf("option_stats"), s.hiddenOptionCards)
    }

    /** Moving to the renamed app on Google Play (owner, 8 Dec 2026): films' progress, watched marks and each title's choices come too. */
    /** One app under three names (Tiviate on GitHub, TVphile on Google Play, Couchwave TV before): each one's backup restores in the other. */
    @Test
    fun aBackupFromTheAppsOtherNamesRestores() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "From Play", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        for (name in listOf("TVphile", "Couchwave", "Tiviate")) {
            val json = JSONObject(Backup(source, newSettings(), "1.0.0").toJson()).put("app", name).toString()
            val into = newDb()
            Backup(into, newSettings(), "0.8.6").restore(json) {}
            assertEquals(name, "From Play", into.playlists().get(pid)!!.name)
            into.close()
        }
        assertTrue("another app's backup is refused", runCatching {
            Backup(newDb(), newSettings(), "0.8.6").restore(JSONObject(Backup(source, newSettings(), "1.0.0").toJson()).put("app", "Other").toString()) {}
        }.isFailure)
    }

    @Test
    fun filmProgressWatchedMarksAndTitleChoicesComeBack() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "VOD", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        source.openHelper.writableDatabase.run {
            execSQL("INSERT INTO watch_progress (playlistId, itemKey, title, poster, positionMs, durationMs, updatedAt, finished) VALUES ($pid, 'movie:7', 'Film', NULL, 600000, 5400000, 1, 0)")
            execSQL("INSERT INTO vod_mark (playlistId, itemKey, kind, addedAt) VALUES ($pid, 'movie:7', 1, 2)")
            execSQL("INSERT INTO title_pref (playlistId, titleKey, audioLang, textLang) VALUES ($pid, 'movie:7', 'tr', 'en')")
        }
        val json = Backup(source, newSettings(), "0.8.4").toJson(nowMs = 42)
        Backup(target, newSettings(), "0.8.4").restore(json) {}

        fun count(sql: String) = target.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }
        assertEquals("where the film was stopped", 1, count("SELECT COUNT(*) FROM watch_progress WHERE itemKey = 'movie:7' AND positionMs = 600000"))
        assertEquals("its mark", 1, count("SELECT COUNT(*) FROM vod_mark WHERE itemKey = 'movie:7'"))
        assertEquals("its audio and subtitle choice", 1, count("SELECT COUNT(*) FROM title_pref WHERE titleKey = 'movie:7' AND audioLang = 'tr' AND textLang = 'en'"))
    }

    /** GitHub #45: a restore cut short (the app closed, the provider slow) leaves its playlists to load at the next start. */
    @Test
    fun aRestoredPlaylistLoadsAgainWhenItsReloadDidNotFinish() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/l.m3u", lastSyncAt = 1_000))
        val json = Backup(source, newSettings(), "0.1.0").toJson(nowMs = 42)
        Backup(target, newSettings(), "0.1.0").restore(json) { throw java.io.IOException("provider unreachable") }
        assertEquals("not loaded yet, so the next start loads it", null, target.playlists().get(pid)!!.lastSyncAt)
    }

    @Test
    fun aBackupThatCantBeWrittenLeavesEverythingAsItWas() = runBlocking {
        val pid = target.playlists().insert(PlaylistEntity(name = "Mine", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        target.favorites().toggle(pid, "A", nowMs = 1)
        // A playlist row without its name (NOT NULL): the insert fails half-way through the restore.
        val broken = """{"app":"Tiviate","format":1,"tables":{"playlist":[{"id":7,"type":"M3U_URL"}]},"settings":{}}"""
        assertTrue(runCatching { Backup(target, newSettings(), "0.2.3").restore(broken) {} }.isFailure)
        assertEquals(listOf("Mine"), target.playlists().all().map { it.name })
        assertEquals(setOf("A"), target.favorites().observeKeys(pid).first().toSet())
    }

    @Test
    fun aBackupFromANewerVersionWithExtraColumnsStillRestores() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        val json = JSONObject(Backup(source, newSettings(), "0.2.3").toJson())
        json.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).put("someFutureColumn", 5)
        Backup(target, newSettings(), "0.2.3").restore(json.toString()) {}
        assertEquals("My IPTV", target.playlists().get(pid)!!.name)
    }

    @Test
    fun otherFilesAreRefused() = runBlocking {
        val r = runCatching { Backup(target, newSettings(), "0.1.0").restore("""{"app":"Other"}""") {} }
        assertTrue(r.isFailure)
    }
}
