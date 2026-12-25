package app.tiviate.data.backup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Sync with a code (Settings → Sync → "Sync code"), the way Brave's sync chain works: no account, the code is the key.
 * The setup is encrypted on the device with a key made from the code before it leaves; the relay (sync-relay)
 * keeps only those bytes, under a keyed hash of a token also made from the code. It can't read a setup or tell whose it is.
 * Whoever has the code has the setup: when it gets out, "Change the sync code" moves the setup and the old code stops.
 */

/** 16 characters of Crockford's base32 (80 random bits), shown as XXXX-XXXX-XXXX-XXXX. */
object SyncCode {
    /** No I, L, O or U: a code read off a TV is hard to mistype. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val LENGTH = 16

    fun new(random: SecureRandom = SecureRandom()): String = buildString { repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** A code as typed ("k7qm 2xrp-9dta hw4c"; O for 0, I or L for 1), or null when it isn't one. */
    fun parse(text: String): String? {
        val s = text.uppercase().filter { it.isLetterOrDigit() }.map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }.joinToString("")
        return s.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun pretty(code: String) = code.chunked(4).joinToString("-")
}

/**
 * What a code opens: [token] names the setup on the relay, [key] encrypts it; neither gives the other away (HKDF-SHA256).
 * The code is stretched first (PBKDF2-SHA256, 100,000 rounds): the code is random, and this makes each guess at it
 * 100,000 times dearer, also for someone holding a copy of the relay's database.
 */
class CloudKeys(code: String) {
    val token: String
    internal val key: ByteArray

    init {
        // Once per code while the app runs: a slow box takes a moment for it.
        val prk = stretched.getOrPut(code) { pbkdf2(code.toByteArray(), "tiviate-sync-v1".toByteArray(), ROUNDS) }
        token = android.util.Base64.encodeToString(expand(prk, "token"), android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        key = expand(prk, "key")
    }

    /** Tells codes apart (the store's id, logs) without saying anything about them. */
    val label: String get() = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    internal companion object {
        const val ROUNDS = 100_000
        private val stretched = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

        fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        /** HKDF-Expand for one 32-byte block. */
        fun expand(prk: ByteArray, info: String) = hmac(prk, info.toByteArray() + 1)

        /** PBKDF2-HMAC-SHA256, one 32-byte block (RFC 8018); Android has it built in only from 8.0. */
        fun pbkdf2(password: ByteArray, salt: ByteArray, rounds: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
            var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
            val out = u.copyOf()
            repeat(rounds - 1) {
                u = mac.doFinal(u)
                for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
            }
            return out
        }
    }
}

/** A setup sealed with AES-256-GCM: version, 12-byte nonce, then the gzipped text and its tag. */
internal object CloudBox {
    private const val VERSION: Byte = 1
    private val AAD = "tiviate-sync-v1".toByteArray()

    fun seal(key: ByteArray, text: String, random: SecureRandom = SecureRandom()): ByteArray {
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(AAD)
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()
        return byteArrayOf(VERSION) + nonce + cipher.doFinal(zipped)
    }

    /** Throws when the bytes weren't sealed with this key or were changed on the way. */
    fun open(key: ByteArray, box: ByteArray): String {
        if (box.size < 1 + 12 + 16 || box[0] != VERSION) throw IOException("Not a sync setup")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, box, 1, 12))
        cipher.updateAAD(AAD)
        val zipped = cipher.doFinal(box, 13, box.size - 13)
        return GZIPInputStream(zipped.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8)
    }
}

/**
 * "Link a device with a one-time code": a short code that carries the sync code to a new device once. The sync code is
 * sealed on this device with a key made from the link code and left on the relay for at most 10 minutes; the first
 * device that reads it takes it away. A link code seen over a shoulder is worth nothing once used or after 10 minutes,
 * and the relay never sees the sync code.
 */
object LinkCode {
    /** 10 characters of the sync code's alphabet (50 random bits), shown as XXXXX-XXXXX. */
    const val LENGTH = 10
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    /** How long the relay keeps one (sync-relay's LINK_MS). */
    const val LIFETIME_MS = 10 * 60_000L

