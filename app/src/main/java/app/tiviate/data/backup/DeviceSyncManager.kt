package app.tiviate.data.backup

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.tiviate.AppGraph
import app.tiviate.BuildConfig
import app.tiviate.data.AppSettings
import app.tiviate.data.PhoneLink
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Sync between devices (Settings → Sync): the store the settings name, this device's side, and automatic syncs. */
class DeviceSyncManager(private val graph: AppGraph, private val context: Context) {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _lastProblem = MutableStateFlow<Pair<SyncProblem, String>?>(null)
    /** Why the last sync failed (and the error's text), or null after one that worked (GitHub #92). */
    val lastProblem: StateFlow<Pair<SyncProblem, String>?> = _lastProblem
    private val lock = Mutex()
    @Volatile private var lastAutoAt = 0L

    val side = object : SyncSide {
        private fun backup() = Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME)
        override suspend fun snapshot() = backup().snapshot()
        override suspend fun apply(json: String) {
            var reloaded = false
            backup().applySync(json) { id -> graph.playlists.syncChannels(id); reloaded = true }
            // The other device's playlists replaced these, guide included: it loads again too, as after a restore
            // (Reddit, n8th8n: after a sync the channels had no programmes until "Update guide now").
            if (reloaded) graph.playlists.loadGuidesAndLibraries()
        }
        override suspend fun isEmpty() = graph.db.playlists().all().isEmpty()
        override suspend fun applyChannels(json: String) = backup().applyChannelChoices(json)
    }

    private val bases = object : SyncBases {
        private suspend fun map() = graph.settings.settings.first().syncBases?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        override suspend fun get(storeId: String): Pair<String?, String?> =
            map().optJSONArray(storeId)?.let { it.optString(0).ifEmpty { null } to it.optString(1).ifEmpty { null } } ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) {
            val m = map().put(storeId, JSONArray().put(local.orEmpty()).put(remote.orEmpty()))
            graph.settings.update { it.copy(syncBases = m.toString()) }
        }
    }

    /** The store the settings name; null for Wi-Fi (a device is picked each time) or when it isn't set up yet. */
    fun store(s: AppSettings): SyncStore? = when (s.syncMode) {
        "webdav" -> s.syncWebdavUrl?.takeIf { it.isNotBlank() }?.let { WebDavStore(graph.http, it, s.syncWebdavUser, s.syncWebdavPass) }
        "drive" -> if (s.syncDriveClientId.isNullOrBlank() || s.syncDriveClientSecret.isNullOrBlank() || s.syncDriveRefresh.isNullOrBlank()) null
            else DriveStore(graph.http, DriveAuth(graph.http, s.syncDriveClientId, s.syncDriveClientSecret), s.syncDriveRefresh)
        "folder" -> s.syncFolder?.let { FolderStore(context, Uri.parse(it)) }
        "cloud" -> s.syncCloudCode?.let { cloudStore(it, s.syncCloudDevice.orEmpty()) }
        else -> null
    }

    private val _cloudDevices = MutableStateFlow<List<CloudDevice>>(emptyList())
    /** The devices of this sync code, as the last sync saw them. */
    val cloudDevices: StateFlow<List<CloudDevice>> = _cloudDevices

    /** The name the others see: the one set in the device's settings ("Living room TV"), else its model. */
    fun deviceName(): String = runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: (android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL)

    fun cloudStore(code: String, deviceId: String) = CloudStore(graph.http, code, CloudDevice(deviceId, deviceName()), ownTables = {
        runCatching { JSONObject(side.snapshot()).getJSONObject("tables") }.getOrNull()
    })

    /** A new sync code with this device's setup; the code is returned (and kept, with sync on). */
    suspend fun startCloud(): String {
        val code = SyncCode.new()
        val device = java.util.UUID.randomUUID().toString()
        cloudStore(code, device).create(side.snapshot())
        graph.settings.update { it.copy(syncMode = "cloud", syncCloudCode = code, syncCloudDevice = device) }
        syncNow()
        return code
    }

    /**
     * Joins the setup of [code]: a device without playlists takes it, one with its own setup gets [SyncResult.CHOOSE].
     * A code that opens nothing isn't kept.
     */
    suspend fun joinCloud(code: String, direction: SyncDirection = SyncDirection.AUTO): SyncResult {
        val before = graph.settings.settings.first()
        // GitHub #222: the relay lists a device as soon as it reads the setup, before the restore is done; a new id on each
        // try listed the same TV twice. A try again keeps this device's id (a removed one gets a new id, see syncNow).
        val device = before.syncCloudDevice ?: joinDevice ?: java.util.UUID.randomUUID().toString().also { joinDevice = it }
        app.tiviate.data.EventLog.note("Sync", "joining with a code (${if (before.syncCloudDevice != null) "this device's id" else "a new or kept id"}, $direction)")
        graph.settings.update { it.copy(syncMode = "cloud", syncCloudCode = code, syncCloudDevice = device) }
        val result = syncNow(direction)
        if (result == SyncResult.FAILED && graph.settings.latest.syncCloudCode == code) {
            graph.settings.update { it.copy(syncMode = before.syncMode, syncCloudCode = before.syncCloudCode, syncCloudDevice = before.syncCloudDevice) }
        }
        // Joined: the id lives in the settings from here on.
        if (result != SyncResult.FAILED) joinDevice = null
        return result
    }

    /**
     * The id a join that failed used, for the next try (GitHub #222). Kept on the device, not only in memory: the app
     * closed or restarted between two tries gave the second one a new id, and the TV was listed twice (Romerski).
     */
    private var joinDevice: String?
        get() = joinPrefs.getString("device", null)
        set(value) { joinPrefs.edit().apply { if (value == null) remove("device") else putString("device", value) }.apply() }
    private val joinPrefs get() = context.getSharedPreferences("sync_join", Context.MODE_PRIVATE)

    /** A one-time link code that brings this device's sync code to a new one (null without a sync code). */
    suspend fun offerCloudLink(): String? = graph.settings.settings.first().syncCloudCode?.let { CloudLinks(graph.http).offer(it) }

    /** Takes back a link code nobody used; it would run out by itself within 10 minutes. */
    suspend fun cancelCloudLink(link: String) { runCatching { CloudLinks(graph.http).cancel(link) } }

    /** The sync code a link code carries (used up on the relay). */
    suspend fun takeCloudLink(link: String): String = CloudLinks(graph.http).take(link)

    /**
     * For a code that got out: the setup moves to a new code and the old one stops working on every device. Only once
     * the old one is deleted on the relay is the new one used; null (and the old code kept) when that failed.
     */
    suspend fun changeCloudCode(): String? {
        val s = graph.settings.settings.first()
        val old = store(s) as? CloudStore ?: return null
        if (syncNow() == SyncResult.FAILED) return null
        val code = SyncCode.new()
        val device = s.syncCloudDevice.orEmpty()
        runCatching { cloudStore(code, device).create(side.snapshot()); old.delete() }.onFailure { return null }
        graph.settings.update { it.copy(syncCloudCode = code) }
        syncNow()
        return code
    }

    /** This device stops syncing with its code; the others go on. */
    suspend fun leaveCloud() {
        (store(graph.settings.settings.first()) as? CloudStore)?.let { runCatching { it.leave() } }
        forgetCloud()
    }

    /** Deletes the code's setup from the relay for every device. False when the relay couldn't be reached. */
    suspend fun deleteCloud(): Boolean {
        val store = store(graph.settings.settings.first()) as? CloudStore ?: return false
        if (runCatching { store.delete() }.isFailure) return false
        forgetCloud()
        return true
    }

    suspend fun removeCloudDevice(id: String): Boolean {
        val store = store(graph.settings.settings.first()) as? CloudStore ?: return false
        return runCatching { store.removeDevice(id) }.onSuccess { _cloudDevices.value = store.devices }.isSuccess
    }

    private suspend fun forgetCloud() {
        graph.settings.update { it.copy(syncMode = "off", syncCloudCode = null, syncCloudDevice = null) }
        _cloudDevices.value = emptyList()
    }

    suspend fun syncNow(direction: SyncDirection = SyncDirection.AUTO, store: SyncStore? = null): SyncResult = lock.withLock {
        val target = store ?: store(graph.settings.settings.first()) ?: return SyncResult.FAILED
        _running.value = true
        try {
            var problem: Throwable? = null
            var result = SyncEngine(side, bases).sync(target, direction, onFailure = { problem = it })
            // Another device wrote between this one's read and write: once more, with its changes.
            if (problem is CloudConflict) { problem = null; result = SyncEngine(side, bases).sync(target, direction, onFailure = { problem = it }) }
            _lastProblem.value = problem?.let { syncProblem(it) to (it.message ?: it.javaClass.simpleName) }
            if (target is CloudStore) {
                _cloudDevices.value = target.devices
                // The code was changed or deleted elsewhere, or this device was removed: it stops (Settings says why).
                if (problem is CloudGone || problem is CloudRemoved) {
                    joinDevice = null
                    graph.settings.update { it.copy(syncMode = "off", syncCloudCode = null, syncCloudDevice = null) }
                }
            }
            app.tiviate.data.EventLog.note("Sync", "${target.id.substringBefore(':')}: $result" + (problem?.let { " ($it)" } ?: ""))
            graph.settings.update { it.copy(syncLastAt = System.currentTimeMillis(), syncLastResult = result.name) }
            result
        } finally {
            _running.value = false
        }
    }

    /** On start and when the app leaves the screen: at most every few minutes, and never asks (CHOOSE waits for Settings). */
    fun auto() {
        val now = System.currentTimeMillis()
        if (now - lastAutoAt < AUTO_EVERY_MS) return
        lastAutoAt = now
        graph.appScope.launch {
            val s = graph.settings.settings.first()
            if (s.syncAuto && store(s) != null) syncNow()
        }
    }

    /**
     * GitHub #203 (Romerski): a change made here (favourites, groups, channel choices, settings) goes to the other
     * devices about half a minute later, not only when the app is left. Compared here first: only a real change syncs,
     * and recent channels and watch progress (always changing) wait for the app to open or be left. Only while a way to
     * sync with "Sync by itself" is set up: otherwise nothing is watched (and the database isn't opened for it at start).
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun watchChanges() {
        graph.appScope.launch {
            graph.settings.settings.map { it.syncAuto && store(it) != null }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                kotlinx.coroutines.flow.merge(
                    graph.settings.settings.map { },
                    graph.db.invalidationTracker.createFlow(*WATCHED, emitInitialState = false).map { },
                ).debounce(CHANGE_DELAY_MS).collect {
                    runCatching {
                        val s = graph.settings.settings.first()
                        val store = store(s)?.takeIf { s.syncAuto && !_running.value } ?: return@runCatching
                        val base = bases.get(store.id).first ?: return@runCatching // never synced: Settings asks first
                        if (SyncEngine.changed(side.snapshot(), base, ignoring = UNWATCHED)) syncNow()
                    }
                }
            }
        }
    }

    /** While Settings → Sync shows Wi-Fi: this device answers others on the network that know its code. */
    fun host(): LanHost = LanHost()

    inner class LanHost {
        private val link = PhoneLink(PhoneLink.Form.SYNC, onAsk = { fields ->
            runBlocking {
                when (fields["action"]) {
                    "sync_get" -> side.snapshot()
                    "sync_put" -> runCatching { side.apply(fields["data"].orEmpty()) }
                        .fold({ """{"ok":true}""" }, { JSONObject().put("ok", false).put("error", it.message.orEmpty()).toString() })
                    else -> "{}"
                }
            }
        }, fixedCode = graph.settings.latest.phoneFixedCode) { }
        private var registration: NsdManager.RegistrationListener? = null
        val code get() = link.code
        val name: String = android.os.Build.MODEL

        fun start(): Boolean {
            if (!link.start()) return false
            val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return true
            val info = NsdServiceInfo().apply { serviceName = name; serviceType = SERVICE_TYPE; port = link.port }
            registration = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {}
                override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {}
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
            }.also { runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) } }
            return true
        }

        fun stop() {
            registration?.let { r -> runCatching { (context.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(r) } }
            registration = null
            link.stop()
        }
    }

    data class Peer(val name: String, val address: String)

    /** Other devices on the Wi-Fi showing Settings → Sync (their names and addresses), as they are found. */
    @Suppress("DEPRECATION")
    fun peers(ownName: String): Flow<List<Peer>> = callbackFlow {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) { trySend(emptyList()); awaitClose { }; return@callbackFlow }
        val found = LinkedHashMap<String, Peer>()
        val resolving = Mutex()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {}
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) { found.remove(info.serviceName); trySend(found.values.toList()) }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName == ownName) return
                // One resolve at a time (Android refuses a second while one runs).
                graph.appScope.launch {
                    resolving.withLock {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { done ->
                            nsd.resolveService(info, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(i: NsdServiceInfo, error: Int) { if (done.isActive) done.resumeWith(Result.success(Unit)) }
                                override fun onServiceResolved(i: NsdServiceInfo) {
                                    val addresses = if (android.os.Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                                    val url = peerUrl(addresses, i.port)
                                    if (url != null) { found[i.serviceName] = Peer(i.serviceName, url); trySend(found.values.toList()) }
                                    if (done.isActive) done.resumeWith(Result.success(Unit))
                                }
                            })
                        }
                    }
                }
            }
        }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        trySend(emptyList())
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    companion object {
        /**
         * The other device's address for a request: IPv4 when it has one, else IPv6 in brackets (GitHub #92: an
         * IPv6 address gave "http://fe80::1%wlan0:8723", which no request can use, so every sync failed).
         */
        fun peerUrl(addresses: List<java.net.InetAddress>, port: Int): String? {
            val address = addresses.firstOrNull { it is java.net.Inet4Address } ?: addresses.firstOrNull() ?: return null
            val host = address.hostAddress?.substringBefore('%') ?: return null
            return if (address is java.net.Inet6Address) "http://[$host]:$port" else "http://$host:$port"
        }

        const val SERVICE_TYPE = "_tiviate-sync._tcp"
        private const val AUTO_EVERY_MS = 5 * 60_000L
        private const val CHANGE_DELAY_MS = 30_000L
        private val WATCHED = arrayOf("favorite", "custom_group", "custom_group_member", "group_pref", "profile", "kids_group", "vod_mark", "title_pref", "playlist", "epg_source", "channel")
        private val UNWATCHED = setOf("tables.history", "tables.watch_progress")
    }
}
