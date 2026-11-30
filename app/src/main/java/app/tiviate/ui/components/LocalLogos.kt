package app.tiviate.ui.components

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.tiviate.data.db.ChannelEntity

/** "Logos folder" (Settings): pictures named like a channel ("BBC One.png") replace its logo. */
object LocalLogos {
    private val IMAGES = setOf("png", "jpg", "jpeg", "webp", "gif", "svg")

    /** Picture by channel-name key; observable so logos on screen change when the folder does. */
    var byName by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** "BBC One HD" and "bbc-one-hd.png" meet at "bbconehd". */
    fun key(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }

    fun find(channel: ChannelEntity, pictures: Map<String, String> = byName): String? {
        if (pictures.isEmpty()) return null
        return sequenceOf(channel.name, channel.tvgName, channel.tvgId).filterNotNull().map(::key).filter { it.isNotEmpty() }.firstNotNullOfOrNull { pictures[it] }
    }

    /** File names with their links → picture by key (other files left out). */
    fun pictures(files: List<Pair<String, String>>): Map<String, String> = files.mapNotNull { (name, uri) ->
        val ext = name.substringAfterLast('.', "").lowercase()
        key(name.substringBeforeLast('.')).takeIf { ext in IMAGES && it.isNotEmpty() }?.let { it to uri }
    }.toMap()

    /** Reads the picked folder's pictures (none when [tree] is null or can't be read any more). */
    fun index(context: Context, tree: String?) {
        byName = if (tree == null) emptyMap() else runCatching { list(context, Uri.parse(tree)) }.getOrDefault(emptyMap())
    }

    private fun list(context: Context, tree: Uri): Map<String, String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val files = mutableListOf<Pair<String, String>>()
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) files += c.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString()
        }
        return pictures(files)
    }
}