    fun new(random: SecureRandom = SecureRandom()): String = buildString { repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** A link code as typed (spaces, dashes, O for 0, I or L for 1), or null when it isn't one. */
    fun parse(text: String): String? {
        val s = text.uppercase().filter { it.isLetterOrDigit() }.map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }.joinToString("")
        return s.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun pretty(code: String) = code.chunked(5).joinToString("-")
}

/** What a link code opens, made the way [CloudKeys] are but with its own salt and names: never the sync code's keys. */
class LinkKeys(code: String) {
    val token: String
    internal val key: ByteArray

    init {
        val prk = CloudKeys.pbkdf2(code.toByteArray(), "tiviate-link-v1".toByteArray(), CloudKeys.ROUNDS)
        token = android.util.Base64.encodeToString(CloudKeys.expand(prk, "link-token"), android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        key = CloudKeys.expand(prk, "link-key")
    }
}

/** One-time link codes on the relay (sync-relay's /v1/link). */
class CloudLinks(private val http: OkHttpClient, private val server: String = CloudStore.server) {
    private fun request(keys: LinkKeys) = Request.Builder().url("$server/v1/link").header("Authorization", "Bearer ${keys.token}")

    /** 100,000 rounds take a moment on a slow box: off the screen's thread. */
    private suspend fun keys(link: String) = withContext(Dispatchers.Default) { LinkKeys(link) }

    private suspend fun call(request: Request): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { r -> r.code to (r.body?.bytes() ?: ByteArray(0)) }
    }

    /** Leaves [syncCode] on the relay under a new link code (returned), for one read within [LinkCode.LIFETIME_MS]. */
    suspend fun offer(syncCode: String, random: SecureRandom = SecureRandom()): String {
        repeat(3) {
            val link = LinkCode.new(random)
            val keys = keys(link)
            val (code, _) = call(request(keys).put(CloudBox.seal(keys.key, syncCode, random).toRequestBody("application/octet-stream".toMediaType())).build())
            // 409: that link code is taken (1 in 2^50): another one.
            if (code in 200..299) return link
            if (code != 409) throw IOException("HTTP $code")
        }
        throw IOException("HTTP 409")
    }

    /** The sync code [link] carries; the relay forgets it. [CloudMissing] when it was used, ran out or is mistyped. */
    suspend fun take(link: String): String {
        val keys = keys(link)
        val (code, body) = call(request(keys).get().build())
        if (code == 404) throw CloudMissing()
        if (code != 200) throw IOException("HTTP $code")
        return SyncCode.parse(CloudBox.open(keys.key, body)) ?: throw IOException("Not a sync code")
    }

    /** Takes back an offer nobody used (the dialog closed). */
    suspend fun cancel(link: String) {
        call(request(keys(link)).delete().build())
    }
}

/**
 * Playlist logins: Xtream and Stalker usernames and passwords, M3U links (they carry the account) and other links with a
 * login in them. Unless "Sync playlist logins" is on they stay on each device; one a device doesn't send never clears another's.
 */
internal object PlaylistLogins {
    /** The synced setting that sends them too (not a "sync_" key: every device of the code follows it). */
    const val SETTING = "cloud_sync_logins"
    private val IN_LINK = Regex("[?&](username|password|user|pass|token)=", RegexOption.IGNORE_CASE)
    private val CANDIDATES = mapOf("playlist" to listOf("xtreamUser", "xtreamPass", "url", "epgUrl"), "epg_source" to listOf("url"))

    private fun isLogin(table: String, row: JSONObject, key: String): Boolean {
        if (row.isNull(key)) return false
        return when {
            key == "xtreamUser" || key == "xtreamPass" -> true
            table == "playlist" && key == "url" && row.optString("type") == "M3U_URL" -> true
            else -> IN_LINK.containsMatchIn(row.optString(key))
        }
    }

