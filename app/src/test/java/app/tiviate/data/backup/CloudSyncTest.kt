package app.tiviate.data.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/** Sync with a code: the code, the keys it makes, the sealed setup, playlist logins, and the store on a relay like sync-relay. */
@RunWith(AndroidJUnit4::class)
class CloudSyncTest {
    /** The relay's rules (sync-relay/src/index.js): by SHA-256 of the token, versions, a mark once deleted. */
    private class FakeRelay : Dispatcher() {
        class Entry(var rev: Int, var data: ByteArray?)
        val entries = HashMap<String, Entry>()
        val bodies = ArrayList<ByteArray>()

        /** One-time links (/v1/link): handed out once, then gone. */
        val links = HashMap<String, ByteArray>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.path != "/v1/sync" && request.path != "/v1/link") return MockResponse().setResponseCode(404)
            val token = Regex("^Bearer ([A-Za-z0-9_-]{43})$").find(request.getHeader("Authorization").orEmpty())?.groupValues?.get(1)
                ?: return MockResponse().setResponseCode(401)
            val id = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            if (request.path == "/v1/link") return when (request.method) {
                "PUT" -> if (id in links) MockResponse().setResponseCode(409) else { links[id] = request.body.readByteArray().also { bodies += it }; MockResponse().setResponseCode(201) }
                "GET" -> links.remove(id)?.let { MockResponse().setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
                "DELETE" -> { links.remove(id); MockResponse().setResponseCode(204) }
                else -> MockResponse().setResponseCode(405)
            }
            val e = entries[id]
            return when (request.method) {
                "GET" -> when {
                    e == null -> MockResponse().setResponseCode(404)
                    e.data == null -> MockResponse().setResponseCode(410)
                    else -> MockResponse().setHeader("ETag", "\"${e.rev}\"").setBody(Buffer().write(e.data!!))
                }
                "PUT" -> {
                    val body = request.body.readByteArray().also { bodies += it }
                    val ifMatch = request.getHeader("If-Match")
                    when {
                        e?.data == null && e != null -> MockResponse().setResponseCode(410)
                        request.getHeader("If-None-Match") == "*" -> if (e != null) MockResponse().setResponseCode(412)
                            else { entries[id] = Entry(1, body); MockResponse().setHeader("ETag", "\"1\"") }
                        ifMatch == null -> MockResponse().setResponseCode(428)
                        e == null || ifMatch != "\"${e.rev}\"" -> MockResponse().setResponseCode(412)
                        else -> { e.rev++; e.data = body; MockResponse().setHeader("ETag", "\"${e.rev}\"") }
                    }
                }
                "DELETE" -> { entries[id] = Entry((e?.rev ?: 0) + 1, null); MockResponse().setResponseCode(204) }
                else -> MockResponse().setResponseCode(405)
            }
        }
    }

    private val relay = FakeRelay()
    private val server = MockWebServer().apply { dispatcher = relay; start() }
    private val http = OkHttpClient()
    private val base = server.url("/").toString().trimEnd('/')

    @After
    fun tearDown() = server.shutdown()

    private fun setup(user: String? = "amit", pass: String? = "secret", logins: Boolean = false, favourite: String = "bbc1") = JSONObject()
        .put("app", "Tiviate").put("format", 1).put("version", "0.9.26").put("createdAt", 1)
        .put("tables", JSONObject()
            .put("playlist", JSONArray()
                .put(JSONObject().put("id", 1).put("name", "My provider").put("type", "XTREAM").put("xtreamServer", "http://tv.example:8080")
                    .put("xtreamUser", user ?: JSONObject.NULL).put("xtreamPass", pass ?: JSONObject.NULL).put("url", JSONObject.NULL).put("epgUrl", JSONObject.NULL))
                .put(JSONObject().put("id", 2).put("name", "Free list").put("type", "M3U_URL").put("url", "http://lists.example/get.php?username=amit&password=secret")
                    .put("xtreamUser", JSONObject.NULL).put("xtreamPass", JSONObject.NULL).put("epgUrl", "http://epg.example/guide.xml"))
                .put(JSONObject().put("id", 3).put("name", "File").put("type", "M3U_FILE").put("url", "content://files/list.m3u")
                    .put("xtreamUser", JSONObject.NULL).put("xtreamPass", JSONObject.NULL).put("epgUrl", JSONObject.NULL)))
            .put("epg_source", JSONArray().put(JSONObject().put("id", 7).put("url", "http://tv.example:8080/xmltv.php?username=amit&password=secret")))
            .put("favorite", JSONArray().put(JSONObject().put("stableKey", favourite))))
        .put("settings", JSONObject().put(PlaylistLogins.SETTING, JSONObject().put("t", "b").put("v", logins)))

    private fun store(code: String, device: String, own: JSONObject? = null, now: Long = 1_000_000L) =
        CloudStore(http, code, CloudDevice(device, "TV $device"), ownTables = { own?.getJSONObject("tables") }, server = base, now = { now })

    @Test
    fun aCodeIs16CharactersThatAreHardToMistype() {
        val code = SyncCode.new()
        assertEquals(16, code.length)
        assertTrue(code, code.none { it in "ILOU" })
        assertEquals(code, SyncCode.parse(SyncCode.pretty(code)))
        assertEquals("K7QM2XRP9DTAHW4C", SyncCode.parse("k7qm 2xrp-9dta hw4c"))
        assertEquals("letters read as digits", "0110000000000000", SyncCode.parse("OIL0000000000000"))
        assertNull("too short", SyncCode.parse("K7QM-2XRP"))
        assertNull("U isn't in a code", SyncCode.parse("UUUU-UUUU-UUUU-UUUU"))
        assertEquals("K7QM-2XRP-9DTA-HW4C", SyncCode.pretty("K7QM2XRP9DTAHW4C"))
    }

    /** Fixed forever: a code made by one version must open its setup on every later one (PBKDF2 + HKDF, checked in Python's hashlib). */
    @Test
    fun theKeysAComeFromTheCodeTheSameWayEverywhere() {
        val keys = CloudKeys("K7QM2XRP9DTAHW4C")
        assertEquals("iR0eLFDe7HyqQVWa-_HdxxqxiVsG330A8MRqrnja0mk", keys.token)
        assertEquals("e82dce3d18b6f4737df1de9f14c45f576fadd67f897f84bfceb389f9bad4133a", keys.key.joinToString("") { "%02x".format(it) })
        assertEquals("3e95b07aaedf", keys.label)
        assertNotEquals(keys.token, CloudKeys("K7QM2XRP9DTAHW4D").token)
    }

    @Test
    fun aSealedSetupOpensOnlyWithItsKeyAndUntouched() {
        val key = CloudKeys("K7QM2XRP9DTAHW4C").key
        val text = setup().toString().repeat(50)
        val box = CloudBox.seal(key, text)
        assertEquals(text, CloudBox.open(key, box))
        assertTrue("compressed before sealing", box.size < text.length / 5)
        assertFalse("the text isn't readable in it", String(box, Charsets.ISO_8859_1).contains("My provider"))
        assertTrue("another key", runCatching { CloudBox.open(CloudKeys("0000000000000000").key, box) }.isFailure)
        val changed = box.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertTrue("a changed byte", runCatching { CloudBox.open(key, changed) }.isFailure)
        assertFalse("a new nonce each time", CloudBox.seal(key, text).contentEquals(box))
    }

    @Test
    fun playlistLoginsAreLeftOutAndEachDeviceKeepsItsOwn() {
        val stripped = PlaylistLogins.strip(setup())
        val rows = stripped.getJSONObject("tables").getJSONArray("playlist")
        assertFalse(rows.getJSONObject(0).has("xtreamUser") || rows.getJSONObject(0).has("xtreamPass"))
        assertEquals("the server isn't a login", "http://tv.example:8080", rows.getJSONObject(0).getString("xtreamServer"))
        assertFalse("an M3U link carries the account", rows.getJSONObject(1).has("url"))
        assertEquals("a guide link without a login", "http://epg.example/guide.xml", rows.getJSONObject(1).getString("epgUrl"))
        assertEquals("a local file", "content://files/list.m3u", rows.getJSONObject(2).getString("url"))
        assertFalse("a guide link with a login", stripped.getJSONObject("tables").getJSONArray("epg_source").getJSONObject(0).has("url"))
        assertFalse(stripped.toString().contains("secret"))

        // This device has its own logins: the setup comes back as it is here, so nothing looks changed.
        val mine = setup(user = "amit", pass = "mine")
        val filled = PlaylistLogins.fill(JSONObject(stripped.toString()), mine.getJSONObject("tables"))
        assertEquals("mine", filled.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).getString("xtreamPass"))
        // A new device has none: the playlist comes without them (null, not missing).
        val fresh = PlaylistLogins.fill(JSONObject(stripped.toString()), null).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0)
        assertTrue(fresh.isNull("xtreamUser") && fresh.has("xtreamUser"))
        // Another device sending empty logins never wipes these.
        val empty = PlaylistLogins.fill(setup(user = null, pass = ""), mine.getJSONObject("tables"))
        assertEquals("amit" to "mine", empty.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).let { it.getString("xtreamUser") to it.getString("xtreamPass") })
        // A login another device did send wins (it was changed there).
        assertEquals("secret", PlaylistLogins.fill(setup(), mine.getJSONObject("tables")).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).getString("xtreamPass"))
        // Same id, another provider: its login isn't used.
        val other = JSONObject(stripped.toString()).also { it.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).put("xtreamServer", "http://other.example") }
        assertTrue(PlaylistLogins.fill(other, mine.getJSONObject("tables")).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).isNull("xtreamPass"))
    }

    @Test
    fun theRelayGetsOnlyLockedBytesAndLoginsStayUnlessAsked() = runBlocking {
        val code = SyncCode.new()
        val tv = store(code, "tv", own = setup())
        tv.create(setup().toString())
        val body = String(relay.bodies.last(), Charsets.ISO_8859_1)
        assertFalse(body.contains("My provider") || body.contains("secret") || body.contains("bbc1"))
        assertEquals("only the token's hash is a key there", MessageDigest.getInstance("SHA-256").digest(CloudKeys(code).token.toByteArray()).joinToString("") { "%02x".format(it) }, relay.entries.keys.single())

        // A new phone joins: everything but the logins.
        val phone = store(code, "phone", own = null)
        val got = JSONObject(phone.read())
        assertEquals("bbc1", got.getJSONObject("tables").getJSONArray("favorite").getJSONObject(0).getString("stableKey"))
        assertTrue(got.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).isNull("xtreamPass"))
        // The TV reads its own setup back with its logins: the same as here.
        assertEquals(SyncEngine.fingerprint(setup().toString()), SyncEngine.fingerprint(tv.read()))

        // "Sync playlist logins" on: they go too.
        tv.write(setup(logins = true).toString())
        assertEquals("secret", JSONObject(phone.read()).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).getString("xtreamPass"))
    }

    @Test
    fun twoDevicesCantOverwriteEachOther() = runBlocking {
        val code = SyncCode.new()
        val tv = store(code, "tv")
        tv.create(setup().toString())
        val phone = store(code, "phone")
        tv.read(); phone.read()
        phone.write(setup(favourite = "itv").toString())
        assertTrue("the TV saw an older version", runCatching { tv.write(setup(favourite = "cnn").toString()) }.exceptionOrNull() is CloudConflict)
        assertTrue(tv.read().contains("itv"))
        tv.write(setup(favourite = "cnn").toString())
        assertTrue(phone.read().contains("cnn"))
        assertTrue("a second first setup for the same code", runCatching { store(code, "box").create(setup().toString()) }.exceptionOrNull() is CloudConflict)
    }

    @Test
    fun devicesAreListedRemovedAndAChangedCodeStopsTheOldOne() = runBlocking {
        val code = SyncCode.new()
        val tv = store(code, "tv")
        tv.create(setup().toString())
        val phone = store(code, "phone")
        phone.read()
        tv.read()
        assertEquals(setOf("tv", "phone"), tv.devices.map { it.id }.toSet())
        assertEquals("TV phone", tv.devices.first { it.id == "phone" }.name)

        tv.removeDevice("phone")
        assertTrue(runCatching { phone.read() }.exceptionOrNull() is CloudRemoved)
        assertEquals(listOf("tv"), tv.devices.map { it.id })

        tv.delete()
        assertTrue("deleted or moved: the code opens nothing", runCatching { tv.read() }.exceptionOrNull() is CloudGone)
        assertTrue("and can't be filled again", runCatching { tv.write(setup().toString()) }.exceptionOrNull() is CloudGone)
        assertTrue("a code nobody made", runCatching { store(SyncCode.new(), "tv").read() }.exceptionOrNull() is CloudMissing)
        assertEquals(SyncProblem.NO_SETUP, syncProblem(CloudMissing()))
        assertEquals(SyncProblem.CODE_CHANGED, syncProblem(CloudGone()))
        assertEquals(SyncProblem.REMOVED, syncProblem(CloudRemoved()))
    }

    @Test
    fun aLinkCodeIs10CharactersThatAreHardToMistype() {
        val link = LinkCode.new()
        assertEquals(10, link.length)
        assertEquals(link, LinkCode.parse(LinkCode.pretty(link)))
        assertEquals("K7QM2-XRP9D", LinkCode.pretty("K7QM2XRP9D"))
        assertEquals("K7QM2XRP9D", LinkCode.parse(" k7qm2 xrp9d "))
        assertEquals("letters read as digits", "0100001000", LinkCode.parse("OI0000L000"))
        assertNull("a sync code isn't a link code", LinkCode.parse("K7QM-2XRP-9DTA-HW4C"))
        assertNull("a link code isn't a sync code", SyncCode.parse("K7QM2-XRP9D"))
    }

    /** Fixed forever, like the sync code's (checked in Python's hashlib); not the sync code's keys for the same text. */
    @Test
    fun theLinkKeysComeFromTheLinkCodeTheSameWayEverywhere() {
        val keys = LinkKeys("K7QM2XRP9D")
        assertEquals("4Im9LsF2Wpi-3G6RhuZLRAnnuFsUWouNDHgzMTuTiV0", keys.token)
        assertEquals("8a3cf73b0b8875e71e01e193bdda732031fa82c382968524574c02adc484f06b", keys.key.joinToString("") { "%02x".format(it) })
        assertNotEquals(CloudKeys("K7QM2XRP9D").token, keys.token)
        assertFalse(CloudKeys("K7QM2XRP9D").key.contentEquals(keys.key))
    }

    @Test
    fun aLinkCodeCarriesTheSyncCodeOnceAndTheRelayNeverSeesIt() = runBlocking {
        val code = SyncCode.new()
        val links = CloudLinks(http, base)
        val link = links.offer(code)
        assertEquals(10, link.length)
        assertFalse("sealed", String(relay.bodies.last(), Charsets.ISO_8859_1).contains(code))
        assertEquals("only the token's hash is a key there", MessageDigest.getInstance("SHA-256").digest(LinkKeys(link).token.toByteArray()).joinToString("") { "%02x".format(it) }, relay.links.keys.single())
        assertEquals(code, links.take(link))
        assertTrue("used up", runCatching { links.take(link) }.exceptionOrNull() is CloudMissing)

        val other = links.offer(code)
        links.cancel(other)
        assertTrue("taken back", runCatching { links.take(other) }.exceptionOrNull() is CloudMissing)
        assertTrue("a mistyped code", runCatching { links.take(LinkCode.new()) }.exceptionOrNull() is CloudMissing)
    }

    @Test
    fun aDeviceThatOnlyReceivesStillShowsAsSeenOnceADay() = runBlocking {
        val code = SyncCode.new()
        store(code, "tv", now = 0).create(setup().toString())
        val puts = { relay.bodies.size }
        val before = puts()
        store(code, "tv", now = 1_000).read()
        assertEquals("seen moments ago: no write", before, puts())
        store(code, "tv", now = 2 * 24 * 60 * 60_000L).read()
        assertEquals("a day later: one write", before + 1, puts())
        assertArrayEquals(relay.bodies.last(), relay.entries.values.single().data)
    }
}
