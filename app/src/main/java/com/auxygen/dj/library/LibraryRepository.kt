package com.auxygen.dj.library

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.auxygen.dj.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Local music only. Two ways in:
 *  - Folders you pick with the system folder picker (no storage permission needed).
 *  - "All music on this phone" through MediaStore (needs the Music & audio permission).
 */
class LibraryRepository(private val context: Context, private val scope: CoroutineScope) {
    private val db = LibraryDb.create(context)
    private val dao = db.dao()
    private val scanLock = Mutex()

    data class ScanState(val running: Boolean = false, val label: String = "", val done: Int = 0, val total: Int = 0)
    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan

    val sources: Flow<List<SourceEntity>> = dao.sources()
    val trackCount: Flow<Int> = dao.count()
    fun tracks(query: String, sort: String): Flow<List<TrackEntity>> = dao.tracks(query.trim(), sort)

    init {
        // Pick up new or deleted files since last time.
        scope.launch { rescanAll() }
    }

    fun hasAudioPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun addFolder(treeUri: Uri) = scope.launch {
        context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val label = folderLabel(treeUri)
        val src = SourceEntity(treeUri.toString(), SourceEntity.KIND_FOLDER, label, System.currentTimeMillis())
        dao.upsertSource(src)
        DiagLog.log("Library: added folder $label")
        scanSource(src)
    }

    fun addMediaStore() = scope.launch {
        val src = SourceEntity(SourceEntity.MEDIASTORE_URI, SourceEntity.KIND_MEDIASTORE, "All music on this phone", System.currentTimeMillis())
        dao.upsertSource(src)
        DiagLog.log("Library: added all phone music")
        scanSource(src)
    }

    fun removeSource(src: SourceEntity) = scope.launch {
        dao.deleteTracksOf(src.uri)
        dao.deleteSource(src.uri)
        if (src.kind == SourceEntity.KIND_FOLDER) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(src.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        DiagLog.log("Library: removed ${src.label}")
    }

    fun rescan() = scope.launch { rescanAll() }

    private suspend fun rescanAll() {
        dao.sourcesNow().forEach { scanSource(it) }
    }

    private suspend fun scanSource(src: SourceEntity) = scanLock.withLock {
        _scan.value = ScanState(true, src.label)
        val t0 = System.currentTimeMillis()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                when (src.kind) {
                    SourceEntity.KIND_MEDIASTORE -> scanMediaStore(src)
                    else -> scanFolder(src)
                }
            }
        }
        result.onSuccess { n ->
            dao.upsertSource(src.copy(lastScanAt = System.currentTimeMillis(), trackCount = n))
            DiagLog.log("Library: ${src.label}: $n tracks (${System.currentTimeMillis() - t0} ms)")
        }.onFailure { e ->
            DiagLog.log("Library: scan of ${src.label} failed: ${e.message}")
        }
        _scan.value = ScanState()
    }

    // ------------------------------------------------------------------ MediaStore

    private suspend fun scanMediaStore(src: SourceEntity): Int {
        if (!hasAudioPermission()) throw SecurityException("Music & audio permission not granted")
        val cols = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DATE_ADDED,
        )
        // Skip ringtones/alarms/notifications and anything shorter than 30 s.
        val sel = "${MediaStore.Audio.Media.IS_RINGTONE}=0 AND ${MediaStore.Audio.Media.IS_ALARM}=0 AND " +
            "${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND ${MediaStore.Audio.Media.DURATION}>=30000"
        val found = ArrayList<TrackEntity>()
        val base = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(base, cols, sel, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: ""
                found += TrackEntity(
                    uri = ContentUris.withAppendedId(base, id).toString(),
                    sourceUri = src.uri,
                    displayName = name,
                    title = c.getString(2)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    artist = c.getString(3)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "",
                    album = c.getString(4) ?: "",
                    durationMs = c.getLong(5),
                    sizeBytes = c.getLong(6),
                    mime = c.getString(7) ?: "",
                    folder = (c.getString(8) ?: "").trimEnd('/'),
                    lastModified = c.getLong(9) * 1000,
                    addedAt = c.getLong(10) * 1000,
                )
                if (found.size % 200 == 0) _scan.value = _scan.value.copy(done = found.size)
            }
        }
        replaceSourceTracks(src, found)
        return found.size
    }

    // ------------------------------------------------------------------ SAF folder

    private suspend fun scanFolder(src: SourceEntity): Int {
        val tree = Uri.parse(src.uri)
        val files = ArrayList<FolderFile>()
        walk(tree, DocumentsContract.getTreeDocumentId(tree), "", files)
        _scan.value = _scan.value.copy(total = files.size)

        // Reuse metadata for files that haven't changed since the last scan.
        val cached = dao.tracksOf(src.uri).associateBy { it.uri }
        val out = ArrayList<TrackEntity>(files.size)
        val mmr = MediaMetadataRetriever()
        try {
            files.forEachIndexed { i, f ->
                val prev = cached[f.uri]
                out += if (prev != null && prev.lastModified == f.lastModified && prev.sizeBytes == f.size) {
                    prev
                } else {
                    readMetadata(mmr, f, src)
                }
                if (i % 10 == 0) _scan.value = _scan.value.copy(done = i)
            }
        } finally {
            mmr.release()
        }
        replaceSourceTracks(src, out)
        return out.size
    }

    private data class FolderFile(val uri: String, val name: String, val mime: String, val size: Long, val lastModified: Long, val folder: String)

    private fun walk(tree: Uri, docId: String, path: String, out: MutableList<FolderFile>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!name.startsWith(".")) walk(tree, id, if (path.isEmpty()) name else "$path/$name", out)
                } else if (isAudio(name, mime)) {
                    out += FolderFile(
                        uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(),
                        name = name, mime = mime, size = c.getLong(3), lastModified = c.getLong(4), folder = path,
                    )
                }
            }
        }
    }

    private fun readMetadata(mmr: MediaMetadataRetriever, f: FolderFile, src: SourceEntity): TrackEntity {
        var title = ""
        var artist = ""
        var album = ""
        var duration = 0L
        runCatching {
            mmr.setDataSource(context, Uri.parse(f.uri))
            title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""
            artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
            album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: ""
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
        return TrackEntity(
            uri = f.uri, sourceUri = src.uri, displayName = f.name,
            title = title.ifBlank { f.name.substringBeforeLast('.') },
            artist = artist, album = album, durationMs = duration, sizeBytes = f.size, mime = f.mime,
            folder = f.folder, lastModified = f.lastModified, addedAt = System.currentTimeMillis(),
        )
    }

    private suspend fun replaceSourceTracks(src: SourceEntity, tracks: List<TrackEntity>) {
        val existing = dao.tracksOf(src.uri).map { it.uri }.toSet()
        val keep = tracks.map { it.uri }.toSet()
        val gone = existing - keep
        if (gone.isNotEmpty()) gone.chunked(500).forEach { dao.deleteTracks(it) }
        tracks.chunked(500).forEach { dao.upsertTracks(it) }
    }

    private fun folderLabel(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return tree.toString()
        // e.g. "primary:Music/DJ" -> "Music/DJ"
        return id.substringAfter(':').ifEmpty { "Phone storage" }
    }

    companion object {
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "aif", "aiff")

        fun isAudio(name: String, mime: String): Boolean =
            mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO_EXT
    }
}