    /** Same id, kind and server: ids collide when a device kept its own setup at the first sync. */
    private fun sameAccount(a: JSONObject, b: JSONObject): Boolean {
        val type = a.optString("type")
        return type == b.optString("type") && when (type) {
            "XTREAM" -> a.optString("xtreamServer") == b.optString("xtreamServer")
            "STALKER" -> a.optString("url") == b.optString("url")
            else -> true
        }
    }

    fun sendsLogins(setup: JSONObject): Boolean = setup.optJSONObject("settings")?.optJSONObject(SETTING)?.optBoolean("v") == true

    /** [setup] without its logins (the keys are left out, so "not sent" differs from "none"). */
    fun strip(setup: JSONObject): JSONObject {
        val out = JSONObject(setup.toString())
        val tables = out.optJSONObject("tables") ?: return out
        for ((table, keys) in CANDIDATES) {
            val rows = tables.optJSONArray(table) ?: continue
            for (i in 0 until rows.length()) rows.getJSONObject(i).let { row -> keys.filter { isLogin(table, row, it) }.forEach(row::remove) }
        }
        return out
    }

    /** [remote] with this device's own logins wherever the other device sent none: absent, null or empty never wipes one. */
    fun fill(remote: JSONObject, local: JSONObject?): JSONObject {
        val tables = remote.optJSONObject("tables") ?: return remote
        for ((table, keys) in CANDIDATES) {
            val rows = tables.optJSONArray(table) ?: continue
            val mine = local?.optJSONArray(table)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.optLong("id") } }.orEmpty()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val own = mine[row.optLong("id")]?.takeIf { table != "playlist" || sameAccount(it, row) }
                for (key in keys) {
                    val given = !row.isNull(key) && row.optString(key).isNotEmpty()
                    if (given) continue
                    val ownValue = own?.takeIf { !it.isNull(key) && it.optString(key).isNotEmpty() }?.opt(key)
                    if (ownValue != null) row.put(key, ownValue) else if (!row.has(key)) row.put(key, JSONObject.NULL)
                }
            }
        }
        return remote
    }
}

/** A device of a sync code, as the others see it in Settings → Sync. */
data class CloudDevice(val id: String, val name: String, val seenAt: Long = 0)

/** The relay refused: no setup has this code (never made, or gone after 180 days unused). */
class CloudMissing : IOException("HTTP 404: no setup for this sync code")
/** The code was changed or deleted on one of its devices: it opens nothing any more. */
class CloudGone : IOException("HTTP 410: this sync code was changed or deleted")
/** Another device of the code removed this one. */
class CloudRemoved : IOException("This device was removed from sync")
/** Another device wrote between this one's read and write: sync again. */
class CloudConflict : IOException("HTTP 412: changed meanwhile")

/**
 * The setup of a sync code on the relay. [read] remembers the version it saw, and [write] only replaces that one (two
 * TVs can't overwrite each other's changes); the device list rides inside the encrypted setup.
 */
