package app.tiviate.ui.welcome

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/** Report #162 (Amlogic, Android 9): the playlist file on a USB drive wasn't seen. */
class StorageRootsTest {
    @Test
    fun usbDrivesAndCardsAreListedWhereverTheBoxMountsThem() {
        val base = Files.createTempDirectory("roots").toFile()
        val storage = File(base, "storage").apply { mkdirs() }
        File(storage, "emulated").mkdirs()
        File(storage, "self").mkdirs()
        File(storage, "1A2B-3C4D").mkdirs() // a USB drive on most boxes
        val mntUsb = File(base, "mnt/usb").apply { mkdirs() }
        File(mntUsb, "sda1").mkdirs() // older Amlogic boxes
        val drives = storageRoots(listOf(storage, mntUsb, File(base, "missing")))
        assertEquals(listOf("1A2B-3C4D", "sda1"), drives.map { it.name })
    }
}
