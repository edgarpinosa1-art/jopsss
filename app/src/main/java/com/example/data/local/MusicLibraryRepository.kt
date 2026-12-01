package com.example.data.local

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

class MusicLibraryRepository(
    private val context: Context,
    private val database: AmpWaveDatabase
) {
    private val trackDao = database.trackDao()
    private val folderDao = database.linkedFolderDao()
    private val playlistDao = database.playlistDao()
    private val eqProfileDao = database.eqProfileDao()

    val allTracks: Flow<List<TrackEntity>> = trackDao.observeAllTracks()
    val linkedFolders: Flow<List<LinkedFolderEntity>> = folderDao.observeAllFolders()
    val playlistsWithTracks: Flow<List<PlaylistWithTracks>> = playlistDao.observePlaylistsWithTracks()
    val eqProfiles: Flow<List<EqProfileEntity>> = eqProfileDao.observeProfiles()

    suspend fun ensureBuiltInEqProfiles() = withContext(Dispatchers.IO) {
        if (eqProfileDao.countProfiles() == 0) {
            eqProfileDao.insertAll(AmpWaveDatabase.BUILT_IN_EQ_PROFILES)
        }
    }

    suspend fun importAudioUris(uris: List<Uri>, folderUri: String? = null): Int =
        withContext(Dispatchers.IO) {
            var imported = 0
            for (uri in uris) {
                takeReadPermission(uri)
                val existing = trackDao.getByUri(uri.toString())
                if (existing != null) continue
                val entity = extractTrackMetadata(uri, folderUri)
                if (entity != null) {
                    trackDao.insertTrackIgnore(entity)
                    imported++
                }
            }
            imported
        }

    suspend fun linkAndScanFolder(treeUri: Uri): Int = withContext(Dispatchers.IO) {
        takeReadPermission(treeUri)
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val displayName = docId.substringAfterLast(':', docId).substringAfterLast('/')
            .ifBlank { "Music Folder" }

        val audioUris = mutableListOf<Uri>()
        collectAudioUrisFromTree(treeUri, docId, audioUris)

        val importedCount = importAudioUris(audioUris, folderUri = treeUri.toString())
        folderDao.upsertFolder(
            LinkedFolderEntity(
                uriString = treeUri.toString(),
                displayName = displayName,
                lastScannedAt = System.currentTimeMillis(),
                trackCount = audioUris.size
            )
        )
        importedCount
    }

    suspend fun rescanAllLinkedFolders(): Int = withContext(Dispatchers.IO) {
        var totalImported = 0
        val folders = folderDao.getAllFoldersOnce()
        for (folder in folders) {
            val treeUri = Uri.parse(folder.uriString)
            runCatching {
                totalImported += linkAndScanFolder(treeUri)
            }
        }
        totalImported
    }

    /**
     * Automatically scans ALL accessible audio files anywhere on the device (Internal Storage,
     * Downloads, Music, Documents, Messaging/App folders, and mounted SD Cards) using:
     * 1. MediaStore.Audio.Media (without strict duration filter so fresh downloads aren't skipped)
     * 2. MediaStore.Files (catches MP3/FLAC/WAV even when MIME_TYPE is missing or generic)
     * 3. Direct storage volume directory traversal (catches unindexed audio files anywhere)
     *
     * Inserts tracks into Room immediately as they are found so the UI populates right away,
     * then enriches Hi-Res sample rate / artwork in the same background pass.
     */
    suspend fun scanDeviceMediaStore(): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val existingTracks = trackDao.getAllTracksOnce()
        val seenUris = existingTracks.map { it.uriString }.toHashSet()
        val seenSignatures = existingTracks
            .filter { it.fileSizeBytes > 0L }
            .map { "${it.fileSizeBytes}_${it.durationMs / 1000L}" }
            .toHashSet()

        val newlyInserted = mutableListOf<Pair<TrackEntity, Long>>() // (entity, albumId)

        // 1. Scan MediaStore.Audio.Media across all external volumes
        val audioCollection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val audioProjection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_NOTIFICATION
        )

        runCatching {
            resolver.query(
                audioCollection,
                audioProjection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val isMusicCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                val isRingtoneCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
                val isAlarmCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
                val isNotifCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)

                while (cursor.moveToNext()) {
                    val isMusic = if (isMusicCol >= 0) cursor.getInt(isMusicCol) != 0 else true
                    val isSystemTone =
                        (isRingtoneCol >= 0 && cursor.getInt(isRingtoneCol) != 0) ||
                            (isAlarmCol >= 0 && cursor.getInt(isAlarmCol) != 0) ||
                            (isNotifCol >= 0 && cursor.getInt(isNotifCol) != 0)
                    if (!isMusic && isSystemTone) continue

                    val mediaId = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        mediaId
                    )
                    if (contentUri.toString() in seenUris) continue

                    val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                    val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                    if (!isSupportedAudioFile(mimeType, displayName)) continue

                    val durationMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    if (durationMs in 1L..999L) continue

                    val rawTitle = if (titleCol >= 0) cursor.getString(titleCol) else null
                    val title = rawTitle?.takeIf { it.isNotBlank() }
                        ?: displayName.substringBeforeLast('.').replace('_', ' ').ifBlank { "Offline Track" }
                    val artist = (if (artistCol >= 0) cursor.getString(artistCol) else null)
                        ?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Local Library"
                    val album = (if (albumCol >= 0) cursor.getString(albumCol) else null)
                        ?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Downloaded Music"
                    val fileSize = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                    val albumId = if (albumIdCol >= 0) cursor.getLong(albumIdCol) else -1L

                    val sig = "${fileSize}_${durationMs / 1000L}"
                    if (fileSize > 0L && durationMs > 0L && sig in seenSignatures) continue

                    val formatLabel = detectFormatLabel(displayName, mimeType)
                    val fastEntity = TrackEntity(
                        uriString = contentUri.toString(),
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        sampleRateHz = 44100,
                        bitDepth = 16,
                        channelCount = 2,
                        mimeType = mimeType.ifBlank { "audio/*" },
                        formatLabel = formatLabel,
                        isHiRes = false,
                        fileSizeBytes = fileSize,
                        artworkPath = null,
                        folderUri = null
                    )

                    val insertedId = trackDao.insertTrackIgnore(fastEntity)
                    if (insertedId > 0L) {
                        val saved = fastEntity.copy(id = insertedId)
                        newlyInserted.add(saved to albumId)
                        seenUris.add(saved.uriString)
                        if (fileSize > 0L && durationMs > 0L) seenSignatures.add(sig)
                    }
                }
            }
        }

        // 2. Scan MediaStore.Files for audio files anywhere (even if MIME_TYPE is generic/missing)
        val filesCollection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val filesProjection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE
        )
        val extSelection = AUDIO_EXTENSIONS.joinToString(" OR ") {
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.$it'"
        }
        val filesSelection = "(${MediaStore.Files.FileColumns.MIME_TYPE} LIKE 'audio/%') OR ($extSelection)"

        runCatching {
            resolver.query(
                filesCollection,
                filesProjection,
                filesSelection,
                null,
                "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val fileId = cursor.getLong(idCol)
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                    val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                    if (!isSupportedAudioFile(mimeType, displayName)) continue

                    val fileUri = ContentUris.withAppendedId(filesCollection, fileId)
                    if (fileUri.toString() in seenUris) continue

                    val entity = extractTrackMetadata(fileUri, folderUri = null) ?: continue
                    if (entity.durationMs in 1L..999L) continue
                    val sig = "${entity.fileSizeBytes}_${entity.durationMs / 1000L}"
                    if (entity.fileSizeBytes > 0L && sig in seenSignatures) continue

                    val insertedId = trackDao.insertTrackIgnore(entity)
                    if (insertedId > 0L) {
                        newlyInserted.add(entity.copy(id = insertedId) to -1L)
                        seenUris.add(entity.uriString)
                        if (entity.fileSizeBytes > 0L) seenSignatures.add(sig)
                    }
                }
            }
        }

        // 3. Direct storage root walk across internal & SD card volumes for unindexed MP3/audio files
        for (root in getAccessibleStorageRoots()) {
            val dirCount = scanDirectoryTree(root, seenUris, seenSignatures, depth = 0)
            if (dirCount > 0) {
                // Already inserted inside scanDirectoryTree
            }
        }

        // 4. Enrich fast-inserted MediaStore tracks with Hi-Res specs & cached album artwork
        for ((track, albumId) in newlyInserted) {
            if (albumId >= 0L || track.formatLabel in setOf("FLAC", "WAV", "ALAC", "AIFF", "MP3", "M4A", "OPUS")) {
                val enriched = enrichMediaStoreTrackEntity(track, albumId)
                if (enriched != track) {
                    trackDao.updateTrack(enriched)
                }
            }
        }

        newlyInserted.size
    }

    private fun getAccessibleStorageRoots(): List<File> {
        val roots = linkedSetOf<File>()
        runCatching {
            @Suppress("DEPRECATION")
            val primary = Environment.getExternalStorageDirectory()
            if (primary != null && primary.exists() && primary.canRead()) {
                roots.add(primary)
            }
        }
        runCatching {
            context.getExternalFilesDirs(null).forEach { appDir ->
                val path = appDir?.absolutePath ?: return@forEach
                val idx = path.indexOf("/Android/data")
                if (idx > 0) {
                    val volumeRoot = File(path.substring(0, idx))
                    if (volumeRoot.exists() && volumeRoot.canRead()) {
                        roots.add(volumeRoot)
                    }
                }
            }
        }
        return roots.toList()
    }

    private suspend fun scanDirectoryTree(
        dir: File,
        seenUris: MutableSet<String>,
        seenSignatures: MutableSet<String>,
        depth: Int
    ): Int {
        if (depth > 8 || !dir.exists() || !dir.isDirectory || !dir.canRead()) return 0
        val dirName = dir.name
        if (dirName.startsWith(".") ||
            dirName.equals("Android", ignoreCase = true) ||
            dirName.equals("Ringtones", ignoreCase = true) ||
            dirName.equals("Notifications", ignoreCase = true) ||
            dirName.equals("Alarms", ignoreCase = true)
        ) {
            return 0
        }

        val children = dir.listFiles() ?: return 0
        var imported = 0
        for (child in children) {
            if (child.isDirectory) {
                imported += scanDirectoryTree(child, seenUris, seenSignatures, depth + 1)
            } else if (child.isFile && child.canRead() && isSupportedAudioFile("", child.name)) {
                val fileUri = Uri.fromFile(child)
                if (fileUri.toString() in seenUris) continue
                val entity = extractTrackMetadata(fileUri, folderUri = null) ?: continue
                if (entity.durationMs in 1L..999L) continue
                val sig = "${entity.fileSizeBytes}_${entity.durationMs / 1000L}"
                if (entity.fileSizeBytes > 0L && sig in seenSignatures) continue

                trackDao.insertTrackIgnore(entity)
                seenUris.add(entity.uriString)
                if (entity.fileSizeBytes > 0L) seenSignatures.add(sig)
                imported++
            }
        }
        return imported
    }

    private fun enrichMediaStoreTrackEntity(
        base: TrackEntity,
        albumId: Long
    ): TrackEntity {
        val uri = Uri.parse(base.uriString)
        var sampleRate = base.sampleRateHz
        var channels = base.channelCount
        var bitDepth = base.bitDepth
        var streamMime = base.mimeType
        var resolvedDuration = base.durationMs

        val extractor = MediaExtractor()
        runCatching {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    streamMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (resolvedDuration <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        resolvedDuration = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ) {
                        bitDepth = when (fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                            AudioFormat.ENCODING_PCM_FLOAT, 22 -> 32
                            21 -> 24
                            else -> 16
                        }
                    }
                    break
                }
            }
        }
        runCatching { extractor.release() }

        if (base.formatLabel in listOf("FLAC", "ALAC", "WAV", "AIFF", "DSD") && sampleRate > 48000 && bitDepth < 24) {
            bitDepth = 24
        }
        val isHiRes = sampleRate > 48000 || bitDepth >= 24

        var artworkPath: String? = base.artworkPath
        if (artworkPath == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && albumId > 0L) {
            val albumArtUri = ContentUris.withAppendedId(
                Uri.parse("content://media/external/audio/albumart"),
                albumId
            )
            runCatching {
                val bmp = context.contentResolver.loadThumbnail(albumArtUri, Size(384, 384), null)
                artworkPath = cacheBitmap(base.uriString, bmp)
                bmp.recycle()
            }
        }
        if (artworkPath == null) {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(context, uri)
                val artBytes = retriever.embeddedPicture
                if (artBytes != null && artBytes.isNotEmpty()) {
                    artworkPath = cacheArtworkThumbnail(base.uriString, artBytes)
                }
            }
            runCatching { retriever.release() }
        }

        return base.copy(
            durationMs = resolvedDuration,
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channelCount = channels,
            mimeType = streamMime.ifBlank { base.mimeType },
            isHiRes = isHiRes,
            artworkPath = artworkPath
        )
    }

    private fun cacheBitmap(uriKey: String, bmp: Bitmap): String? {
        return runCatching {
            val dir = File(context.filesDir, "artwork").apply { mkdirs() }
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(uriKey.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(24)
            val outFile = File(dir, "$hash.jpg")
            if (outFile.exists()) return outFile.absolutePath
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
            outFile.absolutePath
        }.getOrNull()
    }

    suspend fun toggleFavorite(track: TrackEntity) {
        trackDao.setFavorite(track.id, !track.isFavorite)
    }

    suspend fun incrementPlayCount(trackId: Long) {
        trackDao.incrementPlayCount(trackId)
    }

    suspend fun removeTrack(trackId: Long) {
        trackDao.deleteById(trackId)
    }

    suspend fun createPlaylist(name: String): Long {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return -1L
        return playlistDao.insertPlaylist(PlaylistEntity(name = trimmed))
    }

    suspend fun deletePlaylist(playlistId: Long) {
        playlistDao.clearPlaylistTracks(playlistId)
        playlistDao.deletePlaylist(playlistId)
    }

    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long) {
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId))
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
    }

    suspend fun saveCustomEqProfile(name: String, bands: List<Float>, preampBoostDb: Float): Long {
        val cleanName = name.trim().ifBlank { "Custom Profile" }
        return eqProfileDao.insertProfile(
            EqProfileEntity.fromBands(
                name = cleanName,
                bands = bands,
                preampBoostDb = preampBoostDb,
                isBuiltIn = false
            )
        )
    }

    suspend fun deleteCustomEqProfile(profileId: Long) {
        eqProfileDao.deleteCustomProfile(profileId)
    }

    private fun takeReadPermission(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun collectAudioUrisFromTree(
        treeUri: Uri,
        parentDocId: String,
        outUris: MutableList<Uri>
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )

        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idCol)
                    val mime = cursor.getString(mimeCol) ?: ""
                    val name = cursor.getString(nameCol) ?: ""

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        collectAudioUrisFromTree(treeUri, docId, outUris)
                    } else if (isSupportedAudioFile(mime, name)) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        outUris.add(fileUri)
                    }
                }
            }
        }
    }

    private fun extractTrackMetadata(uri: Uri, folderUri: String?): TrackEntity? {
        val resolver = context.contentResolver
        var fileName = "Unknown Track"
        var fileSize = 0L
        var docMime = resolver.getType(uri) ?: ""

        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                    if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
                }
            }
        }

        val fallbackTitle = fileName.substringBeforeLast('.')
            .replace('_', ' ')
            .trim()
            .ifBlank { "Offline Track" }

        var title = fallbackTitle
        var artist = "Local Library"
        var album = "Downloaded Music"
        var durationMs = 0L
        var artworkPath: String? = null

        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it.trim() }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it.trim() }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }?.let { album = it.trim() }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (docMime.isBlank()) {
                docMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: ""
            }
            val embeddedArt = retriever.embeddedPicture
            if (embeddedArt != null && embeddedArt.isNotEmpty()) {
                artworkPath = cacheArtworkThumbnail(uri.toString(), embeddedArt)
            }
        }
        runCatching { retriever.release() }

        // Probe exact sample rate, bit depth, channels & duration via MediaExtractor
        var sampleRate = 44100
        var channels = 2
        var bitDepth = 16
        var streamMime = docMime
        var hasAudioStream = false

        val extractor = MediaExtractor()
        runCatching {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    hasAudioStream = true
                    streamMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (durationMs <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ) {
                        bitDepth = when (fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                            AudioFormat.ENCODING_PCM_FLOAT, 22 -> 32
                            21 -> 24
                            else -> 16
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        fmt.containsKey("bits-per-sample")
                    ) {
                        bitDepth = fmt.getInteger("bits-per-sample").coerceIn(16, 32)
                    }
                    break
                }
            }
        }
        runCatching { extractor.release() }

        if (!hasAudioStream && !isSupportedAudioFile(streamMime, fileName)) {
            return null
        }

        val formatLabel = detectFormatLabel(fileName, streamMime)
        // Lossless FLAC/ALAC/WAV often report 24-bit in header or high sample rates
        if (formatLabel in listOf("FLAC", "ALAC", "WAV", "AIFF", "DSD") && sampleRate > 48000 && bitDepth < 24) {
            bitDepth = 24
        }
        val isHiRes = sampleRate > 48000 || bitDepth >= 24

        return TrackEntity(
            uriString = uri.toString(),
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs.coerceAtLeast(0L),
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channelCount = channels,
            mimeType = streamMime.ifBlank { "audio/*" },
            formatLabel = formatLabel,
            isHiRes = isHiRes,
            fileSizeBytes = fileSize,
            artworkPath = artworkPath,
            folderUri = folderUri
        )
    }

    private fun cacheArtworkThumbnail(uriKey: String, bytes: ByteArray): String? {
        return runCatching {
            val dir = File(context.filesDir, "artwork").apply { mkdirs() }
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(uriKey.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(24)
            val outFile = File(dir, "$hash.jpg")
            if (outFile.exists()) return outFile.absolutePath

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            val sampleSize = if (maxDim > 512) (maxDim / 512).coerceAtLeast(1) else 1

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
            bmp.recycle()
            outFile.absolutePath
        }.getOrNull()
    }

    companion object {
        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "alac", "aiff", "aif", "wma", "wv"
        )

        fun isSupportedAudioFile(mimeType: String, displayName: String): Boolean {
            if (mimeType.startsWith("audio/")) return true
            val ext = displayName.substringAfterLast('.', "").lowercase()
            return ext in AUDIO_EXTENSIONS
        }

        fun detectFormatLabel(fileName: String, mimeType: String): String {
            val ext = fileName.substringAfterLast('.', "").uppercase()
            return when {
                ext in setOf("FLAC", "WAV", "MP3", "M4A", "AAC", "OGG", "OPUS", "ALAC", "AIFF") -> ext
                mimeType.contains("flac", ignoreCase = true) -> "FLAC"
                mimeType.contains("wav", ignoreCase = true) || mimeType.contains("x-wav", ignoreCase = true) -> "WAV"
                mimeType.contains("mpeg", ignoreCase = true) -> "MP3"
                mimeType.contains("mp4a", ignoreCase = true) || mimeType.contains("aac", ignoreCase = true) -> "AAC"
                mimeType.contains("opus", ignoreCase = true) -> "OPUS"
                mimeType.contains("vorbis", ignoreCase = true) || mimeType.contains("ogg", ignoreCase = true) -> "OGG"
                mimeType.contains("alac", ignoreCase = true) -> "ALAC"
                else -> "PCM"
            }
        }
    }
}
