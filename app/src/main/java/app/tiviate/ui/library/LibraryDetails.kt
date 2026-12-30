package app.tiviate.ui.library

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.meta.Kind
import app.tiviate.core.meta.Ratings
import app.tiviate.core.meta.TmdbCast
import app.tiviate.core.meta.TmdbDetails
import app.tiviate.core.xtream.XtreamDetails
import app.tiviate.core.xtream.XtreamEpisode
import app.tiviate.core.xtream.XtreamSeriesInfo
import app.tiviate.data.Follows
import app.tiviate.data.LibraryRepository
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.WatchProgressEntity
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.RemoteImage
import app.tiviate.ui.organise.TextInputDialog
import app.tiviate.ui.player.clock
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A film: backdrop and poster, its facts and story, Play / Resume, Trailer, My list and Favorite, the cast and more like it. */
@Composable
fun MovieDetailsScreen(playlistId: Long, streamId: Long) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val playlist by produceState<PlaylistEntity?>(null, playlistId) { value = graph.playlists.get(playlistId) }
    val movie by produceState<MovieEntity?>(null, playlistId, streamId) { value = graph.db.vod().movie(playlistId, streamId) }
    val details by produceState<XtreamDetails?>(null, playlist) { playlist?.let { value = graph.library.movieDetails(it, streamId) } }
    val key = LibraryRepository.movieKey(streamId)
    val progress by remember(playlistId) { graph.library.progressFor(playlistId, listOf(key)) }.collectAsStateWithLifecycle(emptyList())
    val downloads by remember { graph.settings.screenSettings.map { it.downloads } }.collectAsStateWithLifecycle(false)
    val category = movie?.category
    val alike by remember(playlistId, category, movie != null) {
        if (movie == null) kotlinx.coroutines.flow.flowOf(emptyList()) else graph.db.vod().moviesIn(playlistId, category, 21)
    }.collectAsStateWithLifecycle(emptyList())
    val context = LocalContext.current
    val m = movie ?: return
    if (pinFirst(playlistId, series = false, m.category)) return
    val p = playlist ?: return
    val stopped = progress.firstOrNull()?.takeIf { !it.finished && it.positionMs > 0 }
    val resumeAt = stopped?.positionMs
    val d = details ?: XtreamDetails()
    // Looked up once the provider's details (with the year) are in, so the right film is found.
    val (tmdb, ratings) = onlineInfo(Kind.MOVIE, m.name.takeIf { details != null }, d.year?.toIntOrNull())
    if (ageFirst(tmdb?.certification)) return
    // Trakt and Simkl: a film watched there shows as watched, and "Mark watched" goes to them.
    val year = d.year?.take(4)?.toIntOrNull() ?: app.tiviate.core.meta.TitleCleaner.year(m.name)
    val trackers by remember { graph.trackers.connected }.collectAsStateWithLifecycle(emptySet())
    val trackerStates by remember { graph.trackers.states }.collectAsStateWithLifecycle(emptyMap())
    val watchedThere by produceState(false, trackerStates, m.name, year, tmdb?.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { trackerStates.values.any { it.movieWatched(m.name, year, tmdb?.id, tmdb?.imdbId) } }
    }
    val watched = watchedThere || progress.firstOrNull()?.finished == true
    DetailsLayout(
        title = m.name,
        kicker = m.category,
        poster = m.poster,
        backdrop = d.backdrop ?: graph.meta.image(tmdb?.backdrop, "w780"),
        parts = filmParts(d),
        rating = d.rating ?: m.rating,
        badges = ageBadge(tmdb?.certification) + ratingBadges(ratings) + listOfNotNull(("details_watched" to t("Watched")).takeIf { watched }),
        plot = d.plot ?: tmdb?.overview,
        director = d.director,
        castNames = d.cast,
        cast = tmdb?.cast.orEmpty(),
        onPerson = { nav.push(Screen.Person(playlistId, it)) },
        watched = stopped?.let { (it.positionMs.toFloat() / it.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f) to tf("%s left", clock(it.durationMs - it.positionMs)) },
        actions = { first ->
            // Phones: Play across the width, in the thumb's reach.
            val phone = LocalFormFactor.current == FormFactor.PHONE
            Row(if (phone) Modifier.fillMaxWidth() else Modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val share = if (phone) Modifier.weight(1f) else Modifier
                if (resumeAt != null) {
                    ActionButton(tf("Resume from %s", clock(resumeAt)), { nav.push(Screen.VodPlayer(graph.library.moviePlay(p, m, resumeAt))) }, first.then(share), primary = true, tag = "movie_resume", icon = Icons.Rounded.PlayArrow)
                    ActionButton(t("From the start"), { nav.push(Screen.VodPlayer(graph.library.moviePlay(p, m, 0))) }, share, tag = "movie_play", icon = Icons.Rounded.Replay)
                } else {
                    ActionButton(t("Play"), { nav.push(Screen.VodPlayer(graph.library.moviePlay(p, m, 0))) }, first.then(share), primary = true, tag = "movie_play", icon = Icons.Rounded.PlayArrow)
                }
            }
            // A portal's link is made at play time (and expires): no download for its films.
            ExtraButtons(
                playlistId, key, d.trailer, m.name, if (downloads && p.type != app.tiviate.data.db.PlaylistType.STALKER) ({ startDownload(context, graph, graph.library.moviePlay(p, m, 0)) }) else null,
                markWatched = if (trackers.isEmpty() || watched) null else ({
                    val length = ((d.durationSec ?: 0) * 1000L).coerceAtLeast(1)
                    val film = app.tiviate.data.Media(app.tiviate.core.meta.TitleCleaner.clean(m.name), year, tmdb?.id, tmdb?.imdbId)
                    graph.appScope.launch {
                        graph.library.saveProgress(graph.library.moviePlay(p, m, 0), length, length)
                        graph.trackers.markWatched(listOf(film))
                    }
                }),
            )
        },
        more = alike.filter { it.streamId != streamId }.take(20),
        onMore = { nav.push(if (it is MovieEntity) Screen.MovieDetails(playlistId, it.streamId) else Screen.SeriesDetails(playlistId, (it as SeriesEntity).seriesId)) },
    )
}

