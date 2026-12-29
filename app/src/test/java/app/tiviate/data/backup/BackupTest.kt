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

    /**
     * The move to the Google Play build on the same device (owner, 29 Dec 2026: "nothing lost, even the smallest setting"):
     * this device's own settings (AI key, sync code, sign-ins) and the small stores outside the settings come along; only
     * which version was last seen stays. A plain backup still leaves the device's own settings out.
     */
    @Test
    fun theMoveToTheOtherBuildCarriesEverySettingAndTheSmallStores() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://h/list.m3u"))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, aiKey = "sk-moved", seenVersionCode = 83, zoomPercent = 130) }
        context.getSharedPreferences("second_player", android.content.Context.MODE_PRIVATE).edit().putStringSet("channels", setOf("1:k:9")).apply()
        context.getSharedPreferences("track_picks", android.content.Context.MODE_PRIVATE).edit().putString("1:k:9", "audio=eng").apply()

        val plain = Backup(source, settings, "1.6.0").toJson()
        assertTrue("a plain backup leaves this device's AI key out", "sk-moved" !in plain)
        val move = Backup(source, settings, "1.6.0").toMoveJson(AppMove.prefsJson(context))

        // The other build: an empty app (its own prefs cleared), which last showed What's New for an older version.
        context.getSharedPreferences("second_player", android.content.Context.MODE_PRIVATE).edit().clear().apply()
        context.getSharedPreferences("track_picks", android.content.Context.MODE_PRIVATE).edit().clear().apply()
        val there = newSettings()
        there.update { it.copy(seenVersionCode = 80) }
        Backup(target, there, "1.6.0").restore(move) {}
        AppMove.restorePrefs(context, move)

        val s = there.settings.first()
        assertEquals("sk-moved", s.aiKey)
        assertEquals(130, s.zoomPercent)
        assertEquals("What's New is the new copy's own", 80, s.seenVersionCode)
        assertEquals(setOf("1:k:9"), context.getSharedPreferences("second_player", android.content.Context.MODE_PRIVATE).getStringSet("channels", null))
        assertEquals("audio=eng", context.getSharedPreferences("track_picks", android.content.Context.MODE_PRIVATE).getString("1:k:9", null))
        assertEquals("My IPTV", target.playlists().get(pid)?.name)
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
        source.organise().addMembers(listOf(CustomGroupMemberEntity(gid, pid, "A", 0)))
        source.epg().insertSource(EpgSourceEntity(url = "http://g/guide.xml", name = "Extra guide", origin = EpgOrigin.MANUAL, priority = 0))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, channelSort = ChannelSort.NAME, zoomPercent = 120, hiddenOptionCards = setOf("option_stats")) }

        val json = Backup(source, settings, "0.1.0").toJson(nowMs = 42)
        assertEquals("TVphile", JSONObject(json).getString("app")) // one name for both builds since 1.6.0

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
        assertEquals("Kids", target.organise().customGroups().first().single().name)
        assertEquals(listOf(pid to "A"), target.organise().members(gid).map { it.playlistId to it.stableKey })
        assertEquals(listOf("Extra guide"), target.epg().observeSources().first().map { it.name })
        val s = restored.settings.first()
        assertEquals(pid, s.activePlaylistId)
        assertEquals(ChannelSort.NAME, s.channelSort)
        assertEquals(120, s.zoomPercent)
        assertEquals(setOf("option_stats"), s.hiddenOptionCards)
    }

    /** Moving to the renamed app on Google Play (owner, 8 Dec 2026): films' progress, watched marks and each title's choices come too. */
    /** Sync between devices: a device's own sync setup (and its password) never leaves it, in backups or synced setups. */
    @Test
    fun backupsAndSyncedSetupsLeaveOutThisDevicesSyncSettings() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://x/list.m3u", lastSyncAt = 77))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, syncMode = "webdav", syncWebdavPass = "secret", zoomPercent = 110) }
        val backup = Backup(source, settings, "1").toJson()
        val snapshot = Backup(source, settings, "1").snapshot()
        for (json in listOf(backup, snapshot)) {
            assertTrue(json, !json.contains("sync_webdav_pass") && !json.contains("secret") && !json.contains("sync_mode"))
            assertTrue("the viewer's own settings go", json.contains("zoom"))
        }
        assertTrue("a refresh time isn't a change", !JSONObject(snapshot).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).has("lastSyncAt"))
    }

    /** Sync with the same playlists on both devices: the viewer's choices change, nothing reloads, this device's sync setup stays. */
    @Test
    fun aSyncedSetupWithTheSamePlaylistsChangesOnlyTheViewersChoices() = runBlocking {
        for (db in listOf(source, target)) {
            db.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
            db.channels().insertAll(channels(1))
        }
        target.channels().setHidden(1, listOf("B"), true) // hidden here, shown on the other device
        source.channels().setHidden(1, listOf("A"), true)
        source.favorites().toggle(1, "B", nowMs = 5)
        val theirs = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, zoomPercent = 130) } }
        val mine = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, syncMode = "webdav", syncWebdavUrl = "https://dav/x") } }

        var reloaded = 0
        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) { reloaded++ }

        assertEquals("the same playlists don't reload", 0, reloaded)
        assertEquals(setOf("B"), target.favorites().observeKeys(1).first().toSet())
        assertTrue(target.channels().byKey(1, "A")!!.hidden)
        assertTrue("shown again, as on the other device", !target.channels().byKey(1, "B")!!.hidden)
        val s = mine.settings.first()
        assertEquals(130, s.zoomPercent)
        assertEquals("webdav" to "https://dav/x", s.syncMode to s.syncWebdavUrl)
    }

    /** Where each device is (its last channel and group, its profile, its own folders) isn't synced: it would count as a change all the time. */
    @Test
    fun aSyncedSetupLeavesOutWhereThisDeviceIs() = runBlocking {
        for (db in listOf(source, target)) db.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        val theirs = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, lastGroup = "Sports", lastChannelKey = "A", activeProfileId = 2, zoomPercent = 130) } }
        val mine = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, lastGroup = "News", lastChannelKey = "B", activeProfileId = 1) } }
        val snapshot = Backup(source, theirs, "1").snapshot()
        assertTrue(snapshot, !snapshot.contains("last_group") && !snapshot.contains("last_channel_key") && !snapshot.contains("active_profile"))
        assertTrue("a backup still keeps them", Backup(source, theirs, "1").toJson().contains("last_group"))
        Backup(target, mine, "1").applySync(snapshot) {}
        val s = mine.settings.first()
        assertEquals(130, s.zoomPercent)
        assertEquals(Triple("News", "B", 1L), Triple(s.lastGroup, s.lastChannelKey, s.activeProfileId))
    }

    /** The whole way round with the real setup: this device sends, the other device adds a favourite, it arrives here. */
    @Test
    fun aFavouriteAddedOnTheOtherDeviceArrivesThroughSync() = runBlocking {
        source.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        source.channels().insertAll(channels(1))
        val settings = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1) } }
        val side = object : SyncSide {
            val b = Backup(source, settings, "1")
            override suspend fun snapshot() = b.snapshot()
            override suspend fun apply(json: String) = b.applySync(json) {}
            override suspend fun isEmpty() = false
        }
        val store = object : SyncStore {
            override val id = "mem"
            var json: String? = null
            override suspend fun read() = json
            override suspend fun write(json: String) { this.json = json }
        }
        val bases = object : SyncBases {
            val m = HashMap<String, Pair<String?, String?>>()
            override suspend fun get(storeId: String) = m[storeId] ?: (null to null)
            override suspend fun set(storeId: String, local: String?, remote: String?) { m[storeId] = local to remote }
        }
        val engine = SyncEngine(side, bases)
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
        val other = JSONObject(store.json!!)
        other.getJSONObject("tables").getJSONArray("favorite").put(JSONObject().put("playlistId", 1).put("stableKey", "B").put("addedAt", 5).put("position", 0))
        store.json = other.toString()
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(setOf("B"), source.favorites().observeKeys(1).first().toSet())
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
    }

    /** Other playlists on the other device: they come over and load, as in a restore. */
    @Test
    fun aSyncedSetupWithOtherPlaylistsLoadsThem() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "Theirs", type = PlaylistType.M3U_URL, url = "http://x/theirs.m3u"))
        target.playlists().insert(PlaylistEntity(name = "Mine", type = PlaylistType.M3U_URL, url = "http://x/mine.m3u"))
        val reloaded = ArrayList<Long>()
        Backup(target, newSettings(), "1").applySync(Backup(source, newSettings(), "1").snapshot()) { reloaded += it }
        assertEquals(listOf(pid), reloaded)
        assertEquals(listOf("Theirs"), target.playlists().all().map { it.name })
    }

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
            execSQL("INSERT INTO title_pref (playlistId, titleKey, audioLang, textLang, subtitleOffsetMs) VALUES ($pid, 'movie:7', 'tr', 'en', -1500)")
        }
        val settings = newSettings().also {
            it.update { s -> s.copy(subtitleOffsetMs = 400, channelSubtitleOffsets = mapOf("$pid:ch1" to -800, "$pid:k=v" to 2500)) }
        }
        val json = Backup(source, settings, "0.8.4").toJson(nowMs = 42)
        val restoredSettings = newSettings()
        Backup(target, restoredSettings, "0.8.4").restore(json) {}

        fun count(sql: String) = target.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }
        assertEquals("where the film was stopped", 1, count("SELECT COUNT(*) FROM watch_progress WHERE itemKey = 'movie:7' AND positionMs = 600000"))
        assertEquals("its mark", 1, count("SELECT COUNT(*) FROM vod_mark WHERE itemKey = 'movie:7'"))
        assertEquals("its audio, subtitle and sync choice", 1, count("SELECT COUNT(*) FROM title_pref WHERE titleKey = 'movie:7' AND audioLang = 'tr' AND textLang = 'en' AND subtitleOffsetMs = -1500"))
        val rs = restoredSettings.settings.first()
        assertEquals(400, rs.subtitleOffsetMs)
        assertEquals(mapOf("$pid:ch1" to -800, "$pid:k=v" to 2500), rs.channelSubtitleOffsets)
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

    /** Own groups across playlists: each member's playlist comes back, and older backups' members join their group's playlist. */
    @Test
    fun ownGroupsAcrossPlaylistsComeBackAndOlderBackupsStillRestore() = runBlocking {
        val a = source.playlists().insert(PlaylistEntity(name = "A", type = PlaylistType.M3U_URL, url = "http://x/a.m3u"))
        val b = source.playlists().insert(PlaylistEntity(name = "B", type = PlaylistType.M3U_URL, url = "http://x/b.m3u"))
        val gid = source.organise().insertCustomGroup(CustomGroupEntity(playlistId = a, name = "Sport"))
        source.organise().addMembers(listOf(CustomGroupMemberEntity(gid, a, "A", 0), CustomGroupMemberEntity(gid, b, "A", 1), CustomGroupMemberEntity(gid, b, "B", 2)))
        val json = Backup(source, newSettings(), "1").toJson()
        Backup(target, newSettings(), "1").restore(json) {}
        assertEquals(listOf(a to "A", b to "A", b to "B"), target.organise().members(gid).map { it.playlistId to it.stableKey })

        // A backup made before: members without a playlist, and one of a group that is gone.
        val old = JSONObject(json)
        val members = org.json.JSONArray()
            .put(JSONObject().put("groupId", gid).put("stableKey", "B").put("position", 0))
            .put(JSONObject().put("groupId", 999).put("stableKey", "X").put("position", 0))
        old.getJSONObject("tables").put("custom_group_member", members)
        val fresh = newDb()
        try {
            Backup(fresh, newSettings(), "1").restore(old.toString()) {}
            assertEquals(listOf(a to "B"), fresh.organise().members(gid).map { it.playlistId to it.stableKey })
        } finally {
            fresh.close()
        }
    }

    /** Sync carries an own group's channels of several playlists, as each device sees them. */
    @Test
    fun aSyncedSetupCarriesOwnGroupsAcrossPlaylists() = runBlocking {
        for (db in listOf(source, target)) {
            db.playlists().insert(PlaylistEntity(id = 1, name = "A", type = PlaylistType.M3U_URL, url = "http://x/a.m3u"))
            db.playlists().insert(PlaylistEntity(id = 2, name = "B", type = PlaylistType.M3U_URL, url = "http://x/b.m3u"))
        }
        val gid = source.organise().insertCustomGroup(CustomGroupEntity(playlistId = 1, name = "Sport"))
        source.organise().addMembers(listOf(CustomGroupMemberEntity(gid, 1, "A", 0), CustomGroupMemberEntity(gid, 2, "A", 1)))
        Backup(target, newSettings(), "1").applySync(Backup(source, newSettings(), "1").snapshot()) {}
        assertEquals(listOf("Sport"), target.organise().customGroups().first().map { it.name })
        assertEquals(listOf(1L to "A", 2L to "A"), target.organise().members(gid).map { it.playlistId to it.stableKey })
    }

    @Test
    fun otherFilesAreRefused() = runBlocking {
        val r = runCatching { Backup(target, newSettings(), "0.1.0").restore("""{"app":"Other"}""") {} }
        assertTrue(r.isFailure)
    }
}
