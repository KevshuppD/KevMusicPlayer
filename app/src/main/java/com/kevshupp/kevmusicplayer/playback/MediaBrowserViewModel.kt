package com.kevshupp.kevmusicplayer.playback

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import android.app.Application
import android.content.ComponentName
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.room.withTransaction
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.AudioScanner
import com.kevshupp.kevmusicplayer.data.AppDatabase
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.kevshupp.kevmusicplayer.data.LyricsRepository
import com.kevshupp.kevmusicplayer.data.OrphanedSong
import com.kevshupp.kevmusicplayer.data.SongIdentity
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import org.json.JSONObject
import org.json.JSONArray
import java.io.InputStream
import java.io.OutputStream
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.kevshupp.kevmusicplayer.ui.screens.stripAccents

private class ScanOutcome(
    val files: List<AudioFile>,
    val dbChanged: Boolean,
    // Old MediaStore id -> new id of the songs that were re-indexed by the system
    val idRemap: Map<Long, Long> = emptyMap()
)

/** Live listening stats of a song, kept outside the song list so a play doesn't invalidate the whole library. */
data class PlayStats(val playCount: Int, val lastPlayed: Long)

/** Lyrics of a song loaded on demand from the database; the song list itself never carries them. */
private const val MAX_LOADED_LYRICS = 50

data class SongLyrics(val lyrics: String?, val translatedLyrics: String?)

/** Nombre de las listas de fusión: "Fusión con <amigo>". */
const val BLEND_PREFIX = "Fusión con "

class MediaBrowserViewModel(application: Application) : AndroidViewModel(application) {
    private var initialDbLoadJob: kotlinx.coroutines.Job? = null
    private var browserFuture: ListenableFuture<MediaBrowser>? = null
    val browser = mutableStateOf<MediaBrowser?>(null)
    val localAudioFiles = mutableStateListOf<AudioFile>()
    val audioFileMap: Map<String, AudioFile> by androidx.compose.runtime.derivedStateOf {
        localAudioFiles.associateBy { it.id.toString() }
    }
    val searchIndex: Map<Long, String> by androidx.compose.runtime.derivedStateOf {
        localAudioFiles.associate { song ->
            song.id to "${song.title.stripAccents()} ${song.artist.stripAccents()} ${song.album.stripAccents()} ${song.genre.stripAccents()}"
        }
    }

    // Play counts that changed since the list was loaded. Screens that rank by listening stats read
    // audioFilesWithStats; everything else keeps reading localAudioFiles, which stays stable while playing.
    val playStatsOverrides = androidx.compose.runtime.mutableStateMapOf<Long, PlayStats>()
    val statsVersion = androidx.compose.runtime.mutableIntStateOf(0)

    fun withStats(song: AudioFile): AudioFile {
        val stats = playStatsOverrides[song.id] ?: return song
        return if (stats.playCount == song.playCount && stats.lastPlayed == song.lastPlayed) song
        else song.copy(playCount = stats.playCount, lastPlayed = stats.lastPlayed)
    }

    val audioFilesWithStats: List<AudioFile> by androidx.compose.runtime.derivedStateOf {
        if (playStatsOverrides.isEmpty()) localAudioFiles.toList() else localAudioFiles.map { withStats(it) }
    }

    /**
     * Para Inicio y Estadísticas: la biblioteca más las canciones temporales que se han escuchado. No usar
     * donde "estar en la lista" signifique tener el archivo.
     */
    val listenedSongs: List<AudioFile> by androidx.compose.runtime.derivedStateOf {
        statsVersion.intValue // las temporales viven en SharedPreferences: esto avisa de que cambiaron
        audioFilesWithStats + com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
            .temporarySongs(getApplication()).filter { it.playCount > 0 }
    }

    // Mezclas de "Hecho para ti": se conservan al navegar y se renuevan una vez al día
    val homeMixes = androidx.compose.runtime.mutableStateOf<List<com.kevshupp.kevmusicplayer.data.HomeMix>>(emptyList())

