package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.MainViewModel
import com.example.ui.components.MiniPlayerBar
import com.example.ui.components.NowPlayingScreen
import com.example.ui.components.QueueBottomSheet
import com.example.ui.screens.EqualizerDspScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PlaylistsScreen
import com.example.ui.theme.AmpWaveTheme
import com.example.ui.theme.ThemeMode

object AppRoutes {
    const val ROUTE_LIBRARY = "library"
    const val ROUTE_EQUALIZER = "equalizer"
    const val ROUTE_PLAYLISTS = "playlists"
}

private data class NavDestinationItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleViewIntent(intent)

        setContent {
            val preferences by viewModel.preferences.collectAsStateWithLifecycle()
            AmpWaveTheme(themeMode = preferences.themeMode) {
                AmpWaveRootScreen(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshOnResume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri: Uri? = intent.data
            if (uri != null) {
                viewModel.openExternalAudioUri(uri)
            }
        }
    }
}

@Composable
fun AmpWaveRootScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AppRoutes.ROUTE_LIBRARY

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val filteredTracks by viewModel.filteredTracks.collectAsStateWithLifecycle()
    val allTracks by viewModel.allTracks.collectAsStateWithLifecycle()
    val linkedFolders by viewModel.linkedFolders.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val eqProfiles by viewModel.eqProfiles.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val hasAudioPermission by viewModel.hasAudioPermission.collectAsStateWithLifecycle()

    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var askedNotifPermission by rememberSaveable { mutableStateOf(false) }
    var askedAudioPermission by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val audioPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    var audioPermissionPermanentlyDenied by rememberSaveable { mutableStateOf(false) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            audioPermissionPermanentlyDenied = false
        } else {
            val activity = context as? android.app.Activity
            val showRationale = activity != null &&
                androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, audioPermission)
            audioPermissionPermanentlyDenied = !showRationale
        }
        viewModel.onAudioPermissionResult(granted)
    }

    LaunchedEffect(hasAudioPermission) {
        if (!hasAudioPermission && !askedAudioPermission) {
            askedAudioPermission = true
            audioPermissionLauncher.launch(audioPermission)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    fun maybeRequestNotificationPermission() {
        if (askedNotifPermission) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotifPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importAudioFiles(uris)
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.linkMusicFolder(treeUri)
        }
    }

    val destinations = remember {
        listOf(
            NavDestinationItem(
                route = AppRoutes.ROUTE_LIBRARY,
                labelRes = R.string.tab_library,
                selectedIcon = Icons.Rounded.LibraryMusic,
                unselectedIcon = Icons.Outlined.LibraryMusic,
                testTag = "nav_library"
            ),
            NavDestinationItem(
                route = AppRoutes.ROUTE_EQUALIZER,
                labelRes = R.string.tab_equalizer,
                selectedIcon = Icons.Rounded.Equalizer,
                unselectedIcon = Icons.Outlined.Equalizer,
                testTag = "nav_equalizer"
            ),
            NavDestinationItem(
                route = AppRoutes.ROUTE_PLAYLISTS,
                labelRes = R.string.tab_playlists,
                selectedIcon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                unselectedIcon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                testTag = "nav_playlists"
            )
        )
    }

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        Column {
                            if (telemetry.currentTrack != null) {
                                MiniPlayerBar(
                                    telemetry = telemetry,
                                    gainBoostDb = preferences.gainBoostDb,
                                    onOpenNowPlaying = { showNowPlaying = true },
                                    onTogglePlayPause = {
                                        maybeRequestNotificationPermission()
                                        viewModel.togglePlayPause()
                                    },
                                    onSkipNext = { viewModel.skipNext() },
                                    onToggleFavorite = viewModel::toggleFavorite
                                )
                            }
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.96f)
                            ) {
                                destinations.forEach { item ->
                                    val selected = currentRoute == item.route
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { navigateTo(item.route) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                                contentDescription = stringResource(item.labelRes)
                                            )
                                        },
                                        label = { Text(stringResource(item.labelRes)) },
                                        modifier = Modifier.testTag(item.testTag)
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .statusBarsPadding()
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            destinations.forEach { item ->
                                val selected = currentRoute == item.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(item.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = stringResource(item.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(item.labelRes)) },
                                    modifier = Modifier.testTag(item.testTag)
                                )
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Box(modifier = Modifier.weight(1f)) {
                            NavHost(
                                navController = navController,
                                startDestination = AppRoutes.ROUTE_LIBRARY
                            ) {
                                composable(AppRoutes.ROUTE_LIBRARY) {
                                    LibraryScreen(
                                        tracks = filteredTracks,
                                        allTrackCount = allTracks.size,
                                        linkedFolders = linkedFolders,
                                        playlists = playlists,
                                        currentTrackId = telemetry.currentTrack?.id,
                                        isPlaying = telemetry.isPlaying,
                                        isScanning = isScanning,
                                        hasAudioPermission = hasAudioPermission,
                                        searchQuery = searchQuery,
                                        selectedFilter = selectedFilter,
                                        themeMode = preferences.themeMode,
                                        onSearchQueryChange = viewModel::updateSearchQuery,
                                        onSelectFilter = viewModel::selectFilter,
                                        onRequestAutoScan = {
                                            if (hasAudioPermission) {
                                                viewModel.scanDeviceAudioLibrary(showFeedback = true)
                                            } else if (audioPermissionPermanentlyDenied) {
                                                val settingsIntent = Intent(
                                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", context.packageName, null)
                                                )
                                                context.startActivity(settingsIntent)
                                            } else {
                                                audioPermissionLauncher.launch(audioPermission)
                                            }
                                        },
                                        onCycleTheme = {
                                            val next = when (preferences.themeMode) {
                                                ThemeMode.DARK -> ThemeMode.LIGHT
                                                ThemeMode.LIGHT -> ThemeMode.SYSTEM
                                                ThemeMode.SYSTEM -> ThemeMode.DARK
                                            }
                                            viewModel.setThemeMode(next)
                                        },
                                        onPickFiles = {
                                            filePickerLauncher.launch(arrayOf("audio/*"))
                                        },
                                        onPickFolder = {
                                            folderPickerLauncher.launch(null)
                                        },
                                        onRescanFolders = viewModel::rescanLinkedFolders,
                                        onPlayTrack = { track ->
                                            maybeRequestNotificationPermission()
                                            viewModel.playTrackFromList(track, filteredTracks)
                                        },
                                        onPlayNext = viewModel::playNextInQueue,
                                        onToggleFavorite = viewModel::toggleFavorite,
                                        onAddTrackToPlaylist = viewModel::addTrackToPlaylist,
                                        onRemoveTrack = viewModel::removeTrack
                                    )
                                }

                                composable(AppRoutes.ROUTE_EQUALIZER) {
                                    EqualizerDspScreen(
                                        preferences = preferences,
                                        telemetry = telemetry,
                                        profiles = eqProfiles,
                                        onGainBoostChange = viewModel::setGainBoostDb,
                                        onSoftLimiterChange = viewModel::setSoftLimiterEnabled,
                                        onEqEnabledChange = viewModel::setEqEnabled,
                                        onBandGainChange = viewModel::setBandGain,
                                        onResetFlat = viewModel::resetEqFlat,
                                        onApplyProfile = viewModel::applyEqProfile,
                                        onSaveProfile = viewModel::saveCustomEqProfile,
                                        onDeleteProfile = viewModel::deleteCustomEqProfile,
                                        onCrossfadeChange = viewModel::setCrossfadeSeconds,
                                        onThemeModeChange = viewModel::setThemeMode
                                    )
                                }

                                composable(AppRoutes.ROUTE_PLAYLISTS) {
                                    PlaylistsScreen(
                                        playlists = playlists,
                                        onCreatePlaylist = viewModel::createPlaylist,
                                        onDeletePlaylist = viewModel::deletePlaylist,
                                        onPlayPlaylist = { pl ->
                                            val first = pl.tracks.firstOrNull()
                                            if (first != null) {
                                                maybeRequestNotificationPermission()
                                                viewModel.playTrackFromList(first, pl.tracks)
                                            }
                                        },
                                        onPlayTrackInPlaylist = { track, list ->
                                            maybeRequestNotificationPermission()
                                            viewModel.playTrackFromList(track, list)
                                        },
                                        onRemoveTrackFromPlaylist = viewModel::removeTrackFromPlaylist
                                    )
                                }
                            }
                        }

                        if (useRail && telemetry.currentTrack != null) {
                            MiniPlayerBar(
                                telemetry = telemetry,
                                gainBoostDb = preferences.gainBoostDb,
                                onOpenNowPlaying = { showNowPlaying = true },
                                onTogglePlayPause = {
                                    maybeRequestNotificationPermission()
                                    viewModel.togglePlayPause()
                                },
                                onSkipNext = { viewModel.skipNext() },
                                onToggleFavorite = viewModel::toggleFavorite
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showNowPlaying && telemetry.currentTrack != null,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
        ) {
            NowPlayingScreen(
                telemetry = telemetry,
                preferences = preferences,
                onDismiss = { showNowPlaying = false },
                onTogglePlayPause = {
                    maybeRequestNotificationPermission()
                    viewModel.togglePlayPause()
                },
                onSkipNext = viewModel::skipNext,
                onSkipPrevious = viewModel::skipPrevious,
                onSeekTo = viewModel::seekTo,
                onToggleShuffle = viewModel::toggleShuffle,
                onCycleRepeat = viewModel::cycleRepeatMode,
                onToggleFavorite = viewModel::toggleFavorite,
                onOpenEqualizer = {
                    showNowPlaying = false
                    navigateTo(AppRoutes.ROUTE_EQUALIZER)
                },
                onOpenQueue = { showQueueSheet = true }
            )
        }

        if (showQueueSheet) {
            QueueBottomSheet(
                queue = queue,
                currentTrackId = telemetry.currentTrack?.id,
                onSelectTrack = { track ->
                    maybeRequestNotificationPermission()
                    viewModel.playTrackFromList(track, queue)
                },
                onDismiss = { showQueueSheet = false }
            )
        }
    }
}
