package com.example.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AmpWaveApplication
import com.example.audio.DspSettings
import com.example.audio.PlaybackService
import com.example.audio.PlaybackTelemetry
import com.example.data.local.AudioPreferences
import com.example.data.local.EqProfileEntity
import com.example.data.local.LinkedFolderEntity
import com.example.data.local.PlaylistWithTracks
import com.example.data.local.RepeatMode
import com.example.data.local.TrackEntity
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryFilter(val label: String) {
    ALL("All"),
    HI_RES("Hi-Res"),
    LOSSLESS("Lossless"),
    FAVORITES("Favorites")
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AmpWaveApplication
    private val libraryRepo = app.libraryRepository
    private val prefsRepo = app.preferencesRepository
    private val playerEngine = app.playerEngine

    private var playbackService: PlaybackService? = null
    private var serviceBound = false
    private var scanJob: Job? = null
    private var observerRegistered = false

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            scheduleBackgroundRescan()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? PlaybackService.LocalBinder ?: return
            playbackService = binder.getService().apply {
                onNextRequested = { skipNext() }
                onPreviousRequested = { skipPrevious() }
            }
            serviceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService = null
            serviceBound = false
        }
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedFilter = MutableStateFlow(LibraryFilter.ALL)
    val selectedFilter: StateFlow<LibraryFilter> = _selectedFilter.asStateFlow()

    private val _queue = MutableStateFlow<List<TrackEntity>>(emptyList())
    val queue: StateFlow<List<TrackEntity>> = _queue.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _hasAudioPermission = MutableStateFlow(checkAudioPermission())
    val hasAudioPermission: StateFlow<Boolean> = _hasAudioPermission.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    val preferences: StateFlow<AudioPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AudioPreferences())

    val allTracks: StateFlow<List<TrackEntity>> = libraryRepo.allTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredTracks: StateFlow<List<TrackEntity>> = combine(
        allTracks,
        _searchQuery,
        _selectedFilter
    ) { tracks, query, filter ->
        val q = query.trim().lowercase()
        tracks.filter { track ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.HI_RES -> track.isHiRes
                LibraryFilter.LOSSLESS -> track.formatLabel in setOf("FLAC", "WAV", "ALAC", "AIFF")
                LibraryFilter.FAVORITES -> track.isFavorite
            }
            val matchesQuery = q.isEmpty() ||
                track.title.lowercase().contains(q) ||
                track.artist.lowercase().contains(q) ||
                track.album.lowercase().contains(q) ||
                track.formatLabel.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val linkedFolders: StateFlow<List<LinkedFolderEntity>> = libraryRepo.linkedFolders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<PlaylistWithTracks>> = libraryRepo.playlistsWithTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val eqProfiles: StateFlow<List<EqProfileEntity>> = libraryRepo.eqProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val telemetry: StateFlow<PlaybackTelemetry> = playerEngine.telemetry

    init {
        viewModelScope.launch {
            libraryRepo.ensureBuiltInEqProfiles()
            if (_hasAudioPermission.value) {
                registerMediaObserverIfNeeded()
                scanDeviceAudioLibrary(showFeedback = false)
            }
        }

        // Sync DataStore preferences -> real-time AudioTrack DSP engine
        viewModelScope.launch {
            preferences.collect { prefs ->
                playerEngine.updateDspSettings(
                    DspSettings(
                        gainBoostDb = prefs.gainBoostDb,
                        softLimiterEnabled = prefs.softLimiterEnabled,
                        eqEnabled = prefs.eqEnabled,
                        bandGainsDb = prefs.bandGainsDb
                    )
                )
                playerEngine.crossfadeSeconds = prefs.crossfadeSeconds
            }
        }

        // Keep queue metadata synced if favorites/tracks update
        viewModelScope.launch {
            allTracks.collect { latestTracks ->
                if (_queue.value.isEmpty() && latestTracks.isNotEmpty()) {
                    _queue.value = latestTracks
                } else if (_queue.value.isNotEmpty()) {
                    val mapById = latestTracks.associateBy { it.id }
                    _queue.value = _queue.value.mapNotNull { mapById[it.id] }
                }
            }
        }

        playerEngine.nextTrackResolver = { current -> resolveNextTrack(current) }
        playerEngine.onTrackAutoAdvanced = { nextTrack ->
            viewModelScope.launch {
                libraryRepo.incrementPlayCount(nextTrack.id)
            }
        }

        bindPlaybackService()
    }

    private fun bindPlaybackService() {
        val intent = Intent(app, PlaybackService::class.java)
        app.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun ensureForegroundServiceRunning() {
        val intent = Intent(app, PlaybackService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            app.startForegroundService(intent)
        } else {
            app.startService(intent)
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectFilter(filter: LibraryFilter) {
        _selectedFilter.value = filter
    }

    fun importAudioFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isScanning.value = true
            val count = libraryRepo.importAudioUris(uris)
            _isScanning.value = false
            _snackbarMessages.tryEmit(
                if (count > 0) "Added $count offline track${if (count == 1) "" else "s"}"
                else "Selected songs are already in your library"
            )
        }
    }

    fun openExternalAudioUri(uri: Uri) {
        viewModelScope.launch {
            _isScanning.value = true
            libraryRepo.importAudioUris(listOf(uri))
            _isScanning.value = false
            val imported = allTracks.value.firstOrNull { it.uriString == uri.toString() }
            if (imported != null) {
                playTrackFromList(imported, allTracks.value)
            }
        }
    }

    fun linkMusicFolder(treeUri: Uri) {
        viewModelScope.launch {
            _isScanning.value = true
            val count = libraryRepo.linkAndScanFolder(treeUri)
            _isScanning.value = false
            _snackbarMessages.tryEmit("Folder linked · $count new track${if (count == 1) "" else "s"} imported")
        }
    }

    fun rescanLinkedFolders() {
        viewModelScope.launch {
            _isScanning.value = true
            var count = 0
            if (checkAudioPermission()) {
                _hasAudioPermission.value = true
                count += libraryRepo.scanDeviceMediaStore()
            }
            count += libraryRepo.rescanAllLinkedFolders()
            _isScanning.value = false
            _snackbarMessages.tryEmit(
                if (count > 0) "Found $count new track${if (count == 1) "" else "s"}"
                else "Library is up to date"
            )
        }
    }

    fun onAudioPermissionResult(granted: Boolean) {
        _hasAudioPermission.value = granted || checkAudioPermission()
        if (_hasAudioPermission.value) {
            registerMediaObserverIfNeeded()
            scanDeviceAudioLibrary(showFeedback = true)
        }
    }

    fun refreshOnResume() {
        val granted = checkAudioPermission()
        _hasAudioPermission.value = granted
        if (granted) {
            registerMediaObserverIfNeeded()
            scheduleBackgroundRescan(delayMs = 250L)
        }
    }

    private fun registerMediaObserverIfNeeded() {
        if (observerRegistered) return
        runCatching {
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver
            )
            val filesUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Files.getContentUri("external")
            }
            app.contentResolver.registerContentObserver(
                filesUri,
                true,
                mediaObserver
            )
            observerRegistered = true
        }
    }

    private fun scheduleBackgroundRescan(delayMs: Long = 1000L) {
        if (!checkAudioPermission() || _isScanning.value) return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            delay(delayMs)
            scanDeviceAudioLibrary(showFeedback = false)
        }
    }

    fun scanDeviceAudioLibrary(showFeedback: Boolean = true) {
        if (!checkAudioPermission() || _isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            val count = libraryRepo.scanDeviceMediaStore()
            _isScanning.value = false
            if (showFeedback) {
                _snackbarMessages.tryEmit(
                    if (count > 0) "Auto-imported $count song${if (count == 1) "" else "s"} from device"
                    else "All device MP3 & audio files are up to date"
                )
            }
        }
    }

    private fun checkAudioPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(app, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun playTrackFromList(track: TrackEntity, sourceList: List<TrackEntity>) {
        val list = if (sourceList.isNotEmpty()) sourceList else listOf(track)
        _queue.value = if (preferences.value.shuffleEnabled) {
            listOf(track) + list.filter { it.id != track.id }.shuffled()
        } else {
            list
        }
        startPlayback(track)
    }

    fun playNextInQueue(track: TrackEntity) {
        val current = telemetry.value.currentTrack
        val currentQueue = _queue.value.toMutableList()
        currentQueue.removeAll { it.id == track.id }
        val insertIndex = if (current == null) {
            0
        } else {
            val idx = currentQueue.indexOfFirst { it.id == current.id }
            if (idx >= 0) idx + 1 else 0
        }
        currentQueue.add(insertIndex.coerceIn(0, currentQueue.size), track)
        _queue.value = currentQueue
        playerEngine.invalidatePreloadedNext()
        _snackbarMessages.tryEmit("Queued next: ${track.title}")
    }

    private fun startPlayback(track: TrackEntity) {
        ensureForegroundServiceRunning()
        val svc = playbackService
        if (svc != null) {
            svc.playTrackWithFocus(track)
        } else {
            playerEngine.play(track)
        }
        viewModelScope.launch {
            libraryRepo.incrementPlayCount(track.id)
        }
    }

    fun togglePlayPause() {
        val t = telemetry.value
        if (t.currentTrack == null) {
            val first = filteredTracks.value.firstOrNull() ?: allTracks.value.firstOrNull()
            if (first != null) {
                playTrackFromList(first, filteredTracks.value.ifEmpty { allTracks.value })
            }
            return
        }
        if (t.isPlaying) {
            playerEngine.pause()
        } else {
            ensureForegroundServiceRunning()
            playbackService?.requestFocusAndResume() ?: playerEngine.resume()
        }
    }

    fun skipNext() {
        val current = telemetry.value.currentTrack ?: return
        val next = resolveNextTrack(current, ignoreRepeatOne = true) ?: return
        startPlayback(next)
    }

    fun skipPrevious() {
        val t = telemetry.value
        val current = t.currentTrack ?: return
        if (t.positionMs > 3000L) {
            playerEngine.seekTo(0L)
            return
        }
        val activeQueue = _queue.value.ifEmpty { allTracks.value }
        if (activeQueue.isEmpty()) return
        val idx = activeQueue.indexOfFirst { it.id == current.id }
        val prevIdx = when {
            idx > 0 -> idx - 1
            preferences.value.repeatMode == RepeatMode.ALL -> activeQueue.lastIndex
            else -> 0
        }
        startPlayback(activeQueue[prevIdx])
    }

    fun seekTo(positionMs: Long) {
        playerEngine.seekTo(positionMs)
    }

    private fun resolveNextTrack(current: TrackEntity, ignoreRepeatOne: Boolean = false): TrackEntity? {
        val prefs = preferences.value
        if (!ignoreRepeatOne && prefs.repeatMode == RepeatMode.ONE) {
            return current
        }
        val activeQueue = _queue.value.ifEmpty { allTracks.value }
        if (activeQueue.isEmpty()) return null
        val idx = activeQueue.indexOfFirst { it.id == current.id }
        if (idx < 0) return activeQueue.firstOrNull()
        return if (idx + 1 < activeQueue.size) {
            activeQueue[idx + 1]
        } else if (prefs.repeatMode == RepeatMode.ALL) {
            activeQueue.first()
        } else {
            null
        }
    }

    fun toggleShuffle() {
        viewModelScope.launch {
            val newShuffle = !preferences.value.shuffleEnabled
            prefsRepo.setShuffleEnabled(newShuffle)
            val current = telemetry.value.currentTrack
            val baseList = allTracks.value
            if (baseList.isNotEmpty()) {
                _queue.value = if (newShuffle) {
                    if (current != null) {
                        listOf(current) + baseList.filter { it.id != current.id }.shuffled()
                    } else {
                        baseList.shuffled()
                    }
                } else {
                    baseList
                }
                playerEngine.invalidatePreloadedNext()
            }
        }
    }

    fun cycleRepeatMode() {
        viewModelScope.launch {
            val next = when (preferences.value.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.OFF
            }
            prefsRepo.setRepeatMode(next)
            playerEngine.invalidatePreloadedNext()
        }
    }

    fun toggleFavorite(track: TrackEntity) {
        viewModelScope.launch { libraryRepo.toggleFavorite(track) }
    }

    fun removeTrack(track: TrackEntity) {
        viewModelScope.launch {
            if (telemetry.value.currentTrack?.id == track.id) {
                playerEngine.stop()
            }
            libraryRepo.removeTrack(track.id)
            _snackbarMessages.tryEmit("Removed ${track.title}")
        }
    }

    // DSP & Preferences controls
    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setGainBoostDb(gainDb: Float) {
        viewModelScope.launch { prefsRepo.setGainBoostDb(gainDb) }
    }

    fun setSoftLimiterEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setSoftLimiterEnabled(enabled) }
    }

    fun setEqEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setEqEnabled(enabled) }
    }

    fun setBandGain(bandIndex: Int, gainDb: Float) {
        val current = preferences.value.bandGainsDb.toMutableList()
        if (bandIndex in current.indices) {
            current[bandIndex] = gainDb.coerceIn(-12f, 12f)
            viewModelScope.launch { prefsRepo.setBandGains(current, profileId = -1L) }
        }
    }

    fun resetEqFlat() {
        viewModelScope.launch {
            prefsRepo.setBandGains(List(10) { 0f }, profileId = 1L)
        }
    }

    fun applyEqProfile(profile: EqProfileEntity) {
        viewModelScope.launch {
            prefsRepo.applyProfile(profile)
            _snackbarMessages.tryEmit("Profile applied: ${profile.name}")
        }
    }

    fun saveCustomEqProfile(name: String) {
        viewModelScope.launch {
            val prefs = preferences.value
            val id = libraryRepo.saveCustomEqProfile(name, prefs.bandGainsDb, prefs.gainBoostDb)
            prefsRepo.setBandGains(prefs.bandGainsDb, profileId = id)
            _snackbarMessages.tryEmit("Saved sound profile: $name")
        }
    }

    fun deleteCustomEqProfile(profile: EqProfileEntity) {
        viewModelScope.launch {
            libraryRepo.deleteCustomEqProfile(profile.id)
            _snackbarMessages.tryEmit("Deleted ${profile.name}")
        }
    }

    fun setCrossfadeSeconds(seconds: Int) {
        viewModelScope.launch {
            prefsRepo.setCrossfadeSeconds(seconds)
            playerEngine.invalidatePreloadedNext()
        }
    }

    // Playlist CRUD
    fun createPlaylist(name: String) {
        viewModelScope.launch {
            val id = libraryRepo.createPlaylist(name)
            if (id > 0) _snackbarMessages.tryEmit("Playlist \"$name\" created")
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch { libraryRepo.deletePlaylist(playlistId) }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long, playlistName: String) {
        viewModelScope.launch {
            libraryRepo.addTrackToPlaylist(playlistId, trackId)
            _snackbarMessages.tryEmit("Added to $playlistName")
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        viewModelScope.launch { libraryRepo.removeTrackFromPlaylist(playlistId, trackId) }
    }

    override fun onCleared() {
        if (observerRegistered) {
            runCatching { app.contentResolver.unregisterContentObserver(mediaObserver) }
            observerRegistered = false
        }
        if (serviceBound) {
            runCatching { app.unbindService(serviceConnection) }
            serviceBound = false
        }
        super.onCleared()
    }
}
