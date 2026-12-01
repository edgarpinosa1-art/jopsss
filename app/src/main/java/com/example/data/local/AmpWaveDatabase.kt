package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        LinkedFolderEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        EqProfileEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AmpWaveDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun linkedFolderDao(): LinkedFolderDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun eqProfileDao(): EqProfileDao

    companion object {
        @Volatile
        private var INSTANCE: AmpWaveDatabase? = null

        fun getInstance(context: Context): AmpWaveDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AmpWaveDatabase::class.java,
                    "ampwave_offline.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        val BUILT_IN_EQ_PROFILES = listOf(
            EqProfileEntity.fromBands(
                name = "Flat Studio",
                bands = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
                preampBoostDb = 0f,
                isBuiltIn = true
            ),
            EqProfileEntity.fromBands(
                name = "Overdrive Bass",
                bands = listOf(7.5f, 6.5f, 4.5f, 1.5f, -1f, -0.5f, 1.5f, 3f, 4f, 3.5f),
                preampBoostDb = 8f,
                isBuiltIn = true
            ),
            EqProfileEntity.fromBands(
                name = "Vocal Clarity",
                bands = listOf(-2f, -1.5f, -0.5f, 1.5f, 3.5f, 5f, 4.5f, 3f, 1.5f, 0.5f),
                preampBoostDb = 4.5f,
                isBuiltIn = true
            ),
            EqProfileEntity.fromBands(
                name = "Night Warmth",
                bands = listOf(3f, 2.5f, 2f, 1f, 0f, -0.5f, -1f, -1.5f, -2f, -2.5f),
                preampBoostDb = 2f,
                isBuiltIn = true
            ),
            EqProfileEntity.fromBands(
                name = "Hi-Res Sparkle",
                bands = listOf(2f, 1.5f, 0.5f, 0f, 0f, 1f, 2.5f, 4.5f, 6f, 6.5f),
                preampBoostDb = 5f,
                isBuiltIn = true
            ),
            EqProfileEntity.fromBands(
                name = "Max Loudness",
                bands = listOf(5f, 4.5f, 3f, 2f, 2.5f, 3.5f, 4f, 4.5f, 5f, 4f),
                preampBoostDb = 14f,
                isBuiltIn = true
            )
        )
    }
}
