package app.tiviate.data.record

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.NasPrefs
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Recordings on a network folder: links and paths, the copy checked before the device's file goes, the password kept home. */
@RunWith(AndroidJUnit4::class)
class NetworkFolderTest {
    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val dao get() = app.graph.db.recordings()
    private val config = NasConfig("nas.local", "Media", "TV/Tiviate", "amit", "secret")
    private val remote = FakeFolder()
    private val realFiles = NetworkFolder.files

    /** A shared folder in memory; [short] cuts every file written by that many bytes (a copy that broke off). */
    private class FakeFolder : RemoteFiles {
        val files = HashMap<String, ByteArray>()
        val dirs = HashSet<String>()
        var short = 0
        override fun mkdirs(dir: String) { dirs += dir }
        override fun write(path: String, from: InputStream) {
            val bytes = ByteArrayOutputStream().also { from.copyTo(it) }.toByteArray()
            files[path] = bytes.copyOf((bytes.size - short).coerceAtLeast(0))
        }
        override fun size(path: String) = files[path]?.size?.toLong()
        override fun delete(path: String) { files.remove(path) }
        override fun close() {}
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        NetworkFolder.files = { remote }
    }

    @After
    fun tearDown() {
        NetworkFolder.files = realFiles
    }

    @Test
    fun pathsJoinWhicheverSlashesWereTyped() {
        assertEquals("TV\\Tiviate\\News.ts", NetworkFolder.sharePath("/TV/Tiviate/", "News.ts"))
        assertEquals("TV\\Tiviate\\News.ts", NetworkFolder.sharePath("TV\\Tiviate", "News.ts"))
        assertEquals("News.ts", NetworkFolder.sharePath("", "News.ts"))
    }

    @Test
    fun aLinkKeepsOddNamesAndNoPassword() {
        val name = "BBC One - News #1 100% (42).ts"
        val link = NetworkFolder.uri(config, name)
        assertFalse(link.contains("secret") || link.contains("amit"))
        assertEquals(SmbLocation("nas.local", null, "Media", "TV\\Tiviate\\$name"), NetworkFolder.parse(link))
        assertEquals(SmbLocation("nas", 4450, "Share", "a.ts"), NetworkFolder.parse("smb://nas:4450/Share/a.ts"))
        assertNull(NetworkFolder.parse("smb://nas/OnlyShare"))
        assertNull(NetworkFolder.parse("file:///x.ts"))
    }

    @Test
    fun copiesStartOnlyOnceTurnedOnWithAServerAndAShare() {
        val on = AppSettings(nas = NasPrefs(nasEnabled = true, nasHost = " nas.local ", nasShare = "/Media/", nasPass = "p"))
        assertEquals(NasConfig("nas.local", "Media", "", "", "p"), NasConfig.ifOn(on))
        assertNull(NasConfig.ifOn(on.copy(nas = on.nas.copy(nasEnabled = false))))
        assertNull(NasConfig.ifOn(on.copy(nas = on.nas.copy(nasShare = " "))))
        // Turned off, recordings already there still play with the saved login.
        assertEquals("p", NasConfig.from(on.copy(nas = on.nas.copy(nasEnabled = false)))?.password)
    }

    @Test
    fun thePasswordStaysOnThisDevice() {
        assertTrue(SettingsStore.deviceOnly("nas_pass"))
        assertFalse(SettingsStore.deviceOnly("nas_host"))
        assertTrue(SettingsStore.syncLocal("nas_host"))
    }

    @Test
    fun aCopyThatCameOutShortIsDeletedAndNotTrusted() {
        val local = File.createTempFile("rec", ".ts").apply { writeBytes(ByteArray(1000) { 7 }) }
        assertTrue(NetworkFolder.copyAndVerify(local, remote, "TV", local.name))
        assertEquals(1000, remote.files["TV\\${local.name}"]?.size)
        remote.short = 10
        assertFalse(NetworkFolder.copyAndVerify(local, remote, "TV", local.name))
        assertNull(remote.files["TV\\${local.name}"])
    }

    private fun recording(file: File, url: String? = null, stopMs: Long = 2_000): Long = runBlocking {
        val id = dao.insert(RecordingEntity(playlistId = 1, stableKey = "news", channelName = "News", title = "News", startMs = 1_000, stopMs = stopMs, status = RecordingStatus.DONE, url = url))
        dao.setFile(id, file.path, file.length())
        id
    }

