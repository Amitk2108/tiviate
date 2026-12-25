package app.tiviate.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import app.tiviate.data.record.NasConfig
import app.tiviate.data.record.NetworkFolder
import app.tiviate.data.record.SmbFiles
import java.io.IOException

/**
 * A recording on the network folder (smb:// link), streamed: read ahead in large parts, as each read is a round trip to
 * the server. [config] gives the saved login, used only for that server and share.
 */
@OptIn(UnstableApi::class)
internal class SmbDataSource(private val config: () -> NasConfig?) : BaseDataSource(true) {
    private var files: SmbFiles? = null
    private var file: com.hierynomus.smbj.share.File? = null
    private var uri: Uri? = null
    private var fetchAt = 0L // the server's next byte to read
    private var left = 0L // still to hand on
    private val buffer = ByteArray(BUFFER)
    private var bufferAt = 0
    private var buffered = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val at = NetworkFolder.parse(dataSpec.uri.toString()) ?: throw IOException("Not a network folder link")
        try {
            val f = NetworkFolder.connect(at, config()).also { files = it }
            val handle = f.openRead(at.path).also { file = it }
            val size = handle.fileInformation.standardInformation.endOfFile
            if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            fetchAt = dataSpec.position
            left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, size - dataSpec.position) else size - dataSpec.position
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: e.javaClass.simpleName, e) // smbj's own errors aren't IOExceptions
        }
        bufferAt = 0
        buffered = 0
        uri = dataSpec.uri
        opened = true
        transferStarted(dataSpec)
        return left
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        if (bufferAt == buffered) {
            val n = try { file!!.read(buffer, fetchAt, 0, minOf(BUFFER.toLong(), left).toInt()) } catch (e: Exception) { throw IOException(e.message ?: e.javaClass.simpleName, e) }
            if (n <= 0) return C.RESULT_END_OF_INPUT
            fetchAt += n
            bufferAt = 0
            buffered = n
        }
        val n = minOf(length.toLong(), (buffered - bufferAt).toLong(), left).toInt()
        System.arraycopy(buffer, bufferAt, target, offset, n)
        bufferAt += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        runCatching { file?.close() }
        runCatching { files?.close() }
        file = null
        files = null
        uri = null
        if (opened) { opened = false; transferEnded() }
    }

    private companion object {
        const val BUFFER = 1 shl 20
    }
}

/** Links go to [other] (the player's usual network source); smb:// ones to an [SmbDataSource]. */
@OptIn(UnstableApi::class)
internal class SmbOrOther(private val other: DataSource, private val config: () -> NasConfig?) : DataSource {
    private val smb by lazy { SmbDataSource(config) }
    private val listeners = ArrayList<TransferListener>()
    private var current: DataSource = other

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        other.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        current = if (dataSpec.uri.scheme == NetworkFolder.SCHEME) smb.also { s -> listeners.forEach(s::addTransferListener); listeners.clear() } else other
        return current.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)
    override fun getUri(): Uri? = current.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders
    override fun close() = current.close()
}
