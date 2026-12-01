package com.example.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "tracks",
    indices = [Index(value = ["uriString"], unique = true)]
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val uriString: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sampleRateHz: Int,
    val bitDepth: Int,
    val channelCount: Int,
    val mimeType: String,
    val formatLabel: String,
    val isHiRes: Boolean,
    val fileSizeBytes: Long,
    val artworkPath: String? = null,
    val folderUri: String? = null,
    val isFavorite: Boolean = false,
    val playCount: Int = 0,
    val dateAdded: Long = System.currentTimeMillis()
)

@Entity(tableName = "linked_folders")
data class LinkedFolderEntity(
    @PrimaryKey val uriString: String,
    val displayName: String,
    val lastScannedAt: Long = System.currentTimeMillis(),
    val trackCount: Int = 0
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_track_cross_ref",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index(value = ["trackId"])]
)
data class PlaylistTrackCrossRef(
    val playlistId: Long,
    val trackId: Long,
    val addedAt: Long = System.currentTimeMillis()
)

data class PlaylistWithTracks(
    @Embedded val playlist: PlaylistEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = PlaylistTrackCrossRef::class,
            parentColumn = "playlistId",
            entityColumn = "trackId"
        )
    )
    val tracks: List<TrackEntity>
)

@Entity(tableName = "eq_profiles")
data class EqProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val bandGainsCsv: String,
    val preampBoostDb: Float = 0f,
    val isBuiltIn: Boolean = false
) {
    fun toBandGainsList(): List<Float> {
        val parsed = bandGainsCsv.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return List(10) { idx -> parsed.getOrElse(idx) { 0f }.coerceIn(-12f, 12f) }
    }

    companion object {
        fun fromBands(
            name: String,
            bands: List<Float>,
            preampBoostDb: Float = 0f,
            isBuiltIn: Boolean = false
        ): EqProfileEntity {
            val csv = List(10) { idx -> "%.1f".format(java.util.Locale.US, bands.getOrElse(idx) { 0f }) }
                .joinToString(",")
            return EqProfileEntity(
                name = name,
                bandGainsCsv = csv,
                preampBoostDb = preampBoostDb,
                isBuiltIn = isBuiltIn
            )
        }
    }
}
