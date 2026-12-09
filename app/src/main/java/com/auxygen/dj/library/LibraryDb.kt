package com.auxygen.dj.library

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Where tracks come from: a folder picked with the system picker, or all music on the phone. */
@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey val uri: String,
    val kind: String,          // KIND_FOLDER | KIND_MEDIASTORE
    val label: String,
    val addedAt: Long,
    val lastScanAt: Long = 0,
    val trackCount: Int = 0,
) {
    companion object {
        const val KIND_FOLDER = "folder"
        const val KIND_MEDIASTORE = "mediastore"
        const val MEDIASTORE_URI = "mediastore://audio"
    }
}

/** Cached per-track metadata. BPM and waveform summary arrive in Phase 2/3. */
@Entity(tableName = "tracks", indices = [Index("sourceUri"), Index("title"), Index("artist")])
data class TrackEntity(
    @PrimaryKey val uri: String,
    val sourceUri: String,
    val displayName: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mime: String,
    val folder: String,
    val lastModified: Long,
    val addedAt: Long,
    val bpm: Double? = null,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM sources ORDER BY addedAt")
    fun sources(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources")
    suspend fun sourcesNow(): List<SourceEntity>

    @Upsert
    suspend fun upsertSource(s: SourceEntity)

    @Query("DELETE FROM sources WHERE uri = :uri")
    suspend fun deleteSource(uri: String)

    @Query(
        """SELECT * FROM tracks
           WHERE (:q = '' OR title LIKE '%' || :q || '%' OR artist LIKE '%' || :q || '%'
                  OR album LIKE '%' || :q || '%' OR displayName LIKE '%' || :q || '%')
           ORDER BY
             CASE WHEN :sort = 'artist' THEN artist END COLLATE NOCASE,
             CASE WHEN :sort = 'folder' THEN folder END COLLATE NOCASE,
             CASE WHEN :sort = 'recent' THEN -addedAt END,
             title COLLATE NOCASE"""
    )
    fun tracks(q: String, sort: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE sourceUri = :source")
    suspend fun tracksOf(source: String): List<TrackEntity>

    @Query("SELECT COUNT(*) FROM tracks")
    fun count(): Flow<Int>

    @Upsert
    suspend fun upsertTracks(t: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE uri IN (:uris)")
    suspend fun deleteTracks(uris: List<String>)

    @Query("DELETE FROM tracks WHERE sourceUri = :source")
    suspend fun deleteTracksOf(source: String)
}

@Database(entities = [SourceEntity::class, TrackEntity::class], version = 1, exportSchema = false)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        fun create(context: Context): LibraryDb =
            Room.databaseBuilder(context, LibraryDb::class.java, "library.db")
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
