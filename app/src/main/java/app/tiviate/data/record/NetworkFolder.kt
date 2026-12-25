package app.tiviate.data.record

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.EventLog
import app.tiviate.data.db.RecordingEntity
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Settings → Recording → "Save recordings to a network folder": where, and the login (the password stays on this device). */
data class NasConfig(val host: String, val share: String, val folder: String, val user: String, val password: String) {
    companion object {
        /** The folder recordings are copied to: null while that's off or before the server and the shared folder are set. */
        fun ifOn(s: AppSettings): NasConfig? = if (s.nas.nasEnabled) from(s) else null

        /** The saved folder and login, on or off (recordings already there still play and delete with it). */
        fun from(s: AppSettings): NasConfig? {
            val host = s.nas.nasHost?.trim()?.ifEmpty { null } ?: return null
            val share = s.nas.nasShare?.trim()?.trim('/', '\\')?.ifEmpty { null } ?: return null
            return NasConfig(host, share, s.nas.nasFolder.orEmpty().trim(), s.nas.nasUser.orEmpty().trim(), s.nas.nasPass.orEmpty())
        }
    }
}

/** A file's place in a network folder, as an smb:// link says it: [path] inside [share], backslashes between folders. */
data class SmbLocation(val host: String, val port: Int?, val share: String, val path: String)

/** What copying needs of a network folder (a fake in tests). */
internal interface RemoteFiles : Closeable {
    fun mkdirs(dir: String)
    fun write(path: String, from: InputStream)
    /** The file's size, or null when it isn't there. */
    fun size(path: String): Long?
    fun delete(path: String)
}

/**
 * Recordings on a network folder (SMB 2/3: a NAS, a router's USB drive, a shared folder on a computer). A finished
 * recording is copied there in the background on Wi-Fi or Ethernet; the copy on the device goes once the copy there has
 * its size. The recording then keeps the copy's smb:// link (no password in it) and plays from there ([app.tiviate.player.SmbDataSource]).
 */
object NetworkFolder {
    const val SCHEME = "smb"
    const val TAG = "tiviate-nas-copy"
    internal const val MAX_TRIES = 8

    fun isRemote(path: String?) = path?.startsWith("$SCHEME://") == true

    /** "Recordings/TV" + "News.ts" → "Recordings\TV\News.ts", whichever slashes the viewer typed. */
    fun sharePath(folder: String, name: String): String =
        (folder.split('/', '\\') + name).filter { it.isNotBlank() }.joinToString("\\")

    /** The smb:// link of [name] in [c]'s folder, each part encoded (recordings' names have spaces, # and %). */
    fun uri(c: NasConfig, name: String): String =
        "$SCHEME://${c.host}/" + (listOf(c.share) + sharePath(c.folder, name).split('\\')).joinToString("/") { enc(it) }

    fun parse(uri: String): SmbLocation? {
        if (!isRemote(uri)) return null
        val rest = uri.removePrefix("$SCHEME://")
        val authority = rest.substringBefore('/')
        val parts = rest.substringAfter('/', "").split('/').filter { it.isNotEmpty() }.map { URLDecoder.decode(it, "UTF-8") }
        if (authority.isEmpty() || parts.size < 2) return null
        val port = authority.substringAfter(':', "").toIntOrNull()
        return SmbLocation(authority.substringBefore(':'), port, parts.first(), parts.drop(1).joinToString("\\"))
    }

    private fun enc(part: String) = URLEncoder.encode(part, "UTF-8").replace("+", "%20")

    /**
     * Copies [local] into [dir] as [name]; true once the copy there has the same size (only then may the one on the device
     * go). A copy that came out short is deleted, for the next try to write again.
     */
    /**
     * [name] with this device's tag before its extension: two TVs recording the same airing (synced series rules) would
     * otherwise write, and delete, one file on the shared folder.
     */
    internal fun remoteName(name: String, device: String): String {
        val tag = device.filter(Char::isLetterOrDigit).take(6).ifEmpty { return name }
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "$name-$tag" else name.substring(0, dot) + "-" + tag + name.substring(dot)
    }

    internal fun copyAndVerify(local: File, remote: RemoteFiles, dir: String, name: String): Boolean {
        remote.mkdirs(dir)
        val path = sharePath(dir, name)
        local.inputStream().use { remote.write(path, it) }
        if (remote.size(path) == local.length()) return true
        remote.delete(path)
        return false
    }

    /** Connects to [c]'s shared folder; its host may carry a port ("nas.local:4450"), its user a domain ("WORKGROUP\amit"). Tests put a fake here. */
    internal var files: (NasConfig) -> RemoteFiles = { c ->
        SmbFiles.connect(c.host.substringBefore(':'), c.host.substringAfter(':', "").toIntOrNull(), c.share, c.user, c.password)
    }

    /**
     * Settings' Test: connects, makes the folder and writes, reads back and deletes a small file. Null when all of that
     * worked, else what went wrong.
     */
    suspend fun test(c: NasConfig): String? = withContext(Dispatchers.IO) {
        runCatching {
            files(c).use { remote ->
                val probe = File.createTempFile("tiviate-test", ".txt").apply { writeText("Tiviate") }
                try {
                    if (!copyAndVerify(probe, remote, c.folder, ".tiviate-test")) throw IOException("the test file came out short")
                    remote.delete(sharePath(c.folder, ".tiviate-test"))
                } finally { probe.delete() }
            }
        }.exceptionOrNull()?.let { it.message?.take(200) ?: it.javaClass.simpleName }
    }

    fun workName(id: Long) = "nas-copy:$id"