/** A title of a locked group (Settings → Parental control; Reddit, WillingObscurity): the PIN first, Cancel goes back. */
@Composable
private fun pinFirst(playlistId: Long, series: Boolean, group: String?): Boolean {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle<app.tiviate.data.AppSettings?>(null)
    val unlocked by graph.player.unlocked.collectAsStateWithLifecycle()
    val s = settings ?: return true
    if (unlocked || !app.tiviate.data.Parental.libraryLocked(s, playlistId, series, group)) return false
    app.tiviate.ui.components.PinDialog(t("Enter the PIN"), onPin = { pin ->
        app.tiviate.data.Parental.matches(s, pin).also { if (it) graph.player.unlock() }
    }, onCancel = { nav.back() })
    return true
}

/** Downloads [play] with the recordings (they list, play and delete it), and says so. */
private fun startDownload(context: android.content.Context, graph: app.tiviate.AppGraph, play: app.tiviate.data.VodPlay) {
    graph.appScope.launch { app.tiviate.data.record.Recordings.download(context, play) }
    android.widget.Toast.makeText(context, tf("Downloading %s. It's in Recordings.", play.title), android.widget.Toast.LENGTH_LONG).show()
}

/** Where a series goes on: the episode stopped in (resume), the one after the last watched, else the first. */
internal data class SeriesStart(val episode: XtreamEpisode, val atMs: Long, val resume: Boolean, val next: Boolean)

internal fun seriesStart(episodes: List<XtreamEpisode>, progress: List<WatchProgressEntity>): SeriesStart? {
    val first = episodes.firstOrNull() ?: return null
    val last = progress.maxByOrNull { it.updatedAt } ?: return SeriesStart(first, 0, resume = false, next = false)
    val i = episodes.indexOfFirst { LibraryRepository.episodeKey(it.id) == last.itemKey }
    if (i < 0) return SeriesStart(first, 0, resume = false, next = false)
    if (!last.finished && last.positionMs > 0) return SeriesStart(episodes[i], last.positionMs, resume = true, next = false)
    // The last one watched to the end: the next, or (all seen) the first again.
    return episodes.getOrNull(i + 1)?.let { SeriesStart(it, 0, resume = false, next = true) } ?: SeriesStart(first, 0, resume = false, next = false)
}

