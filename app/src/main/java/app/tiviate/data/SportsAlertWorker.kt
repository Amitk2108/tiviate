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
        if (!s.sportsAlertsClosed || !s.sportsScores || s.sportsTeams.isEmpty()) return Result.success()
        val mine = runCatching { graph.scores.board(null, SportsDay.TODAY)?.mine?.map { it.game } }.getOrNull() ?: return Result.success()
        val (alerts, state) = SportsAlerts.next(s.sportsAlertState, mine, System.currentTimeMillis())
        graph.settings.update { it.copy(sportsAlertState = state) }
        if (!graph.player.foreground) alerts.forEach { notify(applicationContext, it, hideScores = s.sportsHideScores != ScoreSpoilers.OFF) }
        return Result.success()
    }

    companion object {
        private const val WORK = "sports-alerts"
        private const val CHANNEL_ID = "sports"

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

        /** What a notification says: the game, then the kick-off, the goal or the result (no score with [hideScores]). */
        internal fun text(alert: SportsAlerts.Alert, hideScores: Boolean): String {
            val g = alert.game
            return when (alert.kind) {
                SportsAlerts.Kind.KICKOFF -> t("Starting now")
                SportsAlerts.Kind.GOAL -> if (hideScores) t("Goal") else tf("Goal: %s", GoalAlerts.text(g))
                SportsAlerts.Kind.FINAL -> if (hideScores) t("Final score: hidden") else tf("Final: %s", "${g.home?.name.orEmpty()} ${g.home?.score.orEmpty()}–${g.away?.score.orEmpty()} ${g.away?.name.orEmpty()}")
            }
        }

        private fun notify(context: Context, alert: SportsAlerts.Alert, hideScores: Boolean) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, t("Sports"), NotificationManager.IMPORTANCE_DEFAULT))
            val id = "${alert.game.id}:${alert.kind}".hashCode()
            val open = PendingIntent.getActivity(
                context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val note = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_foreground)
                .setContentTitle(alert.game.title)
                .setContentText(text(alert, hideScores))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { manager.notify(id, note) } // no permission: nothing to show
        }
    }
}
