package app.tiviate.data.backup

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Where a synced setup is kept: a folder, WebDAV, the user's own Google Drive, or another device on the Wi-Fi. */
interface SyncStore {
    /** Tells stores apart in [SyncBases]: which setup was last seen there. */
    val id: String
    /** The setup kept there, or null when there is none yet. Throws when it can't be reached. */
    suspend fun read(): String?
    suspend fun write(json: String)
}

/** This device: its setup as a backup-format snapshot, and taking another one. */
interface SyncSide {
    suspend fun snapshot(): String
    suspend fun apply(json: String)
    /** No playlist yet: a new device takes the setup without asking. */
    suspend fun isEmpty(): Boolean
    /** Only the channel choices of [json] (hidden, renamed, own numbers…), on the channels this device has. */
    suspend fun applyChannels(json: String) {}
}

/** What this device's setup and the store's were, part by part ([SyncEngine.parts]), after the last sync with each store. */
interface SyncBases {
    suspend fun get(storeId: String): Pair<String?, String?>
    suspend fun set(storeId: String, local: String?, remote: String?)
}

enum class SyncResult { IN_SYNC, SENT, RECEIVED, MERGED, CHOOSE, FAILED }

/** Why a sync failed, in words a viewer can act on (GitHub #92: "check the connection and the login" said nothing). */
enum class SyncProblem { WRONG_CODE, UNREACHABLE, OTHER, NO_SETUP, CODE_CHANGED, REMOVED }

fun syncProblem(e: Throwable): SyncProblem = when {
    e is CloudMissing -> SyncProblem.NO_SETUP
    e is CloudGone -> SyncProblem.CODE_CHANGED
    e is CloudRemoved -> SyncProblem.REMOVED
    // 429: the other device refuses every code for a while after too many wrong ones (PhoneLink).
    e.message?.contains("HTTP 403") == true || e.message?.contains("HTTP 401") == true ||
        e.message?.contains("HTTP 429") == true -> SyncProblem.WRONG_CODE
    e is java.net.ConnectException || e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ||
        e is java.net.UnknownHostException -> SyncProblem.UNREACHABLE
    else -> SyncProblem.OTHER
}

/** AUTO: by what changed; SEND / TAKE: the viewer's answer to [SyncResult.CHOOSE] (or a forced direction). */
enum class SyncDirection { AUTO, SEND, TAKE }

/**
 * Keeps one setup on several devices. Each part (a table, a setting) is compared with what it was at the last sync: a
 * part only one side changed goes the other way, so a favourite added on the phone survives the TV's history changing;
 * a part both changed keeps the version of the device you sync from. Never synced and both set up → [SyncResult.CHOOSE].
 */
class SyncEngine(private val side: SyncSide, private val bases: SyncBases) {

    // Off the main thread: the stores read the other device's answer as it arrives, and Android refuses network
    // reads on the main thread ("Sync failed: NetworkOnMainThreadException", GitHub #104).
    suspend fun sync(store: SyncStore, direction: SyncDirection = SyncDirection.AUTO, onFailure: (Throwable) -> Unit = {}): SyncResult =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { syncHere(store, direction, onFailure) }