    /** After a recording's run: a finished one-file recording is queued for the network folder, when that's on. */
    suspend fun queueIfOn(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        if (NasConfig.ifOn(graph.settings.settings.first()) == null) return
        val r = graph.db.recordings().get(id) ?: return
        // shortcut: recordings kept as a folder (FAT32 drives, films from HLS links) stay on the device; copying a folder of parts would need its own walk.
        if (!Recordings.savable(r)) return
        // A film's or an episode's download is for watching away from home: it stays on the device.
        if (r.url != null && r.stopMs <= r.startMs) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NetworkCopyWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .setInputData(workDataOf(NetworkCopyWorker.KEY_ID to id))
                .addTag(TAG).addTag(workName(id))
                .build(),
        )
    }

    /** Deletes a recording's copy on the network folder; false when it couldn't be reached (the file stays there). */
    suspend fun delete(context: Context, r: RecordingEntity): Boolean = withContext(Dispatchers.IO) {
        val at = parse(r.path ?: return@withContext true) ?: return@withContext true
        val c = NasConfig.from((context.applicationContext as TiviateApp).graph.settings.settings.first())
        runCatching { (if (c != null && mine(at, c)) files(c) else connect(at, null)).use { it.delete(at.path) } }
            .onFailure { EventLog.note("Recording", "network copy not deleted: ${it.javaClass.simpleName}") }.isSuccess
    }

    /** [at] is on [c]'s server and share: its login may be used there (a login never goes to another server). */
    private fun mine(at: SmbLocation, c: NasConfig) = c.host.substringBefore(':').equals(at.host, ignoreCase = true) && c.share.equals(at.share, ignoreCase = true)

    /** Connects for [at]: with the saved login when it's that server's and share, else as a guest. */
    internal fun connect(at: SmbLocation, c: NasConfig?): SmbFiles {
        val login = c?.takeIf { mine(at, it) }
        return SmbFiles.connect(at.host, at.port, at.share, login?.user.orEmpty(), login?.password.orEmpty())
    }
}

/** A shared folder over SMB 2/3 (smbj); one connection, closed with it. */
internal class SmbFiles private constructor(private val client: SMBClient, val share: DiskShare) : RemoteFiles {
    override fun mkdirs(dir: String) {
        var at = ""
        for (part in dir.split('/', '\\').filter { it.isNotBlank() }) {
            at = if (at.isEmpty()) part else "$at\\$part"
            if (!share.folderExists(at)) share.mkdir(at)
        }
    }

    override fun write(path: String, from: InputStream) {
        share.openFile(path, EnumSet.of(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null).use { f ->
            f.outputStream.use { out -> from.copyTo(out, 1 shl 16) }
        }
    }

    override fun size(path: String): Long? = runCatching { share.getFileInformation(path).standardInformation.endOfFile }.getOrNull()

    override fun delete(path: String) = share.rm(path)

    fun openRead(path: String): com.hierynomus.smbj.share.File =
        share.openFile(path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)

    override fun close() = client.close() // closes the share, the session and the connection with it

    companion object {
        // Android's own crypto has no MD4 (NTLM) and no AES-CMAC (SMB 3 signing): BouncyCastle's, used directly.
        private val CONFIG = SmbConfig.builder().withSecurityProvider(BCSecurityProvider())
            .withTimeout(30, TimeUnit.SECONDS).withSoTimeout(60, TimeUnit.SECONDS).build()

        fun connect(host: String, port: Int?, share: String, user: String, password: String): SmbFiles {
            val client = SMBClient(CONFIG)
            try {
                val connection = if (port != null) client.connect(host, port) else client.connect(host)
                val auth = if (user.isBlank()) AuthenticationContext.guest()
                    else AuthenticationContext(user.substringAfter('\\'), password.toCharArray(), user.substringBefore('\\', "").ifEmpty { null })
                val disk = connection.authenticate(auth).connectShare(share) as? DiskShare ?: throw IOException("$share isn't a shared folder")
                return SmbFiles(client, disk)
            } catch (e: Exception) {
                client.close()
                throw e
            }
        }
    }
}

/** Copies a finished recording to the network folder (Wi-Fi or Ethernet only), then removes it from the device. */
class NetworkCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        val graph = (applicationContext as TiviateApp).graph
        val dao = graph.db.recordings()
        val config = NasConfig.ifOn(graph.settings.settings.first()) ?: return Result.success() // turned off meanwhile
        val r = dao.get(id)?.takeIf { Recordings.savable(it) } ?: return Result.success()
        // Playing from the device now: its file can't go from under the player; tried again later.
        if (graph.player.playingKey == "vod:recording:$id") return Result.retry()
        val local = File(r.path!!)
        val name = NetworkFolder.remoteName(local.name, android.provider.Settings.Secure.getString(applicationContext.contentResolver, android.provider.Settings.Secure.ANDROID_ID).orEmpty())
        return try {
            val copied = withContext(Dispatchers.IO) { NetworkFolder.files(config).use { NetworkFolder.copyAndVerify(local, it, config.folder, name) } }
            if (!copied) return retry("the copy came out short")
            if (dao.get(id) == null) {
                // Deleted while it copied: the copy goes too.
                withContext(Dispatchers.IO) { runCatching { NetworkFolder.files(config).use { it.delete(NetworkFolder.sharePath(config.folder, name)) } } }
                return Result.success()
            }
            // The row points at the network copy first: a stop in between leaves a spare file on the device, never no recording.
            dao.setFile(id, NetworkFolder.uri(config, name), local.length())
            local.delete()
            EventLog.note("Recording", "copied to the network folder")
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            retry(e.javaClass.simpleName)
        }
    }

    private fun retry(why: String): Result {
        if (runAttemptCount + 1 < NetworkFolder.MAX_TRIES) return Result.retry()
        EventLog.note("Recording", "not copied to the network folder: $why")
        return Result.failure()
    }

    companion object {
        const val KEY_ID = "recording_id"
    }
}
