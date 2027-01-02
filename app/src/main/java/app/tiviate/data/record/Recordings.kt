package app.tiviate.data.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.tiviate.data.AppSettings
import app.tiviate.R
import app.tiviate.TiviateApp
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.sync.HttpClients
import app.tiviate.ui.t
import app.tiviate.ui.tf
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Recording live channels to the device or a USB drive, now or at a programme's time. */
object Recordings {
    /** A scheduled recording starts this early (Settings → Recording), so the programme's start is in the file… */
    fun earlyMs(s: AppSettings): Long = s.recordEarlyMin * 60_000L
    /** …and runs this much longer than the guide says. */
    fun lateMs(s: AppSettings): Long = s.recordLateMin * 60_000L

    /** Where recordings can go: the device first, then any USB drive or card (no permission needed for these). */
    fun folders(context: Context): List<File> =
        context.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filterNotNull().ifEmpty { listOf(File(context.filesDir, "recordings")) }

    /** A recording ends before it takes the last of the storage. */
    const val KEEP_FREE = 150L shl 20

    fun freeBytes(dir: File): Long = runCatching { dir.mkdirs(); StatFs(dir.path).availableBytes }.getOrDefault(0)

    /**
     * An error's own words for the log, without the links, servers and files they name (report 533 lost its whole reason to a
     * link in it).
     */
    internal fun reasonForLog(message: String): String = message
        .replace(Regex("""\w+://\S+"""), "•")
        .replace(Regex("""/(storage|data|mnt)/.*?(?=: |$)"""), "•")
        .replace(Regex("""\d+\.\d+\.\d+\.\d+(:\d+)?|[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,}(/\S*)?""", RegexOption.IGNORE_CASE), "•")

    /**
     * Discussion #180: [dir] is on a FAT32 drive (most USB sticks), whose files stop at 4 GB: recordings there are kept as
     * folders. Read from the system's mount list; a drive it can't place counts as not FAT32 (recordings stay one file).
     */
    fun onFat32(dir: File): Boolean = runCatching { fat32(dir.canonicalPath, File("/proc/self/mounts").readText()) }.getOrDefault(false)

    /** [path] lies on a FAT mount of [mounts] (/proc/mounts lines): by its mount point, or the /storage/<id> view of /mnt/media_rw/<id>. */
    internal fun fat32(path: String, mounts: String): Boolean {
        val volume = Regex("^/storage/([^/]+)/").find("$path/")?.groupValues?.get(1)?.takeIf { it != "emulated" && it != "self" }
        return mounts.lineSequence().map { it.split(' ') }.filter { it.size >= 3 && it[2].lowercase() in FAT_TYPES }.any { (_, point, _) ->
            "$path/".startsWith(point.trimEnd('/') + "/") || (volume != null && point.trimEnd('/').endsWith("/$volume"))
        }
    }

    private val FAT_TYPES = setOf("vfat", "msdos", "fat")

    fun folder(context: Context, chosen: String?): File =
        (folders(context).firstOrNull { it.path == chosen } ?: folders(context).first()).also { it.mkdirs() }