/** A series: backdrop and poster, its facts, Play (where the viewer goes on), Trailer / My list / Favorite, its seasons and episodes, more like it. */
@Composable
fun SeriesDetailsScreen(playlistId: Long, seriesId: Long) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val playlist by produceState<PlaylistEntity?>(null, playlistId) { value = graph.playlists.get(playlistId) }
    val series by produceState<SeriesEntity?>(null, playlistId, seriesId) { value = graph.db.vod().seriesItem(playlistId, seriesId) }
    var info by remember { mutableStateOf<XtreamSeriesInfo?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(playlist, attempt) {
        val p = playlist ?: return@LaunchedEffect
        failed = false
        // A cancelled load (the page left, or loading again) is not a failure: runCatching took it for one, and a page
        // that loaded twice said "couldn't be loaded" over its episodes.
        try { info = graph.library.seriesInfo(p, seriesId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Tiviate", "Series $seriesId: episodes not loaded", e); failed = true }
    }
    // Opening the page counts as having seen what's new ("New episodes" goes away).
    LaunchedEffect(seriesId) { graph.library.markSeen(playlistId, seriesId); Follows.seen(graph.settings, playlistId, seriesId) }
    val following by remember(playlistId, seriesId) { graph.settings.screenSettings.map { Follows.following(it, playlistId, seriesId) } }.collectAsStateWithLifecycle(false)
    val context = LocalContext.current
    // Android 13+: the new-episode notification needs this permission (the NEW tag shows without it).
    val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val episodes = info?.episodes.orEmpty()
    val keys = remember(episodes) { episodes.map { LibraryRepository.episodeKey(it.id) } }
    val progress by remember(playlistId, keys) { graph.library.progressFor(playlistId, keys) }.collectAsStateWithLifecycle(emptyList())
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    val category = series?.category
    val alike by remember(playlistId, category, series != null) {
        if (series == null) kotlinx.coroutines.flow.flowOf(emptyList()) else graph.db.vod().seriesIn(playlistId, category, 21)
    }.collectAsStateWithLifecycle(emptyList())
    val s = series ?: return
    if (pinFirst(playlistId, series = true, s.category)) return
    val p = playlist ?: return
    val d = info?.details
    val (tmdb, ratings) = onlineInfo(Kind.TV, s.name, (s.year ?: d?.year)?.toIntOrNull())
    if (ageFirst(tmdb?.certification)) return
    val start = remember(episodes, progress) { seriesStart(episodes, progress) }
    // Trakt and Simkl: episodes watched there show as watched, and "Mark season watched" goes to them.
    val year = (s.year ?: d?.year)?.take(4)?.toIntOrNull() ?: app.tiviate.core.meta.TitleCleaner.year(s.name)
    val trackers by remember { graph.trackers.connected }.collectAsStateWithLifecycle(emptySet())
    val trackerStates by remember { graph.trackers.states }.collectAsStateWithLifecycle(emptyMap())
    val watchedThere by produceState(emptySet<Pair<Int, Int>>(), trackerStates, s.name, year, tmdb?.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { trackerStates.values.flatMapTo(HashSet()) { it.episodesWatched(s.name, year, tmdb?.id, tmdb?.imdbId) } }
    }
    val show = if (trackers.isEmpty()) null else app.tiviate.data.Media(app.tiviate.core.meta.TitleCleaner.clean(s.name), year, tmdb?.id, tmdb?.imdbId, show = true)
    DetailsLayout(
        title = s.name,
        kicker = s.category,
        poster = s.cover,
        backdrop = s.backdrop ?: d?.backdrop ?: graph.meta.image(tmdb?.backdrop, "w780"),
        badges = ageBadge(tmdb?.certification) + ratingBadges(ratings),
        cast = tmdb?.cast.orEmpty(),
        onPerson = { nav.push(Screen.Person(playlistId, it)) },
        parts = listOfNotNull(s.year ?: d?.year, s.genre ?: d?.genre, if (seasons.isNotEmpty()) tf("%d seasons", seasons.size) else null),
        rating = s.rating ?: d?.rating,
        plot = s.plot ?: d?.plot ?: tmdb?.overview,
        director = s.director ?: d?.director,
        castNames = s.castNames ?: d?.cast,
        // The focus waits for the episodes: Play goes where the viewer stopped.
        focusKey = info != null || failed,
        actions = { first ->
            when {
                failed -> {
                    Text(t("The episodes couldn't be loaded."), style = AppTextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize))
                    ActionButton(t("Try again"), { attempt++ }, first, tag = "series_retry")
                }
                info == null -> Text(t("Loading episodes…"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                start != null -> {
                    val e = start.episode
                    val label = when {
                        start.resume -> tf("Resume from %s", clock(start.atMs))
                        start.next -> t("Next episode")
                        else -> t("Play")
                    } + " · S${e.season} E${e.episode}"
                    val wide = if (LocalFormFactor.current == FormFactor.PHONE) Modifier.fillMaxWidth() else Modifier
                    ActionButton(label, { nav.push(Screen.VodPlayer(graph.library.episodePlay(p, s.seriesId, s.name, e, s.cover, start.atMs))) }, first.then(wide), primary = true, tag = "series_play", icon = Icons.Rounded.PlayArrow)
                }
            }
            // No episodes listed (no Play): the first focus goes to My list.
            ExtraButtons(playlistId, LibraryRepository.seriesKey(seriesId), s.trailer ?: d?.trailer, s.name, null, if (info != null && start == null) first else Modifier, notify = following to {
                if (!following && android.os.Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                graph.appScope.launch { Follows.toggle(context, graph.settings, playlistId, seriesId, s.name, info?.episodes) }
            })
        },
        below = if (info == null || episodes.isEmpty()) null else ({ Episodes(p, s, episodes, seasons, progress, watchedThere, show) }),
        more = alike.filter { it.seriesId != seriesId }.take(20),
        onMore = { nav.push(if (it is SeriesEntity) Screen.SeriesDetails(playlistId, it.seriesId) else Screen.MovieDetails(playlistId, (it as MovieEntity).streamId)) },
    )
}

/** TMDB's page for the title and its ratings (OMDb); both null without keys. */
@Composable
private fun onlineInfo(kind: Kind, name: String?, year: Int?): Pair<TmdbDetails?, Ratings?> {
    val graph = LocalGraph.current
    val tmdb by produceState<TmdbDetails?>(null, kind, name, year) { if (name != null) value = graph.meta.titleInfo(kind, name, year) }
    val ratings by produceState<Ratings?>(null, tmdb?.imdbId) { tmdb?.imdbId?.let { value = graph.meta.ratings(it) } }
    return tmdb to ratings
}

/** D#177: the title's age rating (TMDB, the viewer's country first), as a badge. */
private fun ageBadge(rating: String?) = listOfNotNull(rating?.let { "details_age" to it })

/**
 * D#177: Settings → Parental control → "Ask for the PIN for titles rated" and this title's TMDB rating is at or above it:
 * the PIN first, Cancel goes back. Titles TMDB has no rating for aren't asked about.
 */
@Composable
private fun ageFirst(rating: String?): Boolean {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle<app.tiviate.data.AppSettings?>(null)
    val unlocked by graph.player.unlocked.collectAsStateWithLifecycle()
    val s = settings ?: return false
    if (unlocked || !app.tiviate.data.Parental.ageLocked(s, rating)) return false
    app.tiviate.ui.components.PinDialog(t("Enter the PIN"), onPin = { pin ->
        app.tiviate.data.Parental.matches(s, pin).also { if (it) graph.player.unlock() }
    }, onCancel = { nav.back() })
    return true
}

private fun ratingBadges(r: Ratings?) = listOfNotNull(r?.imdb?.let { "details_imdb" to "IMDb $it" }, r?.rottenTomatoes?.let { "details_rt" to "Rotten Tomatoes $it" })

/** A section's name over its row, as in Search and Settings. */
@Composable
private fun SectionTitle(text: String) {
    Text(text, style = AppTextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
}

/** The cast: wide cards, the photo (or the first letter) beside the name and the part; OK opens a person's page. */
@Composable
private fun CastRow(cast: List<TmdbCast>, onPerson: (Long) -> Unit) {
    val graph = LocalGraph.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(t("Cast"))
        LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(cast.take(15), key = { _, c -> c.id }) { i, c ->
                FocusSurface(onClick = { onPerson(c.id) }, modifier = Modifier.width(250.dp).testTag("details_cast_$i"), shape = RoundedCornerShape(14.dp), scale = 1.04f, edge = Tokens.TileEdge) {
                    Row(Modifier.height(84.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.fillMaxHeight().aspectRatio(2f / 3f).background(Tokens.Raised), contentAlignment = Alignment.Center) {
                            Text(c.name.take(1), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.TitleSize))
                            RemoteImage(graph.meta.image(c.photo, "w185"), Modifier.fillMaxSize())
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                            c.character?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
                        }
                    }
                }
            }
        }
    }
}

/** More of the same group: posters, OK opens one's page. */
@Composable
private fun MoreRow(titles: List<Any>, onOpen: (Any) -> Unit) {
    if (titles.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(t("More like this"))
        LazyRow(Modifier.roomForFocus().testTag("details_more"), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(titles, key = { _, it -> if (it is MovieEntity) "m${it.streamId}" else "s${(it as SeriesEntity).seriesId}" }) { i, item ->
                val (name, art) = if (item is MovieEntity) item.name to item.poster else (item as SeriesEntity).name to item.cover
                PosterCard(name, art, "details_more_$i", width = 112.dp) { onOpen(item) }
            }
        }
    }
}

/**
 * Trailer (when the provider has one), My list, Favorite, Download (when Settings → Recording allows it), for a series
 * Notify me ([notify]: on or off, and its toggle), and Mark watched (a film, with Trakt or Simkl).
 */
@Composable
private fun ExtraButtons(playlistId: Long, itemKey: String, trailer: String?, title: String, download: (() -> Unit)?, first: Modifier = Modifier, notify: Pair<Boolean, () -> Unit>? = null, markWatched: (() -> Unit)? = null) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onList by remember(playlistId, itemKey) { graph.library.isMarked(playlistId, itemKey, LibraryRepository.MY_LIST) }.collectAsStateWithLifecycle(false)
    val favorite by remember(playlistId, itemKey) { graph.library.isMarked(playlistId, itemKey, LibraryRepository.FAVORITE) }.collectAsStateWithLifecycle(false)
    if (LocalFormFactor.current == FormFactor.PHONE) {
        // Phones: icons with their names under them, side by side, as video apps on phones have them.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (trailer != null) IconAction(Icons.Rounded.Movie, t("Trailer"), "details_trailer") { Trailer.open(context, trailer, title) }
            IconAction(if (onList) Icons.Rounded.Check else Icons.Rounded.Add, if (onList) t("On my list") else t("My list"), "details_mylist") {
                scope.launch { graph.library.toggleMark(playlistId, itemKey, LibraryRepository.MY_LIST) }
            }
            IconAction(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (favorite) t("In favorites") else t("Favorite"), "details_favorite") {
                scope.launch { graph.library.toggleMark(playlistId, itemKey, LibraryRepository.FAVORITE) }
            }
            if (download != null) IconAction(Icons.Rounded.Download, t("Download"), "movie_download", download)
            notify?.let { (on, toggle) -> IconAction(if (on) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsNone, if (on) t("Notifications on") else t("Notify me"), "details_notify", toggle) }
            if (markWatched != null) IconAction(Icons.Rounded.CheckCircle, t("Mark watched"), "movie_mark_watched", markWatched)
        }
        return
    }
    LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (trailer != null) item { ActionButton(t("Trailer"), { Trailer.open(context, trailer, title) }, tag = "details_trailer", icon = Icons.Rounded.Movie) }
        item {
            ActionButton(
                if (onList) t("On my list") else t("My list"), { scope.launch { graph.library.toggleMark(playlistId, itemKey, LibraryRepository.MY_LIST) } }, first,
                tag = "details_mylist", icon = if (onList) Icons.Rounded.Check else Icons.Rounded.Add,
            )
        }
        item {
            ActionButton(
                if (favorite) t("In favorites") else t("Favorite"), { scope.launch { graph.library.toggleMark(playlistId, itemKey, LibraryRepository.FAVORITE) } },
                tag = "details_favorite", icon = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            )
        }
        if (download != null) item { ActionButton(t("Download"), download, tag = "movie_download", icon = Icons.Rounded.Download) }
        notify?.let { (on, toggle) ->
            item { ActionButton(if (on) t("Notifications on") else t("Notify me"), toggle, tag = "details_notify", icon = if (on) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsNone) }
        }
        if (markWatched != null) item { ActionButton(t("Mark watched"), markWatched, tag = "movie_mark_watched", icon = Icons.Rounded.CheckCircle) }
    }
}

