package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.ampWaveDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ampwave_audio_prefs"
)

enum class RepeatMode {
    OFF, ALL, ONE
}

data class AudioPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val gainBoostDb: Float = 6.0f,
    val softLimiterEnabled: Boolean = true,
    val eqEnabled: Boolean = true,
    val bandGainsDb: List<Float> = List(10) { 0f },
    val activeEqProfileId: Long = 1L,
    val crossfadeSeconds: Int = 0,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.ALL
)

class AudioPreferencesRepository(private val context: Context) {

    val preferencesFlow: Flow<AudioPreferences> = context.ampWaveDataStore.data.map { prefs ->
        val themeStr = prefs[KEY_THEME_MODE] ?: ThemeMode.DARK.name
        val themeMode = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.DARK)

        val repeatStr = prefs[KEY_REPEAT_MODE] ?: RepeatMode.ALL.name
        val repeatMode = runCatching { RepeatMode.valueOf(repeatStr) }.getOrDefault(RepeatMode.ALL)

        val csv = prefs[KEY_EQ_BANDS_CSV]
        val bands = if (csv.isNullOrBlank()) {
            List(10) { 0f }
        } else {
            val parsed = csv.split(",").mapNotNull { it.trim().toFloatOrNull() }
            List(10) { idx -> parsed.getOrElse(idx) { 0f }.coerceIn(-12f, 12f) }
        }

        AudioPreferences(
            themeMode = themeMode,
            gainBoostDb = (prefs[KEY_GAIN_BOOST_DB] ?: 6.0f).coerceIn(0f, 18f),
            softLimiterEnabled = prefs[KEY_SOFT_LIMITER] ?: true,
            eqEnabled = prefs[KEY_EQ_ENABLED] ?: true,
            bandGainsDb = bands,
            activeEqProfileId = prefs[KEY_ACTIVE_PROFILE_ID] ?: 1L,
            crossfadeSeconds = (prefs[KEY_CROSSFADE_SECONDS] ?: 0).coerceIn(0, 12),
            shuffleEnabled = prefs[KEY_SHUFFLE] ?: false,
            repeatMode = repeatMode
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.ampWaveDataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setGainBoostDb(gainDb: Float) {
        context.ampWaveDataStore.edit { it[KEY_GAIN_BOOST_DB] = gainDb.coerceIn(0f, 18f) }
    }

    suspend fun setSoftLimiterEnabled(enabled: Boolean) {
        context.ampWaveDataStore.edit { it[KEY_SOFT_LIMITER] = enabled }
    }

    suspend fun setEqEnabled(enabled: Boolean) {
        context.ampWaveDataStore.edit { it[KEY_EQ_ENABLED] = enabled }
    }

    suspend fun setBandGains(bands: List<Float>, profileId: Long = -1L) {
        val csv = List(10) { idx -> "%.1f".format(java.util.Locale.US, bands.getOrElse(idx) { 0f }) }
            .joinToString(",")
        context.ampWaveDataStore.edit { prefs ->
            prefs[KEY_EQ_BANDS_CSV] = csv
            prefs[KEY_ACTIVE_PROFILE_ID] = profileId
        }
    }

    suspend fun applyProfile(profile: EqProfileEntity) {
        context.ampWaveDataStore.edit { prefs ->
            prefs[KEY_EQ_BANDS_CSV] = profile.bandGainsCsv
            prefs[KEY_ACTIVE_PROFILE_ID] = profile.id
            prefs[KEY_GAIN_BOOST_DB] = profile.preampBoostDb.coerceIn(0f, 18f)
            prefs[KEY_EQ_ENABLED] = true
        }
    }

    suspend fun setCrossfadeSeconds(seconds: Int) {
        context.ampWaveDataStore.edit { it[KEY_CROSSFADE_SECONDS] = seconds.coerceIn(0, 12) }
    }

    suspend fun setShuffleEnabled(enabled: Boolean) {
        context.ampWaveDataStore.edit { it[KEY_SHUFFLE] = enabled }
    }

    suspend fun setRepeatMode(mode: RepeatMode) {
        context.ampWaveDataStore.edit { it[KEY_REPEAT_MODE] = mode.name }
    }

    private companion object {
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_GAIN_BOOST_DB = floatPreferencesKey("gain_boost_db")
        val KEY_SOFT_LIMITER = booleanPreferencesKey("soft_limiter")
        val KEY_EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val KEY_EQ_BANDS_CSV = stringPreferencesKey("eq_bands_csv")
        val KEY_ACTIVE_PROFILE_ID = longPreferencesKey("active_profile_id")
        val KEY_CROSSFADE_SECONDS = intPreferencesKey("crossfade_seconds")
        val KEY_SHUFFLE = booleanPreferencesKey("shuffle")
        val KEY_REPEAT_MODE = stringPreferencesKey("repeat_mode")
    }
}