    /** Records [channel] from [startMs] (now, or later) to [stopMs]. */
    suspend fun schedule(context: Context, channel: ChannelEntity, title: String, startMs: Long, stopMs: Long): Long {
        val graph = (context.applicationContext as TiviateApp).graph
        val id = graph.db.recordings().insert(
            RecordingEntity(
                playlistId = channel.playlistId, stableKey = channel.stableKey, channelName = channel.name, title = title,
                startMs = startMs, stopMs = stopMs, status = RecordingStatus.SCHEDULED,
            ),
        )
        val delay = (startMs - earlyMs(graph.settings.settings.first()) - System.currentTimeMillis()).coerceAtLeast(0)
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RecordingWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(RecordingWorker.KEY_ID to id)).addTag(RecordingWorker.TAG).build(),
        )
        return id
    }

    /**
     * #105 (Denio-7): saves a programme from [channel]'s archive, [startMs] to [stopMs], from [link] (the archive link that
     * played, from the programme's start). It lists and plays with the recordings. Only a programme that has ended.
     */
    suspend fun recordArchive(context: Context, channel: ChannelEntity, title: String, startMs: Long, stopMs: Long, link: String): Long {
        val graph = (context.applicationContext as TiviateApp).graph
        val id = graph.db.recordings().insert(
            RecordingEntity(
                playlistId = channel.playlistId, stableKey = channel.stableKey, channelName = channel.name, title = title,
                startMs = startMs, stopMs = stopMs, status = RecordingStatus.SCHEDULED, url = link,
            ),
        )
        app.tiviate.data.EventLog.note("Recording", "from the archive: ${(stopMs - startMs) / 60_000} min, ${app.tiviate.data.Logs.archiveForm(link)}")
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RecordingWorker>().setInputData(workDataOf(RecordingWorker.KEY_ID to id)).addTag(RecordingWorker.TAG).build(),
        )
        return id
    }

    /**
     * How long an archive download may run: some archive links never end (a timeshift that goes on live) or stall, so
     * twice the programme plus 10 minutes, at most a day (as IPTVnator bounds its catch-up downloads).
     */
    internal fun archiveTimeLimitMs(startMs: Long, stopMs: Long): Long = minOf(24 * 3_600_000L, (stopMs - startMs).coerceAtLeast(0) * 2 + 600_000L)

    /** Downloads a film or an episode now (Settings → Recording → Downloads); it lists and plays with the recordings. */
    suspend fun download(context: Context, play: app.tiviate.data.VodPlay): Long {
        val graph = (context.applicationContext as TiviateApp).graph
        val now = System.currentTimeMillis()
        val id = graph.db.recordings().insert(
            RecordingEntity(
                playlistId = play.playlistId, stableKey = play.itemKey, channelName = play.seriesName ?: t("Film"), title = play.title,
                startMs = now, stopMs = now, status = RecordingStatus.SCHEDULED, url = play.url,
            ),
        )
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RecordingWorker>().setInputData(workDataOf(RecordingWorker.KEY_ID to id)).addTag(RecordingWorker.TAG).build(),
        )
        return id
    }

    /** Downloads in [DOWNLOAD_QUEUE] stopped by the viewer: each one ends at its next progress, and the queue goes on. */
    internal val stopping: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Recordings whose worker is running in this process now. A "recording" row not in it was cut short. */
    internal val running: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Queued downloads run one after another: providers often allow a single connection at a time. */
    private const val DOWNLOAD_QUEUE = "downloads"

    /**
     * "Download season": every one of [plays], one at a time, from [atMs] on (Tonight at 2:00), or now.
     * Each shows in Recordings at once, as waiting.
     */
    suspend fun downloadAll(context: Context, plays: List<app.tiviate.data.VodPlay>, atMs: Long? = null): Int {
        if (plays.isEmpty()) return 0
        val graph = (context.applicationContext as TiviateApp).graph
        val now = System.currentTimeMillis()
        val start = atMs ?: now
        val requests = plays.mapIndexed { i, play ->
            val id = graph.db.recordings().insert(
                RecordingEntity(
                    playlistId = play.playlistId, stableKey = play.itemKey, channelName = play.seriesName ?: t("Film"), title = play.title,
                    startMs = start, stopMs = start, status = RecordingStatus.SCHEDULED, url = play.url,
                ),
            )
            OneTimeWorkRequestBuilder<RecordingWorker>().setInputData(workDataOf(RecordingWorker.KEY_ID to id))
                .addTag(RecordingWorker.TAG).addTag(workName(id))
                .apply { if (i == 0 && start > now) setInitialDelay(start - now, TimeUnit.MILLISECONDS) }
                .build()
        }
        var chain = WorkManager.getInstance(context).beginUniqueWork(DOWNLOAD_QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, requests.first())
        requests.drop(1).forEach { chain = chain.then(it) }
        chain.enqueue()
        return plays.size
    }

    /** The next 2:00 at night ("Tonight at 2:00"): today's while it's still to come. */
    fun tonightAt2(nowMs: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val c = java.util.Calendar.getInstance(zone).apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 2); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= nowMs) c.add(java.util.Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** Stops a recording that is running (the file is kept) or calls off one still to come. */
    suspend fun stop(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        if (r.status == RecordingStatus.SCHEDULED) graph.db.recordings().setStatus(id, RecordingStatus.CANCELLED)
        // A run cut short (the app was closed) has no worker to end the row: without this it would say Recording for ever.
        val cutShort = r.status == RecordingStatus.RECORDING && id !in running
        if (!cutShort) stopping += id // a queued download ends at its next progress (cancelling its work would cancel the rest of the queue)
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        if (cutShort) endCutShort(graph.db.recordings(), r, r.path?.let(::File), RecordingStatus.CANCELLED)
    }

    /**
     * Ends a recording whose run was cut short (the system closed the app, an update, a restart): it keeps what
     * [file] holds; with nothing saved (or a download only partly saved) it ends as [empty], failed for [why].
     */
    internal suspend fun endCutShort(dao: app.tiviate.data.db.RecordingDao, r: RecordingEntity, file: File?, empty: String, why: String? = null) {
        val bytes = file?.takeIf { it.isFile }?.length() ?: 0L
        dao.setFile(r.id, file?.takeIf { it.isFile }?.path ?: r.path, bytes)
        if (bytes > 0 && r.url == null) dao.setStatus(r.id, RecordingStatus.DONE)
        else dao.setStatus(r.id, empty, if (empty == RecordingStatus.FAILED) why ?: t("Recording failed") else null)
    }

    /**
     * Readies the MPEG-TS file of a recording cut short to go on: the last write may have stopped inside a 188-byte
     * packet, so the file is cut back to a multiple of 188 bytes, which drops that partial packet. Returns the bytes it keeps.
     */
    internal fun trimToPackets(file: File): Long {
        val keep = file.length() / TS_PACKET * TS_PACKET
        java.io.RandomAccessFile(file, "rw").use { it.setLength(keep) }
        return keep
    }

    private const val TS_PACKET = 188L

    /**
     * GitHub #105 (Denio-7): a copy of a finished recording in Download/<app>, where a file manager can move it to a USB
     * drive or share it. Returns where it went. shortcut: one-file recordings only; a FAT32 folder of HLS parts would
     * need joining into one file first.
     */
    suspend fun saveToDownloads(context: Context, r: RecordingEntity): String = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val file = File(requireNotNull(r.path) { "no file" })
        require(savable(r)) { "kept as a folder" }
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "video/mp2t"
        app.tiviate.data.backup.BackupFiles.saveFile(context, file.name, mime) { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
    }

    /**
     * True when [r] can be saved with [saveToDownloads]: finished and kept as one file. An HLS copy (a film downloaded from
     * an HLS link, or any recording on a FAT32 stick) points at its local list, a small file beside its parts: not that.
     */
    fun savable(r: RecordingEntity): Boolean =
        r.status == RecordingStatus.DONE && r.path?.let { File(it).isFile && !it.endsWith(".m3u8", ignoreCase = true) } == true

    /** Removes a recording and its file (on the network folder too). */
    suspend fun delete(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        stopping += id
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        WorkManager.getInstance(context).cancelUniqueWork(NetworkFolder.workName(id))
        // shortcut: a network copy that can't be reached now stays on the server (noted in the log); the row goes anyway.
        if (NetworkFolder.isRemote(r.path)) { NetworkFolder.delete(context, r); graph.db.recordings().delete(id); return }
        // GitHub #191: callers run on the main thread, and a big file or a folder of segments on a USB drive takes seconds:
        // the app froze, and keys pressed meanwhile made Android close it as not responding.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            r.path?.let { path ->
                // A recording kept as a folder is listed by its master list: the folder goes with it.
                val file = File(path)
                runCatching { if (file.name == StreamRecorder.LIST) file.parentFile?.deleteRecursively() else file.delete() }
            }
        }
        graph.db.recordings().delete(id)
    }

    fun workName(id: Long) = "record:$id"

    /** What the player opens for a recording's [path]: the file, or its copy on the network folder. */
    fun playUrl(path: String): String = if (NetworkFolder.isRemote(path)) path else File(path).toURI().toString()

    /**
     * "News - News at Ten - 2026-11-20 21-00 (42)" → a file name that every file system accepts. The row's id makes it
     * the recording's own (two recordings in one minute, or a season's episodes all starting at once, would share one
     * file); a long channel and title are cut, by UTF-8 bytes as file systems count them, to leave the date and id whole.
     * The channel (a series' name for an episode) is cut first, so the title or episode still shows.
     */
    internal fun fileName(r: RecordingEntity): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.ROOT).format(Date(r.startMs))
        val end = " - $date (${r.id})"
        val head = "${cutToBytes(r.channelName, CHANNEL_BYTES).trim()} - ${r.title}".replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        return cutToBytes(head, NAME_BYTES - end.toByteArray(Charsets.UTF_8).size).trim() + end
    }

    /** The longest name, leaving room for the extension within the 255 bytes file systems allow. */
    private const val NAME_BYTES = 240
    private const val CHANNEL_BYTES = 80

    /** The start of [text] that fits in [max] UTF-8 bytes, never cutting a character (or a surrogate pair) in two. */
    private fun cutToBytes(text: String, max: Int): String {
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            bytes += when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            if (bytes > max) break
            i += Character.charCount(cp)
        }
        return text.substring(0, i)
    }
}

