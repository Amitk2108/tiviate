package app.tiviate.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.tiviate.MainActivity
import app.tiviate.R
import app.tiviate.TiviateApp
import app.tiviate.core.sports.GoalAlerts
import app.tiviate.core.sports.SportsAlerts
import app.tiviate.ui.t
import app.tiviate.ui.tf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/**
 * Settings → Sports → Sports alerts when Tiviate is closed (off by default): every 15 minutes (Android's shortest), while
 * scores are on and teams are followed, the followed teams' games are looked at and kick-offs, goals and results posted as
 * notifications. With Hide scores on they say no score. While Tiviate is open it only keeps up (the app shows goals itself).
 */
class SportsAlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        // Switched off (or every team unfollowed) while Tiviate was closed, or by a synced setup: the look stops itself.
        if (!wanted(s)) { schedule(applicationContext, false); return Result.success() }
        // Offline or ESPN unreachable: nothing told, and what the last look saw stays for the next one.
        val mine = graph.scores.followedNow() ?: return Result.success()
        val now = System.currentTimeMillis()
        val (alerts, state) = SportsAlerts.next(s.sports.sportsAlertState, mine, now)
        graph.settings.update { it.copy(sports = it.sports.copy(sportsAlertState = state)) }
        if (!graph.player.foreground) {
            val time = android.text.format.DateFormat.getTimeFormat(applicationContext)
            // Only followed teams' games are told, so either Hide scores choice hides them.
            alerts.forEach { notify(applicationContext, it, text(it, hideScores = s.sports.sportsHideScores != ScoreSpoilers.OFF, now) { ms -> time.format(java.util.Date(ms)) }) }
        }
        return Result.success()
    }

    companion object {
        private const val WORK = "sports-alerts"
        private const val CHANNEL_ID = "sports"
        /** On the notification's intent: "league|id" of its game, which Tiviate opens on. */
        const val EXTRA_GAME = "app.tiviate.extra.SPORTS_GAME"

        /** The look runs while its setting and the scores are on and a team is followed. */
        fun wanted(s: AppSettings) = s.sports.sportsAlertsClosed && s.sports.sportsScores && s.sports.sportsTeams.isNotEmpty()

        /** Starts the 15-minute look ([on]), keeping one already running, or stops it. */
        fun schedule(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) { work.cancelUniqueWork(WORK); return }
            work.enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SportsAlertWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            )
        }

        /**
         * What a notification says under the game's name: the kick-off as a reminder says it ("Starts at 20:00" before it,
         * "Starting now" after; [time] formats the start), the goal or the result (no score with [hideScores]).
         */
        internal fun text(alert: SportsAlerts.Alert, hideScores: Boolean, nowMs: Long, time: (Long) -> String): String {
            val g = alert.game
            return when (alert.kind) {
                SportsAlerts.Kind.KICKOFF -> if (g.startMs > nowMs) tf("Starts at %s", time(g.startMs)) else t("Starting now")
                SportsAlerts.Kind.GOAL -> if (hideScores) t("Goal") else tf("Goal: %s", GoalAlerts.text(g))
                SportsAlerts.Kind.FINAL -> if (hideScores) t("Final score: hidden") else tf("Final: %s", "${g.home?.name.orEmpty()} ${g.home?.score.orEmpty()}–${g.away?.score.orEmpty()} ${g.away?.name.orEmpty()}")
            }
        }

        // As a reminder's: heads-up, and tapping opens Tiviate (here on the game's Sports card).
        private fun notify(context: Context, alert: SportsAlerts.Alert, text: String) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, t("Sports"), NotificationManager.IMPORTANCE_HIGH))
            val id = "${alert.game.id}:${alert.kind}".hashCode()
            val open = PendingIntent.getActivity(
                context, id,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_GAME, "${alert.game.league}|${alert.game.id}"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val note = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_foreground)
                .setContentTitle(alert.game.title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            runCatching { manager.notify(id, note) } // no permission: nothing to show
        }
    }
}