    fun refreshHomeMixes() {
        blendRefresh.value = System.currentTimeMillis()
        val songs = audioFilesWithStats.toList()
        if (songs.isEmpty()) return
        viewModelScope.launch {
            homeMixes.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                com.kevshupp.kevmusicplayer.data.HomeMixes.forToday(getApplication(), songs)
            }
        }
    }

    // Lyrics of the songs played this session, loaded on demand from SQLite
    val loadedLyrics = androidx.compose.runtime.mutableStateMapOf<Long, SongLyrics>()

    /** Ids de [loadedLyrics] en orden de carga, para no acumular en RAM la letra de cada canción reproducida. */
    private val lyricsLoadOrder = LinkedHashSet<Long>()

    private fun putLoadedLyrics(id: Long, lyrics: SongLyrics) {
        val changed = loadedLyrics[id] != lyrics
        loadedLyrics[id] = lyrics
        // KevMusic Desktop recibió la letra al empezar la canción; si llega después, se la reenvía
        if (changed) com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.lyricsChanged
            .tryEmit(Triple(id, lyrics.lyrics, lyrics.translatedLyrics))
        lyricsLoadOrder.remove(id)
        lyricsLoadOrder.add(id)
        val playingId = browser.value?.currentMediaItem?.mediaId?.toLongOrNull()
        val iterator = lyricsLoadOrder.iterator()
        while (lyricsLoadOrder.size > MAX_LOADED_LYRICS && iterator.hasNext()) {
            val oldest = iterator.next()
            if (oldest == playingId || oldest == id) continue
            iterator.remove()
            loadedLyrics.remove(oldest)
        }
    }

    /** Returns the stored lyrics of a song, reading them from SQLite the first time they are needed. */
    suspend fun ensureLyricsLoaded(id: Long): SongLyrics {
        loadedLyrics[id]?.let { return it }
        val fromDb = withContext(Dispatchers.IO) {
            SongLyrics(audioDao.getLyricsById(id), audioDao.getTranslatedLyricsById(id))
        }
        // Keep anything saved while the query was running
        return loadedLyrics[id] ?: fromDb.also { putLoadedLyrics(id, it) }
    }

    fun songWithLyrics(mediaId: String?): AudioFile? {
        val song = audioFileMap[mediaId ?: return null] ?: return null
        val lyrics = loadedLyrics[song.id] ?: return song
        return song.copy(lyrics = lyrics.lyrics, translatedLyrics = lyrics.translatedLyrics)
    }

    // Songs whose sidecar/embedded lyrics were already checked, or that LrcLib already answered for, this session
    private val localLyricsCheckedIds = HashSet<Long>()
    private val onlineLyricsFoundIds = HashSet<Long>()

    private fun clearPerSongOverlays() {
        playStatsOverrides.clear()
        statsVersion.intValue++
        loadedLyrics.clear()
        lyricsLoadOrder.clear()
        localLyricsCheckedIds.clear()
        onlineLyricsFoundIds.clear()
    }

    val enabledTabs = mutableStateOf(run {
        val prefs = application.getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE)
        val saved = prefs.getString("enabled_tabs", null)
        if (!saved.isNullOrBlank()) {
            saved.split(",")
        } else {
            listOf("Songs", "Albums", "Artists", "Genres", "Folders", "Playlists")
        }
    })
    val sortBy = mutableStateOf("Alphabetical")
    
    // Requested global navigation target triggers
    val requestedTab = mutableStateOf<String?>(null)
    val requestedSubViewType = mutableStateOf<String?>(null)
    /** Lista abierta en su panel sobre Inicio. */
    val homePlaylist = mutableStateOf<String?>(null)
    val requestedSubViewName = mutableStateOf<String?>(null)
    val returnToHomeScreenOnDetailBack = mutableStateOf(false)
    /** Artista, álbum o lista abiertos desde el buscador: atrás vuelve a él, con el mismo texto. */
    val returnToSearchOnDetailBack = mutableStateOf(false)
    val searchScreenQuery = mutableStateOf("")
    /** Artista o álbum abierto desde el reproductor: atrás vuelve al reproductor (LibraryScreen.navigateBack). */
    val returnToPlayerOnDetailBack = mutableStateOf(false)

    val isScanning = mutableStateOf(false)
    val isShuffleActive = mutableStateOf(false)
    var ignoreSavePlaybackState = false

    private val audioScanner = AudioScanner(application)
    val database = AppDatabase.getDatabase(application)
    val audioDao = database.audioDao()
    private val backupManager = com.kevshupp.kevmusicplayer.playback.managers.BackupManager(audioDao)

    val batchLyricsManager = com.kevshupp.kevmusicplayer.playback.managers.BatchLyricsManager(
        audioDao = audioDao,
        localAudioFiles = localAudioFiles,
        coroutineScope = viewModelScope,
        onLyricsSaved = { songId, lyrics ->
            // Only songs already loaded this session are kept in memory; the rest are read from SQLite when played
            loadedLyrics[songId]?.let { putLoadedLyrics(songId, it.copy(lyrics = lyrics)) }
            syncLyricsToCloud(songId)
        },
        onAllLyricsDeleted = {
            loadedLyrics.clear()
            lyricsLoadOrder.clear()
        lyricsLoadOrder.clear()
            localLyricsCheckedIds.clear()
            onlineLyricsFoundIds.clear()
        }
    )
    val isDownloadingAllLyrics get() = batchLyricsManager.isDownloadingAllLyrics
    val isDeletingAllLyrics get() = batchLyricsManager.isDeletingAllLyrics
    val downloadAllLyricsCurrent get() = batchLyricsManager.downloadAllLyricsCurrent
    val downloadAllLyricsTotal get() = batchLyricsManager.downloadAllLyricsTotal
    val downloadAllLyricsSuccessCount get() = batchLyricsManager.downloadAllLyricsSuccessCount
    val downloadAllLyricsCurrentName get() = batchLyricsManager.downloadAllLyricsCurrentName

    val storageToolsManager = com.kevshupp.kevmusicplayer.playback.managers.StorageToolsManager(
        application = application,
        localAudioFiles = localAudioFiles,
        coroutineScope = com.kevshupp.kevmusicplayer.data.BackgroundTasks.scope,
        onTriggerScan = { isManual -> scanFiles(isManual = isManual) }
    )

    val audioFilesPagingFlow = Pager(
        config = PagingConfig(
            pageSize = 40,
            prefetchDistance = 20,
            enablePlaceholders = false,
            initialLoadSize = 60
        )
    ) {
        audioDao.getAudioFilesPagingSource()
    }.flow.cachedIn(viewModelScope)

    init {
        bridgeShuffleToRemote()
        // Lets the player UI show a song's length before ExoPlayer has prepared it
        com.kevshupp.kevmusicplayer.ui.screens.KnownSongDurations.lookup = { mediaId ->
            audioFileMap[mediaId]?.duration ?: 0L
        }
        // Canciones descargadas o reparadas con el bot de Telegram: escanear para añadirlas
        com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue.onSongSaved = { scanFiles() }
        // Song titles of an artist, so the artist photo search can tell apart artists with the same name
        com.kevshupp.kevmusicplayer.data.ArtistImageHelper.songTitlesProvider = { artist ->
            try {
                localAudioFiles.toList().asSequence()
                    .filter { it.artist.equals(artist, ignoreCase = true) }
                    .map { it.title }
                    .distinct()
                    .take(3)
                    .toList()
            } catch (e: Exception) {
                emptyList()
            }
        }
        // Force jaudiotagger to run in Android mode (bypasses java.awt classes)
        try {
            org.jaudiotagger.tag.TagOptionSingleton.getInstance().setAndroid(true)
        } catch (t: Throwable) {
            t.printStackTrace()
        }

        viewModelScope.launch(Dispatchers.IO) {
            checkAutoBackup(application)
        }

        // Instantly load cached songs with lightweight metadata from SQLite database (lyrics loaded on demand to minimize startup RAM)
        initialDbLoadJob = viewModelScope.launch {
            try {
                val allFiles = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    audioDao.getAllAudioFilesLightweight()
                }
                if (allFiles.isNotEmpty()) {
                    localAudioFiles.clear()
                    localAudioFiles.addAll(allFiles)
                    loadPlaylists() // also refreshes the smart playlists
                }

                // Pre-warm the list thumbnail cache in background for initial batch of songs
                val appCtx = getApplication<android.app.Application>()
                val itemsToPrewarm = localAudioFiles.take(150).map { it.uriString }
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    for (uriStr in itemsToPrewarm) {
                        try {
                            com.kevshupp.kevmusicplayer.ui.screens.preloadAlbumArtThumbnail(appCtx, uriStr)
                        } catch (e: Exception) {}
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    "Init_Database_Load",
                    "Failed to load cached audio files from Room DB on startup",
                    e
                )
            }
        }
    }

    fun connect() {
        ignoreSavePlaybackState = false
        if (browser.value != null && browser.value?.isConnected == true) {
            if (localAudioFiles.isEmpty()) {
                scanFiles()
            }
            return
        }

        browser.value?.release()
        browserFuture?.let {
            try {
                MediaBrowser.releaseFuture(it)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        browser.value = null

        val sessionToken = SessionToken(
            getApplication(),
            ComponentName(getApplication(), PlaybackService::class.java)
        )
        
        // Explicitly start the service to ensure it transitions to the started state and doesn't get destroyed on client unbind
        try {
            val startIntent = android.content.Intent(getApplication(), PlaybackService::class.java)
            getApplication<android.app.Application>().startService(startIntent)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val future = MediaBrowser.Builder(getApplication(), sessionToken).buildAsync()
        browserFuture = future
        
        future.addListener({
            try {
                if (future.isCancelled) return@addListener
                val connectedBrowser = future.get()
                
                if (browserFuture != future) {
                    connectedBrowser.release()
                    return@addListener
                }
                
                browser.value = connectedBrowser
                com.kevshupp.kevmusicplayer.data.together.TogetherController.attach(getApplication(), connectedBrowser, togetherLibrary)
                if (playCountJob == null) {
                    // El servicio decide qué cuenta como reproducción; aquí solo se refleja
                    playCountJob = viewModelScope.launch {
                        PlaybackService.playCounted.collect { (id, at) -> incrementSongPlayCount(id, at) }
                    }
                }

                connectedBrowser.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        savePlaybackState()
                        fetchLyricsForCurrentSong()
                        preloadUpcomingArtwork()
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        savePlaybackState()
                    }
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        savePlaybackState()
                        preloadUpcomingArtwork()
                    }
                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                        isShuffleActive.value = shuffleModeEnabled
                        savePlaybackState()
                        preloadUpcomingArtwork()
                    }
                })

                restorePlaybackState()
                refreshStatsFromDb()
                scanFiles()
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    "MediaBrowser_Connect",
                    "Failed to initialize MediaBrowser connection",
                    e
                )
            }
        }, ContextCompat.getMainExecutor(getApplication()))
    }

    fun disconnect() {
        browser.value?.release()
        browserFuture?.let {
            try {
                MediaBrowser.releaseFuture(it)
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    "MediaBrowser_Disconnect",
                    "Failed to release MediaBrowser future",
                    e
                )
            }
        }
        browser.value = null
        browserFuture = null
    }

    // PlaybackService persists the queue, the current song and the position (it also runs in the background).
    // The ViewModel only persists its own shuffle mode, so the two never write the same keys.
    fun savePlaybackState() {
        if (ignoreSavePlaybackState) return
        val b = browser.value ?: return
        val shuffleModeEnabled = isShuffleActive.value || b.shuffleModeEnabled
        val prefs = getApplication<Application>().getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("last_shuffle_enabled", false) != shuffleModeEnabled) {
            prefs.edit().putBoolean("last_shuffle_enabled", shuffleModeEnabled).apply()
        }
    }

    fun restorePlaybackState() {
        val b = browser.value ?: return
        val prefs = getApplication<Application>().getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE)
        // The shuffle mode is the app's own (the queue is reordered physically), so it is restored here
        // even when the service already rebuilt the queue
        val lastShuffleEnabled = prefs.getBoolean("last_shuffle_enabled", false)
        isShuffleActive.value = lastShuffleEnabled
        if (b.currentMediaItem != null || b.mediaItemCount > 0) return

        b.shuffleModeEnabled = false

        val lastSongId = prefs.getLong("last_song_id", -1L)
        val lastPosition = prefs.getLong("last_position", 0L)
        val lastActiveIndex = prefs.getInt("last_active_index", 0)
        val lastQueueIdsString = prefs.getString("last_queue_ids", null)

        if (lastSongId != -1L) {
            viewModelScope.launch {
                var attempts = 0
                while (localAudioFiles.isEmpty() && attempts < 15) {
                    kotlinx.coroutines.delay(100)
                    attempts++
                }

                if (localAudioFiles.isEmpty()) return@launch

                // Double check to ensure player hasn't synced/restored its queue during the delay
                if (b.currentMediaItem != null || b.mediaItemCount > 0) return@launch

                val (mediaItems, finalActiveIndex) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val songsMap = localAudioFiles.associateBy { it.id }
                    val items = mutableListOf<MediaItem>()
                    var adjustedActiveIndex = lastActiveIndex
                    
                    if (!lastQueueIdsString.isNullOrEmpty()) {
                        var idStrings = lastQueueIdsString.split(",")
                        if (idStrings.size > 1500) {
                            val start = (lastActiveIndex - 750).coerceAtLeast(0)
                            val end = (start + 1500).coerceAtMost(idStrings.size)
                            val adjustedStart = (end - 1500).coerceAtLeast(0)
                            idStrings = idStrings.subList(adjustedStart, end)
                            adjustedActiveIndex = lastActiveIndex - adjustedStart
                        }
                        idStrings.forEach { idStr ->
                            val idLong = idStr.toLongOrNull()
                            if (idLong != null) {
                                val song = songsMap[idLong] ?: com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.audioFileFor(getApplication(), idLong)
                                if (song != null) {
                                    val trackUri = Uri.parse(song.uriString)
                                    val mediaItem = MediaItem.Builder()
                                        .setMediaId(song.id.toString())
                                        .setUri(trackUri)
                                        .setRequestMetadata(
                                            MediaItem.RequestMetadata.Builder()
                                                .setMediaUri(trackUri)
                                                .build()
                                        )
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle(song.title)
                                                .setArtist(song.artist)
                                                .setAlbumTitle(song.album)
                                                .setIsPlayable(true)
                                                .setIsBrowsable(false)
                                                .build()
                                        )
                                        .build()
                                    items.add(mediaItem)
                                }
                            }
                        }
                    }

                    if (items.isEmpty()) {
                        val song = songsMap[lastSongId]
                        if (song != null) {
                            val trackUri = Uri.parse(song.uriString)
                            val mediaItem = MediaItem.Builder()
                                .setMediaId(song.id.toString())
                                .setUri(trackUri)
                                .setRequestMetadata(
                                    MediaItem.RequestMetadata.Builder()
                                        .setMediaUri(trackUri)
                                        .build()
                                )
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(song.title)
                                        .setArtist(song.artist)
                                        .setAlbumTitle(song.album)
                                        .setIsPlayable(true)
                                        .setIsBrowsable(false)
                                        .build()
                                )
                                .build()
                            items.add(mediaItem)
                            adjustedActiveIndex = 0
                        }
                    }
                    items to adjustedActiveIndex
                }

                if (mediaItems.isNotEmpty()) {
                    b.setMediaItems(mediaItems)
                    val safeIndex = finalActiveIndex.coerceIn(0, mediaItems.size - 1)
                    b.seekTo(safeIndex, lastPosition)
                    b.prepare()
                }
            }
        }
    }

    fun preloadUpcomingArtwork() {
        val b = browser.value ?: return
        val context = getApplication<Application>()
        val prefs = context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
        val preloadCount = prefs.getInt("preload_art_count", 5)
        if (preloadCount <= 0) return

        val totalItems = b.mediaItemCount
        if (totalItems <= 0) return
        val currentIndex = b.currentMediaItemIndex

        val urisToPreload = mutableSetOf<String>()
        for (i in 0..preloadCount) {
            val nextIndex = (currentIndex + i) % totalItems
            val prevIndex = (currentIndex - i + totalItems) % totalItems

            for (targetIndex in listOf(nextIndex, prevIndex)) {
                if (targetIndex in 0 until totalItems) {
                    try {
                        val mediaItem = b.getMediaItemAt(targetIndex)
                        val mediaId = mediaItem.mediaId
                        if (mediaId.isNotBlank()) {
                            urisToPreload.add("content://media/external/audio/media/$mediaId")
                            val audioFile = audioFileMap[mediaId]
                            if (audioFile != null && audioFile.uriString.isNotBlank()) {
                                urisToPreload.add(audioFile.uriString)
                            }
                        }
                        val reqUri = mediaItem.requestMetadata.mediaUri?.toString()
                        if (!reqUri.isNullOrBlank()) {
                            urisToPreload.add(reqUri)
                        }
                        val localUri = mediaItem.localConfiguration?.uri?.toString()
                        if (!localUri.isNullOrBlank()) {
                            urisToPreload.add(localUri)
                        }
                    } catch (e: Exception) {
                        // Ignore
                    }
                }
            }
        }

        if (urisToPreload.isEmpty()) return

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            for (uriString in urisToPreload) {
                try {
                    com.kevshupp.kevmusicplayer.ui.screens.preloadAlbumArt(context, uriString)
                } catch (e: Exception) {
                    // Ignore errors during preload
                }
            }
        }
    }

    fun fetchLyricsForCurrentSong() {
        val b = browser.value ?: return
        val currentItem = b.currentMediaItem ?: return
        val id = currentItem.mediaId.toLongOrNull() ?: return
        val context = getApplication<android.app.Application>()

        viewModelScope.launch {
            try {
                var attempts = 0
                while (localAudioFiles.isEmpty() && attempts < 15) {
                    kotlinx.coroutines.delay(100)
                    attempts++
                }
                val song = audioFileMap[id.toString()] ?: return@launch

                // 0. Lyrics are kept out of the song list: load this song's from SQLite the first time it plays
                val loaded = ensureLyricsLoaded(id)
                val currentSongLyrics = loaded.lyrics
                var currentSongTranslation = loaded.translatedLyrics
                val dbIsSynced = LyricsRepository.isLrcSynced(currentSongLyrics)

                // 1. Check local/embedded sources (LRC file next to it or embedded tag) on Dispatchers.IO.
                // Skipped when there is nothing to gain: synced lyrics already stored, or already checked this session.
                val alreadyCheckedLocal = !localLyricsCheckedIds.add(id)
                val localLyrics = if (alreadyCheckedLocal || dbIsSynced) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    readLocalLrcOrEmbedded(context, song)
                }
                val localTranslation = if (alreadyCheckedLocal || !currentSongTranslation.isNullOrBlank()) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    readLocalTranslatedLrcOrEmbedded(context, song)
                }
                if (!localTranslation.isNullOrBlank() && currentSongTranslation != localTranslation) {
                    updateSongTranslatedLyrics(id, localTranslation)
                    currentSongTranslation = localTranslation
                }

                if (!localLyrics.isNullOrBlank()) {
                    val localIsSynced = LyricsRepository.isLrcSynced(localLyrics)

                    // If local is synced, or if DB is empty, use local lyrics!
                    if (localIsSynced || currentSongLyrics.isNullOrBlank()) {
                        if (currentSongLyrics != localLyrics) {
                            updateSongLyrics(id, localLyrics)
                        }
                        if (localIsSynced) {
                            return@launch // Synchronized lyrics successfully loaded, done!
                        }
                    }
                }

                // 2. If currently stored DB lyrics are already synchronized (or marked instrumental), do not fetch online
                if (dbIsSynced || currentSongLyrics == LyricsRepository.INSTRUMENTAL) {
                    return@launch
                }

                // 3. If currently stored/local lyrics are either blank or unsynced, fetch from LrcLib,
                // unless it already answered for this song in this session (not-found answers are remembered by the repository)
                if (id in onlineLyricsFoundIds) {
                    return@launch
                }
                val fetched = LyricsRepository.fetchLyricsFromLrcLib(song.artist, song.title)
                if (!fetched.isNullOrEmpty()) {
                    onlineLyricsFoundIds.add(id)
                    val fetchedIsSynced = LyricsRepository.isLrcSynced(fetched)
                    // If fetched lyrics are synced, or we currently have nothing, update! Re-read the stored
                    // lyrics: the player may have saved synced ones while the request was running.
                    val storedNow = loadedLyrics[id]?.lyrics
                    if (LyricsRepository.isLrcSynced(storedNow)) return@launch
                    if (fetchedIsSynced || storedNow.isNullOrBlank()) {
                        updateSongLyrics(id, fetched)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    getApplication<android.app.Application>(),
                    "BackgroundLyricsFetch",
                    "Failed to fetch lyrics in background for songId $id",
                    e
                )
            }
        }
    }

    // A scan requested while another runs (e.g. songs saved one after another by Telegram) runs right after it,
    // instead of being dropped and leaving the last songs out of the library until the next scan
    private var rescanRequested = false

    fun scanFiles(isManual: Boolean = false) {
        if (isScanning.value) {
            rescanRequested = true
            return
        }
        isScanning.value = true
        viewModelScope.launch {
            try {
                initialDbLoadJob?.join()
                val isLocalEmpty = localAudioFiles.isEmpty()
                val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val app = getApplication<android.app.Application>()
                    val prefs = app.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
                    val excludedJson = prefs.getString("excluded_folders", "[]") ?: "[]"
                    val musicFolders = com.kevshupp.kevmusicplayer.data.MusicFolders.all(prefs)

                    // Automatic scans are skipped entirely while MediaStore and the folder filters are unchanged
                    // since the last completed scan. Manual scans always run.
                    val scanPrefs = app.getSharedPreferences("scan_prefs", android.content.Context.MODE_PRIVATE)
                    val scanSignature = computeScanSignature(app, musicFolders.joinToString("|"), excludedJson)
                    if (!isManual && !isLocalEmpty && scanSignature != null &&
                        scanSignature == scanPrefs.getString("last_scan_signature", null)
                    ) {
                        return@withContext null
                    }

                    // 0. Fetch existing cached entities first to bypass slow disk I/O on unchanged files.
                    // Lyrics stay in SQLite: they are never rewritten by a scan, so there is no need to load them.
                    val existingEntities = audioDao.getAllAudioFilesLightweight().associateBy { it.id }

                    // 1. Perform background MediaStore scanning, passing the existing cache map
                    val scannedFiles = audioScanner.scanAudioFiles(existingEntities)
                    
                    if (scannedFiles == null) {
                        return@withContext null
                    }

                    // Exclude folders filtering
                    val excludedFolders = try {
                        val jsonArray = org.json.JSONArray(excludedJson)
                        (0 until jsonArray.length()).map { jsonArray.getString(it) }
                    } catch (e: Exception) {
                        com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                            "Excluded_Folders_Parse",
                            "Failed to parse excluded folders JSON",
                            e
                        )
                        emptyList<String>()
                    }

                    val filteredScanned = scannedFiles.filter { file ->
                        val isInsideSelected = com.kevshupp.kevmusicplayer.data.MusicFolders.isInside(file.folderPath, musicFolders)
                        isInsideSelected && excludedFolders.none { excluded ->
                            file.folderPath.equals(excluded, ignoreCase = true) || file.folderPath.startsWith(excluded + "/", ignoreCase = true)
                        }
                    }
                    
                    if (filteredScanned.isEmpty() && !isManual && !isLocalEmpty) {
                        // Automatic scan returned empty, but we already have songs cached in memory.
                        // Keep the cache intact and display the saved songs so the user is never met with an empty screen!
                        return@withContext null
                    }
                    
                    // 2. Map scanned files to database entities, preserving custom edited lyrics and metadata
                    // MediaStore gives a file a new id when it re-indexes a volume. A scanned file with an unknown
                    // id is matched to the old row of the same song (only rows whose own id is gone, each used
                    // once), or to a song archived by an earlier scan, and everything keyed by the old id follows.
                    val scannedIdSet = filteredScanned.mapTo(HashSet()) { it.id }
                    val existingByTitle by lazy(LazyThreadSafetyMode.NONE) {
                        existingEntities.values.filter { it.id !in scannedIdSet }.groupBy { it.title.trim().lowercase() }
                    }
                    val storedOrphans = SongIdentity.loadOrphans(app)
                    val orphansByTitle by lazy(LazyThreadSafetyMode.NONE) {
                        storedOrphans.groupBy { it.title.trim().lowercase() }
                    }
                    val replacements = SongIdentity.loadReplacements(app)
                    val claimedOldIds = HashSet<Long>()
                    val usedOrphanIds = HashSet<Long>()
                    val idRemap = HashMap<Long, Long>()
                    val entities = filteredScanned.map { file ->
                        val sameIdExisting = existingEntities[file.id]
                        val titleKey = file.title.trim().lowercase()
                        // Copia nueva de una canción reparada: hereda la fila antigua aunque cambien título o duración
                        val replaced = if (sameIdExisting == null) {
                            replacements[file.id]?.takeIf { it !in scannedIdSet && it !in claimedOldIds }?.let { existingEntities[it] }
                        } else null
                        val existing = sameIdExisting ?: replaced ?: existingByTitle[titleKey]?.filter {
                            it.id !in claimedOldIds &&
                                SongIdentity.sameSong(it.title, it.artist, it.duration, file.title, file.artist, file.duration)
                        }?.maxByOrNull { SongIdentity.matchScore(it.folderPath, it.album, file.folderPath, file.album) }
                        if (sameIdExisting == null && existing != null) {
                            claimedOldIds.add(existing.id)
                            idRemap[existing.id] = file.id
                        }
                        val orphan = if (existing != null) null else orphansByTitle[titleKey]?.filter {
                            it.oldId !in usedOrphanIds && it.oldId !in scannedIdSet &&
                                SongIdentity.sameSong(it.title, it.artist, it.duration, file.title, file.artist, file.duration)
                        }?.maxByOrNull { SongIdentity.matchScore(it.folderPath, it.album, file.folderPath, file.album) }
                        if (orphan != null) {
                            usedOrphanIds.add(orphan.oldId)
                            idRemap[orphan.oldId] = file.id
                        }
                        val merged = if (existing != null && existing.dateModified == file.dateModified) {
                            // File has not been modified on disk. Preserve user's database metadata edits!
                            file.copy(
                                title = com.kevshupp.kevmusicplayer.data.TagText.repair(existing.title),
                                artist = com.kevshupp.kevmusicplayer.data.TagText.repair(existing.artist),
                                album = com.kevshupp.kevmusicplayer.data.TagText.repair(existing.album),
                                genre = existing.genre,
                                year = existing.year,
                                lyrics = existing.lyrics,
                                translatedLyrics = existing.translatedLyrics,
                                playCount = existing.playCount,
                                lastPlayed = existing.lastPlayed,
                                replayGain = existing.replayGain,
                                track = existing.track
                            )
                        } else if (existing != null) {
                            // File HAS been modified on disk. Read physical tags directly!
                            var finalTitle = file.title
                            var finalArtist = file.artist
                            var finalAlbum = file.album
                            var finalGenre = file.genre
                            var finalYear = file.year
                            var finalTrack = file.track
                            try {
                                val path = getPhysicalPath(getApplication(), file.id, file.uriString)
                                if (!path.isNullOrBlank()) {
                                    val f = File(path)
                                    if (f.exists() && f.isFile) {
                                        val audioFile = safeReadAudioFile(f)
                                        val tag = audioFile.tag
                                        if (tag != null) {
                                            val t = tag.getFirst(org.jaudiotagger.tag.FieldKey.TITLE)
                                            if (!t.isNullOrBlank()) finalTitle = com.kevshupp.kevmusicplayer.data.TagText.repair(t)
                                            val a = tag.getFirst(org.jaudiotagger.tag.FieldKey.ARTIST)
                                            if (!a.isNullOrBlank()) finalArtist = com.kevshupp.kevmusicplayer.data.TagText.repair(a)
                                            val al = tag.getFirst(org.jaudiotagger.tag.FieldKey.ALBUM)
                                            if (!al.isNullOrBlank()) finalAlbum = com.kevshupp.kevmusicplayer.data.TagText.repair(al)
                                            val g = tag.getFirst(org.jaudiotagger.tag.FieldKey.GENRE)
                                            if (!g.isNullOrBlank()) finalGenre = g
                                            val y = tag.getFirst(org.jaudiotagger.tag.FieldKey.YEAR)
                                            if (!y.isNullOrBlank()) finalYear = y
                                            val tr = tag.getFirst(org.jaudiotagger.tag.FieldKey.TRACK)
                                            val parsedTrack = tr?.substringBefore('/')?.toIntOrNull() ?: 0
                                            if (parsedTrack > 0) finalTrack = parsedTrack
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                            file.copy(
                                title = finalTitle,
                                artist = finalArtist,
                                album = finalAlbum,
                                genre = finalGenre,
                                year = finalYear,
                                lyrics = existing.lyrics,
                                translatedLyrics = existing.translatedLyrics,
                                playCount = existing.playCount,
                                lastPlayed = existing.lastPlayed,
                                replayGain = existing.replayGain,
                                track = finalTrack
                            )
                        } else if (orphan != null) {
                            // The song was archived when its old id vanished: give it its data back
                            file.copy(
                                playCount = orphan.playCount,
                                lastPlayed = orphan.lastPlayed,
                                replayGain = orphan.replayGain ?: file.replayGain,
                                lyrics = orphan.lyrics,
                                translatedLyrics = orphan.translatedLyrics
                            )
                        } else {
                            // New file from MediaStore (fast indexed metadata)
                            file
                        }
                        if (sameIdExisting == null && existing != null) {
                            // The file got a new MediaStore id: carry its lyrics over from the old row
                            merged.copy(
                                lyrics = audioDao.getLyricsById(existing.id),
                                translatedLyrics = audioDao.getTranslatedLyricsById(existing.id)
                            )
                        } else {
                            merged
                        }
                    }
                    
                    // 3. Write only the differences to Room, in a single transaction
                    val scannedIds = HashSet<Long>(entities.size * 2)
                    entities.forEach { scannedIds.add(it.id) }
                    val toInsert = entities.filter { it.id !in existingEntities }
                    val toUpdate = entities.filter { entity ->
                        val previous = existingEntities[entity.id]
                        previous != null && previous != entity
                    }
                    // Clean up old files that were deleted from device storage
                    val toDelete = existingEntities.keys.filter { it !in scannedIds }
                    val dbChanged = toInsert.isNotEmpty() || toUpdate.isNotEmpty() || toDelete.isNotEmpty()

                    // Songs that vanished without a replacement (e.g. the SD card was unmounted) are archived
                    // before their rows are deleted, so they recover their data if they come back
                    val vanishedIds = toDelete.filter { it !in idRemap }
                    val newOrphans = if (vanishedIds.isEmpty()) emptyList() else {
                        val playlistIds = SongIdentity.playlistSongIds(app)
                        val now = System.currentTimeMillis()
                        vanishedIds.mapNotNull { id ->
                            val row = existingEntities[id] ?: return@mapNotNull null
                            val lyrics = audioDao.getLyricsById(id)
                            val translated = audioDao.getTranslatedLyricsById(id)
                            val worthKeeping = row.playCount > 0 || !lyrics.isNullOrBlank() ||
                                !translated.isNullOrBlank() || id in playlistIds
                            if (!worthKeeping) null else OrphanedSong(
                                oldId = id, title = row.title, artist = row.artist, album = row.album,
                                duration = row.duration, folderPath = row.folderPath, playCount = row.playCount,
                                lastPlayed = row.lastPlayed, replayGain = row.replayGain, lyrics = lyrics,
                                translatedLyrics = translated, removedAt = now
                            )
                        }
                    }

                    if (dbChanged) {
                        database.withTransaction {
                            toDelete.chunked(900).forEach { audioDao.deleteByIds(it) }
                            if (toInsert.isNotEmpty()) {
                                audioDao.insertAll(toInsert)
                            }
                            toUpdate.forEach { entity ->
                                audioDao.updateScannedMetadata(
                                    id = entity.id,
                                    title = entity.title,
                                    artist = entity.artist,
                                    album = entity.album,
                                    genre = entity.genre,
                                    duration = entity.duration,
                                    uriString = entity.uriString,
                                    folderPath = entity.folderPath,
                                    folderName = entity.folderName,
                                    dateAdded = entity.dateAdded,
                                    year = entity.year,
                                    dateModified = entity.dateModified,
                                    track = entity.track
                                )
                            }
                        }
                    }
                    if (usedOrphanIds.isNotEmpty() || newOrphans.isNotEmpty()) {
                        val newOrphanIds = newOrphans.mapTo(HashSet()) { it.oldId }
                        SongIdentity.saveOrphans(
                            app,
                            storedOrphans.filter { it.oldId !in usedOrphanIds && it.oldId !in newOrphanIds } + newOrphans
                        )
                    }
                    SongIdentity.clearReplacements(app, replacements.keys.filter { it in scannedIdSet })
                    if (idRemap.isNotEmpty()) {
                        SongIdentity.applyIdRemap(app, idRemap)
                        com.kevshupp.kevmusicplayer.data.TelemetryLogger.logInfo(
                            app, "LibraryScan",
                            "MediaStore re-indexed ${idRemap.size} songs: playlists, lyrics and queue moved to the new ids"
                        )
                    }
                    if (scanSignature != null) {
                        scanPrefs.edit().putString("last_scan_signature", scanSignature).apply()
                    }

                    // The in-memory list never carries lyrics
                    val listFiles = entities.map {
                        if (it.lyrics != null || it.translatedLyrics != null) it.copy(lyrics = null, translatedLyrics = null) else it
                    }
                    ScanOutcome(listFiles, dbChanged, idRemap)
                }

                if (outcome != null) {
                    if (outcome.dbChanged || !hasSameSongs(localAudioFiles, outcome.files)) {
                        localAudioFiles.clear()
                        localAudioFiles.addAll(outcome.files)
                        if (outcome.idRemap.isNotEmpty()) {
                            remapLiveQueue(outcome.idRemap, outcome.files)
                        }
                        com.kevshupp.kevmusicplayer.ui.screens.clearNoArtCache()
                        // Songs added or re-indexed can now match keys of the cloud playlists
                        realtimePlaylists.reapply()
                        startRealtimeSongs()
                        loadPlaylists() // also refreshes the smart playlists
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    getApplication<android.app.Application>(),
                    "LibraryScan",
                    "Scan failed",
                    e
                )
            } finally {
                isScanning.value = false
                if (rescanRequested) {
                    rescanRequested = false
                    scanFiles(isManual = true)
                }
            }
        }
    }

    // The queue loaded in the player still points at the old content uris of the re-indexed songs
    private fun remapLiveQueue(idRemap: Map<Long, Long>, songs: List<AudioFile>) {
        for (oldId in idRemap.keys) {
            playStatsOverrides.remove(oldId)
            loadedLyrics.remove(oldId)
            lyricsLoadOrder.remove(oldId)
        }
        val b = browser.value ?: return
        val songsById = songs.associateBy { it.id }
        for (i in 0 until b.mediaItemCount) {
            val oldId = b.getMediaItemAt(i).mediaId.toLongOrNull() ?: continue
            val song = songsById[idRemap[oldId] ?: continue] ?: continue
            // The song being heard keeps playing from the file it already has open
            if (i == b.currentMediaItemIndex && b.isPlaying) continue
            val trackUri = Uri.parse(song.uriString)
            val newItem = MediaItem.Builder()
                .setMediaId(song.id.toString())
                .setUri(trackUri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(trackUri).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                        .setAlbumTitle(song.album)
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .build()
                )
                .build()
            if (i == b.currentMediaItemIndex) {
                val position = b.currentPosition
                b.replaceMediaItem(i, newItem)
                b.seekTo(i, position)
            } else {
                b.replaceMediaItem(i, newItem)
            }
        }
    }

    // "Maximum queue size" from Performance settings. 1500 is the ceiling that keeps the queue under the IPC limit
    private fun queueSizeLimit(): Int {
        return getApplication<Application>().getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
            .getInt("ipc_queue_limit", 1500).coerceIn(100, 1500)
    }

    // Changes whenever MediaStore content or the folder filters change; null if it cannot be determined
    private fun computeScanSignature(context: Context, musicFolder: String?, excludedJson: String): String? {
        return try {
            val version = android.provider.MediaStore.getVersion(context)
            val generation = android.provider.MediaStore.getGeneration(context, android.provider.MediaStore.VOLUME_EXTERNAL)
            "$version|$generation|${musicFolder.orEmpty()}|$excludedJson"
        } catch (e: Exception) {
            null
        }
    }

    // Order-insensitive comparison that ignores play stats, which live in playStatsOverrides
    private fun hasSameSongs(current: List<AudioFile>, scanned: List<AudioFile>): Boolean {
        if (current.size != scanned.size) return false
        val currentById = current.associateBy { it.id }
        return scanned.all { song ->
            val known = currentById[song.id] ?: return@all false
            known.copy(playCount = song.playCount, lastPlayed = song.lastPlayed) == song
        }
    }

    fun forceDeepStorageScan(context: android.content.Context, onComplete: (Int) -> Unit) =
        storageToolsManager.forceDeepStorageScan(context, { running ->
        isScanning.value = running
        if (running) com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("deepscan", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Analizando el almacenamiento", "Scanning storage"), 0, 0)
        else com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("deepscan")
    }, onComplete)

    /** Lista o mezcla de la que salió la cola: la marca el reproductor y la pone primera en "Hecho para ti". */
    data class PlaySource(val key: String, val title: String, val ids: Set<String>)

    var playSource by mutableStateOf(run {
        val prefs = getApplication<Application>().getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE)
        val key = prefs.getString("source_key", null) ?: return@run null
        PlaySource(key, prefs.getString("source_title", key) ?: key, prefs.getString("source_ids", "").orEmpty().split(",").toSet())
    })
        private set
    private var nextSource: Pair<String, String>? = null

    /**
     * Llamar antes de reproducir desde una lista o mezcla. Se aplica en el siguiente [playFile] o [shuffleAll]
     * (el aleatorio de la pantalla llega con retraso, tras cargar la carátula); sin esta llamada, el origen se borra.
     */
    fun playingFrom(key: String, title: String) {
        nextSource = key to title
    }

    private fun applyPlaySource(queue: List<AudioFile>) {
        val source = nextSource?.let { (key, title) -> PlaySource(key, title, queue.mapTo(HashSet()) { it.id.toString() }) }
        nextSource = null
        playSource = source
        getApplication<Application>().getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE).edit()
            .putString("source_key", source?.key)
            .putString("source_title", source?.title)
            .putString("source_ids", source?.ids?.joinToString(","))
            .apply()
    }

    fun playFile(file: AudioFile, customQueue: List<AudioFile>? = null) {
        val b = browser.value ?: return

        // Ensure the service is started
        try {
            val startIntent = android.content.Intent(getApplication(), PlaybackService::class.java)
            getApplication<android.app.Application>().startService(startIntent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        // Si la canción no está en la lista (p. ej. una colaboración etiquetada solo con otro artista en el
        // perfil en línea), se pone delante: antes sonaba la primera de la lista en su lugar.
        val baseQueue = customQueue ?: localAudioFiles
        val fullQueue = if (baseQueue.any { it.id == file.id }) baseQueue else listOf(file) + baseQueue
        queueManager.setOriginalQueue(fullQueue.toList())
        applyPlaySource(fullQueue)
        val fullIndex = fullQueue.indexOfFirst { it.id == file.id }.coerceAtLeast(0)
        
        // Limit queue size to 1500 items to avoid IPC TransactionTooLargeException
        val queueLimit = queueSizeLimit()
        val (queue, index) = if (fullQueue.size > queueLimit) {
            val half = queueLimit / 2
            val start = (fullIndex - half).coerceAtLeast(0)
            val end = (start + queueLimit).coerceAtMost(fullQueue.size)
            val adjustedStart = (end - queueLimit).coerceAtLeast(0)
            fullQueue.subList(adjustedStart, end) to (fullIndex - adjustedStart)
        } else {
            fullQueue to fullIndex
        }

        val mediaItems = queue.map { audioFile ->
            val trackUri = Uri.parse(audioFile.uriString)
            MediaItem.Builder()
                .setMediaId(audioFile.id.toString())
                .setUri(trackUri)
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setMediaUri(trackUri)
                        .build()
                )
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(audioFile.title)
                        .setArtist(audioFile.artist)
                        .setAlbumTitle(audioFile.album)
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .build()
                )
                .build()
        }

        isShuffleActive.value = false
        b.shuffleModeEnabled = false
        b.setMediaItems(mediaItems, index, 0L)
        b.prepare()
        b.play()
        preloadUpcomingArtwork()
    }

    fun shuffleAll(customQueue: List<AudioFile>? = null, startSong: AudioFile? = null): AudioFile? {
        val b = browser.value ?: return null

        try {
            val startIntent = android.content.Intent(getApplication(), PlaybackService::class.java)
            getApplication<android.app.Application>().startService(startIntent)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val fullQueue = (customQueue ?: localAudioFiles).toList()
        if (fullQueue.isEmpty()) return null
        queueManager.setOriginalQueue(fullQueue)
        applyPlaySource(fullQueue)

        val random = kotlin.random.Random(System.nanoTime())
        val shuffledList = if (startSong != null) {
            val remaining = fullQueue.filter { it.id != startSong.id }.shuffled(random)
            listOf(startSong) + remaining
        } else {
            fullQueue.shuffled(random)
        }

        val queueLimit = queueSizeLimit()
        val queue = if (shuffledList.size > queueLimit) {
            shuffledList.take(queueLimit)
        } else {
            shuffledList
        }

        val mediaItems = queue.map { audioFile ->
            val trackUri = Uri.parse(audioFile.uriString)
            MediaItem.Builder()
                .setMediaId(audioFile.id.toString())
                .setUri(trackUri)
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setMediaUri(trackUri)
                        .build()
                )
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(audioFile.title)
                        .setArtist(audioFile.artist)
                        .setAlbumTitle(audioFile.album)
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .build()
                )
                .build()
        }

        isShuffleActive.value = true
        b.shuffleModeEnabled = false
        b.setMediaItems(mediaItems, 0, 0L)
        b.prepare()
        b.play()
        preloadUpcomingArtwork()
        return queue.firstOrNull()
    }

    private fun bridgeShuffleToRemote() {
        // KevMusic Desktop muestra y cambia el aleatorio propio de la app
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { isShuffleActive.value }.collect {
                com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.shuffleEnabled.value = it
            }
        }
        viewModelScope.launch {
            com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.shuffleToggleRequests.collect { toggleShuffle() }
        }
    }

    fun toggleShuffle() {
        if (com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptShuffle()) return
        val b = browser.value ?: return
        val newShuffle = !isShuffleActive.value
        isShuffleActive.value = newShuffle
        if (newShuffle) {
            queueManager.shuffleUpcomingQueue()
        } else {
            queueManager.restoreUnshuffledQueue()
        }
        savePlaybackState()
    }

    fun updateSongLyrics(id: Long, newLyrics: String?) {
        viewModelScope.launch {
            try {
                audioDao.updateLyrics(id, newLyrics)
                audioDao.updateTranslatedLyrics(id, null)
                putLoadedLyrics(id, SongLyrics(newLyrics, null))
                syncLyricsToCloud(id)
                val file = audioFileMap[id.toString()]
                if (file != null) {
                    // Physically write lyrics inside the song metadata and LRC file next to it!
                    if (!newLyrics.isNullOrBlank()) {
                        withContext(Dispatchers.IO) {
                            saveLyricsPhysical(getApplication(), id, file.title, file.folderPath, newLyrics)
                        }
                    }
                }
                triggerAutoSync()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun downloadAllLyrics(context: android.content.Context) = batchLyricsManager.downloadAllLyrics(context)

    fun cancelDownloadAllLyrics() = batchLyricsManager.cancelDownloadAllLyrics()

    fun deleteSongTranslatedLyrics(id: Long) {
        viewModelScope.launch {
            try {
                audioDao.updateTranslatedLyrics(id, null)
                loadedLyrics[id]?.let { putLoadedLyrics(id, it.copy(translatedLyrics = null)) }
                syncLyricsToCloud(id)
                triggerAutoSync()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun updateSongTranslatedLyrics(id: Long, newTranslatedLyrics: String?) {
        viewModelScope.launch {
            try {
                audioDao.updateTranslatedLyrics(id, newTranslatedLyrics)
                loadedLyrics[id]?.let { putLoadedLyrics(id, it.copy(translatedLyrics = newTranslatedLyrics)) }
                syncLyricsToCloud(id)
                val file = audioFileMap[id.toString()]
                if (file != null) {
                    if (!newTranslatedLyrics.isNullOrBlank()) {
                        withContext(Dispatchers.IO) {
                            saveTranslatedLyricsPhysical(getApplication(), id, file.title, file.folderPath, newTranslatedLyrics)
                        }
                    }
                }
                triggerAutoSync()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun exportBackup(
        context: Context,
        outputStream: OutputStream,
        includeSettings: Boolean = true,
        includeEqualizer: Boolean = true,
        includePlaylists: Boolean = true,
        includeLyrics: Boolean = true,
        includeStatistics: Boolean = true,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                backupManager.exportBackup(
                    context = context,
                    outputStream = outputStream,
                    includeSettings = includeSettings,
                    includeEqualizer = includeEqualizer,
                    includePlaylists = includePlaylists,
                    includeLyrics = includeLyrics,
                    includeStatistics = includeStatistics
                )
                withContext(Dispatchers.Main) {
                    onSuccess()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    "Backup_Export",
                    "Failed to export settings/playlists backup JSON",
                    e
                )
                withContext(Dispatchers.Main) {
                    onError(e)
                }
            }
        }
    }

    fun importBackup(
        context: Context,
        inputStream: InputStream,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = backupManager.importBackup(context, inputStream)
                val updatedFiles = audioDao.getAllAudioFilesLightweight()

                withContext(Dispatchers.Main) {
                    if (result.importedLanguage != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        try {
                            val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
                            localeManager?.applicationLocales = android.os.LocaleList.forLanguageTags(result.importedLanguage)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                    if (result.restoredTabs != null) {
                        enabledTabs.value = result.restoredTabs
                    }
                    localAudioFiles.clear()
                    localAudioFiles.addAll(updatedFiles)
                    clearPerSongOverlays()
                    loadPlaylists() // Reload playlists and smart playlists state instantly!
                    realtimePlaylists.mergeLocalIntoCloud()
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.mergeLocalIntoCloud(getApplication())

                    ignoreSavePlaybackState = true

                    // IMPORTANTE: Limpiar preferencias de sesión de audio para evitar que el servicio 
                    // restaure una cola con IDs obsoletos o inconsistentes tras la restauración.
                    val playbackPrefs = context.getSharedPreferences("playback_prefs", Context.MODE_PRIVATE)
                    playbackPrefs.edit()
                        .remove("last_song_id")
                        .remove("last_queue_ids")
                        .remove("last_active_index")
                        .apply()

                    // Safely clear previous playback items without tearing down the browser connection
                    try {
                        browser.value?.stop()
                        browser.value?.clearMediaItems()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    if (browser.value == null) {
                        connect()
                    }

                    onSuccess()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    "Backup_Import",
                    "Failed to import/restore settings/playlists backup JSON",
                    e
                )
                withContext(Dispatchers.Main) {
                    onError(e)
                }
            }
        }
    }

    val cloudUser = com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.currentUser

    fun getGoogleSignInIntent(context: Context): Intent =
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.getGoogleSignInIntent(context)

    fun handleGoogleSignInResult(
        context: Context,
        intent: Intent?,
        onSuccess: (com.kevshupp.kevmusicplayer.data.cloud.CloudUser) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            val result = com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.handleGoogleSignInResult(context, intent)
            result.onSuccess { user ->
                withContext(Dispatchers.Main) { onSuccess(user) }
            }.onFailure { err ->
                withContext(Dispatchers.Main) { onError(err.localizedMessage ?: "Error al iniciar sesión") }
            }
        }
    }

    fun updateCustomUserPhoto(context: Context, photoUri: String?) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.updateCustomPhoto(context, photoUri)
    }

    fun signOutGoogle(context: Context) {
        viewModelScope.launch {
            com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.signOut(context)
        }
    }

    private var autoSyncJob: kotlinx.coroutines.Job? = null

    // "Something changed since the last upload" flag, persisted so it survives the process being killed.
    // Without it, every time the app was minimized the whole backup was uploaded again.
    private val cloudSyncStatePrefs by lazy {
        getApplication<Application>().getSharedPreferences("cloud_sync_state", Context.MODE_PRIVATE)
    }
    @Volatile
    private var cloudChangeCounter = 0

    private fun markCloudChangesPending() {
        cloudChangeCounter++
        if (!cloudSyncStatePrefs.getBoolean("pending_changes", false)) {
            cloudSyncStatePrefs.edit().putBoolean("pending_changes", true).apply()
        }
    }

    // Defaults to true so the first run after an update still syncs once
    private fun hasPendingCloudChanges(): Boolean = cloudSyncStatePrefs.getBoolean("pending_changes", true)

    private fun clearPendingCloudChanges(counterAtUpload: Int) {
        // Keep the flag if something else changed while the upload was running
        if (cloudChangeCounter == counterAtUpload) {
            cloudSyncStatePrefs.edit().putBoolean("pending_changes", false).apply()
        }
    }

    // Una instalación nueva (o una cuenta recién vinculada) no sube nada automáticamente hasta que
    // sus datos parten de la nube: tras restaurar, tras una subida manual o al comprobar que la
    // nube no tiene copia. Sin esto, al iniciar sesión el selector de cuentas de Google dejaba la
    // app en segundo plano, la subida "al salir" enviaba la biblioteca vacía y machacaba la copia
    // buena; la restauración posterior bajaba esa copia vacía.
    private fun cloudBaselineKey(uid: String) = "baseline_$uid"

    private fun hasCloudBaseline(user: com.kevshupp.kevmusicplayer.data.cloud.CloudUser): Boolean {
        val key = cloudBaselineKey(user.uid)
        if (cloudSyncStatePrefs.contains(key)) return cloudSyncStatePrefs.getBoolean(key, false)
        // Dispositivos que ya sincronizaban antes de esta comprobación
        val synced = user.lastSyncTimestamp > 0L
        if (synced) cloudSyncStatePrefs.edit().putBoolean(key, true).apply()
        return synced
    }

    private fun markCloudBaseline(uid: String) {
        cloudSyncStatePrefs.edit().putBoolean(cloudBaselineKey(uid), true).apply()
    }

    // Settings, equalizer and playlists are part of the backup but are edited all over the UI,
    // so changes are detected at the source. Kept in a field: SharedPreferences holds listeners weakly.
    private val backupPrefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Bookkeeping keys that are not user data; the sync timestamp in particular is written by every upload
        val isBookkeeping = key != null && (key == "cloud_last_sync_timestamp" || key.startsWith("cached_"))
        if (!isBookkeeping) {
            markCloudChangesPending()
        }
    }
    private val backupPrefsFiles = listOf("settings_prefs", "equalizer_prefs", "playlists_prefs")

    init {
        backupPrefsFiles.forEach { name ->
            application.getSharedPreferences(name, Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(backupPrefsChangeListener)
        }
    }

    fun triggerAutoSync(
        debounceMs: Long = 4000L,
        trigger: com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger = com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger.REALTIME
    ) {
        // Every REALTIME call reports a change, whatever the configured mode ends up doing with it
        if (trigger == com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger.REALTIME) {
            markCloudChangesPending()
        }

        val user = cloudUser.value ?: return
        if (!user.isAutoSyncEnabled) return
        if (!hasCloudBaseline(user)) return

        // Al salir, nada que subir si no hubo cambios desde la última subida correcta
        if (trigger == com.kevshupp.kevmusicplayer.data.cloud.AutoSyncTrigger.ON_EXIT && !hasPendingCloudChanges()) return

        autoSyncJob?.cancel()
        autoSyncJob = viewModelScope.launch(Dispatchers.IO) {
            if (debounceMs > 0) {
                kotlinx.coroutines.delay(debounceMs)
            }
            try {
                val counterAtUpload = cloudChangeCounter
                val cloudBackupMgr = com.kevshupp.kevmusicplayer.data.cloud.CloudBackupManager(getApplication())
                if (cloudBackupMgr.uploadBackupToCloud(user).isSuccess) {
                    clearPendingCloudChanges(counterAtUpload)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun setCloudAutoSync(context: Context, enabled: Boolean) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.setAutoSyncEnabled(context, enabled)
        if (enabled) {
            triggerAutoSync(debounceMs = 0L)
        }
    }

    fun setCloudSyncIncludePlaylists(context: Context, include: Boolean) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.setIncludePlaylists(context, include)
    }

    fun setCloudSyncIncludeLyrics(context: Context, include: Boolean) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.setIncludeLyrics(context, include)
    }

    fun setCloudSyncIncludeStats(context: Context, include: Boolean) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.setIncludeStats(context, include)
    }

    fun setCloudSyncIncludeSettings(context: Context, include: Boolean) {
        com.kevshupp.kevmusicplayer.data.cloud.CloudAuthManager.setIncludeSettings(context, include)
    }

    fun uploadCloudBackup(
        context: Context,
        onSuccess: (Long) -> Unit,
        onError: (String) -> Unit,
        userInitiated: Boolean = true
    ) {
        val user = cloudUser.value ?: run {
            onError("Debes iniciar sesión con Google primero")
            return
        }
        if (!userInitiated && !hasCloudBaseline(user)) return
        viewModelScope.launch {
            val counterAtUpload = cloudChangeCounter
            val cloudBackupMgr = com.kevshupp.kevmusicplayer.data.cloud.CloudBackupManager(context)
            val result = cloudBackupMgr.uploadBackupToCloud(user)
            result.onSuccess { timestamp ->
                markCloudBaseline(user.uid)
                clearPendingCloudChanges(counterAtUpload)
                withContext(Dispatchers.Main) { onSuccess(timestamp) }
            }.onFailure { err ->
                withContext(Dispatchers.Main) { onError(err.localizedMessage ?: "Error al subir copia de seguridad") }
            }
        }
    }

    fun restoreCloudBackup(
        context: Context,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val user = cloudUser.value ?: run {
            onError("Debes iniciar sesión con Google primero")
            return
        }
        viewModelScope.launch {
            val cloudBackupMgr = com.kevshupp.kevmusicplayer.data.cloud.CloudBackupManager(context)
            val result = cloudBackupMgr.restoreBackupFromCloud(user)
            result.onSuccess { importResult ->
                markCloudBaseline(user.uid)
                val updatedFiles = audioDao.getAllAudioFilesLightweight()
                withContext(Dispatchers.Main) {
                    if (importResult.importedLanguage != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        try {
                            val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
                            localeManager?.applicationLocales = android.os.LocaleList.forLanguageTags(importResult.importedLanguage)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                    if (importResult.restoredTabs != null) {
                        enabledTabs.value = importResult.restoredTabs
                    }
                    localAudioFiles.clear()
                    localAudioFiles.addAll(updatedFiles)
                    clearPerSongOverlays()
                    loadPlaylists() // also refreshes the smart playlists
                    realtimePlaylists.mergeLocalIntoCloud()
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.mergeLocalIntoCloud(getApplication())

                    ignoreSavePlaybackState = true
                    val playbackPrefs = context.getSharedPreferences("playback_prefs", Context.MODE_PRIVATE)
                    playbackPrefs.edit()
                        .remove("last_song_id")
                        .remove("last_queue_ids")
                        .remove("last_active_index")
                        .apply()

                    // Safely clear previous playback items without tearing down the browser connection
                    try {
                        browser.value?.stop()
                        browser.value?.clearMediaItems()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    if (browser.value == null) {
                        connect()
                    }

                    onSuccess()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) { onError(err.localizedMessage ?: "Error al restaurar copia") }
            }
        }
    }

    /**
     * Onboarding con sesión: restaura la copia de la nube sin preguntar, conservando la carpeta de música recién
     * elegida. Un fallo de la consulta no es «no hay copia»: se reintenta y, si sigue, se avisa.
     */
    fun restoreBackupOnFirstRun(context: Context, onDone: () -> Unit, onError: (String) -> Unit) {
        val app = context.applicationContext
        val user = cloudUser.value ?: run {
            onError("Sin sesión de Google")
            return
        }
        viewModelScope.launch {
            val manager = com.kevshupp.kevmusicplayer.data.cloud.CloudBackupManager(app)
            var result = manager.getLatestCloudBackupInfo(user)
            var tries = 1
            while (result.isFailure && tries++ < 3) {
                kotlinx.coroutines.delay(2000)
                result = manager.getLatestCloudBackupInfo(user)
            }
            when {
                result.isFailure -> onError(result.exceptionOrNull()?.localizedMessage.orEmpty())
                result.getOrNull() == null -> {
                    markCloudBaseline(user.uid)
                    onDone()
                }
                else -> {
                    val prefs = app.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
                    // La carpeta es de este teléfono: la copia trae las del anterior
                    val folders = listOf("music_folder_path", "extra_music_folders").associateWith { prefs.getString(it, null) }
                    fun keepFolders() = prefs.edit().apply { folders.forEach { (k, v) -> if (v != null) putString(k, v) else remove(k) } }.apply()
                    restoreCloudBackup(app, onSuccess = { keepFolders(); onDone() }, onError = { keepFolders(); onError(it) })
                }
            }
        }
    }

    fun getLatestCloudBackupInfo(
        context: Context,
        onResult: (com.kevshupp.kevmusicplayer.data.cloud.CloudBackupMetadata?) -> Unit
    ) {
        val user = cloudUser.value ?: run {
            onResult(null)
            return
        }
        viewModelScope.launch {
            val cloudBackupMgr = com.kevshupp.kevmusicplayer.data.cloud.CloudBackupManager(context)
            val result = cloudBackupMgr.getLatestCloudBackupInfo(user)
            // La nube no tiene copia: nada que machacar, ya se puede sincronizar
            if (result.isSuccess && result.getOrNull() == null) markCloudBaseline(user.uid)
            withContext(Dispatchers.Main) {
                onResult(result.getOrNull())
            }
        }
    }

    fun checkAutoBackup(context: Context) {
        backupManager.checkAutoBackup(context) { outputStream, onComplete, onErr ->
            exportBackup(
                context = context,
                outputStream = outputStream,
                includeSettings = true,
                includeEqualizer = true,
                includePlaylists = true,
                includeLyrics = true,
                includeStatistics = true,
                onSuccess = {
                    onComplete()
                    val user = cloudUser.value
                    if (user != null && user.isAutoSyncEnabled) {
                        uploadCloudBackup(context, onSuccess = {}, onError = {}, userInitiated = false)
                    }
                },
                onError = onErr
            )
        }
    }

    fun updateSortBy(newSortBy: String) {
        sortBy.value = newSortBy
    }

    fun deleteAllLyrics(context: Context, onComplete: () -> Unit) =
        batchLyricsManager.deleteAllLyrics(context, onComplete)

    fun organizeMusicByArtistFolder(
        context: Context,
        onProgress: (current: Int, total: Int, currentName: String) -> Unit,
        onComplete: (successCount: Int, failures: List<com.kevshupp.kevmusicplayer.playback.managers.FileOpFailure>) -> Unit
    ) = storageToolsManager.organizeMusicByArtistFolder(context, { c, t, n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("organize", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Organizando música por artista", "Organizing music by artist"), c, t, n)
        onProgress(c, t, n)
    }, { ok, failures ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("organize", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$ok listas · ${failures.size} fallaron", "$ok done · ${failures.size} failed"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Organizando música por artista", "Organizing music by artist"))
        onComplete(ok, failures)
    })

    fun migrateMusicFolder(
        context: Context,
        fromPath: String,
        toPath: String,
        onProgress: (current: Int, total: Int, currentName: String) -> Unit,
        onComplete: (successCount: Int, failures: List<com.kevshupp.kevmusicplayer.playback.managers.FileOpFailure>) -> Unit
    ) = storageToolsManager.migrateFolder(context, fromPath, toPath, { c, t, n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("migrate", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Moviendo música", "Moving music"), c, t, n)
        onProgress(c, t, n)
    }, { ok, failures ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("migrate", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$ok movidas · ${failures.size} fallaron", "$ok moved · ${failures.size} failed"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Moviendo música", "Moving music"))
        onComplete(ok, failures)
    })

    fun deleteAllFolderCoverImages(
        context: Context,
        onProgress: (current: Int, total: Int) -> Unit,
        onComplete: (deletedCount: Int) -> Unit
    ) = storageToolsManager.deleteAllFolderCoverImages(context, { c, t ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("covers_del", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando portadas de carpeta", "Deleting folder covers"), c, t)
        onProgress(c, t)
    }, { n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("covers_del", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$n eliminados", "$n deleted"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando portadas de carpeta", "Deleting folder covers"))
        onComplete(n)
    })

    fun deleteAllNoMediaFiles(
        context: Context,
        onProgress: (current: Int, total: Int) -> Unit,
        onComplete: (deletedCount: Int) -> Unit
    ) = storageToolsManager.deleteAllNoMediaFiles(context, { c, t ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("nomedia", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando archivos .nomedia", "Deleting .nomedia files"), c, t)
        onProgress(c, t)
    }, { n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("nomedia", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$n eliminados", "$n deleted"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando archivos .nomedia", "Deleting .nomedia files"))
        onComplete(n)
    })

    fun deleteAllLyricsFiles(
        context: Context,
        onProgress: (current: Int, total: Int) -> Unit,
        onComplete: (deletedCount: Int) -> Unit
    ) = storageToolsManager.deleteAllLyricsFiles(context, { c, t ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("lyrics_del", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando archivos de letras", "Deleting lyrics files"), c, t)
        onProgress(c, t)
    }, { n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("lyrics_del", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$n eliminados", "$n deleted"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Borrando archivos de letras", "Deleting lyrics files"))
        onComplete(n)
    })

    fun updateEnabledTabs(tabs: List<String>) {
        enabledTabs.value = tabs
        val prefs = getApplication<Application>().getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .putString("enabled_tabs", tabs.joinToString(","))
            .apply()
        triggerAutoSync()
    }

    private var playCountJob: kotlinx.coroutines.Job? = null

    fun incrementSongPlayCount(id: Long, playedAt: Long = System.currentTimeMillis()) {
        // PlaybackService is the one that persists the play in Room (it also runs while the app is in the
        // background). Here we only mirror it in memory, without touching the song list.
        val base = playStatsOverrides[id]?.playCount ?: audioFileMap[id.toString()]?.playCount
        if (base != null) {
            playStatsOverrides[id] = PlayStats(base + 1, playedAt)
            statsVersion.intValue++
        } else if (id < 0) {
            statsVersion.intValue++
        }

        playlistManager.updateSmartPlaylists(statsOnly = true)
        triggerAutoSync(debounceMs = 30000L)
    }

    /** Sets every play count and last-played date to zero here and, through the cloud, on the other devices. */
    fun resetPlayStats() {
        val context = getApplication<Application>()
        com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.resetStats(context)
        resetPlayStatsLocal()
    }

    /** Local part of the reset (Room, in-memory mirror and archived orphans); also run when another device resets. */
    private fun resetPlayStatsLocal() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                audioDao.resetAllPlayStats()
                val context = getApplication<Application>()
                com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.clearPendingPlays(context)
                val orphans = com.kevshupp.kevmusicplayer.data.SongIdentity.loadOrphans(context)
                if (orphans.any { it.playCount > 0 || it.lastPlayed > 0 }) {
                    com.kevshupp.kevmusicplayer.data.SongIdentity.saveOrphans(
                        context, orphans.map { it.copy(playCount = 0, lastPlayed = 0L) }
                    )
                }
                withContext(Dispatchers.Main) {
                    for (song in localAudioFiles) playStatsOverrides[song.id] = PlayStats(0, 0L)
                    statsVersion.intValue++
                    playlistManager.updateSmartPlaylists(statsOnly = true)
                    triggerAutoSync()
                }
            } catch (e: Exception) {
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(getApplication(), "Stats", "Failed to reset play stats", e)
            }
        }
    }

    fun refreshStatsFromDb() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val lightweight = audioDao.getAllAudioFilesLightweight()
                if (lightweight.isEmpty()) return@launch
                val dbMap = lightweight.associateBy { it.id }
                withContext(Dispatchers.Main) {
                    var hasChanges = false
                    for (current in localAudioFiles) {
                        val dbEntry = dbMap[current.id] ?: continue
                        val known = playStatsOverrides[current.id]
                        val knownCount = known?.playCount ?: current.playCount
                        val knownLastPlayed = known?.lastPlayed ?: current.lastPlayed
                        // The play count is the source of truth; lastPlayed alone differs by a few ms between
                        // the in-memory mirror and the service, which is not worth a refresh
                        if (dbEntry.playCount != knownCount || (known == null && dbEntry.lastPlayed != knownLastPlayed)) {
                            playStatsOverrides[current.id] = PlayStats(dbEntry.playCount, dbEntry.lastPlayed)
                            hasChanges = true
                        }
                    }
                    if (hasChanges) {
                        statsVersion.intValue++
                        // Plays registered by the service while the app was in the background still have to reach the cloud
                        markCloudChangesPending()
                        playlistManager.updateSmartPlaylists(statsOnly = true)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    // Playlists system
    val playlistManager = com.kevshupp.kevmusicplayer.playback.managers.PlaylistManager(
        application = application,
        localAudioFiles = localAudioFiles,
        scope = viewModelScope,
        songsWithStats = { audioFilesWithStats }
    )
    val playlists get() = playlistManager.playlists
    val playlistCovers get() = playlistManager.playlistCovers
    val smartPlaylists get() = playlistManager.smartPlaylists
    val smartPlaylistConfigs get() = playlistManager.smartPlaylistConfigs

    // Las listas inteligentes solo se calculan aquí; KevMusic Desktop las recibe ya resueltas (ids).
    // Debe ir después de crear playlistManager: el init del principio de la clase corre antes (1.8.2 se cerraba al abrir).
    init {
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { smartPlaylists.mapValues { (_, songs) -> songs.map { it.id } } }.collect {
                com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.smartPlaylists.value = it
            }
        }
        bridgeLibraryEditsToRemote()
    }

    // Ediciones de la biblioteca desde KevMusic Desktop (listas y borrado de canciones). Va después de
    // realtimePlaylists, que usan createPlaylist() y compañía: un init anterior lo vería aún nulo.
    private fun bridgeLibraryEditsToRemote() {
        viewModelScope.launch(Dispatchers.Main) {
            com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.libraryEdits.collect { edit ->
                val msg = edit.msg
                val name = msg.optString("name").trim()
                val ids = msg.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.optLong(it) } } ?: emptyList()
                val isSmart = smartPlaylistConfigs.any { it.name == name }
                when (msg.optString("type")) {
                    "playlistCreate" -> when {
                        name.isEmpty() -> edit.reply("La lista necesita un nombre.")
                        playlists.containsKey(name) || isSmart -> edit.reply("Ya existe una lista llamada \"$name\".")
                        else -> {
                            createPlaylist(name)
                            if (ids.isNotEmpty()) addSongsToPlaylist(name, ids)
                            edit.reply(null)
                        }
                    }
                    "playlistAdd" -> when {
                        isSmart -> edit.reply("Las listas inteligentes se llenan solas con sus reglas.")
                        !playlists.containsKey(name) -> edit.reply("La lista \"$name\" ya no existe.")
                        else -> { addSongsToPlaylist(name, ids); edit.reply(null) }
                    }
                    "playlistRemove" -> when {
                        isSmart -> edit.reply("Las listas inteligentes se llenan solas con sus reglas.")
                        !playlists.containsKey(name) -> edit.reply("La lista \"$name\" ya no existe.")
                        else -> { ids.forEach { removeSongFromPlaylist(name, it) }; edit.reply(null) }
                    }
                    "playlistDelete" -> when {
                        name == com.kevshupp.kevmusicplayer.ui.screens.FAVORITES_PLAYLIST -> edit.reply("Favoritos no se puede eliminar.")
                        !playlists.containsKey(name) && !isSmart -> edit.reply("La lista \"$name\" ya no existe.")
                        else -> { deletePlaylist(name); edit.reply(null) }
                    }
                    // Bajo demanda desde el PC (panel de artista): suena en el teléfono como si se tocara aquí
                    "odPlay", "odQueue" -> {
                        val t = msg.optJSONObject("track")
                        if (!com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.isEnabled(getApplication())) {
                            edit.reply("Activa el modo bajo demanda en el teléfono (Ajustes › Biblioteca › Descargas).")
                        } else if (t == null) {
                            edit.reply("Falta la canción.")
                        } else {
                            val track = com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack(
                                id = t.optLong("id"), title = t.optString("title"), artist = t.optString("artist"),
                                album = t.optString("album"), durationSec = t.optInt("duration"),
                                coverSmall = t.optString("cover"), coverXl = t.optString("coverXl"),
                                link = t.optString("link").ifBlank { "https://www.deezer.com/track/${t.optLong("id")}" }
                            )
                            if (msg.optString("type") == "odPlay") playOnDemand(track) else queueOnDemand(track, msg.optBoolean("next"))
                            edit.reply(null)
                        }
                    }
                    "deleteSongs" -> {
                        val known = ids.filter { id -> localAudioFiles.any { it.id == id } }
                        if (known.isEmpty()) edit.reply("Esas canciones ya no están en el teléfono.")
                        else deleteSongs(getApplication(), known) {
                            loadPlaylists()
                            edit.reply(null)
                        }
                    }
                }
            }
        }
    }

    // Playlists synced in real time with Firestore (one document per playlist, see RealtimePlaylistSync)
    val realtimePlaylists = com.kevshupp.kevmusicplayer.data.cloud.RealtimePlaylistSync(
        context = application,
        library = { ArrayList(localAudioFiles) },
        temporaries = { com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.temporarySongs(getApplication()) },
        onRemoteApplied = { viewModelScope.launch(Dispatchers.Main) { playlistManager.loadPlaylists() } }
    )

    init {
        viewModelScope.launch {
            cloudUser.collect { user ->
                if (user != null && user.isAuthenticated && user.isAutoSyncEnabled && user.includePlaylists) realtimePlaylists.start(user.uid)
                else realtimePlaylists.stop()
                if (user != null && user.isAuthenticated && user.isAutoSyncEnabled) {
                    startRealtimeSongs()
                } else {
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.stop()
                }
                // Una normalización se cortó antes de unir con la nube: se termina ahora (une las claves nuevas)
                if (user != null && user.isAuthenticated && user.isAutoSyncEnabled &&
                    com.kevshupp.kevmusicplayer.data.LibraryNormalizer.isMergePending(application)) {
                    realtimePlaylists.mergeLocalIntoCloud()
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.mergeLocalIntoCloud(application)
                    com.kevshupp.kevmusicplayer.data.LibraryNormalizer.setMergePending(application, false)
                }
            }
        }
    }

    init {
        com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.onRemoteStatsReset = { resetPlayStatsLocal() }
        com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.onRemoteApplied = { lyricsChanged ->
            viewModelScope.launch(Dispatchers.Main) {
                lyricsChanged.forEach { id ->
                    if (loadedLyrics.containsKey(id)) {
                        audioDao.getLyricsOnly(id)?.let { putLoadedLyrics(id, SongLyrics(it.lyrics, it.translatedLyrics)) }
                    }
                }
                refreshStatsFromDb()
            }
        }
    }

    /** No hace nada si ya está en marcha; tras un escaneo completa la unión que esperaba a tener canciones. */
    private fun startRealtimeSongs() {
        val user = cloudUser.value ?: return
        if (!user.isAuthenticated || !user.isAutoSyncEnabled) return
        com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.start(getApplication(), user.uid, user.includeStats, user.includeLyrics)
    }

    private fun syncLyricsToCloud(id: Long) {
        val song = audioFileMap[id.toString()] ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val stored = audioDao.getLyricsOnly(id) ?: return@launch
            com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.recordLyrics(getApplication(), song, stored.lyrics, stored.translatedLyrics)
        }
    }

    private fun songsById(ids: List<Long>): List<AudioFile> {
        val wanted = ids.toHashSet()
        return localAudioFiles.filter { it.id in wanted } + wanted.mapNotNull {
            com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.audioFileFor(getApplication(), it)
        }
    }

    fun updateSmartPlaylists() = playlistManager.updateSmartPlaylists()
    fun loadPlaylists() = playlistManager.loadPlaylists()
    fun createPlaylist(name: String) {
        playlistManager.createPlaylist(name)
        realtimePlaylists.onPlaylistCreated(name)
        triggerAutoSync()
    }
    fun createSmartPlaylist(name: String, rule: SmartPlaylistRule, limit: Int, isAdvanced: Boolean = false, advancedRule: SmartRuleNode? = null) {
        playlistManager.createSmartPlaylist(name, rule, limit, isAdvanced, advancedRule)
        getApplication<android.app.Application>().getSharedPreferences("playlists_prefs", Context.MODE_PRIVATE)
            .getString("smart_playlist_config_$name", null)?.let { realtimePlaylists.onSmartPlaylistCreated(name, it) }
        triggerAutoSync()
    }
    fun setPlaylistCover(name: String, imageUriStr: String) {
        playlistManager.setPlaylistCover(name, imageUriStr)
        triggerAutoSync()
    }
    fun addSongToPlaylist(playlistName: String, songId: Long) {
        playlistManager.addSongToPlaylist(playlistName, songId)
        realtimePlaylists.onSongsAdded(playlistName, songsById(listOf(songId)))
        triggerAutoSync()
    }
    fun addSongsToPlaylist(playlistName: String, songIds: List<Long>) {
        playlistManager.addSongsToPlaylist(playlistName, songIds)
        realtimePlaylists.onSongsAdded(playlistName, songsById(songIds))
        triggerAutoSync()
    }
    fun removeSongFromPlaylist(playlistName: String, songId: Long) {
        playlistManager.removeSongFromPlaylist(playlistName, songId)
        realtimePlaylists.onSongsRemoved(playlistName, songsById(listOf(songId)))
        triggerAutoSync()
    }
    fun deletePlaylist(name: String) {
        // Una fusión no es una lista guardada: eliminarla es dejar de mostrarla
        blends.value[name]?.let { setBlendChosen(it.friend.uid, false); return }
        playlistManager.deletePlaylist(name)
        realtimePlaylists.onPlaylistDeleted(name)
        triggerAutoSync()
    }

    // Fusiones con amigos (después de playlistManager, que es donde se muestran)
    private val blendRefresh = kotlinx.coroutines.flow.MutableStateFlow(0L)
    /** Por nombre de lista, para marcar de quién es cada canción. */
    val blends = mutableStateOf<Map<String, com.kevshupp.kevmusicplayer.data.social.BlendList>>(emptyMap())

    /** Amigos aceptados, para elegir con quién crear una fusión. */
    val friends = mutableStateOf<List<com.kevshupp.kevmusicplayer.data.social.FriendProfile>>(emptyList())

    init {
        viewModelScope.launch { followBlends() }
    }

    fun createBlend(friend: com.kevshupp.kevmusicplayer.data.social.FriendProfile, style: com.kevshupp.kevmusicplayer.data.social.BlendStyle, size: Int) {
        val uid = cloudUser.value?.uid ?: return
        com.kevshupp.kevmusicplayer.data.social.BlendBuilder.setOptions(getApplication(), uid, friend.uid, style, size)
        setBlendChosen(friend.uid, true)
    }

    private fun setBlendChosen(friendUid: String, chosen: Boolean) {
        val uid = cloudUser.value?.uid ?: return
        com.kevshupp.kevmusicplayer.data.social.BlendBuilder.setChosen(getApplication(), uid, friendUid, chosen)
        blendRefresh.value = System.currentTimeMillis()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun followBlends() {
        val telegram = com.kevshupp.kevmusicplayer.data.telegram.TelegramMusicClient
        cloudUser.distinctUntilChangedBy { it?.takeIf { u -> u.isAuthenticated }?.uid }.collectLatest { user ->
            if (user == null || !user.isAuthenticated) {
                this@MediaBrowserViewModel.friends.value = emptyList()
                showBlends(emptyList())
                return@collectLatest
            }
            val friends = com.kevshupp.kevmusicplayer.data.social.Friends.observe(user.uid)
                .map { list -> list.filter { it.accepted }.map { it.friend } }
                .distinctUntilChanged()
                // Sin las reglas pegadas en la consola no hay amigos, pero la app sigue igual
                .catch { emit(emptyList()) }
            val onDemandReady = kotlinx.coroutines.flow.combine(telegram.enabled, telegram.authState, telegram.bot) { _, _, _ -> telegram.isReady }
                .distinctUntilChanged()
            kotlinx.coroutines.flow.combine(friends, onDemandReady, blendRefresh, androidx.compose.runtime.snapshotFlow { localAudioFiles.size }) { f, _, _, size -> f to size }
                .conflate()
                .collect { (list, size) ->
                    this@MediaBrowserViewModel.friends.value = list
                    // Las recién creadas aparecen ya, mientras se arman
                    val chosen = com.kevshupp.kevmusicplayer.data.social.BlendBuilder.chosen(getApplication(), user.uid)
                    val shown = blends.value.values.associateBy { it.friend.uid }
                    showBlends(list.filter { it.uid in chosen }.map { shown[it.uid] ?: com.kevshupp.kevmusicplayer.data.social.BlendList(it, problem = "Preparando…") })
                    // Espera a que la biblioteca termine de cargar
                    kotlinx.coroutines.delay(3000)
                    if (size > 0) rebuildBlends(user.uid, list)
                }
        }
    }

    private suspend fun rebuildBlends(uid: String, friends: List<com.kevshupp.kevmusicplayer.data.social.FriendProfile>) {
        if (friends.isEmpty()) {
            showBlends(emptyList())
            return
        }
        val app = getApplication<android.app.Application>()
        if (com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.isEnabled(app)) {
            com.kevshupp.kevmusicplayer.data.telegram.TelegramMusicClient.start(app)
        }
        val local = audioFilesWithStats.toList()
        val liked = playlists[com.kevshupp.kevmusicplayer.ui.screens.FAVORITES_PLAYLIST].orEmpty().mapTo(HashSet()) { it.id }
        val shareStats = cloudUser.value?.includeStats == true
        val built = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val builder = com.kevshupp.kevmusicplayer.data.social.BlendBuilder
            val mine = com.kevshupp.kevmusicplayer.data.social.Blend.taste(local, liked)
            // Con las estadísticas fuera de la sincronización no se comparte nada
            if (shareStats) quietly { builder.publishTaste(app, uid, friends.size, mine) }
            val chosen = builder.chosen(app, uid)
            friends.filter { it.uid in chosen }.map { friend ->
                try {
                    builder.build(app, uid, friend, mine, local)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(app, "Blend", "No se pudo armar la fusión", e)
                    com.kevshupp.kevmusicplayer.data.social.BlendList(friend, problem = "Error: ${e.localizedMessage}")
                }
            }
        }
        showBlends(built)
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(getApplication(), "Blend", "No se pudo armar la fusión", e)
        null
    }

    private fun showBlends(lists: List<com.kevshupp.kevmusicplayer.data.social.BlendList>) {
        val named = LinkedHashMap<String, com.kevshupp.kevmusicplayer.data.social.BlendList>()
        lists.forEach { blend ->
            val base = BLEND_PREFIX + blend.friend.name.substringBefore(' ')
            var name = base
            var n = 2
            while (name in named) name = "$base ${n++}"
            named[name] = blend
        }
        if (blends.value == named) return
        blends.value = named
        playlistManager.setBlends(named.mapValues { it.value.songs })
    }

    // Queue system
    val queueManager = com.kevshupp.kevmusicplayer.playback.managers.QueueManager(browser, localAudioFiles) { savePlaybackState() }

    /** En Escuchar juntos como invitado, la cola es la del anfitrión: la canción se le envía a él. */
    fun addToQueue(file: AudioFile) {
        if (com.kevshupp.kevmusicplayer.data.together.TogetherController.isGuest) com.kevshupp.kevmusicplayer.data.together.TogetherController.requestQueue(file, next = false) else queueManager.addToQueue(file)
    }

    /** La canción local si ya se descargó a la biblioteca; si no, la remota. */
    private fun onDemandFile(track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack): AudioFile {
        val od = com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
        od.localIdFor(getApplication(), track.id)?.let { id -> audioFileMap[id.toString()]?.let { return it } }
        return od.register(getApplication(), track)
    }

    /** Modo bajo demanda: reproduce ya una canción de Deezer (la pide al bot si no está descargada). */
    /** Lo que "Escuchar juntos" usa de la biblioteca para seguir al otro teléfono. */
    private val togetherLibrary = object : com.kevshupp.kevmusicplayer.data.together.TogetherController.Library {
        override fun fileForMediaId(mediaId: String): AudioFile? = audioFileMap[mediaId]
        override fun findLocal(title: String, artist: String, durationMs: Long): AudioFile? =
            localAudioFiles.firstOrNull { com.kevshupp.kevmusicplayer.data.SongIdentity.sameSong(title, artist, durationMs, it.title, it.artist, it.duration) }
        override fun playSong(file: AudioFile) = playFile(file, listOf(file))
        override fun playOnDemand(track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack) = this@MediaBrowserViewModel.playOnDemand(track)
        // Directo al gestor: las versiones públicas desvían al anfitrión cuando somos invitados
        override fun queueSong(file: AudioFile, next: Boolean) = if (next) queueManager.playNext(file) else queueManager.addToQueue(file)
        override fun queueOnDemand(track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack, next: Boolean) {
            val file = onDemandFile(track)
            if (next) queueManager.playNext(file) else queueManager.addToQueue(file)
        }
    }

    fun playOnDemand(track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack) {
        val b = browser.value ?: return
        val file = onDemandFile(track)
        if (b.mediaItemCount == 0) {
            queueManager.addToQueue(file)
            b.seekTo(0, 0L)
        } else {
            queueManager.playNext(file)
            b.seekTo(b.currentMediaItemIndex + 1, 0L)
        }
        b.prepare()
        b.play()
    }

    /** Modo bajo demanda: añade una canción de Deezer al final de la cola o justo después de la actual. */
    fun queueOnDemand(track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack, next: Boolean) {
        val file = onDemandFile(track)
        if (next) queueManager.playNext(file) else queueManager.addToQueue(file)
    }
    fun playNext(file: AudioFile) {
        if (com.kevshupp.kevmusicplayer.data.together.TogetherController.isGuest) com.kevshupp.kevmusicplayer.data.together.TogetherController.requestQueue(file, next = true) else queueManager.playNext(file)
    }
    fun getPlayerQueue(): List<AudioFile> = queueManager.getPlayerQueue()
    fun removeFromQueue(index: Int) = queueManager.removeFromQueue(index)
    fun clearQueue() = queueManager.clearQueue()
    fun shuffleUpcomingQueue() = queueManager.shuffleUpcomingQueue()
    fun restoreUnshuffledQueue() = queueManager.restoreUnshuffledQueue()

    /** Quita de la cola las canciones que se van a borrar; si se quita la que suena, ExoPlayer pasa solo a la siguiente. */
    private fun removeFromLiveQueue(ids: Set<String>) {
        localAudioFiles.filter { it.id.toString() in ids }.forEach { com.kevshupp.kevmusicplayer.data.remote.PcRemote.deleted(it.title, it.artist) }
        val b = browser.value ?: return
        for (i in b.mediaItemCount - 1 downTo 0) {
            if (b.getMediaItemAt(i).mediaId in ids) b.removeMediaItem(i)
        }
    }

    fun deleteSong(context: android.content.Context, songId: Long) {
        viewModelScope.launch {
            try {
                val song = localAudioFiles.find { it.id == songId } ?: return@launch
                
                removeFromLiveQueue(setOf(songId.toString()))
                
                // 1. Physically delete from storage first if it's a direct file path or resolvable MediaStore DATA path
                try {
                    val uri = Uri.parse(song.uriString)
                    val path = if (uri.scheme == "file") {
                        uri.path
                    } else if (uri.scheme == "content") {
                        val projection = arrayOf(android.provider.MediaStore.Audio.Media.DATA)
                        val cursor = context.contentResolver.query(uri, projection, null, null, null)
                        val dataPath = cursor?.use {
                            if (it.moveToFirst()) {
                                val columnIndex = it.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DATA)
                                it.getString(columnIndex)
                            } else null
                        }
                        dataPath
                    } else {
                        song.uriString
                    }
                    
                    if (!path.isNullOrEmpty()) {
                        val file = java.io.File(path)
                        if (file.exists()) {
                            val deletedFile = file.delete()
                            android.util.Log.d("MediaBrowserViewModel", "Physical file deletion at $path: $deletedFile")
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 2. Delete using ContentResolver
                try {
                    val uri = Uri.parse(song.uriString)
                    context.contentResolver.delete(uri, null, null)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                
                audioDao.deleteById(songId)
                localAudioFiles.removeAll { it.id == songId }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    val tagEditorManager = com.kevshupp.kevmusicplayer.playback.managers.TagEditorManager(
        application = application,
        audioDao = audioDao,
        localAudioFiles = localAudioFiles,
        playlists = playlists,
        browser = browser,
        coroutineScope = com.kevshupp.kevmusicplayer.data.BackgroundTasks.scope,
        onUpdateSmartPlaylists = { updateSmartPlaylists() },
        onTriggerScan = { isManual -> scanFiles(isManual = isManual) }
    )

    fun updateSongMetadata(
        context: Context,
        songId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String,
        coverBytes: ByteArray? = null,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) = tagEditorManager.updateSongMetadata(
        context, songId, title, artist, album, genre, coverBytes,
        onSuccess = {
            triggerAutoSync()
            onSuccess()
        },
        onError = onError
    )

    fun updateAlbumCover(
        context: Context,
        albumName: String,
        coverBytes: ByteArray,
        targetSongIds: List<Long>? = null,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) = tagEditorManager.updateAlbumCover(
        context, albumName, coverBytes, targetSongIds,
        onSuccess = {
            triggerAutoSync()
            onSuccess()
        },
        onError = onError
    )

    fun updateAlbumMetadata(
        context: Context,
        oldAlbumName: String,
        songs: List<AudioFile>,
        newAlbumName: String,
        newArtist: String,
        onSuccess: () -> Unit
    ) = tagEditorManager.updateAlbumMetadata(
        context, oldAlbumName, songs, newAlbumName, newArtist,
        onSuccess = {
            triggerAutoSync()
            onSuccess()
        }
    )

    fun updateAlbumMetadata(
        context: Context,
        oldAlbumName: String,
        newAlbumName: String,
        newArtist: String,
        coverBytes: ByteArray? = null,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) = tagEditorManager.updateAlbumMetadata(
        context, oldAlbumName, newAlbumName, newArtist, coverBytes,
        onSuccess = {
            triggerAutoSync()
            onSuccess()
        },
        onError = onError
    )

    fun renameSongFilesToMetadata(
        context: Context,
        onProgress: (current: Int, total: Int, currentName: String) -> Unit,
        onComplete: (successCount: Int, errorCount: Int) -> Unit
    ) = tagEditorManager.renameSongFilesToMetadata(context, { c, t, n ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.progress("rename", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Renombrando archivos", "Renaming files"), c, t, n)
        onProgress(c, t, n)
    }, { ok, errors ->
        com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("rename", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("$ok renombrados · $errors fallaron", "$ok renamed · $errors failed"), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Renombrando archivos", "Renaming files"))
        onComplete(ok, errors)
    })

    fun getExcludedFolders(): List<String> {
        val prefs = getApplication<android.app.Application>().getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
        val json = prefs.getString("excluded_folders", "[]") ?: "[]"
        return try {
            val jsonArray = org.json.JSONArray(json)
            (0 until jsonArray.length()).map { jsonArray.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun setExcludedFolders(folders: List<String>) {
        val prefs = getApplication<android.app.Application>().getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
        val jsonArray = org.json.JSONArray()
        folders.forEach { jsonArray.put(it) }
        prefs.edit().putString("excluded_folders", jsonArray.toString()).apply()
        // Force manual scan to apply exclusions instantly!
        scanFiles(isManual = true)
    }

    fun getAllDeviceFolders(context: Context): List<String> {
        val list = mutableListOf<String>()
        val settingsPrefs = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
        val musicFolders = com.kevshupp.kevmusicplayer.data.MusicFolders.all(settingsPrefs)

        val projection = arrayOf(android.provider.MediaStore.Audio.Media.DATA)
        try {
            context.contentResolver.query(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val dataColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DATA)
                while (cursor.moveToNext()) {
                    val dataPath = cursor.getString(dataColumn) ?: continue
                    val file = java.io.File(dataPath)
                    val parentFile = file.parentFile
                    if (parentFile != null) {
                        val parentPath = parentFile.absolutePath
                        if (com.kevshupp.kevmusicplayer.data.MusicFolders.isInside(parentPath, musicFolders) && !list.contains(parentPath)) {
                            list.add(parentPath)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list.sorted()
    }

    suspend fun findDuplicates(context: android.content.Context): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val groups = mutableListOf<DuplicateGroup>()
        val localFilesCopy = ArrayList(localAudioFiles)
        if (localFilesCopy.isEmpty()) return@withContext emptyList()
        
        val pathMap = mutableMapOf<Long, String>()
        val sizeMap = mutableMapOf<Long, Long>()
        try {
            val projection = arrayOf(
                android.provider.MediaStore.Audio.Media._ID,
                android.provider.MediaStore.Audio.Media.DATA,
                android.provider.MediaStore.Audio.Media.SIZE
            )
            context.contentResolver.query(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val dataCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.SIZE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val data = cursor.getString(dataCol)
                    val size = cursor.getLong(sizeCol)
                    if (!data.isNullOrEmpty()) {
                        pathMap[id] = data
                        sizeMap[id] = size
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        localFilesCopy.forEach { file ->
            val path = pathMap[file.id]
            if (path != null && sizeMap[file.id] == null) {
                try {
                    val f = java.io.File(path)
                    if (f.exists()) {
                        sizeMap[file.id] = f.length()
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        val processedIds = mutableSetOf<Long>()

        fun item(file: AudioFile): DuplicateItem {
            val path = pathMap[file.id] ?: ""
            val size = sizeMap[file.id] ?: 0L
            return DuplicateItem(file, path, size, duplicateQualityLabel(path, size, file.duration))
        }

        // El original es el de mejor calidad (sin pérdida > mayor bitrate); a igualdad, el que no tiene sufijo de
        // copia, el más antiguo y la ruta más corta. Antes solo contaban estos tres y se proponía borrar el FLAC.
        fun group(files: List<AudioFile>) {
            val sorted = files.sortedWith(
                compareByDescending<AudioFile> { isLosslessPath(pathMap[it.id] ?: "") }
                    .thenByDescending { estimatedKbps(sizeMap[it.id] ?: 0L, it.duration) / 32 }
                    .thenBy { file ->
                        val name = java.io.File(pathMap[file.id] ?: "").name
                        val hasSuffix = name.contains(REGEX_SUFFIX_PARENTHESIS) ||
                                        name.contains(REGEX_SUFFIX_COPIA) ||
                                        name.contains(REGEX_SUFFIX_UNDERSCORE)
                        if (hasSuffix) 1 else 0
                    }
                    .thenBy { it.dateAdded }
                    .thenBy { (pathMap[it.id] ?: "").length }
            )
            sorted.forEach { processedIds.add(it.id) }
            groups.add(DuplicateGroup(original = item(sorted.first()), duplicates = sorted.drop(1).map(::item)))
        }

        // 1. Mismo nombre de archivo (sin extensión ni sufijos de copia) en la misma carpeta
        val folderGroups = localFilesCopy.groupBy { file ->
            val path = pathMap[file.id] ?: ""
            val parentPath = if (path.isNotEmpty()) java.io.File(path).parent ?: "" else file.folderPath
            val name = if (path.isNotEmpty()) java.io.File(path).name else file.title
            val cleanName = cleanFilename(name).lowercase()
            Pair(parentPath.lowercase(), cleanName)
        }
        folderGroups.forEach { (_, files) -> if (files.size > 1) group(files) }

        // 2. Mismo título y artista, como LibraryMatcher: sin tildes, mayúsculas ni puntuación, y sin
        // "(feat. …)", "(Remastered)", "- Live"… Dentro, solo las que duran casi lo mismo: ±3 s, o ±8 s si además
        // son del mismo álbum (la misma pista de dos ediciones o rips difiere en el silencio final: en ARIRANG de
        // BTS, Hooligan 3:02/3:06 y Aliens 2:47/2:51 no se detectaban con ±3 s)
        val norm = com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
        val remainingFiles = localFilesCopy.filter { !processedIds.contains(it.id) }
        val metaGroups = remainingFiles.groupBy { file ->
            Pair(norm.normalizeTitle(file.title), norm.normalizeTitle(file.artist))
        }

        metaGroups.forEach { (metaKey, files) ->
            val (title, artist) = metaKey
            val isUnknown = title.isBlank() || title.contains("unknown") ||
                            artist.isBlank() || artist.contains("unknown") || artist.contains("desconocido")
            if (isUnknown || files.size < 2) return@forEach
            val partitions = mutableListOf<MutableList<AudioFile>>()
            files.sortedBy { it.duration }.forEach { file ->
                val album = norm.normalizeTitle(file.album)
                val part = partitions.firstOrNull { p ->
                    val first = p.first()
                    val sameAlbum = album.isNotEmpty() && !album.contains("unknown") && norm.normalizeTitle(first.album) == album
                    Math.abs(first.duration - file.duration) <= if (sameAlbum) 8000 else 3000
                }
                if (part != null) part.add(file) else partitions.add(mutableListOf(file))
            }
            partitions.forEach { part -> if (part.size > 1) group(part) }
        }

        return@withContext groups
    }

    private fun isLosslessPath(path: String) =
        path.substringAfterLast('.', "").lowercase() in setOf("flac", "wav", "aiff", "aif", "alac", "ape", "wv")

    /** kbps medios por tamaño y duración (incluye la carátula incrustada, así que es aproximado). */
    private fun estimatedKbps(sizeBytes: Long, durationMs: Long): Long =
        if (sizeBytes <= 0 || durationMs <= 0) 0 else sizeBytes * 8 / durationMs

    /** "FLAC · 920 kbps" para mostrar en el buscador de duplicados. */
    private fun duplicateQualityLabel(path: String, sizeBytes: Long, durationMs: Long): String {
        val ext = path.substringAfterLast('.', "").uppercase()
        val kbps = estimatedKbps(sizeBytes, durationMs)
        return listOfNotNull(ext.ifBlank { null }, if (kbps > 0) "~$kbps kbps" else null).joinToString(" · ")
    }

    private fun cleanFilename(filename: String): String {
        val nameWithoutExt = filename.substringBeforeLast(".")
        return nameWithoutExt
            .replace(REGEX_CLEAN_PARENTHESIS, "")
            .replace(REGEX_CLEAN_COPIA, "")
            .replace(REGEX_CLEAN_UNDERSCORE, "")
            .trim()
    }

    /** Analiza la biblioteca con Deezer para "Normalizar biblioteca" (ver [com.kevshupp.kevmusicplayer.data.LibraryNormalizer]). */
    fun startNormalizeScan(full: Boolean) = com.kevshupp.kevmusicplayer.data.LibraryNormalizer.scan(getApplication(), ArrayList(localAudioFiles), full)

    /** Normalizar solo estas canciones (un álbum), siempre completo. */
    fun startNormalizeScan(songs: List<com.kevshupp.kevmusicplayer.data.AudioFile>) =
        com.kevshupp.kevmusicplayer.data.LibraryNormalizer.scan(getApplication(), ArrayList(songs), full = true)

    /**
     * Aplica las correcciones elegidas. Título y artista forman la clave de las listas y estadísticas en la nube
     * (`songKey`), así que al terminar se vuelven a unir con la nube: si no, el oyente de listas buscaría las
     * claves viejas, no encontraría la canción y la quitaría de sus listas.
     */
    fun applyNormalization(context: Context, proposals: List<com.kevshupp.kevmusicplayer.data.LibraryNormalizer.Proposal>, fields: Set<com.kevshupp.kevmusicplayer.data.LibraryNormalizer.Field>) {
        com.kevshupp.kevmusicplayer.data.LibraryNormalizer.apply(
            context, proposals, fields,
            onApplied = { batch ->
                withContext(Dispatchers.Main) {
                    val byId = batch.associateBy { it.id }
                    // Una sola escritura de la lista por tanda
                    val updated = localAudioFiles.map { old ->
                        byId[old.id]?.copy(lyrics = old.lyrics, translatedLyrics = old.translatedLyrics, playCount = old.playCount, lastPlayed = old.lastPlayed) ?: old
                    }
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                        updated.forEachIndexed { i, s -> if (localAudioFiles[i] !== s) localAudioFiles[i] = s }
                    }
                }
            },
            onFinished = {
                withContext(Dispatchers.Main) {
                    loadPlaylists()
                    realtimePlaylists.mergeLocalIntoCloud()
                    com.kevshupp.kevmusicplayer.data.cloud.RealtimeSongSync.mergeLocalIntoCloud(getApplication())
                    com.kevshupp.kevmusicplayer.data.LibraryNormalizer.setMergePending(getApplication(), false)
                    triggerAutoSync()
                }
            }
        )
    }

    fun deleteSongs(context: android.content.Context, songIds: List<Long>, onComplete: () -> Unit) {
        viewModelScope.launch {
            try {
                removeFromLiveQueue(songIds.map { it.toString() }.toSet())

                songIds.forEach { songId ->
                    val song = localAudioFiles.find { it.id == songId } ?: return@forEach
                    
                    var path: String? = null
                    try {
                        val uri = Uri.parse(song.uriString)
                        path = if (uri.scheme == "file") {
                            uri.path
                        } else if (uri.scheme == "content") {
                            val projection = arrayOf(android.provider.MediaStore.Audio.Media.DATA)
                            val cursor = context.contentResolver.query(uri, projection, null, null, null)
                            val dataPath = cursor?.use {
                                if (it.moveToFirst()) {
                                    val columnIndex = it.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DATA)
                                    it.getString(columnIndex)
                                } else null
                            }
                            dataPath
                        } else {
                            song.uriString
                        }
                        
                        if (!path.isNullOrEmpty()) {
                            val file = java.io.File(path)
                            if (file.exists()) {
                                file.delete()
                            }
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                            context,
                            "FileDelete",
                            "Failed to physically delete file for songId $songId (path: $path)",
                            e
                        )
                    }
                    
                    try {
                        val uri = Uri.parse(song.uriString)
                        context.contentResolver.delete(uri, null, null)
                    } catch (e: Exception) {
                        e.printStackTrace()
                        com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                            context,
                            "ContentResolverDelete",
                            "Failed to delete URI from ContentResolver for songId $songId (uri: ${song.uriString})",
                            e
                        )
                    }
                    
                    audioDao.deleteById(songId)
                    localAudioFiles.removeAll { it.id == songId }
                }
                
                withContext(Dispatchers.Main) {
                    onComplete()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError(
                    context,
                    "DeleteSongs",
                    "Bulk deletion operation failed",
                    e
                )
            }
        }
    }

    val integrityManager = com.kevshupp.kevmusicplayer.playback.managers.IntegrityCheckerManager(localAudioFiles, com.kevshupp.kevmusicplayer.data.BackgroundTasks.scope)
    val isVerifyingIntegrity get() = integrityManager.isVerifyingIntegrity
    val verifyIntegrityCurrent get() = integrityManager.verifyIntegrityCurrent
    val verifyIntegrityTotal get() = integrityManager.verifyIntegrityTotal
    val verifyIntegrityCurrentName get() = integrityManager.verifyIntegrityCurrentName

    /** Último resultado de la verificación: el aviso de «terminó» reabre el diálogo con él en vez de volver a verificar. */
    var lastIntegrityResult by mutableStateOf<List<Pair<AudioFile, String>>?>(null)

    fun verifySongsIntegrity(context: Context, onComplete: (List<Pair<AudioFile, String>>) -> Unit) =
        integrityManager.verifySongsIntegrity(context) { damaged ->
            lastIntegrityResult = damaged
            com.kevshupp.kevmusicplayer.data.BackgroundTasks.finish("integrity", com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("${damaged.size} archivos con problemas. Toca para revisarlos.", "${damaged.size} files with problems. Tap to review."), com.kevshupp.kevmusicplayer.data.BackgroundTasks.t("Verificación de integridad lista", "Integrity check done"), openTool = "integrity")
            onComplete(damaged)
        }

    override fun onCleared() {
        super.onCleared()
        realtimePlaylists.stop()
        com.kevshupp.kevmusicplayer.ui.screens.KnownSongDurations.lookup = { 0L }
        com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue.onSongSaved = null
        backupPrefsFiles.forEach { name ->
            getApplication<Application>().getSharedPreferences(name, Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(backupPrefsChangeListener)
        }
        browser.value?.release()
        browserFuture?.let { MediaBrowser.releaseFuture(it) }
        browser.value = null
    }
}

