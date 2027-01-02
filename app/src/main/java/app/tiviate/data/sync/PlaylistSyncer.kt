package app.tiviate.data.sync

import app.tiviate.core.m3u.M3uEntry
import app.tiviate.core.m3u.M3uParser
import app.tiviate.core.m3u.M3uTitles
import app.tiviate.core.m3u.VodPlayback
import app.tiviate.core.match.NameEditor
import app.tiviate.core.match.QualityFamily
import app.tiviate.core.match.StableKeyAssigner
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.core.xtream.XtreamJson
import app.tiviate.core.xtream.XtreamUrls
import app.tiviate.data.LibraryRepository
import app.tiviate.data.Parental
import app.tiviate.data.PlaylistRepository
import app.tiviate.data.Profiles
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ListEpisodeEntity
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.deleteInBatches
import app.tiviate.data.db.deleteStaleInBatches
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.buffer
import okio.source

data class PlaylistSyncResult(val channels: Int, val skipped: Int, val detectedEpgUrl: String?, val serverTimezone: String? = null)

/**
 * Downloads and parses a playlist straight into the database in batches. Rows are stamped with
 * this sync's time; rows from earlier syncs are deleted only after the whole playlist was read,
 * so a failed sync never empties the channel list.
 */
class PlaylistSyncer(
    private val db: TiviateDatabase,
    private val http: OkHttpClient,
    private val openLocal: (String) -> InputStream,
    private val clock: () -> Long = System::currentTimeMillis,
    /** "Don't load hidden groups" (Settings): their channels aren't stored, so they get no guide either. */
    private val skipHiddenGroups: suspend () -> Boolean = { false },
    /** "Give a channel's repeats one number" (Settings): off by default, so learned numbers never move. */
    private val oneNumberForRepeats: suspend () -> Boolean = { false },
    /** "Tidier channel names" (Settings, off by default): plain letters, and separator rows hidden as they arrive. */
    private val plainNames: suspend () -> Boolean = { false },
    /** "Match guides more loosely" (Settings, off by default). */
    private val looseGuideMatch: suspend () -> Boolean = { false },
    private val guideIdOnly: suspend () -> Boolean = { false },
    private val stalker: app.tiviate.data.stalker.StalkerPortal = app.tiviate.data.stalker.StalkerPortal(http),
    /** Groups locked with the PIN ([Parental.groupKey]): films in them stay there. */
    private val lockedGroups: suspend () -> Set<String> = { emptySet() },
) {

    /**
     * Playlists and Xtream channel lists are one big download, and panels often build them before sending a byte:
     * the shared client's 20 s read timeout cut them off ("Playlist download failed: timeout"). Same pool, longer waits.
     */
    private val slowHttp: OkHttpClient = http.newBuilder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    suspend fun sync(playlistId: Long, onProgress: (Int) -> Unit = {}): PlaylistSyncResult = withContext(Dispatchers.IO) {
        val playlist = db.playlists().get(playlistId) ?: throw SyncException("Playlist not found")
        val stamp = clock()
        val m3u = playlist.type == PlaylistType.M3U_URL || playlist.type == PlaylistType.M3U_FILE
        // What to load: Live TV off (a films-only account) keeps no channels and asks for none, unless the films are in the list.
        val filmsInList = m3u && LibraryRepository.libraryCreds(playlist) == null && (playlist.loadMovies || playlist.loadSeries)
        if (!playlist.loadLive) {
            db.channels().deleteAll(playlist.id)
            if (!filmsInList) {
                db.playlists().markSynced(playlist.id, stamp, null)
                return@withContext PlaylistSyncResult(0, 0, null)
            }
        }
        try {
            val writer = ChannelWriter(playlist.id, stamp, onProgress)
            val keepOneNumber = oneNumberForRepeats()
            val prefixes = NameEditor.parse(playlist.namePrefixes)
            val suffixes = NameEditor.parse(playlist.nameSuffixes)
            val plain = plainNames()
            writer.cleanName = { NameEditor.clean(it, prefixes, suffixes, plain) }
            writer.hideSeparators = plain
            writer.keep = playlist.loadLive
            val hidden = db.organise().hiddenGroupNames(playlist.id)
            if (skipHiddenGroups()) writer.skipGroups = hidden.toHashSet()
            val titles = TitleWriter(playlist, stamp, stayGroups(playlist.id) + hidden, db.organise().pickedKeys(playlist.id).toHashSet())
            // An update runs behind the lists being scrolled (report 501); a first load is what the viewer waits for.
            val result = behindTheScreen(playlist.lastSyncAt != null) { when (playlist.type) {
                PlaylistType.M3U_URL -> syncM3uUrl(playlist, writer, titles, keepOneNumber)
                PlaylistType.M3U_FILE -> openLocal(requireNotNull(playlist.url)).use { syncM3u(it, writer, titles, keepOneNumber) }
                PlaylistType.XTREAM -> syncXtream(playlist, writer)
                PlaylistType.STALKER -> syncStalker(playlist, writer)
            } }
            writer.flush()
            titles.flush()
            // Deleted while it loaded (GitHub #90: Delete no longer waits for a load that hangs): leave nothing behind.
            if (db.playlists().get(playlist.id) == null) {
                for (table in listOf("channel", "movie", "series", "list_episode")) db.deleteInBatches(table, "playlistId", playlist.id)
                throw SyncException("Playlist not found")
            }
            // An empty answer (expired account page, provider hiccup) must not wipe the viewer's channels
            // and everything set up on them: keep what is stored and report it.
            // With Live TV off, a list of channels only is a good answer too: it has no films.
            if (writer.count + titles.count == 0 && (playlist.loadLive || result.channels == 0)) throw SyncException("The provider sent no channels. Your channels were kept; try again later.")
            db.deleteStaleInBatches("channel", playlist.id, keepStamp = stamp)
            if (titles.listRead) titles.deleteStale()
            db.playlists().markSynced(playlist.id, stamp, result.detectedEpgUrl)
            result.serverTimezone?.let { db.playlists().setServerTimezone(playlist.id, it) }
            EpgLinker(db, clock, looseGuideMatch(), guideIdOnly()).relink(playlist.id)
            if (playlist.loadLive) result else result.copy(channels = 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e as? SyncException ?: SyncException(e.message ?: e.javaClass.simpleName, e)
            db.playlists().setError(playlist.id, error.message)
            throw error
        }
    }

    /**
     * An M3U link. A panel's get.php link that times out or is refused (many panels answer get.php with a made-up status
     * such as HTTP 884, or take longer than any read timeout to build a big list) loads the same channels through the
     * panel's JSON API (player_api.php) with the login in the link: TiviMate and other players do the same.
     */
    private fun syncM3uUrl(p: PlaylistEntity, writer: ChannelWriter, titles: TitleWriter, keepOneNumber: Boolean): PlaylistSyncResult {
        val url = app.tiviate.core.m3u.ShareLinks.direct(requireNotNull(p.url))
        val panel = app.tiviate.core.xtream.xtreamCredentialsFromM3uUrl(url)
        return try {
            slowHttp.getOrThrow(url, p.userAgent, "Playlist").use {
                syncM3u(it.body.byteStream(), writer, titles, keepOneNumber, single = p.name to url, base = it.request.url)
            }
                // An error page instead of a list (blocked get.php): the API may still answer.
                .also { if (writer.count + titles.count == 0 && panel != null) throw SyncException("Playlist download failed: no channels in the answer") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (panel == null) throw e
            // A note, not a problem report: the provider's link failed and Tiviate carried on (report 312 was noise).
            app.tiviate.data.EventLog.note("Sync", "${p.name}: the M3U link failed (${e.message}); loading through the panel's API")
            try {
                // Keys as the M3U gives them, so favourites, numbers and hidden channels stay on their channels.
                syncXtream(p, writer.restart(), panel, m3uKeys = true)
            } catch (api: CancellationException) {
                throw api
            } catch (api: Exception) {
                throw SyncException("${e.message}. The panel's API failed too: ${api.message}", e)
            }
        }
    }

    /** [single]: the playlist's name and link, for a link that turns out to be one stream (it becomes that one channel). */
    private fun syncM3u(input: InputStream, writer: ChannelWriter, titles: TitleWriter, keepOneNumber: Boolean, single: Pair<String, String>? = null, base: okhttp3.HttpUrl? = null): PlaylistSyncResult {
        val keys = StableKeyAssigner()
        var epgUrl: String? = null
        // With the setting on, a channel listed several times (multi-source) keeps one number — its
        // repeats are its extra links, not extra channels. Off by default: learned numbers stay put.
        var autoNumber = 0
        val numbers = HashMap<String, Int>()
        val stats = M3uParser.parse(
            input.source().buffer(),
            onHeader = { header -> if (epgUrl == null) epgUrl = header.epgUrls.joinToString(",").ifEmpty { null } },
        ) { e ->
            val position = writer.count + titles.moved + 1 // films keep their number, so no channel's moves
            val key = keys.keyFor(null, e.tvgId, e.name, e.groupTitle)
            if (titles.take(e, key, base)) return@parse
            writer.add(
                ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = key,
                    number = e.tvgChno ?: (if (keepOneNumber) numbers.getOrPut(key.replace(REPEAT_SUFFIX, "")) { ++autoNumber } else position),
                    name = e.name,
                    groupName = e.groupTitle,
                    logoUrl = e.tvgLogo,
                    streamUrl = e.url,
                    tvgId = e.tvgId,
                    tvgName = e.tvgName,
                    userAgent = e.userAgent,
                    referrer = e.referrer,
                    headers = app.tiviate.core.m3u.StoredHeaders.encode(e.headers),
                    epgRef = null,
                    logoFallback = null,
                    catchupDays = e.catchupDays,
                    catchupType = e.catchup,
                    catchupSource = e.catchupSource,
                    drmScheme = e.drmScheme,
                    drmLicense = e.drmLicense,
                    manifestType = e.manifestType,
                    sortIndex = position,
                    syncStamp = writer.stamp,
                ),
            )
        }
        titles.listRead = true
        // A viewer's email: a channel's own link (an HLS stream, "works in any web browser") added as an M3U link.
        if (stats.hlsStream && single != null) {
            val (name, link) = single
            // shortcut: drops only unwritten rows (up to BATCH); a live segment list has a handful, a 500+ segment film list would leave some.
            writer.restart() // a segment list's #EXTINF lines went in as "channels"
            writer.add(
                ChannelEntity(
                    playlistId = writer.playlistId, stableKey = keys.keyFor(null, null, name, null), number = 1, name = name,
                    groupName = null, logoUrl = null, streamUrl = link, tvgId = null, tvgName = null, userAgent = null, referrer = null,
                    epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 1, syncStamp = writer.stamp,
                ),
            )
            return PlaylistSyncResult(1, 0, null)
        }
        return PlaylistSyncResult(stats.entries - titles.moved, stats.skipped, epgUrl)
    }

    private fun syncXtream(
        p: PlaylistEntity,
        writer: ChannelWriter,
        login: XtreamCredentials? = null,
        m3uKeys: Boolean = false,
    ): PlaylistSyncResult {
        val main = login?.server?.let(XtreamUrls::normalizeServer) ?: XtreamUrls.normalizeServer(requireNotNull(p.xtreamServer))
        var creds = login?.copy(server = main) ?: XtreamCredentials(main, requireNotNull(p.xtreamUser), requireNotNull(p.xtreamPass))
        fun account(c: XtreamCredentials) = http.getOrThrow(XtreamUrls.api(c), p.userAgent, "Account").use { XtreamJson.account(it.body.source()) }
        val account = try {
            account(creds)
        } catch (e: SyncException) {
            // Backup addresses belong to Xtream accounts; an M3U link has none to move to.
            if (login != null) throw e
            // The server doesn't answer: the provider's other addresses. The one that answers becomes the
            // server, so live TV, films and the guide all use it; the old one waits as a backup for next time.
            val backups = app.tiviate.core.xtream.XtreamServers.parse(p.xtreamBackupServers).filter { it != main }
            val (alt, found) = backups.firstNotNullOfOrNull { b -> runCatching { b to account(creds.copy(server = b)) }.getOrNull() } ?: throw e
            creds = creds.copy(server = alt)
            db.playlists().moveServerBlocking(p.id, alt, (listOf(main) + backups.filter { it != alt }).joinToString(", "))
            app.tiviate.data.EventLog.note("Sync", "${p.name}: the server didn't answer (${e.message}); ${java.net.URI(alt).host} did, and is the server now")
            found
        }
        if (!account.authorized) throw SyncException("Xtream login failed — check the server, username and password")
        val ext = XtreamUrls.preferredExtension(account.allowedFormats, p.preferHls)

        val categoryList = http.getOrThrow(XtreamUrls.api(creds, "get_live_categories"), p.userAgent, "Categories")
            .use { XtreamJson.categories(it.body.source()) }
        // No groups this time although the playlist had them: a provider error page, not a real change.
        // Going on would strip every channel of its group (and bring back channels of hidden groups).
        if (categoryList.isEmpty() && db.channels().hasGroupsBlocking(p.id)) {
            throw SyncException("The provider didn't send its groups. Your channels were kept; try again later.")
        }
        val categories = categoryList.associate { it.id to it.name }
        // A stream's id written another way finds its category by the one spelling, but only when no category has
        // the id exactly as written: "07" and "7" can be two different categories, and then each keeps its own.
        val byForm = HashMap<String, String>().apply { categoryList.forEach { putIfAbsent(categoryKey(it.id), it.id) } }
        fun categoryOf(id: String) = if (id in categories) id else byForm[categoryKey(id)]
        // Groups show in the provider's category order (not where their first channel happens to be):
        // each category gets a band of sort positions, and channels keep the provider's order inside it.
        val rank = HashMap<String, Int>().apply { categoryList.forEach { putIfAbsent(it.id, size) } }
        val band = Int.MAX_VALUE.toLong() / (categoryList.size + 2)

        val keys = StableKeyAssigner()
        // Where each stream already shows, as one number per stream and group (lists run to 100,000 streams).
        val groupNumber = HashMap<String, Long>().apply { categories.values.forEach { putIfAbsent(it, size.toLong()) } }
        fun place(streamId: Long, group: String) = streamId * 1_048_576 + groupNumber.getValue(group)
        val placed = HashSet<Long>()
        val placedByIds = HashSet<Long>()
        var loaded = 0
        // The whole channel list in one answer: big accounts take a while to send it.
        val count = slowHttp.getOrThrow(XtreamUrls.api(creds, "get_live_streams"), p.userAgent, "Channels").use { response ->
            XtreamJson.liveStreams(response.body.source()) { s ->
                // provider "num" values often repeat; list order keeps number entry unambiguous. A channel listed in
                // several groups has one number: its rows are one channel, and later channels keep their numbers.
                val position = loaded + 1
                val before = writer.count
                fun row(key: String, categoryId: String?, group: String?) = ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = key,
                    number = position,
                    name = s.name,
                    groupName = group,
                    logoUrl = s.icon,
                    streamUrl = XtreamUrls.live(creds, s.streamId, ext),
                    tvgId = s.epgChannelId,
                    tvgName = null,
                    userAgent = null,
                    referrer = null,
                    epgRef = null,
                    logoFallback = null,
                    catchupDays = if (s.tvArchive) s.tvArchiveDays else null,
                    catchupType = if (s.tvArchive) "xc" else null,
                    sortIndex = ((categoryId?.let(rank::get) ?: categoryList.size) * band + position)
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    syncStamp = writer.stamp,
                )
                // Newer panels put a stream in several groups (category_ids). Its first known group keeps the key it
                // always had ("x:<id>"), so favourites and history stay attached; each other group gets a row of its own
                // ("x:<id>@<category>", not a "#k" repeat, so "Play a channel's repeats as its sources" keeps it in that group).
                val ids = (listOfNotNull(s.categoryId) + s.otherCategoryIds).map { categoryOf(it) ?: it }
                val primary = ids.firstOrNull { it in categories } ?: s.categoryId
                val group = primary?.let(categories::get)
                // Some panels also list the stream once per group as separate items: a group category_ids already
                // gave it is not added again, but a plain repeat in the same group still is (it gets "#k" as before).
                val primarySlot = group?.let { place(s.streamId, it) }
                if (primarySlot == null || primarySlot !in placedByIds) {
                    writer.add(row(keys.keyFor(if (m3uKeys) null else s.streamId, s.epgChannelId, s.name, group), primary, group))
                    primarySlot?.let(placed::add)
                }
                for (id in ids) {
                    val other = categories[id] ?: continue
                    val slot = place(s.streamId, other)
                    if (!placed.add(slot)) continue
                    placedByIds += slot
                    writer.add(row("x:${s.streamId}@$id", id, other))
                }
                if (writer.count > before) loaded++
            }
        }
        return PlaylistSyncResult(count, 0, XtreamUrls.xmltv(creds), account.timezone)
    }

    /** Panels write one category id as 7, "7", 7.0, "07" or " 7 " in their two lists: one spelling so they match. */
    private fun categoryKey(id: String): String {
        val t = id.trim()
        return t.toLongOrNull()?.toString() ?: t.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && kotlin.math.abs(it) < 1e15 }?.toLong()?.toString() ?: t
    }

    /** A Stalker portal's channels, in its genres; each link is made when played (portal links expire). */
    private fun syncStalker(p: PlaylistEntity, writer: ChannelWriter): PlaylistSyncResult {
        val portal = requireNotNull(p.url)
        val lineup = stalker.lineup(portal, requireNotNull(p.xtreamUser), p.userAgent, p.xtreamPass)
        val root = portal.trim().substringBefore("://", "http") + "://" + portal.trim().substringAfter("://").substringBefore('/')
        for (c in lineup.channels) {
            val position = writer.count + 1
            writer.add(
                ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = "k:${c.id}",
                    number = c.number ?: position,
                    name = c.name,
                    groupName = c.genreId?.let(lineup.groups::get),
                    // Some portals give their logos as paths on the portal itself.
                    logoUrl = c.logo?.let { if (it.startsWith("/")) root + it else it },
                    streamUrl = app.tiviate.data.stalker.StalkerLinks.of(p.id, c.cmd, c.id, c.tempLink),
                    tvgId = c.xmltvId,
                    tvgName = null,
                    userAgent = null,
                    referrer = null,
                    epgRef = null,
                    logoFallback = null,
                    // GitHub #111: the portal's archive, played through its own guide (Catchup.STALKER).
                    catchupDays = c.archiveDays,
                    catchupType = c.archiveDays?.let { app.tiviate.core.catchup.Catchup.STALKER },
                    sortIndex = position,
                    syncStamp = writer.stamp,
                ),
            )
        }
        // The portal's own guide comes with the guide update (EpgSyncer.PORTAL_GUIDE), unless the playlist names an XMLTV link.
        return PlaylistSyncResult(writer.count, 0, null)
    }

    /** Buffers rows and writes them in transactions of [BATCH] to keep memory flat on large playlists. */
    private inner class ChannelWriter(val playlistId: Long, val stamp: Long, private val onProgress: (Int) -> Unit) {
        private val buffer = ArrayList<ChannelEntity>(BATCH)
        var cleanName: (String) -> String = { it }
        var skipGroups: Set<String> = emptySet()
        var hideSeparators = false
        /** False: Live TV isn't loaded, only the films in the list are. */
        var keep = true
        var count = 0
            private set

        /** Keeps the playlist's own name, shows the cleaned one, and dates new channels; its quality copies are told by the playlist's name (GitHub #202). */
        fun add(row: ChannelEntity) {
            if (!keep || (row.groupName != null && row.groupName in skipGroups)) return
            buffer += row.copy(
                originalName = row.name, name = cleanName(row.name), addedAt = stamp, hidden = row.hidden || (hideSeparators && NameEditor.isSeparator(row.name)),
                qualityFamily = QualityFamily.of(row.name), qualityRank = QualityFamily.rank(row.name),
            )
            count++
            if (buffer.size >= BATCH) flush()
        }

        /** Starts over for a second source after the first failed part way: rows already written are overwritten by key. */
        fun restart(): ChannelWriter {
            buffer.clear()
            count = 0
            return this
        }

        fun flush() {
            if (buffer.isEmpty()) return
            db.channels().upsertBlocking(playlistId, ArrayList(buffer))
            buffer.clear()
            onProgress(count)
        }
    }

    /** The groups the viewer locked or gave to a kids profile: their films stay on Live TV, where that holds. */
    private suspend fun stayGroups(playlistId: Long): Set<String> {
        val locked = lockedGroups().mapNotNull { key -> key.removePrefix(Parental.groupKey(playlistId, "")).takeIf { it != key } }
        val kids = db.profiles().all().filter { it.kids }.flatMap { Profiles.decode(it.allowed) }
            .mapNotNull { key -> key.removePrefix(Profiles.groupKey(playlistId, "")).takeIf { it != key } }
        return HashSet(locked + kids)
    }

    /**
     * The films and series an M3U playlist lists ([M3uTitles]) go to Movies & Series, each with its whole link (Reddit,
     * pruebasa and Expensive-Elk3791: they were on Live TV only). A panel's own film links leave Live TV; film files of other
     * lists show in both, as some lists have them as channels. What the viewer set up on Live TV stays there too: favourites,
     * own groups ([picked]) and hidden, locked or kids groups ([stay], whose films don't show in Movies & Series).
     */
    private inner class TitleWriter(private val p: PlaylistEntity, private val stamp: Long, private val stay: Set<String>, private val picked: Set<String>) {
        private val ownPanel = LibraryRepository.libraryCreds(p) != null
        // The panel's own lists know more (LibrarySyncer): once they loaded, the playlist's are only left out of Live TV.
        private val writeMovies by lazy(LazyThreadSafetyMode.NONE) { !ownPanel || !db.vod().hasPanelMoviesBlocking(p.id) }
        private val writeSeries by lazy(LazyThreadSafetyMode.NONE) { !ownPanel || !db.vod().hasPanelSeriesBlocking(p.id) }
        private val movies = ArrayList<MovieEntity>()
        private val series = ArrayList<SeriesEntity>()
        private val episodes = ArrayList<ListEpisodeEntity>()
        private val shows = HashSet<Long>()
        /** The list came in full: what it no longer has can go. */
        var listRead = false
        /** Films and episodes found, and how many of them are off Live TV. */
        var count = 0
            private set
        var moved = 0
            private set

        /** True when [e] is a film or an episode and not a channel as well. */
        fun take(e: M3uEntry, key: String, base: okhttp3.HttpUrl?): Boolean {
            if (p.url == PlaylistRepository.DEMO_URI || e.groupTitle in stay) return false
            val t = if (e.drmScheme != null) {
                M3uTitles.ofClearKeyVod(e, ownPanel)
            } else {
                if (e.referrer != null || e.headers.isNotEmpty()) return false
                M3uTitles.of(e.name, e.url, ownPanel)
            } ?: return false
            val show = t.series
            if (!(if (show == null) p.loadMovies else p.loadSeries)) return false
            // An API catalogue may already own the library. Don't remove a DRM channel if its link cannot be stored.
            if (e.drmScheme != null && !(if (show == null) writeMovies else writeSeries)) return false
            val playback = if (e.drmScheme != null) VodPlayback.from(e) else null
            // A local list has no HTTP base. A bare relative path must never be treated as an Xtream file type.
            val url = if (playback != null && "://" !in e.url) {
                base?.resolve(e.url)?.toString() ?: return false
            } else e.url
            count++
            val link = url + e.userAgent?.let { "|$it" }.orEmpty()
            if (show == null) {
                if (writeMovies) movies += MovieEntity(p.id, t.id, e.name, e.groupTitle, e.tvgLogo, null, link, null, count, stamp, playback)
            } else if (writeSeries) {
                val id = t.seriesId!!
                if (shows.add(id)) series += SeriesEntity(p.id, id, show, e.groupTitle, e.tvgLogo, null, null, null, null, count, stamp)
                episodes += ListEpisodeEntity(p.id, t.id, id, t.season, t.episode, t.title, link, stamp, playback)
            }
            if (movies.size + episodes.size >= BATCH) flush()
            val leaves = (t.inPanel || t.explicitVod) && key !in picked
            if (leaves) moved++
            return leaves
        }

        fun flush() {
            if (movies.isNotEmpty()) db.vod().upsertMoviesBlocking(ArrayList(movies))
            // The episodes first: a series without any counts as the panel's.
            if (episodes.isNotEmpty()) db.vod().upsertListEpisodesBlocking(ArrayList(episodes))
            if (series.isNotEmpty()) db.vod().upsertSeriesBlocking(ArrayList(series))
            movies.clear(); episodes.clear(); series.clear()
        }

        fun deleteStale() {
            if (writeMovies) db.deleteStaleInBatches("movie", p.id, stamp)
            if (writeSeries) { db.deleteStaleInBatches("series", p.id, stamp); db.deleteStaleInBatches("list_episode", p.id, stamp) }
        }
    }

    private companion object {
        const val BATCH = 500
        /** The "#k" StableKeyAssigner gives the k-th row of the same channel (compiled once: lists run to 100,000 rows). */
        val REPEAT_SUFFIX = Regex("""#\d+$""")
    }
}

/** [work] with less of the processor than the screen gets, as the guide's. Not a suspend block: it must end on its thread. */
internal fun <T> behindTheScreen(on: Boolean = true, work: () -> T): T {
    if (!on) return work()
    val tid = android.os.Process.myTid()
    val priority = android.os.Process.getThreadPriority(tid)
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
    try { return work() } finally { android.os.Process.setThreadPriority(tid, priority) }
}