/** A phone's action: its icon over its name, a wide touch target. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.IconAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = Modifier.weight(1f).testTag(tag), container = Tokens.Surface, edge = Tokens.TileEdge, shape = RoundedCornerShape(16.dp), scale = 1f) {
        Column(Modifier.align(Alignment.Center).padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
        }
    }
}

/**
 * Seasons and the chosen season's episodes. TV: the seasons as tabs (moving onto one shows it), the episodes as a row of
 * cards with their pictures; phones: season chips and a list. Go to episode for long seasons.
 */
@Composable
private fun Episodes(
    p: PlaylistEntity, s: SeriesEntity, episodes: List<XtreamEpisode>, seasons: List<Int>, progress: List<WatchProgressEntity>,
    /** (season, episode) watched on Trakt or Simkl. */
    elsewhere: Set<Pair<Int, Int>> = emptySet(),
    /** The series as Trakt and Simkl take it, while one is connected: "Mark season watched" goes there too. */
    show: app.tiviate.data.Media? = null,
) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val tv = LocalFormFactor.current == FormFactor.TV
    val context = LocalContext.current
    val downloads by remember { graph.settings.screenSettings.map { it.downloads } }.collectAsStateWithLifecycle(false)
    val byKey = progress.associateBy { it.itemKey }
    fun done(e: XtreamEpisode) = byKey[LibraryRepository.episodeKey(e.id)]?.finished == true || (e.season to e.episode) in elsewhere
    var season by remember(seasons) {
        // Open on the season of the episode watched last, otherwise the first.
        mutableIntStateOf(progress.maxByOrNull { it.updatedAt }?.let { last -> episodes.firstOrNull { LibraryRepository.episodeKey(it.id) == last.itemKey }?.season } ?: seasons.firstOrNull() ?: 1)
    }
    val inSeason = remember(episodes, season) { episodes.filter { it.season == season } }
    val requesters = remember(inSeason) { List(inSeason.size) { FocusRequester() } }
    val row = rememberLazyListState()
    var asking by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(target) {
        val n = target ?: return@LaunchedEffect
        if (inSeason.isEmpty()) return@LaunchedEffect // coerceIn(0, -1) below would throw
        val index = inSeason.indexOfFirst { it.episode == n }.takeIf { it >= 0 } ?: (n - 1).coerceIn(0, inSeason.lastIndex)
        if (tv) row.scrollToItem(index) // a card out of view isn't there to take the focus
        requesters.getOrNull(index)?.let { focusSoon(it) }
        target = null
    }
    val scope = rememberCoroutineScope()
    var downloadAsk by remember { mutableStateOf(false) }
    fun play(e: XtreamEpisode, at: Long) = nav.push(Screen.VodPlayer(graph.library.episodePlay(p, s.seriesId, s.name, e, s.cover, at)))
    // Hold OK (a long press on phones) downloads one, when Settings → Recording allows downloads.
    fun downloadOf(e: XtreamEpisode): (() -> Unit)? = if (downloads && p.type != app.tiviate.data.db.PlaylistType.STALKER) { { startDownload(context, graph, graph.library.episodePlay(p, s.seriesId, s.name, e, s.cover, 0)) } } else null
    // The whole season watched at once, or downloaded (now, or tonight at 2:00), one episode after another.
    val allWatched = inSeason.isNotEmpty() && inSeason.all(::done)
    val seasonActions = @Composable {
        if (!allWatched && inSeason.isNotEmpty()) ActionButton(t("Mark season watched"), {
            scope.launch { graph.library.markWatched(p, s, inSeason) }
            show?.let { sh -> graph.appScope.launch { graph.trackers.markWatched(inSeason.map { sh.copy(season = it.season, episode = it.episode) }) } }
        }, tag = "series_season_watched", icon = Icons.Rounded.CheckCircle)
        if (downloads && p.type != app.tiviate.data.db.PlaylistType.STALKER && inSeason.isNotEmpty()) ActionButton(t("Download season"), { downloadAsk = true }, tag = "series_season_download", icon = Icons.Rounded.Download)
        if (inSeason.size > 30) ActionButton(t("Go to episode"), { asking = true }, tag = "series_goto", icon = Icons.Rounded.Search)
    }
    if (tv) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // The season's actions beside the title: after the tabs, a long series (25 seasons) had them out of sight.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { SectionTitle(t("Episodes")) }
                seasonActions()
            }
            if (seasons.size > 1) LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(seasons, key = { "s$it" }) { n ->
                    // Moving through the seasons shows each one's episodes.
                    SeasonTab(n, episodes.count { it.season == n }, n == season, Modifier.onFocusChanged { if (it.hasFocus) season = n }) { season = n }
                }
            }
            LazyRow(state = row, modifier = Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                itemsIndexed(inSeason, key = { _, e -> e.id }) { i, e ->
                    val prog = byKey[LibraryRepository.episodeKey(e.id)]
                    val at = prog?.takeIf { !it.finished && it.positionMs > 0 }?.positionMs ?: 0
                    EpisodeCard(e, prog, done(e), at, s.cover, Modifier.focusRequester(requesters[i]).testTag("series_episode_$i"), downloadOf(e)) { play(e, at) }
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Episodes"))
            if (seasons.size > 1) {
                LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(seasons, key = { it }) { n -> Chip(tf("Season %d", n), n == season, "series_season_$n") { season = n } }
                }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { seasonActions() }
            inSeason.forEachIndexed { i, e ->
                val prog = byKey[LibraryRepository.episodeKey(e.id)]
                val at = prog?.takeIf { !it.finished && it.positionMs > 0 }?.positionMs ?: 0
                EpisodeRow(e, prog, done(e), at, s.cover, Modifier.focusRequester(requesters[i]).testTag("series_episode_$i"), downloadOf(e)) { play(e, at) }
            }
        }
    }
    if (downloadAsk) {
        fun queue(at: Long?) {
            downloadAsk = false
            val plays = inSeason.map { graph.library.episodePlay(p, s.seriesId, s.name, it, s.cover, 0) }
            graph.appScope.launch { app.tiviate.data.record.Recordings.downloadAll(context, plays, at) }
            android.widget.Toast.makeText(context, tf("Downloading %d episodes. They're in Recordings.", plays.size), android.widget.Toast.LENGTH_LONG).show()
        }
        app.tiviate.ui.player.ChoiceDialog(
            t("Download season"),
            listOf(
                app.tiviate.ui.player.Choice(t("Now"), false) { queue(null) },
                app.tiviate.ui.player.Choice(t("Tonight at 2:00"), false) { queue(app.tiviate.data.record.Recordings.tonightAt2(System.currentTimeMillis())) },
            ),
            tag = "series_download_when", onDismiss = { downloadAsk = false },
        )
        // On a TV, Back is the page's: it left the series page with the question still open.
        androidx.activity.compose.BackHandler { downloadAsk = false }
    }
    if (asking) {
        TextInputDialog(
            t("Go to episode"), t("Episode number"), "",
            onSave = { v -> asking = false; target = v.trim().toIntOrNull() },
            onCancel = { asking = false }, tag = "series_goto_dialog",
        )
    }
}