class CloudStore(
    private val http: OkHttpClient,
    code: String,
    private val me: CloudDevice,
    /** This device's own tables, for the logins a setup came without. */
    private val ownTables: suspend () -> JSONObject?,
    private val server: String = CloudStore.server,
    private val now: () -> Long = System::currentTimeMillis,
) : SyncStore {
    private val keys = CloudKeys(code)
    override val id = "cloud:" + keys.label
    private var version: String? = null
    private var envelope: JSONObject? = null

    /** The devices of this code, from the last [read]. */
    val devices: List<CloudDevice>
        get() = envelope?.optJSONArray("devices")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { d -> CloudDevice(d.optString("id"), d.optString("name"), d.optLong("seen")) } }
        }.orEmpty()

    private fun request() = Request.Builder().url("$server/v1/sync").header("Authorization", "Bearer ${keys.token}")

    private suspend fun call(request: Request): Pair<Int, Pair<String?, ByteArray>> = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { r -> r.code to (r.header("ETag") to (r.body?.bytes() ?: ByteArray(0))) }
    }

    private fun fail(code: Int): Nothing = throw when (code) {
        404 -> CloudMissing()
        410 -> CloudGone()
        412 -> CloudConflict()
        else -> IOException("HTTP $code")
    }

    override suspend fun read(): String {
        val (code, answer) = call(request().get().build())
        if (code != 200) fail(code)
        val env = JSONObject(CloudBox.open(keys.key, answer.second))
        val removed = env.optJSONArray("removed")
        if (removed != null && (0 until removed.length()).any { removed.optString(it) == me.id }) throw CloudRemoved()
        version = answer.first
        envelope = env
        // Devices that only ever receive still show as seen (and keep the setup from expiring): once a day at most.
        val seen = devices.firstOrNull { it.id == me.id }
        if (seen == null || seen.name != me.name || now() - seen.seenAt > DAY_MS) runCatching { put(withMe(env)) }
        return PlaylistLogins.fill(JSONObject(env.getJSONObject("setup").toString()), ownTables()).toString()
    }

    override suspend fun write(json: String) {
        val setup = JSONObject(json)
        put(withMe(envelope ?: JSONObject()).put("setup", if (PlaylistLogins.sendsLogins(setup)) setup else PlaylistLogins.strip(setup)))
    }

    /** A new code's first setup (refused if the code has one already). */
    suspend fun create(json: String) {
        envelope = JSONObject()
        version = null
        write(json)
    }

    /** Takes [id] off the list; that device stops syncing when it next sees the list. */
    suspend fun removeDevice(id: String) {
        read()
        val env = envelope ?: return
        env.put("devices", JSONArray(devicesJson(env).filter { it.optString("id") != id }))
        // The last 50 removed: enough for any household, and the setup stays small.
        val removed = (env.optJSONArray("removed")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty() + id).takeLast(50)
        put(env.put("removed", JSONArray(removed)))
    }

    /** This device leaves the list (the setup stays for the others). */
    suspend fun leave() {
        read()
        val env = envelope ?: return
        put(env.put("devices", JSONArray(devicesJson(env).filter { it.optString("id") != me.id })))
    }

    /** Deletes the setup for every device: the relay keeps a mark, so the code can't be used again. */
    suspend fun delete() {
        val (code, _) = call(request().delete().build())
        if (code !in 200..299) fail(code)
    }

    private fun devicesJson(env: JSONObject): List<JSONObject> =
        env.optJSONArray("devices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()

    private fun withMe(env: JSONObject): JSONObject {
        val others = devicesJson(env).filter { it.optString("id") != me.id }
        return env.put("devices", JSONArray(others + JSONObject().put("id", me.id).put("name", me.name).put("seen", now())))
    }

    private suspend fun put(env: JSONObject) {
        val box = CloudBox.seal(keys.key, env.toString())
        if (box.size > MAX_BYTES) throw IOException("The setup is too big to sync (${box.size / 1024} KB)")
        val request = request().put(box.toRequestBody(BINARY)).apply {
            version?.let { header("If-Match", it) } ?: header("If-None-Match", "*")
        }.build()
        val (code, answer) = call(request)
        if (code !in 200..299) fail(code)
        version = answer.first
        envelope = env
    }

    companion object {
        /** The relay (sync-relay); tests point it at a fake. */
        @Volatile var server = "https://tiviate-sync.tiviate-report-relay.workers.dev"
        /** The relay refuses more (D1 keeps up to 2 MB in a value). */
        const val MAX_BYTES = 1_900_000
        private const val DAY_MS = 24 * 60 * 60_000L
        private val BINARY = "application/octet-stream".toMediaType()
    }
}

/** A playlist that came without its login: it can't load until the viewer enters it on this device. */
val app.tiviate.data.db.PlaylistEntity.needsLogin: Boolean
    get() = when (type) {
        app.tiviate.data.db.PlaylistType.XTREAM -> xtreamUser.isNullOrBlank() || xtreamPass.isNullOrBlank()
        app.tiviate.data.db.PlaylistType.M3U_URL -> url.isNullOrBlank()
        app.tiviate.data.db.PlaylistType.STALKER -> xtreamUser.isNullOrBlank()
        app.tiviate.data.db.PlaylistType.M3U_FILE -> false
    }
