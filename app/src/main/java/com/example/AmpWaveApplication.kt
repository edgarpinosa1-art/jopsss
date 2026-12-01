package com.example

import android.app.Application
import com.example.audio.AudioTrackPlayerEngine
import com.example.data.local.AmpWaveDatabase
import com.example.data.local.AudioPreferencesRepository
import com.example.data.local.MusicLibraryRepository

class AmpWaveApplication : Application() {
    val database: AmpWaveDatabase by lazy { AmpWaveDatabase.getInstance(this) }
    val preferencesRepository: AudioPreferencesRepository by lazy {
        AudioPreferencesRepository(this)
    }
    val libraryRepository: MusicLibraryRepository by lazy {
        MusicLibraryRepository(this, database)
    }
    val playerEngine: AudioTrackPlayerEngine by lazy {
        AudioTrackPlayerEngine(this)
    }

    override fun onTerminate() {
        playerEngine.release()
        super.onTerminate()
    }
}