/** A season's tab: its number and how many episodes; the one shown is filled. */
@Composable
private fun SeasonTab(n: Int, count: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick, modifier = modifier.testTag("series_season_$n"), shape = Tokens.PillShape, scale = 1.04f,
        container = if (selected) Tokens.Cyan else Tokens.Surface, focusedContainer = if (selected) Tokens.Text else Tokens.Focused,
        edge = if (selected) null else Tokens.TileEdge,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tf("Season %d", n), maxLines = 1, style = AppTextStyle(color = if (selected) Tokens.Background else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            Text("$count", maxLines = 1, style = AppTextStyle(color = if (selected) Tokens.Background else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
        }
    }
}

/** An episode on a TV: a wide card, its picture (the series' poster without one, how far it was watched) beside number and title, length, the start of its story. */
@Composable
private fun EpisodeCard(e: XtreamEpisode, prog: WatchProgressEntity?, watched: Boolean, at: Long, fallback: String?, modifier: Modifier, onLongClick: (() -> Unit)?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    FocusSurface(
        onClick = onClick, onLongClick = onLongClick,
        modifier = modifier.width(380.dp).zIndex(if (focused) 1f else 0f).onFocusChanged { focused = it.isFocused },
        shape = RoundedCornerShape(16.dp), scale = 1.04f, edge = Tokens.TileEdge,
    ) {
        Row(Modifier.height(108.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f).background(Tokens.Raised), contentAlignment = Alignment.Center) {
                Text("E${e.episode}", style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.TitleSize, fontWeight = FontWeight.Bold))
                RemoteImage(e.image ?: fallback, Modifier.fillMaxSize())
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(30.dp).background(Tokens.Scrim, CircleShape).padding(5.dp))
                if (watched) Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).background(Tokens.Background.copy(alpha = 0.8f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, contentDescription = t("Watched"), tint = Tokens.Cyan, modifier = Modifier.size(16.dp)) }
                if (at > 0 && prog != null) ProgressLine((at.toFloat() / prog.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f), Modifier.align(Alignment.BottomStart))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                app.tiviate.ui.components.ScrollText("E${e.episode} · ${e.title}", style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                val facts = listOfNotNull(
                    e.airDate,
                    when {
                        watched -> t("Watched")
                        at > 0 && prog != null -> tf("%s left", clock(prog.durationMs - at))
                        else -> e.durationSec?.let { runtime(it) }
                    },
                )
                if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                Text(e.plot.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp))
            }
        }
    }
}