    private fun turnOn() = runBlocking {
        app.graph.settings.update { it.copy(nas = it.nas.copy(nasEnabled = true, nasHost = config.host, nasShare = config.share, nasFolder = config.folder, nasUser = config.user, nasPass = config.password)) }
    }

    private fun copy(id: Long, attempt: Int = 0) = runBlocking {
        TestListenableWorkerBuilder<NetworkCopyWorker>(app).setInputData(workDataOf(NetworkCopyWorker.KEY_ID to id)).setRunAttemptCount(attempt).build().doWork()
    }

    @Test
    fun theDevicesFileGoesOnlyOnceTheCopyIsChecked() = runBlocking {
        turnOn()
        val local = File(app.filesDir, "News (1).ts").apply { writeBytes(ByteArray(5000) { 1 }) }
        val id = recording(local)
        remote.short = 1
        assertEquals(ListenableWorker.Result.retry(), copy(id))
        assertTrue("kept while the copy is short", local.exists())
        assertEquals(local.path, dao.get(id)!!.path)
        remote.short = 0
        assertEquals(ListenableWorker.Result.success(), copy(id))
        assertFalse(local.exists())
        assertEquals("smb://nas.local/Media/TV/Tiviate/News%20%281%29.ts", dao.get(id)!!.path)
        assertEquals(5000, remote.files["TV\\Tiviate\\News (1).ts"]?.size)
    }

    @Test
    fun anUnreachableFolderIsTriedAgainThenGivenUpWithTheFileKept() = runBlocking {
        turnOn()
        NetworkFolder.files = { throw java.io.IOException("no route") }
        val local = File(app.filesDir, "Late.ts").apply { writeBytes(ByteArray(10)) }
        val id = recording(local)
        assertEquals(ListenableWorker.Result.retry(), copy(id))
        assertEquals(ListenableWorker.Result.failure(), copy(id, attempt = NetworkFolder.MAX_TRIES - 1))
        assertTrue(local.exists())
        assertEquals(local.path, dao.get(id)!!.path)
    }

    @Test
    fun finishedRecordingsAreQueuedButDownloadsStay() = runBlocking {
        val rec = recording(File(app.filesDir, "Rec.ts").apply { writeBytes(ByteArray(10)) })
        val film = recording(File(app.filesDir, "Film.mp4").apply { writeBytes(ByteArray(10)) }, url = "http://x/film.mp4", stopMs = 1_000)
        NetworkFolder.queueIfOn(app, rec)
        assertTrue("off: nothing queued", WorkManager.getInstance(app).getWorkInfosForUniqueWork(NetworkFolder.workName(rec)).get().isEmpty())
        turnOn()
        NetworkFolder.queueIfOn(app, rec)
        NetworkFolder.queueIfOn(app, film)
        assertEquals(WorkInfo.State.ENQUEUED, WorkManager.getInstance(app).getWorkInfosForUniqueWork(NetworkFolder.workName(rec)).get().single().state)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork(NetworkFolder.workName(film)).get().isEmpty())
    }

    @Test
    fun deletingARecordingOnTheFolderDeletesItThere() = runBlocking {
        turnOn()
        val local = File(app.filesDir, "Gone.ts").apply { writeBytes(ByteArray(10)) }
        val id = recording(local)
        copy(id)
        assertEquals(1, remote.files.size)
        Recordings.delete(app, id)
        assertNull(dao.get(id))
        assertEquals(emptyMap<String, ByteArray>(), remote.files)
    }

    /** Two TVs recording one airing don't share (and delete) one file on the folder. */
    @org.junit.Test
    fun eachDeviceNamesItsCopyItsOwnWay() {
        org.junit.Assert.assertEquals("News_2026-12-25_12-a1b2c3.ts", NetworkFolder.remoteName("News_2026-12-25_12.ts", "a1b2c3d4e5f6"))
        org.junit.Assert.assertEquals("News-a1b2c3", NetworkFolder.remoteName("News", "a1-b2-c3-d4"))
        org.junit.Assert.assertEquals("News.ts", NetworkFolder.remoteName("News.ts", ""))
    }
}