/** A queued download the viewer stopped ([Recordings.stop]). */
internal class StoppedByViewer : Exception()
/** Not an IOException: those count as a dropped connection, and the stream is asked for again. */
internal class DiskFull : Exception("The storage is full")

/** Runs one recording in the foreground (a notification shows while it records). */
class RecordingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        // Its worker is still running here (stopped by the system but not yet out of a blocking read): it is left to it.
        if (!Recordings.running.add(id)) return Result.success()
        try {
            return record(id)
        } finally {
            Recordings.running -= id
            // Settings → Recording → network folder: a finished recording goes there once on Wi-Fi or Ethernet.
            withContext(NonCancellable) { runCatching { NetworkFolder.queueIfOn(applicationContext, id) } }
        }
    }

    private suspend fun record(id: Long): Result {
        val graph = (applicationContext as TiviateApp).graph
        val dao = graph.db.recordings()
        val r = dao.get(id) ?: return Result.success()
        // Still "recording": the run was cut short (the system closed the app, an update, a restart) and WorkManager runs it again.
        // A recording goes on in the same file; a download starts over (a partly saved film is of no use).
        val resuming = r.status == RecordingStatus.RECORDING && r.url == null
        if (r.status != RecordingStatus.SCHEDULED && r.status != RecordingStatus.RECORDING) return Result.success()
        val earlier = if (resuming) earlierFile(r, graph.settings.settings.first().recordingFolder) else null
        // Over by now, or an .mp4 (fMP4 can't simply be added to): it ends with what was saved.
        if (resuming && (System.currentTimeMillis() >= r.stopMs || (earlier != null && earlier.extension != "ts"))) {
            Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED)
            return Result.success()
        }
        // It goes on from when its file last grew (read before the file is touched below); any other starts at its time.
        val from = earlier?.lastModified()?.takeIf { it > 0 } ?: r.startMs
        // What the run cut short saved stays; the rest is added after it. A file that can't be written to now
        // (a read-only or remounted drive) ends the recording with what was saved.
        val before = if (earlier == null) 0L else runCatching { Recordings.trimToPackets(earlier) }.getOrElse {
            Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED)
            return Result.success()
        }
        // A download (a film's or an episode's own link) has no channel and no end time; a programme from the archive
        // (#105) has both, and its link may be a portal's (stalker://), asked for a real one now.
        val archive = r.url != null && r.stopMs > r.startMs
        val download = r.url?.let { link ->
            if (!link.startsWith(app.tiviate.data.stalker.StalkerLinks.SCHEME + ":")) link
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.tiviate.data.stalker.StalkerLinks.resolve(link) }
                ?: run { dao.setStatus(id, RecordingStatus.FAILED, t("Recording failed")); return Result.success() }
        }
        val archiveChannel = if (archive) graph.db.channels().byKey(r.playlistId, r.stableKey) else null
        // It can't go on: a recording cut short still keeps what it saved.
        val fail: suspend (String) -> Unit = { why -> if (resuming) Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED, why) else dao.setStatus(id, RecordingStatus.FAILED, why) }
        val channel = if (download != null) null else {
            if (System.currentTimeMillis() >= r.stopMs) { fail(t("The programme was over before the recording could start")); return Result.success() }
            val c = graph.db.channels().byKey(r.playlistId, r.stableKey)
                ?: run { fail(t("The channel is no longer in the playlist")); return Result.success() }
            if (app.tiviate.player.DrmSupport.unrecordable(c)) {
                fail(t("Protected (DRM) and DASH channels can't be recorded"))
                return Result.success()
            }
            c
        }
        val playlist = graph.playlists.get(r.playlistId)
        val settings = graph.settings.settings.first()
        runCatching { setForeground(foregroundInfo(r)) } // without it the system may stop long recordings
        dao.setStatus(id, RecordingStatus.RECORDING)
        val dir = Recordings.folder(applicationContext, settings.recordingFolder)
        var file: File? = earlier
        var bytes = before
        var lastSaved = 0L
        try {
            val open = { ext: String ->
                if (earlier != null) {
                    if (ext != "ts") throw java.io.IOException(t("Recording failed")) // the channel changed format: what was saved stays
                    java.io.FileOutputStream(earlier, true).buffered(256 * 1024)
                } else {
                    File(dir, "${Recordings.fileName(r)}.$ext").also { file = it }.outputStream().buffered(256 * 1024)
                }
            }
            // A new folder (never one already there: it is deleted whole with the recording).
            val openMaster = {
                // Going on in a .ts file cut short: picture and sound in a folder can't be added to it, so what was saved stays.
                if (earlier != null) throw java.io.IOException(t("Recording failed"))
                val name = Recordings.fileName(r)
                val folder = generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) name else "$name ($it)") }.first { !it.exists() }
                if (!folder.mkdirs()) throw java.io.IOException("Can't create ${folder.path}")
                File(folder, StreamRecorder.LIST).also { file = it }
            }
            val onProgress = { total: Long ->
                bytes = before + total // first: what was just written counts when the viewer stops it
                if (id in Recordings.stopping) throw StoppedByViewer()
                val now = System.currentTimeMillis()
                // A disk filled to the last byte closed Tiviate: nothing else could be saved either (report 818).
                if (now - lastSaved > 5_000 && Recordings.freeBytes(dir) in 1 until Recordings.KEEP_FREE) throw DiskFull()
                if (now - lastSaved > 5_000) { lastSaved = now; kotlinx.coroutines.runBlocking { dao.setFile(id, file?.path, bytes) } }
            }
            bytes = before + if (download != null && archive) {
                val c = archiveChannel
                StreamRecorder(graph.http).download(
                    download,
                    c?.userAgent ?: playlist?.userAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(r.url!!) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent,
                    c?.requestHeaders().orEmpty() + app.tiviate.data.stalker.StalkerLinks.headers(r.url!!), open, openMaster, onProgress,
                    untilMs = System.currentTimeMillis() + Recordings.archiveTimeLimitMs(r.startMs, r.stopMs), plainExtension = "ts",
                )
            } else if (download != null) {
                StreamRecorder(graph.http).download(download, playlist?.userAgent ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent, emptyMap(), open, openMaster, onProgress)
            } else {
                // GitHub #238: a list whose address stops after some minutes is asked for at the channel's link again, as while watching.
                StreamRecorder(graph.http.newBuilder().addInterceptor(app.tiviate.player.LiveListInterceptor()).build()).record(
                    url = channel!!.streamUrl,
                    userAgent = channel.userAgent ?: playlist?.userAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(channel.streamUrl) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent,
                    headers = channel.requestHeaders() + app.tiviate.data.stalker.StalkerLinks.headers(channel.streamUrl),
                    untilMs = r.stopMs,
                    open = open,
                    openMaster = openMaster,
                    onProgress = onProgress,
                    // A FAT32 drive's files stop at 4 GB (discussion #180): the recording goes into a folder instead.
                    folder = earlier == null && Recordings.onFat32(dir).also { if (it) app.tiviate.data.EventLog.note("Recording", "FAT32 drive: kept as a folder") },
                    fromMs = from,
                )
            }
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0) RecordingStatus.DONE else RecordingStatus.FAILED, if (bytes > 0) null else t("Nothing was received from the channel"))
            // Report 435 said only "Record won't work": the log now says how it ended.
            if (bytes > 0) app.tiviate.data.EventLog.note("Recording", "ended: ${bytes / 1_048_576} MB")
            else app.tiviate.data.EventLog.problem("Recording", "nothing was received from the channel")
        } catch (e: StoppedByViewer) {
            // Stopped: it ends here (a queued download's queue goes on); a recording keeps what it has.
            Recordings.stopping -= id
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
        } catch (e: CancellationException) {
            // Stopped by the viewer: what was recorded stays (a download stopped halfway isn't done).
            withContext(NonCancellable) {
                dao.setFile(id, file?.path, bytes)
                dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
            }
            throw e
        } catch (e: Exception) {
            val why = (if (e is DiskFull) "ENOSPC" else e.message)?.let(Recordings::reasonForLog)
            val line = "stopped after ${bytes / 1_048_576} MB: ${e.javaClass.simpleName}${why?.let { " ($it)" }.orEmpty()}"
            // Only what is Tiviate's own to fix goes to the developer by itself: not a protected channel, a server's refusal (report 495) or a full disk (726).
            if (why != null && (why.startsWith("HTTP ") || "is encrypted" in why || "ENOSPC" in why)) app.tiviate.data.EventLog.note("Recording", line)
            else app.tiviate.data.EventLog.problem("Recording", line)
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.FAILED, if (e is DiskFull) t("The storage is full") else e.message ?: t("Recording failed"))
        }
        return Result.success()
    }

    /** The file a recording cut short was saving to: its stored path, or (cut short before that was saved) its usual name. */
    private fun earlierFile(r: RecordingEntity, folder: String?): File? {
        r.path?.let { return File(it).takeIf { f -> f.isFile } }
        val dir = Recordings.folder(applicationContext, folder)
        return listOf("ts", "mp4").map { File(dir, "${Recordings.fileName(r)}.$it") }.firstOrNull { it.isFile }
    }

    private fun foregroundInfo(r: RecordingEntity): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager?.createNotificationChannel(NotificationChannel(CHANNEL, t("Recordings"), NotificationManager.IMPORTANCE_LOW))
        val note = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher_foreground)
            .setContentTitle(if (r.url != null) tf("Downloading %s", r.title) else tf("Recording %s", r.title))
            .setContentText(r.channelName)
            .setOngoing(true)
            .build()
        val notificationId = 40_000 + (r.id % 10_000).toInt()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(notificationId, note)
    }

    companion object {
        const val KEY_ID = "recording_id"
        const val TAG = "tiviate-recording"
        private const val CHANNEL = "recordings"
    }
}
