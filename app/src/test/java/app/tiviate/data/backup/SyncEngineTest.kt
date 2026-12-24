package app.tiviate.data.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sync between devices: which way the setup goes, by what changed since the last sync. */
@RunWith(AndroidJUnit4::class)
class SyncEngineTest {

    private fun setup(favorites: String, createdAt: Long = 1, history: String = "h", lastGroup: String? = null) =
        JSONObject().put("app", "Tiviate").put("format", 1).put("createdAt", createdAt).put("version", "x")
            .put("tables", JSONObject().put("favorite", favorites).put("history", history))
            .put("settings", JSONObject().put("zoom", "100").apply { lastGroup?.let { put("group", it) } }).toString()

    private fun JSONObject.at(path: String): Any? = path.split('.').let { (a, b) -> getJSONObject(a).opt(b) }

    /** [roundTrip] changes what was applied, as a device that keeps some things its own way would. */
    private class Device(var json: String, var empty: Boolean = false, val roundTrip: (String) -> String = { it }) : SyncSide {
        var applied = 0
        override suspend fun snapshot() = json
        override suspend fun apply(json: String) { applied++; this.json = roundTrip(json); empty = false }
        override suspend fun isEmpty() = empty
    }

    private class Store(var json: String? = null) : SyncStore {
        override val id = "test"
        var writes = 0
        override suspend fun read() = json
        override suspend fun write(json: String) { writes++; this.json = json }
    }

