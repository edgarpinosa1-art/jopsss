package com.example.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import com.example.AmpWaveApplication
import com.example.MainActivity
import com.example.R
import com.example.data.local.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground media playback service keeping offline AudioTrack playback alive when the screen
 * turns off or the user switches apps, with MediaSession & headphone unplug handling.
 */
class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: MediaSession
    private var focusRequest: AudioFocusRequest? = null
    private var isForegroundStarted = false

    private val engine: AudioTrackPlayerEngine
        get() = (application as AmpWaveApplication).playerEngine

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                engine.pause()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> engine.pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> engine.pause()
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Keep user control or resume gently if needed
            }
        }
    }

    var onNextRequested: (() -> Unit)? = null
    var onPreviousRequested: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        createNotificationChannel()

        mediaSession = MediaSession(this, "AmpWaveMediaSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    requestFocusAndResume()
                }

                override fun onPause() {
                    engine.pause()
                }

                override fun onSkipToNext() {
                    onNextRequested?.invoke()
                }

                override fun onSkipToPrevious() {
                    onPreviousRequested?.invoke()
                }

                override fun onSeekTo(pos: Long) {
                    engine.seekTo(pos)
                }

                override fun onStop() {
                    engine.stop()
                    stopForegroundCompat()
                }
            })
            isActive = true
        }

        androidx.core.content.ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )

        serviceScope.launch {
            engine.telemetry.collectLatest { telemetry ->
                val track = telemetry.currentTrack
                if (track != null) {
                    updateMediaSession(track, telemetry)
                    val notification = buildNotification(track, telemetry.isPlaying)
                    if (telemetry.isPlaying) {
                        if (!isForegroundStarted) {
                            startForeground(NOTIFICATION_ID, notification)
                            isForegroundStarted = true
                        } else {
                            getSystemService(NotificationManager::class.java)
                                ?.notify(NOTIFICATION_ID, notification)
                        }
                    } else if (isForegroundStarted) {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, notification)
                    }
                } else {
                    stopForegroundCompat()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> {
                if (engine.telemetry.value.isPlaying) {
                    engine.pause()
                } else {
                    requestFocusAndResume()
                }
            }
            ACTION_NEXT -> onNextRequested?.invoke()
            ACTION_PREV -> onPreviousRequested?.invoke()
            ACTION_STOP -> {
                engine.stop()
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun playTrackWithFocus(track: TrackEntity) {
        if (requestAudioFocus()) {
            engine.play(track)
        } else {
            engine.play(track)
        }
    }

    fun requestFocusAndResume() {
        if (requestAudioFocus()) {
            engine.resume()
        } else {
            engine.resume()
        }
    }

    private fun requestAudioFocus(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun updateMediaSession(track: TrackEntity, telemetry: PlaybackTelemetry) {
        val state = if (telemetry.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO
                )
                .setState(state, telemetry.positionMs, 1f)
                .build()
        )
        mediaSession.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, telemetry.durationMs)
                .build()
        )
    }

    private fun buildNotification(track: TrackEntity, isPlaying: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = servicePendingIntent(ACTION_PREV, 1)
        val toggleIntent = servicePendingIntent(ACTION_TOGGLE_PLAY, 2)
        val nextIntent = servicePendingIntent(ACTION_NEXT, 3)

        val playPauseIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = if (isPlaying) "Pause" else "Play"

        val artBitmap = track.artworkPath?.let { path ->
            runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(track.title)
            .setContentText("${track.artist} · ${track.formatLabel}")
            .setContentIntent(openIntent)
            .setLargeIcon(artBitmap)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_previous, "Previous", prevIntent).build())
            .addAction(Notification.Action.Builder(playPauseIcon, playPauseLabel, toggleIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", nextIntent).build())
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun stopForegroundCompat() {
        if (isForegroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(noisyReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
        mediaSession.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "ampwave_playback_channel"
        private const val NOTIFICATION_ID = 4401

        const val ACTION_TOGGLE_PLAY = "com.example.action.TOGGLE_PLAY"
        const val ACTION_NEXT = "com.example.action.NEXT"
        const val ACTION_PREV = "com.example.action.PREV"
        const val ACTION_STOP = "com.example.action.STOP"
    }
}