    private suspend fun syncHere(store: SyncStore, direction: SyncDirection, onFailure: (Throwable) -> Unit): SyncResult = runCatching {
        val local = side.snapshot()
        val remote = store.read()
        suspend fun done(newLocal: String, newRemote: String, result: SyncResult): SyncResult {
            bases.set(store.id, JSONObject(parts(newLocal) as Map<*, *>).toString(), JSONObject(parts(newRemote) as Map<*, *>).toString())
            return result
        }
        suspend fun send(): SyncResult { store.write(local); return done(local, local, SyncResult.SENT) }
        suspend fun take(json: String): String { side.apply(json); return side.snapshot() }
        when {
            direction == SyncDirection.SEND -> send()
            direction == SyncDirection.TAKE -> if (remote == null) SyncResult.FAILED else done(take(remote), remote, SyncResult.RECEIVED)
            remote == null -> send()
            fingerprint(local) == fingerprint(remote) -> done(local, remote, SyncResult.IN_SYNC)
            else -> {
                val (bl, br) = bases.get(store.id)
                if (bl == null || br == null) return@runCatching if (side.isEmpty()) done(take(remote), remote, SyncResult.RECEIVED) else SyncResult.CHOOSE
                var current = local
                var l = parts(current)
                val r = parts(remote); val baseL = hashes(bl).toMutableMap(); val baseR = hashes(br)
                // Channel choices this device couldn't apply (their playlist hadn't loaded: its login was entered later) go
                // on once the channels are there. Not a change of this device's: what it couldn't apply stays the store's.
                if (CHANNELS in r && l[CHANNELS] == baseL[CHANNELS] && r[CHANNELS] == baseR[CHANNELS] && l[CHANNELS] != r[CHANNELS]) {
                    side.applyChannels(remote)
                    current = side.snapshot()
                    l = parts(current)
                    l[CHANNELS]?.let { baseL[CHANNELS] = it }
                }
                val all = l.keys + r.keys
                // A part that differs only because a device keeps it its own way (neither side changed it) stays as it is.
                val take = all.filter { l[it] == baseL[it] && r[it] != baseR[it] && l[it] != r[it] }.toSet()
                val send = all.any { l[it] != baseL[it] && l[it] != r[it] }
                val newLocal = if (take.isEmpty()) current else take(merge(current, remote, take))
                val result = when {
                    take.isEmpty() && !send -> SyncResult.IN_SYNC
                    take.isEmpty() -> SyncResult.SENT
                    !send -> SyncResult.RECEIVED
                    else -> SyncResult.MERGED
                }
                // What goes to the store: this device's changes, and the store's own version of every part this device
                // didn't change. A phone without a playlist's login has no channel choices; its other change mustn't wipe
                // the TV's renamed and renumbered channels.
                val keep = all.filter { it !in take && l[it] == baseL[it] && l[it] != r[it] }.toSet()
                val written = if (keep.isEmpty()) newLocal else merge(newLocal, remote, keep)
                if (send) { store.write(written); done(newLocal, written, result) } else done(newLocal, remote, result)
            }
        }
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; onFailure(it); SyncResult.FAILED }

    companion object {
        private const val CHANNELS = "channels"
        private val HEADER = listOf("app", "format", "version", "createdAt")
        /** Tables that only make sense together (ids pointing at each other) are one part. */
        private val TOGETHER = mapOf(
            "tables.epg_source" to "playlists", "tables.playlist" to "playlists", "autoSources" to "playlists",
            "tables.custom_group_member" to "tables.custom_group", "tables.kids_group" to "tables.profile",
        )

        /** Each table, each setting and each other section of a setup, by name ("tables.favorite", "settings.zoom"). */
        private fun slots(json: String): Map<String, Any?> {
            val o = JSONObject(json)
            val out = sortedMapOf<String, Any?>()
            for (k in o.keys()) {
                if (k in HEADER) continue
                val v = o.opt(k)
                if ((k == "tables" || k == "settings") && v is JSONObject) v.keys().forEach { out["$k.$it"] = v.opt(it) } else out[k] = v
            }
            return out
        }

        /** The setup's parts and a short fingerprint of each. */
        fun parts(json: String): Map<String, String> =
            slots(json).entries.groupBy({ TOGETHER[it.key] ?: it.key }, { it.key + "=" + canonical(it.value) })
                .mapValues { (_, v) -> sha256(v.joinToString("\n")).take(16) }

        /** Whether [json]'s parts differ from [base] (one side of a [SyncBases] entry), leaving out [ignoring]. */
        fun changed(json: String, base: String, ignoring: Set<String> = emptySet()): Boolean {
            val now = parts(json)
            val then = hashes(base)
            return (now.keys + then.keys).any { it !in ignoring && now[it] != then[it] }
        }

        private fun hashes(json: String): Map<String, String> = JSONObject(json).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }

        /** [local] with the [taken] parts as [remote] has them (or without them, where the other device removed them). */
        private fun merge(local: String, remote: String, taken: Set<String>): String {
            val out = JSONObject(local)
            val theirs = slots(remote)
            val names = (slots(local).keys + theirs.keys).filter { (TOGETHER[it] ?: it) in taken }
            for (name in names) {
                val dot = name.indexOf('.')
                val (holder, key) = if (dot > 0 && name.substring(0, dot) in listOf("tables", "settings"))
                    (out.optJSONObject(name.substring(0, dot)) ?: JSONObject().also { out.put(name.substring(0, dot), it) }) to name.substring(dot + 1)
                else out to name
                if (name in theirs) holder.put(key, theirs[name]) else holder.remove(key)
            }
            return out.toString()
        }

        private fun sha256(text: String) =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** The setup's fingerprint: the content with its keys in order, without when and by which version it was made. */
        fun fingerprint(json: String): String {
            val o = JSONObject(json)
            for (k in HEADER) o.remove(k)
            return sha256(canonical(o))
        }

        internal fun canonical(v: Any?): String = when (v) {
            is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(v.opt(it)) }
            is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canonical(v.opt(it)) }
            is String -> JSONObject.quote(v)
            null, JSONObject.NULL -> "null"
            else -> v.toString()
        }
    }
}
