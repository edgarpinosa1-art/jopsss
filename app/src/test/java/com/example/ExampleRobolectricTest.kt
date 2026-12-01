package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.PlaybackTelemetry
import com.example.data.local.AmpWaveDatabase
import com.example.data.local.AudioPreferences
import com.example.data.local.TrackEntity
import com.example.ui.LibraryFilter
import com.example.ui.screens.EqualizerDspScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.theme.AmpWaveTheme
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun appNameMatchesAmpWave() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("AmpWave", appName)
    }

    @Test
    fun roomDatabaseStoresOfflineTrackAndBuiltInEqProfiles() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AmpWaveDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            db.eqProfileDao().insertAll(AmpWaveDatabase.BUILT_IN_EQ_PROFILES)
            val profiles = db.eqProfileDao().observeProfiles().first()
            assertTrue(profiles.size >= 5)

            val track = TrackEntity(
                uriString = "content://downloads/test_song.flac",
                title = "Studio Master",
                artist = "Test Artist",
                album = "Offline Hi-Res",
                durationMs = 240_000L,
                sampleRateHz = 96_000,
                bitDepth = 24,
                channelCount = 2,
                mimeType = "audio/flac",
                formatLabel = "FLAC",
                isHiRes = true,
                fileSizeBytes = 42_000_000L
            )
            db.trackDao().insertTrackIgnore(track)
            val tracks = db.trackDao().observeAllTracks().first()
            assertEquals(1, tracks.size)
            assertEquals("Studio Master", tracks.first().title)
            assertTrue(tracks.first().isHiRes)
        } finally {
            db.close()
        }
    }

    @Test
    fun libraryScreenRendersEmptyStateAndActions() {
        composeTestRule.setContent {
            AmpWaveTheme(themeMode = ThemeMode.DARK) {
                LibraryScreen(
                    tracks = emptyList(),
                    allTrackCount = 0,
                    linkedFolders = emptyList(),
                    playlists = emptyList(),
                    currentTrackId = null,
                    isPlaying = false,
                    isScanning = false,
                    hasAudioPermission = false,
                    searchQuery = "",
                    selectedFilter = LibraryFilter.ALL,
                    themeMode = ThemeMode.DARK,
                    onSearchQueryChange = {},
                    onSelectFilter = {},
                    onRequestAutoScan = {},
                    onCycleTheme = {},
                    onPickFiles = {},
                    onPickFolder = {},
                    onRescanFolders = {},
                    onPlayTrack = {},
                    onPlayNext = {},
                    onToggleFavorite = {},
                    onAddTrackToPlaylist = { _, _, _ -> },
                    onRemoveTrack = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("auto_scan_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Automatic Music Library").assertIsDisplayed()
    }

    @Test
    fun equalizerDspScreenDisplaysBoostSliderAndCrossfade() {
        composeTestRule.setContent {
            AmpWaveTheme(themeMode = ThemeMode.DARK) {
                EqualizerDspScreen(
                    preferences = AudioPreferences(gainBoostDb = 12.0f, crossfadeSeconds = 4),
                    telemetry = PlaybackTelemetry(),
                    profiles = AmpWaveDatabase.BUILT_IN_EQ_PROFILES,
                    onGainBoostChange = {},
                    onSoftLimiterChange = {},
                    onEqEnabledChange = {},
                    onBandGainChange = { _, _ -> },
                    onResetFlat = {},
                    onApplyProfile = {},
                    onSaveProfile = {},
                    onDeleteProfile = {},
                    onCrossfadeChange = {},
                    onThemeModeChange = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("gain_boost_slider").assertIsDisplayed()
        composeTestRule.onNodeWithTag("crossfade_slider").assertIsDisplayed()
        composeTestRule.onNodeWithText("+12.0 dB").assertIsDisplayed()
    }
}