/** An episode on a phone: its picture (with how far it was watched, or a tick), number and title, length, the start of its story. */
@Composable
private fun EpisodeRow(e: XtreamEpisode, prog: WatchProgressEntity?, watched: Boolean, at: Long, fallback: String?, modifier: Modifier, onLongClick: (() -> Unit)?, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), scale = 1f, edge = Tokens.TileEdge) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Tokens.Raised), contentAlignment = Alignment.Center) {
                Text("E${e.episode}", style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                RemoteImage(e.image ?: fallback, Modifier.fillMaxSize())
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(32.dp).background(Tokens.Scrim, CircleShape).padding(5.dp))
                if (watched) Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).background(Tokens.Background.copy(alpha = 0.8f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, contentDescription = t("Watched"), tint = Tokens.Cyan, modifier = Modifier.size(14.dp)) }
                if (at > 0 && prog != null) ProgressLine((at.toFloat() / prog.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f), Modifier.align(Alignment.BottomStart))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("${e.episode}. ${e.title}", maxLines = 2, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                val facts = listOfNotNull(
                    when {
                        watched -> t("Watched")
                        at > 0 && prog != null -> tf("%s left", clock(prog.durationMs - at))
                        else -> e.durationSec?.let { runtime(it) }
                    },
                    e.airDate,
                )
                if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                e.plot?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp)) }
            }
        }
    }
}

