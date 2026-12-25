package app.tiviate.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.tiviate.HomeChannels
import app.tiviate.MainActivity
import app.tiviate.R
import app.tiviate.TiviateApp
import app.tiviate.core.xtream.XtreamEpisode
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.ui.t
import app.tiviate.ui.tf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * A series the viewer follows ("Notify me" on its page) and what the daily check last saw of it: how many episodes the
 * provider listed ([episodes]; -1 until the first check) and the newest one. [newAt]: new episodes were found then and the
 * page hasn't been opened since (its NEW tag).
 */
data class Follow(
    val playlistId: Long, val seriesId: Long, val name: String,
    val episodes: Int, val season: Int = 0, val episode: Int = 0, val newAt: Long? = null,
)

/** "Notify me" on a series: a daily check of the followed series' episodes, a notification and a NEW tag when one is added. */
object Follows {
    private const val WORK = "tiviate-follows"
    private const val CHANNEL_ID = "new_episodes"

    fun decode(json: String?): List<Follow> = runCatching {
        val a = JSONArray(json ?: return emptyList())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Follow(
                o.getLong("p"), o.getLong("s"), o.optString("name"), o.optInt("n", -1), o.optInt("se"), o.optInt("ep"),
                o.optLong("new").takeIf { it > 0 },
            )
        }
    }.getOrDefault(emptyList())

    fun encode(list: List<Follow>): String? = if (list.isEmpty()) null else JSONArray(
        list.map { f ->
            JSONObject().put("p", f.playlistId).put("s", f.seriesId).put("name", f.name).put("n", f.episodes)
                .put("se", f.season).put("ep", f.episode).apply { f.newAt?.let { put("new", it) } }
        },
    ).toString()

    fun following(s: AppSettings, playlistId: Long, seriesId: Long) = decode(s.followedSeries).any { it.playlistId == playlistId && it.seriesId == seriesId }

    /** The followed series of [playlistId] with episodes the viewer hasn't seen yet. */
    fun newSeries(store: SettingsStore, playlistId: Long): Flow<Set<Long>> =
        store.settings.map { s -> decode(s.followedSeries).filter { it.playlistId == playlistId && it.newAt != null }.mapTo(HashSet()) { it.seriesId } }.distinctUntilChanged()

    /**
     * Follows the series, or stops. [episodes]: its list as the page has it (null: not loaded yet, the first check takes
     * what is there then). Returns true when it is now followed.
     */
    suspend fun toggle(context: Context, store: SettingsStore, playlistId: Long, seriesId: Long, name: String, episodes: List<XtreamEpisode>?): Boolean {
        var on = false
        var any = false
        store.update { s ->
            val list = decode(s.followedSeries)
            on = list.none { it.playlistId == playlistId && it.seriesId == seriesId }
            val next = if (on) list + newest(Follow(playlistId, seriesId, name, -1), episodes.orEmpty()).copy(episodes = episodes?.size ?: -1)
                else list.filterNot { it.playlistId == playlistId && it.seriesId == seriesId }
            any = next.isNotEmpty()
            s.copy(followedSeries = encode(next))
        }
        schedule(context, any)
        return on
    }

    /** The series' page was opened: its NEW tag goes. */
    suspend fun seen(store: SettingsStore, playlistId: Long, seriesId: Long) {
        if (decode(store.settings.first().followedSeries).none { it.playlistId == playlistId && it.seriesId == seriesId && it.newAt != null }) return
        store.update { s -> s.copy(followedSeries = encode(decode(s.followedSeries).map { if (it.playlistId == playlistId && it.seriesId == seriesId) it.copy(newAt = null) else it })) }
    }

    /** [f] with [episodes]' newest season and episode. */
    private fun newest(f: Follow, episodes: List<XtreamEpisode>): Follow =
        episodes.maxWithOrNull(compareBy({ it.season }, { it.episode }))?.let { f.copy(season = it.season, episode = it.episode) } ?: f

    /**
     * What a check of [f] finds in the provider's [episodes]: the follow as it is now, and "S2E5" (the newest) when
     * episodes were added. An empty list (the provider sent none) changes nothing; fewer episodes are only noted.
     */
    fun check(f: Follow, episodes: List<XtreamEpisode>, now: Long): Pair<Follow, String?> {
        if (episodes.isEmpty()) return f to null
        val seen = newest(f.copy(episodes = episodes.size), episodes)
        val added = f.episodes >= 0 && (episodes.size > f.episodes || compareValuesBy(seen, f, { it.season }, { it.episode }) > 0)
        return if (added) seen.copy(newAt = now) to "S${seen.season}E${seen.episode}" else seen to null
    }

    /** Daily, while any series is followed (the job is kept across restarts by WorkManager). */
    fun schedule(context: Context, any: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!any) { work.cancelUniqueWork(WORK); return }
        val request = PeriodicWorkRequestBuilder<FollowWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * Asks each followed series' provider for its episodes, one series at a time (Xtream panels ban addresses that flood
     * them), and [notify]s the new ones, unless a kids profile is watching ([kids]: Movies & Series are closed to it) or the
     * series is hidden as adult.
     */
    suspend fun checkAll(store: SettingsStore, db: TiviateDatabase, library: LibraryRepository, kids: Boolean, now: Long = System.currentTimeMillis(), notify: (Follow, String) -> Unit) {
        val s = store.settings.first()
        decode(s.followedSeries).forEachIndexed { i, f ->
            if (i > 0) delay(pauseMs)
            val p = db.playlists().get(f.playlistId) ?: return@forEachIndexed
            val episodes = try { library.seriesInfo(p, f.seriesId).episodes } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                EventLog.note("Follow", "episodes not loaded: ${e.javaClass.simpleName}")
                return@forEachIndexed
            }
            val (next, added) = check(f, episodes, now)
            if (next != f) store.update { c -> c.copy(followedSeries = encode(decode(c.followedSeries).map { if (it.playlistId == f.playlistId && it.seriesId == f.seriesId) next else it })) }
            val adult = s.hideAdult && db.vod().isMarked(f.playlistId, LibraryRepository.seriesKey(f.seriesId), LibraryRepository.ADULT).first()
            if (added != null && !kids && !adult) notify(next, added)
        }
    }

    internal var pauseMs = 2_000L

    fun notify(context: Context, f: Follow, episode: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, t("New episodes"), NotificationManager.IMPORTANCE_DEFAULT))
        val id = "follow:${f.playlistId}:${f.seriesId}".hashCode()
        val open = PendingIntent.getActivity(
            context, id,
            Intent(Intent.ACTION_VIEW, Uri.parse(HomeChannels.titleLink(f.playlistId, LibraryRepository.seriesKey(f.seriesId)))).setClass(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val note = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_foreground)
            .setContentTitle(tf("New episode of %s: %s", f.name, episode))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, note) } // no permission: the NEW tag still shows
    }
}

class FollowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as TiviateApp).graph
        Follows.checkAll(graph.settings, graph.db, graph.library, graph.profiles.kidsOn.first()) { f, e -> Follows.notify(applicationContext, f, e) }
        return Result.success()
    }
}