    private class Bases : SyncBases {
        val map = HashMap<String, Pair<String?, String?>>()
        override suspend fun get(storeId: String) = map[storeId] ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) { map[storeId] = local to remote }
    }

    @Test
    fun theFirstDeviceSendsItsSetupAndTheSecondTakesIt() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        assertEquals(SyncResult.SENT, SyncEngine(tv, Bases()).sync(store))
        val phone = Device(setup("nothing yet"), empty = true)
        assertEquals("a new device takes the setup", SyncResult.RECEIVED, SyncEngine(phone, Bases()).sync(store))
        assertEquals(setup("a"), phone.json)
    }

    @Test
    fun onlyTheSideThatChangedGoesTheOtherWay() = runBlocking {
        val store = Store()
        val bases = Bases()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, bases)
        engine.sync(store)
        assertEquals("nothing changed", SyncResult.IN_SYNC, engine.sync(store))
        assertEquals("the time it was made doesn't count", SyncResult.IN_SYNC, SyncEngine(Device(setup("a", createdAt = 99)), bases).sync(store))

        tv.json = setup("a,b")
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(setup("a,b"), store.json)

        store.json = setup("a,b,c") // another device sent its change
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(setup("a,b,c"), tv.json)
        assertEquals(1, tv.applied)
    }

    @Test
    fun whenBothChangedTheDeviceYouSyncFromWins() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        tv.json = setup("tv's change")
        store.json = setup("phone's change")
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(setup("tv's change"), store.json)
    }

    /** A favourite added on the phone isn't lost because the TV changed something else (its history) meanwhile. */
    @Test
    fun changesToDifferentPartsOnEachDeviceAreBothKept() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        tv.json = setup("a", history = "tv watched")
        store.json = setup("a,phone's favourite", lastGroup = "Sports")
        assertEquals(SyncResult.MERGED, engine.sync(store))
        for (json in listOf(tv.json, store.json!!)) {
            val o = JSONObject(json)
            assertEquals("a,phone's favourite", o.at("tables.favorite"))
            assertEquals("tv watched", o.at("tables.history"))
            assertEquals("Sports", o.at("settings.group"))
        }
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
    }

    /** A setting removed on the other device is removed here too. */
    @Test
    fun aPartRemovedOnTheOtherDeviceIsRemovedHere() = runBlocking {
        val store = Store()
        val tv = Device(setup("a", lastGroup = "News"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        store.json = setup("a")
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertNull(JSONObject(tv.json).at("settings.group"))
    }

    /** What a device keeps its own way after taking a setup doesn't count as its change, or it would send back every time. */
    @Test
    fun whatADeviceKeepsItsOwnWayIsNotSentBackEveryTime() = runBlocking {
        val store = Store(setup("phone"))
        val tv = Device(setup("tv"), empty = true) { JSONObject(it).put("tables", JSONObject(it).getJSONObject("tables").put("history", "kept here")).toString() }
        val engine = SyncEngine(tv, Bases())
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
        assertEquals(0, store.writes)
    }

    /** GitHub #92: "Sync failed: check the connection and the login" said nothing of what went wrong. */
    @Test
    fun aFailedSyncSaysWhy() = runBlocking {
        val refusing = object : SyncStore {
            override val id = "lan:box"
            override suspend fun read(): String? { throw java.io.IOException("HTTP 403") }
            override suspend fun write(json: String) {}
        }
        var why: Throwable? = null
        assertEquals(SyncResult.FAILED, SyncEngine(Device(setup("tv")), Bases()).sync(refusing, onFailure = { why = it }))
        assertEquals(SyncProblem.WRONG_CODE, syncProblem(why!!))
        assertEquals(SyncProblem.UNREACHABLE, syncProblem(java.net.ConnectException("failed to connect to /192.168.1.5 (port 8723)")))
        assertEquals(SyncProblem.UNREACHABLE, syncProblem(java.net.SocketTimeoutException("timeout")))
        assertEquals(SyncProblem.OTHER, syncProblem(org.json.JSONException("bad")))
    }

    /** The other device refuses every code for a while after too many wrong ones: still a code problem, not "HTTP 429". */
    @Test
    fun aLockedDeviceIsAWrongCode() {
        assertEquals(SyncProblem.WRONG_CODE, syncProblem(java.io.IOException("HTTP 429")))
    }

    /** GitHub #104, Reddit (Jack2102, n8th8n): "Sync failed: NetworkOnMainThreadException": the other device's answer was read on the screen's thread. */
    @Test
    fun aSyncTalksToTheOtherDeviceOffTheMainThread() = runBlocking {
        var onMain: Boolean? = null
        val store = object : SyncStore {
            override val id = "lan:box"
            override suspend fun read(): String? { onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper(); return null }
            override suspend fun write(json: String) {}
        }
        SyncEngine(Device(setup("tv")), Bases()).sync(store)
        assertEquals(false, onMain)
    }

    /** GitHub #92: an IPv6 address made "http://fe80::1%wlan0:8723", which no request can use. */
    @Test
    fun theOtherDevicesAddressIsOneARequestCanUse() {
        val v4 = java.net.InetAddress.getByName("192.168.1.5")
        val v6 = java.net.InetAddress.getByName("fd00::5")
        assertEquals("http://192.168.1.5:8723", DeviceSyncManager.peerUrl(listOf(v6, v4), 8723))
        assertEquals("http://[fd00:0:0:0:0:0:0:5]:8723", DeviceSyncManager.peerUrl(listOf(v6), 8723))
        assertEquals(null, DeviceSyncManager.peerUrl(emptyList(), 8723))
    }

    @Test
    fun twoSetUpDevicesSyncingForTheFirstTimeAskWhichSetupToKeep() = runBlocking {
        val store = Store(setup("phone"))
        val tv = Device(setup("tv"))
        val engine = SyncEngine(tv, Bases())
        assertEquals(SyncResult.CHOOSE, engine.sync(store))
        assertEquals("nothing was overwritten", setup("phone"), store.json)
        assertEquals(SyncResult.RECEIVED, engine.sync(store, SyncDirection.TAKE))
        assertEquals(setup("phone"), tv.json)
        tv.json = setup("tv again")
        assertEquals(SyncResult.SENT, engine.sync(store, SyncDirection.SEND))
        assertEquals(setup("tv again"), store.json)
    }

    @Test
    fun aStoreThatFailsLeavesBothSidesAsTheyWere() = runBlocking {
        val broken = object : SyncStore {
            override val id = "broken"
            override suspend fun read(): String? = throw java.io.IOException("offline")
            override suspend fun write(json: String) = throw java.io.IOException("offline")
        }
        val tv = Device(setup("a"))
        val bases = Bases()
        assertEquals(SyncResult.FAILED, SyncEngine(tv, bases).sync(broken))
        assertEquals(setup("a"), tv.json)
        assertNull(bases.map["broken"])
    }

    /**
     * A phone that took the setup but can't load a playlist's channels (its login stayed on the TV, the default with a
     * sync code) has no channel choices. A change it then makes must not wipe the TV's renamed and renumbered channels.
     */
    @Test
    fun aPartOneDeviceKeepsItsOwnWayIsNotSentOverTheOthers() = runBlocking {
        val store = Store()
        fun withChannels(favourites: String, channels: String) = JSONObject(setup(favourites)).put("channels", channels).toString()
        val tv = Device(withChannels("a", "renamed"))
        val tvBases = Bases()
        SyncEngine(tv, tvBases).sync(store)
        val phone = Device(withChannels("x", ""), empty = true, roundTrip = { JSONObject(it).put("channels", "").toString() })
        val phoneBases = Bases()
        assertEquals(SyncResult.RECEIVED, SyncEngine(phone, phoneBases).sync(store))
        phone.json = JSONObject(phone.json).also { it.getJSONObject("tables").put("favorite", "b") }.toString()
        assertEquals(SyncResult.SENT, SyncEngine(phone, phoneBases).sync(store))
        assertEquals("the TV's channel choices stay in the store", "renamed", JSONObject(store.json!!).getString("channels"))
        assertEquals("b", JSONObject(store.json!!).getJSONObject("tables").getString("favorite"))
        assertEquals("the phone keeps its own", "", JSONObject(phone.json).getString("channels"))
        // The TV takes the favourite and keeps its channels; nothing goes back and forth after that.
        assertEquals(SyncResult.RECEIVED, SyncEngine(tv, tvBases).sync(store))
        assertEquals("renamed" to "b", JSONObject(tv.json).let { it.getString("channels") to it.getJSONObject("tables").getString("favorite") })
        assertEquals(SyncResult.IN_SYNC, SyncEngine(phone, phoneBases).sync(store))
        assertEquals(SyncResult.IN_SYNC, SyncEngine(tv, tvBases).sync(store))
    }

    /** A device whose channels load only after its playlist's login is entered: it can apply [loaded] of the choices. */
    private class LateChannels(var json: String) : SyncSide {
        var loaded: (String) -> String = { "" }
        override suspend fun snapshot() = json
        override suspend fun apply(json: String) { this.json = JSONObject(json).put("channels", loaded(JSONObject(json).getString("channels"))).toString() }
        override suspend fun isEmpty() = true
        override suspend fun applyChannels(json: String) { apply(JSON_KEEP_TABLES(this.json, json)) }
        private companion object {
            /** This device's own setup with the store's channel choices only. */
            fun JSON_KEEP_TABLES(mine: String, theirs: String) = JSONObject(mine).put("channels", JSONObject(theirs).getString("channels")).toString()
        }
    }

    /** The TV's renamed channels come to the phone once the phone's login is entered and the channels have loaded. */
    @Test
    fun channelChoicesArriveOnceTheChannelsHaveLoaded() = runBlocking {
        val store = Store()
        fun withChannels(favourites: String, channels: String) = JSONObject(setup(favourites)).put("channels", channels).toString()
        SyncEngine(Device(withChannels("a", "renamed")), Bases()).sync(store)
        val phone = LateChannels(withChannels("x", ""))
        val bases = Bases()
        assertEquals(SyncResult.RECEIVED, SyncEngine(phone, bases).sync(store))
        assertEquals("no channels yet", "", JSONObject(phone.json).getString("channels"))
        assertEquals("still not: nothing changes", SyncResult.IN_SYNC, SyncEngine(phone, bases).sync(store))
        phone.loaded = { it } // the login was entered: the channels are there
        SyncEngine(phone, bases).sync(store)
        assertEquals("renamed", JSONObject(phone.json).getString("channels"))
        assertEquals("the store is as it was", "renamed", JSONObject(store.json!!).getString("channels"))
        assertEquals(SyncResult.IN_SYNC, SyncEngine(phone, bases).sync(store))
    }

    /** Some of a playlist's choices apply (one of two playlists loaded): what this device sends never shrinks the store's. */
    @Test
    fun choicesAppliedOnlyInPartAreNotSentBack() = runBlocking {
        val store = Store()
        fun withChannels(favourites: String, channels: String) = JSONObject(setup(favourites)).put("channels", channels).toString()
        SyncEngine(Device(withChannels("a", "one+two")), Bases()).sync(store)
        val phone = LateChannels(withChannels("x", ""))
        val bases = Bases()
        SyncEngine(phone, bases).sync(store)
        phone.loaded = { it.substringBefore('+') } // only the first playlist loaded
        SyncEngine(phone, bases).sync(store)
        assertEquals("one", JSONObject(phone.json).getString("channels"))
        phone.json = JSONObject(phone.json).also { it.getJSONObject("tables").put("favorite", "b") }.toString()
        assertEquals(SyncResult.SENT, SyncEngine(phone, bases).sync(store))
        assertEquals("the store keeps both", "one+two", JSONObject(store.json!!).getString("channels"))
        assertEquals("b", JSONObject(store.json!!).getJSONObject("tables").getString("favorite"))
    }

    /** GitHub #203: a sync soon after a change, but only a real one (recent channels change at every zap). */
    @Test
    fun onlyARealChangeCountsAsOne() {
        val base = JSONObject(SyncEngine.parts(setup("bbc")) as Map<*, *>).toString()
        val ignoring = setOf("tables.history")
        assertFalse(SyncEngine.changed(setup("bbc", createdAt = 99), base, ignoring))
        assertFalse("only the recent channels", SyncEngine.changed(setup("bbc", history = "zapped"), base, ignoring))
        assertTrue(SyncEngine.changed(setup("bbc", history = "zapped"), base))
        assertTrue("a favourite", SyncEngine.changed(setup("itv"), base, ignoring))
    }
}