/** The poster beside the details, rounded, with the title's first letter until (or without) the picture. */
@Composable
private fun PosterArt(poster: String?, title: String, width: Dp) {
    Box(
        Modifier.width(width).aspectRatio(2f / 3f).clip(RoundedCornerShape(18.dp)).background(Tokens.Raised)
            .border(1.dp, Tokens.Cyan.copy(alpha = 0.45f), RoundedCornerShape(18.dp)).testTag("details_poster"),
        contentAlignment = Alignment.Center,
    ) {
        Text(title.take(1), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 48.sp, fontWeight = FontWeight.Bold))
        RemoteImage(poster, Modifier.fillMaxSize())
    }
}

/**
 * A details page. TV and tablets: the backdrop fills the screen behind the poster and the text (darkened where the text
 * is), the episodes, cast and more like it below. Phones: the backdrop (or poster) heads the page, the rest under it.
 * [actions] get the requester for the first button; the focus goes there once [focusKey] is true. [watched]: how far
 * the film was watched and what is left.
 */
@Composable
private fun DetailsLayout(
    title: String, kicker: String?, poster: String?, backdrop: String?, parts: List<String>, rating: String?, plot: String?,
    director: String?, castNames: String?,
    actions: @Composable (Modifier) -> Unit,
    below: (@Composable () -> Unit)? = null,
    badges: List<Pair<String, String>> = emptyList(),
    cast: List<TmdbCast> = emptyList(),
    onPerson: (Long) -> Unit = {},
    focusKey: Boolean = true,
    watched: Pair<Float, String>? = null,
    more: List<Any> = emptyList(),
    onMore: (Any) -> Unit = {},
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(focusKey) { if (focusKey) focusSoon(first) }
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val noTmdb by remember { graph.settings.screenSettings.map { it.tmdbKey.isNullOrBlank() } }.collectAsStateWithLifecycle(false)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("library_details")) {
        val narrow = maxWidth < 600.dp
        val firstAction = Modifier.focusRequester(first)
        val heading = @Composable {
            // The group, unless the facts already say it (a group named after the genre).
            kicker?.takeIf { k -> k.isNotBlank() && parts.none { it.equals(k, ignoreCase = true) } }?.let {
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
            }
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = if (narrow) Tokens.TitleSize else 34.sp, fontWeight = FontWeight.ExtraBold, lineHeight = if (narrow) 30.sp else 40.sp, letterSpacing = (-0.3).sp))
            MetaLine(parts, if (badges.any { it.first == "details_imdb" }) null else rating, badges)
        }
        val body = @Composable {
            plot?.let { Text(it, maxLines = if (narrow) 6 else 3, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, lineHeight = 22.sp)) }
            director?.takeIf { it.isNotBlank() }?.let { Text(tf("Director: %s", it), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            castNames?.takeIf { it.isNotBlank() }?.let { Text(tf("Cast: %s", it), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            watched?.let { (part, left) ->
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProgressLine(part, Modifier.width(180.dp), height = 4.dp)
                    Text(left, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                }
            }
            Box(Modifier.padding(top = 4.dp)) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { actions(firstAction) } }
            // TMDB was there all along but hard to find (sofiane, 11 Dec): without a key, say what it adds and go there.
            if (noTmdb) FocusSurface(
                onClick = { app.tiviate.ui.settings.settingsOnApiKeys(); nav.push(Screen.Settings) },
                container = androidx.compose.ui.graphics.Color.Transparent, shape = Tokens.SmallShape, scale = 1f,
                modifier = Modifier.testTag("details_tmdb_hint"),
            ) {
                Text(
                    t("More details, pictures and cast: add a free TMDB key") + "  ›",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                )
            }
        }
        val text = @Composable { heading(); body() }
        val extras = @Composable {
            below?.invoke()
            if (cast.isNotEmpty()) CastRow(cast, onPerson)
            MoreRow(more, onMore)
        }
        if (narrow) {
            // Phones: the picture across the top fading into the page, Back on it, the poster over its foot beside the name;
            // then Play across the width, the actions, the story and the rest.
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(312.dp)) {
                    RemoteImage(backdrop ?: poster, Modifier.fillMaxWidth().height(230.dp).then(if (backdrop != null) Modifier.testTag("details_backdrop") else Modifier))
                    Box(Modifier.fillMaxWidth().height(230.dp).background(Brush.verticalGradient(0.3f to Tokens.Background.copy(alpha = 0.15f), 1f to Tokens.Background)))
                    val back = t("Back")
                    FocusSurface(
                        onClick = { nav.back() },
                        modifier = Modifier.padding(12.dp).size(44.dp).testTag("details_back").semantics { contentDescription = back },
                        container = Tokens.Background.copy(alpha = 0.65f), shape = CircleShape, scale = 1f,
                    ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Tokens.Text, modifier = Modifier.align(Alignment.Center).size(22.dp)) }
                    Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
                        PosterArt(poster, title, 112.dp)
                        Column(Modifier.weight(1f).padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { heading() }
                    }
                }
                Column(Modifier.padding(horizontal = 20.dp).padding(top = 18.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    body()
                    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) { extras() }
                }
            }
            return@BoxWithConstraints
        }
        if (backdrop != null) {
            RemoteImage(backdrop, Modifier.fillMaxSize().testTag("details_backdrop"))
            // Dark on the left (where the text is) and at the bottom (the rows), so both stay readable on any picture.
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Tokens.Background.copy(alpha = 0.97f), 0.5f to Tokens.Background.copy(alpha = 0.82f), 1f to Tokens.Background.copy(alpha = 0.3f))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Tokens.Background.copy(alpha = 0f), 0.75f to Tokens.Background.copy(alpha = 0.92f), 1f to Tokens.Background)))
        }
        val side = (maxWidth * 0.2f).coerceIn(150.dp, 230.dp)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 40.dp, vertical = 36.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            item(key = "head") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    PosterArt(poster, title, side)
                    Column(Modifier.weight(1f).widthIn(max = 680.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { text() }
                }
            }
            item(key = "extras") { Column(verticalArrangement = Arrangement.spacedBy(28.dp)) { extras() } }
        }
    }
}
