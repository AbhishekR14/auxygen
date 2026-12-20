package com.auxygen.dj.fake

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.robolectric.Robolectric
import java.io.File

/**
 * A folder of real files served the way the Storage Access Framework serves the folder the user
 * picks on the phone ("Music" on internal storage, document ids like "primary:Music/House/x.mp3").
 *
 * A plain ContentProvider answering the SAF document URIs, because Robolectric calls providers
 * through the old query() signature that DocumentsProvider refuses.
 */
class FakeMusicFolder : ContentProvider() {
    override fun onCreate() = true

    private fun file(docId: String): File = File(root, docId.removePrefix(ROOT_ID).trimStart('/'))
    private fun idOf(f: File): String = f.relativeTo(root).path.let { if (it.isEmpty() || it == ".") ROOT_ID else "$ROOT_ID/$it" }

    /** content://authority/tree/<treeId>/document/<docId>[/children] */
    private fun docId(uri: Uri): String = uri.pathSegments.let { s -> if (s.size >= 4 && s[2] == "document") s[3] else s[1] }

    private fun row(c: MatrixCursor, f: File) {
        c.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, idOf(f))
            .add(Document.COLUMN_DISPLAY_NAME, f.name)
            .add(Document.COLUMN_MIME_TYPE, if (f.isDirectory) Document.MIME_TYPE_DIR else mimeOf(f))
            .add(Document.COLUMN_SIZE, if (f.isDirectory) 0 else f.length())
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
    }

    private fun mimeOf(f: File) = if (f.extension == "mp3") "audio/mpeg" else "text/plain"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val c = MatrixCursor(projection ?: DEFAULT_COLS)
        val f = file(docId(uri))
        if (uri.lastPathSegment == "children") f.listFiles()?.sortedBy { it.name }?.forEach { row(c, it) } else row(c, f)
        return c
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(docId(uri)), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        const val ROOT_ID = "primary:Music"
        private val DEFAULT_COLS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
        lateinit var root: File

        /** The tree URI the folder picker returns for internal storage › Music. */
        val treeUri: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)

        fun documentUri(relativePath: String): Uri =
            DocumentsContract.buildDocumentUriUsingTree(treeUri, "$ROOT_ID/$relativePath")

        fun install(dir: File) {
            root = dir
            Robolectric.buildContentProvider(FakeMusicFolder::class.java)
                .create(ProviderInfo().apply { authority = AUTHORITY; exported = true; grantUriPermissions = true })
        }
    }
}
