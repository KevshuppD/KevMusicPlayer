package com.kevshupp.kevmusicplayer.ui.screens

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.kevshupp.kevmusicplayer.data.LyricsTranslator
import com.kevshupp.kevmusicplayer.ui.screens.dialogs.*
import androidx.compose.animation.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.net.Uri
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.Player
import coil.compose.SubcomposeAsyncImage
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.res.stringResource
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.activity.compose.BackHandler
import com.kevshupp.kevmusicplayer.R
import com.kevshupp.kevmusicplayer.data.LyricLine
import com.kevshupp.kevmusicplayer.data.LyricsRepository
import com.kevshupp.kevmusicplayer.data.LrcLibSearchResult
import androidx.palette.graphics.Palette
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    player: Player?,
    viewModel: MediaBrowserViewModel? = null,
    onBack: () -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val disableAnimations = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
    if (player == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp)
            )
        }
        return
    }

    val playerState = rememberPlayerState(player)

    if (playerState.mediaItemCount == 0) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp)
            )
        }
        LaunchedEffect(playerState.mediaItemCount) {
            if (playerState.mediaItemCount == 0) {
                kotlinx.coroutines.delay(200)
                if (playerState.mediaItemCount == 0) {
                    onBack()
                }
            }
        }
        return
    }
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    val settingsPrefs = remember(context) { context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE) }
    val targetLang = remember(settingsPrefs, locale) {
        val langPref = settingsPrefs.getString("language", locale.language) ?: locale.language
        if (langPref.startsWith("es")) "es" else if (langPref.startsWith("en")) "en" else langPref
    }
    val isEs = targetLang == "es"
    val rememberLyricsOpen = remember(settingsPrefs) { settingsPrefs.getBoolean("remember_lyrics_open", true) }

    var showMoreOptions by remember { mutableStateOf(false) }
    var showDevicesDialog by remember { mutableStateOf(false) }
    // Canción con colaboradores: al ir al artista se elige cuál (antes abría siempre el principal)
    var artistChoices by remember { mutableStateOf<List<String>>(emptyList()) }
    val goToArtist: (String) -> Unit = { field ->
        val files = viewModel?.localAudioFiles
        val parts = if (files == null) listOf(field)
            else com.kevshupp.kevmusicplayer.data.ArtistSplitter(files.map { it.artist }.distinct()).split(field)
        if (parts.size > 1) artistChoices = parts else { onNavigateToArtist(parts.first()); onBack() }
    }
    if (artistChoices.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { artistChoices = emptyList() },
            title = { Text(if (isEs) "Ir al artista" else "Go to artist") },
            text = {
                Column {
                    artistChoices.forEach { name ->
                        Text(
                            name, fontSize = 16.sp,
                            modifier = Modifier.fillMaxWidth().clickable {
                                artistChoices = emptyList()
                                onNavigateToArtist(name); onBack()
                            }.padding(vertical = 12.dp)
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { artistChoices = emptyList() }) { Text(if (isEs) "Cancelar" else "Cancel") } }
        )
    }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showFileInfoDialog by remember { mutableStateOf(false) }
    var showLyrics by rememberSaveable {
        mutableStateOf(if (rememberLyricsOpen) settingsPrefs.getBoolean("lyrics_view_active", false) else false)
    }

    val setLyricsVisible: (Boolean) -> Unit = { visible ->
        showLyrics = visible
        if (rememberLyricsOpen) {
            settingsPrefs.edit().putBoolean("lyrics_view_active", visible).apply()
        }
    }

    val onSkipNext = fun() {
        if (com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSkip(true)) return
        val crossfadeSeconds = settingsPrefs.getInt("crossfade_duration", 0)
        val controller = player as? androidx.media3.session.MediaController
        if (controller != null && crossfadeSeconds > 0) {
            controller.sendCustomCommand(
                androidx.media3.session.SessionCommand("ACTION_SKIP_NEXT", android.os.Bundle.EMPTY),
                android.os.Bundle.EMPTY
            )
        } else {
            player.seekToNext()
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
                player.play()
            }
        }
    }

    val onSkipPrevious = fun() {
        if (com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSkip(false)) return
        val crossfadeSeconds = settingsPrefs.getInt("crossfade_duration", 0)
        val controller = player as? androidx.media3.session.MediaController
        if (controller != null && crossfadeSeconds > 0) {
            controller.sendCustomCommand(
                androidx.media3.session.SessionCommand("ACTION_SKIP_PREV", android.os.Bundle.EMPTY),
                android.os.Bundle.EMPTY
            )
        } else {
            player.seekToPrevious()
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
                player.play()
            }
        }
    }

    var showEditLyricsDialog by remember { mutableStateOf(false) }
    var showShareClipDialog by remember { mutableStateOf(false) }
    var showClipHistory by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showTagEditorDialog by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showTogetherDialog by remember { mutableStateOf(false) }
    val togetherState by com.kevshupp.kevmusicplayer.data.together.TogetherController.state.collectAsState()
    val castState by com.kevshupp.kevmusicplayer.data.cast.CastController.state.collectAsState()
    val castAppContext = androidx.compose.ui.platform.LocalContext.current
    val castEnabled by remember { com.kevshupp.kevmusicplayer.data.cast.CastController.enabled(castAppContext) }.collectAsState()
    val togetherEnabled by remember { com.kevshupp.kevmusicplayer.data.together.TogetherController.enabled(castAppContext) }.collectAsState()
    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var showSaveQueueDialog by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var editLyricsText by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var isSearchingOnline by remember { mutableStateOf(false) }
    var isAutoSearchingLyrics by remember { mutableStateOf(false) }

    var showSearchLyricsDialog by remember { mutableStateOf(false) }
    var searchArtist by remember { mutableStateOf("") }
    var searchTitle by remember { mutableStateOf("") }
    var searchStatusMessage by remember { mutableStateOf("") }
    var searchLyricsResults by remember { mutableStateOf<List<LrcLibSearchResult>>(emptyList()) }

    BackHandler(enabled = showLyrics) {
        setLyricsVisible(false)
    }

    val currentSongFile = remember(playerState.currentSong?.mediaId) {
        derivedStateOf {
            viewModel?.songWithLyrics(playerState.currentSong?.mediaId)
        }
    }.value
    val lyricsText = currentSongFile?.lyrics
    val lyricLines = remember(lyricsText) { LyricsRepository.parseLrc(lyricsText) }
    var translatedLyricLines by remember { mutableStateOf<Map<Long, String>?>(null) }
    var isTranslating by remember { mutableStateOf(false) }
    var showTranslation by remember { mutableStateOf(true) }

    var lastSongId by remember { mutableStateOf<Long?>(null) }
    var lastLyricsText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentSongFile?.id, lyricsText, currentSongFile?.translatedLyrics) {
        val songId = currentSongFile?.id
        val cached = currentSongFile?.translatedLyrics
        if (songId != lastSongId || lyricsText != lastLyricsText) {
            lastSongId = songId
            lastLyricsText = lyricsText
            translatedLyricLines = if (!cached.isNullOrBlank()) {
                LyricsRepository.deserializeTranslations(cached)
            } else {
                null
            }
            showTranslation = true
        } else {
            if (!cached.isNullOrBlank()) {
                translatedLyricLines = LyricsRepository.deserializeTranslations(cached)
            }
        }
    }

    LaunchedEffect(playerState.currentSong?.mediaId, currentSongFile?.id) {
        val songId = playerState.currentSong?.mediaId
        if (songId != null && currentSongFile != null) {
            // Lyrics are loaded on demand: wait for this song's stored lyrics before deciding to search online,
            // so a saved lyric is never replaced by an automatic download
            val storedLyrics = if (viewModel != null) {
                viewModel.ensureLyricsLoaded(currentSongFile.id).lyrics
            } else {
                currentSongFile.lyrics
            }
            val hasLyrics = !storedLyrics.isNullOrBlank()
            if (!hasLyrics) {
                isAutoSearchingLyrics = true
                kotlinx.coroutines.delay(600)
                try {
                    val fetched = LyricsRepository.fetchLyricsFromLrcLib(currentSongFile.artist, currentSongFile.title)
                    val stillMissing = viewModel?.loadedLyrics?.get(currentSongFile.id)?.lyrics.isNullOrBlank()
                    if (!fetched.isNullOrEmpty() && stillMissing) {
                        viewModel?.updateSongLyrics(currentSongFile.id, fetched)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    isAutoSearchingLyrics = false
                }
            }
        }
    }
    
    var isVisualizerEnabled by remember {
        mutableStateOf(settingsPrefs.getBoolean("show_visualizer", false))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        onResult = { isGranted ->
            if (isGranted) {
                isVisualizerEnabled = true
                settingsPrefs.edit().putBoolean("show_visualizer", true).apply()
            } else {
                isVisualizerEnabled = true
                settingsPrefs.edit().putBoolean("show_visualizer", true).apply()
                android.widget.Toast.makeText(
                    context,
                    if (targetLang == "es") "Visualizador en modo simulación (sin permiso de audio)" else "Visualizer in simulation mode (no audio permission)",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    )

    var heartPosition by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var showHeartAnimation by remember { mutableStateOf(false) }

    val currentSongUriString = remember(playerState.currentSong?.mediaId) {
        val mediaId = playerState.currentSong?.mediaId
        if (mediaId != null) "content://media/external/audio/media/$mediaId" else null
    }

    // Las temporales (bajo demanda) no están en la biblioteca, pero sí pueden ser favoritas
    val favoriteId = currentSongFile?.id ?: playerState.currentSong?.mediaId?.toLongOrNull()?.takeIf { it < 0 }
        ?.let { com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.localIdFor(context, -it) ?: it }

    val isFavorite = remember(favoriteId, viewModel?.playlists?.get("Favoritos")) {
        val favList = viewModel?.playlists?.get("Favoritos") ?: emptyList()
        val songId = favoriteId
        songId != null && favList.any { it.id == songId }
    }

    val hasAudioPermission = remember(isVisualizerEnabled) {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    val playbackPrefs = remember(context) { context.getSharedPreferences("playback_prefs", android.content.Context.MODE_PRIVATE) }
    val audioSessionId by produceState(initialValue = 0, key1 = playerState.isPlaying) {
        value = playbackPrefs.getInt("audio_session_id", 0)
    }

    var fftData by remember { mutableStateOf(FloatArray(20) { 0f }) }

    // Real Visualizer binding
    if (isVisualizerEnabled && hasAudioPermission && audioSessionId != 0 && playerState.isPlaying) {
        DisposableEffect(audioSessionId) {
            val visualizer = try {
                android.media.audiofx.Visualizer(audioSessionId).apply {
                    captureSize = 128
                    setDataCaptureListener(object : android.media.audiofx.Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(v: android.media.audiofx.Visualizer?, waveform: ByteArray?, rate: Int) {}
                        override fun onFftDataCapture(v: android.media.audiofx.Visualizer?, fft: ByteArray?, rate: Int) {
                            if (fft != null) {
                                val magnitudes = FloatArray(20)
                                val size = minOf(fft.size / 2, magnitudes.size)
                                for (i in 0 until size) {
                                    val r = fft[2 * i].toFloat()
                                    val im = fft[2 * i + 1].toFloat()
                                    val mag = Math.hypot(r.toDouble(), im.toDouble()).toFloat()
                                    magnitudes[i] = mag
                                }
                                fftData = magnitudes
                            }
                        }
                    }, android.media.audiofx.Visualizer.getMaxCaptureRate() / 2, false, true)
                    enabled = true
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
            onDispose {
                try {
                    visualizer?.enabled = false
                    visualizer?.release()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    // Simulated visualizer wave fallback
    if (!isVisualizerEnabled || !hasAudioPermission || audioSessionId == 0 || !playerState.isPlaying) {
        LaunchedEffect(playerState.isPlaying, isVisualizerEnabled) {
            if (isVisualizerEnabled && playerState.isPlaying) {
                while (true) {
                    val t = System.currentTimeMillis() / 250.0
                    fftData = FloatArray(20) { index ->
                        val base = Math.sin(t + index * 0.4).toFloat() * 0.4f + 0.5f
                        val noise = (Math.random().toFloat() * 0.2f)
                        (base + noise).coerceIn(0.1f, 1.0f) * 70f
                    }
                    kotlinx.coroutines.delay(50)
                }
            } else {
                fftData = FloatArray(20) { 3f }
            }
        }
    }
    val fileInfo by produceState(initialValue = Pair("MP3", "320 kbps"), key1 = playerState.currentSong?.mediaId) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            getAudioFileInfo(context, currentSongUriString)
        }
    }

    val metadata = playerState.currentSong?.mediaMetadata
    val title = metadata?.title?.toString() ?: "Kev Music Player"
    val artist = metadata?.artist?.toString() ?: "Select a song"
    
    // Custom controls state
    // Solo aleatorio y repetir del PC: leer todo lo suyo aquí redibujaba la pantalla entera cada pocos segundos
    val pcModes by remember {
        com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.pcPlayback.map { pc -> pc?.let { it.shuffle to it.repeat } }.distinctUntilChanged()
    }.collectAsState(com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.pcPlayback.value?.let { it.shuffle to it.repeat })
    val shuffleEnabled = playerState.shuffleModeEnabled
    var repeatMode by remember(playerState.currentSong) {
        mutableStateOf(player.repeatMode)
    }

    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val background = MaterialTheme.colorScheme.background

    // Load album art bytes for Palette extraction
    val artBytes = rememberAlbumArt(currentSongUriString)
    val dominantColor = rememberDominantColor(artBytes)
    val animatedColor = if (disableAnimations) dominantColor else animateColorAsState(
        targetValue = dominantColor,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 1000),
        label = "DominantColor"
    ).value

    var glowEnabled by remember { mutableStateOf(settingsPrefs.getBoolean("ambient_glow_enabled", true)) }
    var glowIntensity by remember { mutableStateOf(settingsPrefs.getString("ambient_glow_intensity", "normal") ?: "normal") }

    val prefsListener = remember {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                "ambient_glow_enabled" -> glowEnabled = prefs.getBoolean("ambient_glow_enabled", true)
                "ambient_glow_intensity" -> glowIntensity = prefs.getString("ambient_glow_intensity", "normal") ?: "normal"
                "show_visualizer" -> isVisualizerEnabled = prefs.getBoolean("show_visualizer", false)
            }
        }
    }
    DisposableEffect(settingsPrefs) {
        settingsPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
        onDispose {
            settingsPrefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        }
    }

    // Dynamic background gradient based on the animated extracted cover color
    val backgroundBrush = remember(animatedColor, background, glowEnabled, glowIntensity) {
        if (glowEnabled) {
            val alphaVal = if (glowIntensity == "strong") 0.85f else 0.35f
            Brush.verticalGradient(
                colors = listOf(
                    animatedColor.copy(alpha = alphaVal),
                    background
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    background,
                    background
                )
            )
        }
    }

    // Curated gradient pairs for the massive artwork card
    val artGradient = remember(title) {
        getGradientForString(title)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
    ) {
        val pulseScale = if (glowEnabled && !disableAnimations) {
            val infiniteTransition = rememberInfiniteTransition(label = "pulse")
            val scale by infiniteTransition.animateFloat(
                initialValue = 0.85f,
                targetValue = 1.15f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 4000, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "pulseScale"
            )
            scale
        } else 1f

        if (glowEnabled) {
            val pulseAlpha = if (glowIntensity == "strong") 0.85f else 0.45f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        scaleX = pulseScale
                        scaleY = pulseScale
                        alpha = 0.5f
                        translationY = -120f
                    }
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                animatedColor.copy(alpha = pulseAlpha),
                                Color.Transparent
                            )
                        )
                    )
            )
        }

        suspend fun translateLyrics(isAuto: Boolean = false) {
            val getLocalized: (String, String) -> String = { es, en ->
                if (targetLang == "es") es else en
            }
            if (lyricLines.isEmpty()) return
            isTranslating = true
            try {
                // Por idioma de cada fragmento (canciones en coreano + inglés, etc.); ver LyricsTranslator
                val results = LyricsTranslator.translate(lyricLines.map { it.timeMs to it.text }, targetLang)
                translatedLyricLines = results
                showTranslation = true
                // También se guarda vacía ("{}"): la letra ya está en tu idioma y la traducción automática no
                // vuelve a intentarlo en cada reproducción
                if (currentSongFile != null && viewModel != null) {
                    viewModel.updateSongTranslatedLyrics(currentSongFile.id, LyricsRepository.serializeTranslations(results))
                }
                if (results.isEmpty() && !isAuto) {
                    android.widget.Toast.makeText(
                        context,
                        getLocalized("La letra ya está en tu idioma", "The lyrics are already in your language"),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.kevshupp.kevmusicplayer.data.TelemetryLogger.logError("Translation", "Lyrics translation failed", e)
                if (!isAuto) {
                    android.widget.Toast.makeText(
                        context,
                        getLocalized("Error de red al traducir letras", "Network error while translating lyrics"),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                isTranslating = false
            }
        }

        val autoTranslateEnabled = remember(settingsPrefs) { settingsPrefs.getBoolean("auto_translate", false) }

        LaunchedEffect(currentSongFile?.id, lyricLines, autoTranslateEnabled) {
            val cachedTranslation = currentSongFile?.translatedLyrics
            val lyrics = currentSongFile?.lyrics
            if (autoTranslateEnabled && cachedTranslation.isNullOrBlank() && !lyrics.isNullOrBlank() && !isTranslating) {
                translateLyrics(true)
            }
        }




        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.3f)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Collapse",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }

                // Arriba, de qué álbum viene la canción (sin álbum conocido, el rótulo de siempre)
                val headerAlbum = currentSongFile?.album?.takeIf { it.isNotBlank() && !it.contains("unknown", ignoreCase = true) && it != "<unknown>" }
                // Si la canción salió de una lista o mezcla, se muestra eso en lugar del álbum
                val source = viewModel?.playSource?.takeIf { playerState.currentSong?.mediaId in it.ids }
                val headerName = source?.title ?: headerAlbum
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = when {
                            source?.key?.startsWith("mix:") == true -> if (isEs) "DESDE LA MEZCLA" else "FROM THE MIX"
                            source != null -> if (isEs) "DESDE LA LISTA" else "FROM THE PLAYLIST"
                            headerAlbum != null -> if (isEs) "DEL ÁLBUM" else "FROM THE ALBUM"
                            else -> if (isEs) "REPRODUCIENDO" else "NOW PLAYING"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = if (headerName != null) 10.sp else 12.sp,
                        letterSpacing = 2.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (headerName != null) {
                        Text(
                            text = headerName,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }

                // Spacer to keep NOW PLAYING text perfectly centered without right-side top bar buttons
                Spacer(modifier = Modifier.size(48.dp))
            }

            AnimatedContent(
                targetState = showLyrics,
                transitionSpec = {
                    if (disableAnimations) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(animationSpec = tween(400)) + scaleIn(initialScale = 0.95f, animationSpec = tween(400)) togetherWith
                        fadeOut(animationSpec = tween(300)) + scaleOut(targetScale = 0.95f, animationSpec = tween(300))
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                label = "LyricsTransition"
            ) { targetShowLyrics ->
                if (targetShowLyrics) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 12.dp)
                    ) {
                        ScrollingLyricsView(
                            lyricLines = lyricLines,
                            positionMs = playerState.position,
                            songTitle = title,
                            songArtist = artist,
                            translatedLines = if (showTranslation) translatedLyricLines else null,
                            isTranslating = isTranslating,
                            onTranslateClick = {
                                if (!translatedLyricLines.isNullOrEmpty()) {
                                    showTranslation = !showTranslation
                                } else {
                                    scope.launch {
                                        translateLyrics()
                                        showTranslation = true
                                    }
                                }
                            },
                            onTranslateLongClick = {
                                scope.launch {
                                    translateLyrics()
                                    showTranslation = true
                                }
                            },
                            onLineClick = { timeMs -> if (!com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSeek(timeMs)) player.seekTo(timeMs) },
                            onEditClick = {
                                editLyricsText = lyricsText ?: ""
                                showEditLyricsDialog = true
                            },
                            onSearchOnlineClick = {
                                if (currentSongFile != null) {
                                    searchArtist = currentSongFile.artist
                                    searchTitle = currentSongFile.title
                                    searchStatusMessage = ""
                                    searchLyricsResults = emptyList()
                                    showSearchLyricsDialog = true
                                }
                            },
                            isSearchingOnline = isSearchingOnline || isAutoSearchingLyrics,
                            isInstrumental = currentSongFile?.lyrics == "[[Instrumental]]",
                            onMarkInstrumentalClick = {
                                if (currentSongFile != null) {
                                    viewModel?.updateSongLyrics(currentSongFile.id, "[[Instrumental]]")
                                }
                            },
                            onSwipeLeft = { onSkipNext() },
                            onSwipeRight = { onSkipPrevious() },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val currentMediaItemIndex = playerState.currentMediaItemIndex
                        val pagerState = rememberPagerState(
                            initialPage = currentMediaItemIndex,
                            pageCount = { playerState.mediaItemCount }
                        )

                        LaunchedEffect(currentMediaItemIndex) {
                            if (currentMediaItemIndex in 0 until playerState.mediaItemCount && pagerState.currentPage != currentMediaItemIndex) {
                                pagerState.scrollToPage(currentMediaItemIndex)
                            }
                        }

                        // Swiping the cover changes the song. The page changes while the finger is still moving,
                        // so the seek has to wait for the scroll to settle; and only a user drag counts, so the
                        // pager following the player (auto-advance, new queue) never seeks back.
                        var userSwipedPager by remember { mutableStateOf(false) }
                        LaunchedEffect(pagerState) {
                            pagerState.interactionSource.interactions.collect { interaction ->
                                if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start) {
                                    userSwipedPager = true
                                }
                            }
                        }
                        LaunchedEffect(pagerState, player) {
                            androidx.compose.runtime.snapshotFlow { pagerState.isScrollInProgress }.collect { scrolling ->
                                if (!scrolling && userSwipedPager) {
                                    userSwipedPager = false
                                    val page = pagerState.currentPage
                                    if (page != player.currentMediaItemIndex && page in 0 until player.mediaItemCount) {
                                        player.seekTo(page, 0)
                                        if (player.playbackState == Player.STATE_IDLE) {
                                            player.prepare()
                                        }
                                        player.play()
                                    }
                                }
                            }
                        }

                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = 1,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) { page ->
                            val pageSong = remember(page, playerState.currentSong, playerState.playlistVersion) {
                                if (page in 0 until playerState.mediaItemCount) player.getMediaItemAt(page) else null
                            }
                            val pageSongFile = remember(pageSong?.mediaId) {
                                derivedStateOf {
                                    viewModel?.localAudioFiles?.find { it.id.toString() == pageSong?.mediaId }
                                }
                            }.value
                            val pageFavoriteId = pageSongFile?.id ?: pageSong?.mediaId?.toLongOrNull()?.takeIf { it < 0 }
        ?.let { com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.localIdFor(context, -it) ?: it }
                            val pageTitle = pageSong?.mediaMetadata?.title?.toString() ?: "Unknown Title"
                            val pageArtist = pageSong?.mediaMetadata?.artist?.toString() ?: "Unknown Artist"
                            val pageUriString = remember(pageSong?.mediaId) {
                                if (pageSong?.mediaId != null) "content://media/external/audio/media/${pageSong.mediaId}" else null
                            }
                            val pageIsFavorite = remember(pageFavoriteId, viewModel?.playlists?.get("Favoritos")) {
                                val favList = viewModel?.playlists?.get("Favoritos") ?: emptyList()
                                val songId = pageFavoriteId
                                songId != null && favList.any { it.id == songId }
                            }
                            val pageFileInfo by produceState(initialValue = Pair("MP3", "320 kbps"), key1 = pageSong?.mediaId) {
                                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    getAudioFileInfo(context, pageUriString)
                                }
                            }
                            val pageArtGradient = remember(pageTitle) {
                                getGradientForString(pageTitle)
                            }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(pageSong?.mediaId) {
                                        detectTapGestures(
                                            onDoubleTap = { offset ->
                                                if (pageFavoriteId != null && viewModel != null) {
                                                    val favExists = viewModel.playlists.containsKey("Favoritos")
                                                    if (!favExists) {
                                                        viewModel.createPlaylist("Favoritos")
                                                    }
                                                    if (pageIsFavorite) {
                                                        viewModel.removeSongFromPlaylist("Favoritos", pageFavoriteId)
                                                    } else {
                                                        viewModel.addSongToPlaylist("Favoritos", pageFavoriteId)
                                                    }
                                                }
                                                heartPosition = offset
                                                showHeartAnimation = true
                                            }
                                        )
                                    }
                                    .pointerInput(pageSong?.mediaId) {
                                        var totalY = 0f
                                        detectVerticalDragGestures(
                                            onDragStart = { totalY = 0f },
                                            onDragEnd = {
                                                if (totalY < -100f) {
                                                    setLyricsVisible(true)
                                                } else if (totalY > 100f) {
                                                    onBack()
                                                }
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                change.consume()
                                                totalY += dragAmount
                                            }
                                        )
                                    }
                            ) {
                                Spacer(modifier = Modifier.weight(0.2f))

                                val isArtRounded = com.kevshupp.kevmusicplayer.ui.theme.LocalSongImageRounded.current
                                val artShape = if (isArtRounded) RoundedCornerShape(28.dp) else androidx.compose.ui.graphics.RectangleShape

                                // Premium Album Art Container with rich shadow and organic roundings
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.9f)
                                        .aspectRatio(1f)
                                        .shadow(
                                            elevation = 16.dp,
                                            shape = artShape,
                                            clip = true,
                                            ambientColor = Color.Black.copy(alpha = 0.35f),
                                            spotColor = Color.Black.copy(alpha = 0.45f)
                                        )
                                        .clip(artShape)
                                        .background(pageArtGradient),
                                    contentAlignment = Alignment.Center
                                ) {
                                        val pageArtBytes = rememberAlbumArt(pageUriString)
                                        if (disableAnimations) {
                                            if (pageArtBytes != null) {
                                                Image(
                                                    bitmap = pageArtBytes.asImageBitmap(),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize(0.92f)
                                                        .clip(CircleShape)
                                                        .background(Color.Black.copy(alpha = 0.08f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.MusicNote),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(110.dp),
                                                        tint = Color.White.copy(alpha = 0.95f)
                                                    )
                                                }
                                            }
                                        } else {
                                            androidx.compose.animation.Crossfade(
                                                targetState = pageArtBytes,
                                                animationSpec = androidx.compose.animation.core.tween(durationMillis = 200),
                                                label = "PageAlbumArtCrossfade"
                                            ) { bitmap ->
                                                if (bitmap != null) {
                                                    Image(
                                                        bitmap = bitmap.asImageBitmap(),
                                                        contentDescription = null,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                } else {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize(0.92f)
                                                            .clip(CircleShape)
                                                            .background(Color.Black.copy(alpha = 0.08f)),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.MusicNote),
                                                            contentDescription = null,
                                                            modifier = Modifier.size(110.dp),
                                                            tint = Color.White.copy(alpha = 0.95f)
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        if (showHeartAnimation && page == pagerState.currentPage) {
                                            LaunchedEffect(showHeartAnimation) {
                                                if (showHeartAnimation) {
                                                    kotlinx.coroutines.delay(800)
                                                    showHeartAnimation = false
                                                }
                                            }

                                            val scale = if (disableAnimations) {
                                                if (showHeartAnimation) 1.5f else 0f
                                            } else {
                                                val animScale by animateFloatAsState(
                                                    targetValue = if (showHeartAnimation) 1.5f else 0f,
                                                    animationSpec = androidx.compose.animation.core.spring(
                                                        dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                                                        stiffness = androidx.compose.animation.core.Spring.StiffnessLow
                                                    ),
                                                    label = "heartScale"
                                                )
                                                animScale
                                            }

                                            val hPos = heartPosition ?: androidx.compose.ui.geometry.Offset.Zero
                                            Icon(
                                                imageVector = if (pageIsFavorite) com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.Favorite) else com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.FavoriteBorder),
                                                contentDescription = null,
                                                tint = if (pageIsFavorite) Color.Red else Color.White.copy(alpha = 0.8f),
                                                modifier = Modifier
                                                    .offset {
                                                        androidx.compose.ui.unit.IntOffset(
                                                            (hPos.x - 48.dp.toPx()).toInt(),
                                                            (hPos.y - 48.dp.toPx()).toInt()
                                                        )
                                                    }
                                                    .size(96.dp)
                                                    .graphicsLayer {
                                                        scaleX = scale
                                                        scaleY = scale
                                                        alpha = (1f - (scale - 1f).coerceIn(0f, 1f))
                                                    }
                                            )
                                        }
                                    }

                                if (isVisualizerEnabled) {
                                    val waveColor = animatedColor
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(60.dp)
                                            .padding(vertical = 8.dp)
                                            .clickable {
                                                isVisualizerEnabled = false
                                                settingsPrefs.edit().putBoolean("show_visualizer", false).apply()
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        FFTVisualizer(
                                            fftData = fftData,
                                            hasAudioPermission = hasAudioPermission,
                                            audioSessionId = audioSessionId,
                                            waveColor = waveColor,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Spacer(
                                        modifier = Modifier
                                            .weight(0.3f)
                                            .clickable {
                                                val recordPermission = android.Manifest.permission.RECORD_AUDIO
                                                val hasPermission = androidx.core.content.ContextCompat.checkSelfPermission(
                                                    context,
                                                    recordPermission
                                                ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                                                if (!hasPermission) {
                                                    permissionLauncher.launch(recordPermission)
                                                } else {
                                                    isVisualizerEnabled = true
                                                    settingsPrefs.edit().putBoolean("show_visualizer", true).apply()
                                                }
                                            }
                                    )
                                }

                                // Title and Artist with clean spacing
                                 Column(
                                     horizontalAlignment = Alignment.CenterHorizontally,
                                     modifier = Modifier.fillMaxWidth()
                                 ) {
                                     Text(
                                         text = pageTitle,
                                         style = MaterialTheme.typography.headlineMedium.copy(
                                             fontWeight = FontWeight.Black,
                                             letterSpacing = (-0.5).sp
                                         ),
                                         maxLines = 1,
                                         overflow = TextOverflow.Ellipsis,
                                         textAlign = TextAlign.Center,
                                         color = MaterialTheme.colorScheme.onBackground
                                     )

                                     Spacer(modifier = Modifier.height(4.dp))

                                     Text(
                                         text = pageArtist,
                                         style = MaterialTheme.typography.titleMedium.copy(
                                             fontWeight = FontWeight.Medium
                                         ),
                                         color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                         maxLines = 1,
                                         overflow = TextOverflow.Ellipsis,
                                         textAlign = TextAlign.Center,
                                         modifier = Modifier.clickable {
                                             if (pageArtist != "Unknown Artist" && pageArtist.isNotBlank()) {
                                                 goToArtist(pageArtist)
                                             }
                                         }
                                     )
                                 }

                                 Spacer(modifier = Modifier.weight(0.15f))

                                 // Playback Controls Row (Repeat | Prev | Play/Pause | Next | Shuffle)
                                 Row(
                                     modifier = Modifier.fillMaxWidth(),
                                     horizontalArrangement = Arrangement.SpaceEvenly,
                                     verticalAlignment = Alignment.CenterVertically
                                 ) {
                                     // Repeat Button (Far Left)
                                     IconButton(
                                         onClick = {
                                             val nextMode = when (pcModes?.second ?: repeatMode) {
                                                 Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                                 Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                                 else -> Player.REPEAT_MODE_OFF
                                             }
                                             if (!com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptRepeat(nextMode)) {
                                                 repeatMode = nextMode
                                                 player.repeatMode = nextMode
                                             }
                                         },
                                         modifier = Modifier.size(44.dp)
                                     ) {
                                         val shownRepeat = pcModes?.second ?: repeatMode
                                         val repeatIcon = when (shownRepeat) {
                                             Player.REPEAT_MODE_ONE -> com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.RepeatOne)
                                             else -> com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.Repeat)
                                         }
                                         val isRepeatActive = shownRepeat != Player.REPEAT_MODE_OFF
                                         Icon(
                                             imageVector = repeatIcon,
                                             contentDescription = "Repeat",
                                             tint = if (isRepeatActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                             modifier = Modifier.size(24.dp)
                                         )
                                     }

                                     // Previous Button
                                     IconButton(
                                         onClick = { onSkipPrevious() },
                                         modifier = Modifier.size(54.dp)
                                     ) {
                                         Icon(
                                             imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.SkipPrevious),
                                             contentDescription = "Previous",
                                             tint = MaterialTheme.colorScheme.onBackground,
                                             modifier = Modifier.size(34.dp)
                                         )
                                     }

                                     // Play / Pause Fab circle (con Pixel Retro, color plano de la paleta, sin degradado)
                                     val pixelPalette = com.kevshupp.kevmusicplayer.ui.theme.LocalPixelPalette.current
                                     Box(
                                         modifier = Modifier
                                             .size(72.dp)
                                             .clip(CircleShape)
                                             .background(
                                                 if (pixelPalette != null) androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary)
                                                 else Brush.linearGradient(
                                                     colors = listOf(
                                                         MaterialTheme.colorScheme.primary,
                                                         MaterialTheme.colorScheme.secondary
                                                     )
                                                 )
                                             )
                                             .clickable {
                                                 if (com.kevshupp.kevmusicplayer.data.cast.CastController.interceptToggle() || com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptToggle()) return@clickable
                                                 if (playerState.isPlaying) {
                                                     player.pause()
                                                 } else {
                                                     if (player.playbackState == Player.STATE_IDLE) {
                                                         player.prepare()
                                                     }
                                                     player.play()
                                                 }
                                             },
                                         contentAlignment = Alignment.Center
                                     ) {
                                         Icon(
                                             imageVector = if (playerState.isPlaying) com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.Pause) else com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.PlayArrow),
                                             contentDescription = "Play/Pause",
                                             tint = if (pixelPalette != null) MaterialTheme.colorScheme.onPrimary else Color.White,
                                             modifier = Modifier.size(38.dp)
                                         )
                                     }

                                     // Next Button: sin canción siguiente no se muestra (el hueco mantiene el resto en su sitio)
                                     if (playerState.hasNext) {
                                         IconButton(
                                             onClick = { onSkipNext() },
                                             modifier = Modifier.size(54.dp)
                                         ) {
                                             Icon(
                                                 imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.SkipNext),
                                                 contentDescription = "Next",
                                                 tint = MaterialTheme.colorScheme.onBackground,
                                                 modifier = Modifier.size(34.dp)
                                             )
                                         }
                                     } else {
                                         Spacer(Modifier.size(54.dp))
                                     }

                                      // Shuffle Button (Far Right)
                                      val isShuffle = pcModes?.first ?: viewModel?.isShuffleActive?.value ?: shuffleEnabled
                                      IconButton(
                                          onClick = {
                                              if (viewModel != null) {
                                                  viewModel.toggleShuffle()
                                              } else {
                                                  player.shuffleModeEnabled = !shuffleEnabled
                                              }
                                          },
                                          modifier = Modifier.size(44.dp)
                                      ) {
                                          Icon(
                                              imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.Shuffle),
                                              contentDescription = "Shuffle",
                                              tint = if (isShuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                              modifier = Modifier.size(24.dp)
                                          )
                                      }
                                 }

                                 Spacer(modifier = Modifier.weight(0.15f))
                             }
                         }
                     }
                 }
             }

             // Seeking Slider & Times
             Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                 var sliderPosition by remember { mutableFloatStateOf(0f) }
                 var isDragging by remember { mutableStateOf(false) }

                 LaunchedEffect(playerState.position, isDragging) {
                     if (!isDragging) {
                         sliderPosition = if (playerState.duration > 0) {
                             playerState.position.toFloat() / playerState.duration.toFloat()
                         } else {
                             0f
                         }
                     }
                 }

                 Slider(
                     value = sliderPosition,
                     onValueChange = {
                         isDragging = true
                         sliderPosition = it
                     },
                     onValueChangeFinished = {
                         isDragging = false
                         if (playerState.duration > 0) {
                             val newPos = (sliderPosition * playerState.duration).toLong()
                             if (!com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptSeek(newPos)) player.seekTo(newPos)
                         }
                     },
                     colors = SliderDefaults.colors(
                         activeTrackColor = MaterialTheme.colorScheme.primary,
                         inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f),
                         thumbColor = MaterialTheme.colorScheme.primary
                     ),
                     modifier = Modifier.fillMaxWidth()
                 )

                 Row(
                     modifier = Modifier
                         .fillMaxWidth()
                         .padding(horizontal = 4.dp),
                     horizontalArrangement = Arrangement.SpaceBetween
                 ) {
                     Text(
                         text = formatDuration(playerState.position),
                         fontSize = 12.sp,
                         fontWeight = FontWeight.Bold,
                         color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                     )
                     Text(
                         text = formatDuration(playerState.duration),
                         fontSize = 12.sp,
                         fontWeight = FontWeight.Bold,
                         color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                     )
                 }

                 Spacer(modifier = Modifier.height(10.dp))

                 // Audio Format Info (MP3 · 320 kb/s · 44.1 kHz)
                 val context = LocalContext.current
                 val pageFileInfo by produceState(initialValue = Pair("MP3", "320 kbps"), key1 = playerState.currentSong?.mediaId) {
                     value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                         getAudioFileInfo(context, currentSongUriString)
                     }
                 }
                 val es = context.resources.configuration.locales[0].language == "es"
                 // Bajo demanda sin copia en la biblioteca: se marca como temporal y se puede guardar
                 val temporaryId = playerState.currentSong?.mediaId?.toLongOrNull()?.takeIf { it < 0 }?.let { -it }
                 val saveStatuses by com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.statuses.collectAsState()
                 val queueStatuses by com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue.statuses.collectAsState()
                 val saved = temporaryId != null && com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.localIdFor(context, temporaryId) != null
                 val format = if (temporaryId == null) "${pageFileInfo.first} · ${pageFileInfo.second}" else {
                     // Lo leído por uri no vale para una temporal: el formato sale del archivo ya descargado
                     val extension = com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.readyFile(context, temporaryId)?.extension?.uppercase()
                     listOfNotNull(extension, if (saved) { if (es) "Guardada" else "Saved" } else { if (es) "Temporal" else "Temporary" }).joinToString(" · ")
                 }
                 Text(
                     text = format,
                     style = MaterialTheme.typography.labelSmall.copy(
                         fontWeight = FontWeight.Bold,
                         letterSpacing = 0.8.sp
                     ),
                     color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
                     textAlign = TextAlign.Center,
                     modifier = Modifier.fillMaxWidth()
                 )
                 if (temporaryId != null && !saved) {
                     val status = queueStatuses[temporaryId]
                     // Desde la caché el avance va en OnDemandTracks; si aún no estaba, en la cola de descargas
                     val saving = saveStatuses[temporaryId] is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Downloading ||
                         (status != null && status !is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Failed &&
                             status !is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Done)
                     TextButton(
                         enabled = !saving,
                         onClick = {
                             com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.track(context, temporaryId)
                                 ?.let { com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.saveToLibrary(context, it) }
                         }
                     ) {
                         Text(
                             if (saving) (if (es) "Guardando…" else "Saving…") else (if (es) "Guardar en el teléfono" else "Save to phone"),
                             fontSize = 12.sp, fontWeight = FontWeight.Bold
                         )
                     }
                 }
             }

             Spacer(modifier = Modifier.height(18.dp))

             if (showTogetherDialog) {
                 com.kevshupp.kevmusicplayer.ui.screens.dialogs.TogetherDialog(onDismiss = { showTogetherDialog = false })
             }

             if (showDevicesDialog) {
                 com.kevshupp.kevmusicplayer.ui.screens.dialogs.DevicesDialog(
                     castEnabled = castEnabled,
                     togetherVisible = togetherEnabled || togetherState.active,
                     queue = { com.kevshupp.kevmusicplayer.ui.screens.dialogs.castQueue(context, player, viewModel?.audioFileMap) },
                     onCastStarted = { player.pause() },
                     onOpenTogether = { showDevicesDialog = false; showTogetherDialog = true },
                     onDismiss = { showDevicesDialog = false }
                 )
             }

             // Canción bajo demanda que está cargando o falló: cancelar / reintentar sin tener que ir a la búsqueda
             val odId = playerState.currentSong?.mediaId?.toLongOrNull()?.takeIf { it < 0 }?.let { -it }
             if (odId != null) {
                 val odStatus by com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.statuses.collectAsState()
                 val st = odStatus[odId]
                 val busy = st == com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Queued ||
                     st == com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Requesting ||
                     st is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Downloading
                 val failed = st is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Failed
                 if (busy || failed) {
                     Row(
                         modifier = Modifier
                             .fillMaxWidth()
                             .padding(horizontal = 24.dp, vertical = 6.dp)
                             .clip(RoundedCornerShape(16.dp))
                             .background((if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = 0.15f))
                             .padding(start = 14.dp, end = 4.dp),
                         verticalAlignment = Alignment.CenterVertically
                     ) {
                         Text(
                             if (failed) (st as com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Failed).reason
                             else "Pidiendo la canción al bot…",
                             modifier = Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                             color = MaterialTheme.colorScheme.onBackground
                         )
                         TextButton(onClick = {
                             if (failed) com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.retry(context, odId)
                             else com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.cancel(odId)
                         }) { Text(if (failed) "Reintentar" else "Cancelar") }
                     }
                 }
             }

             // Sonando en un PC ("Sonar en este PC" de KevMusic Desktop): aviso con "Traer aquí"
             val pcPlayback by com.kevshupp.kevmusicplayer.data.remote.PcRemote.nowPlaying.collectAsState(com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.pcPlayback.value)
             pcPlayback?.let { pc ->
                 Row(
                     modifier = Modifier
                         .fillMaxWidth()
                         .padding(horizontal = 24.dp, vertical = 6.dp)
                         .clip(RoundedCornerShape(16.dp))
                         .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                         .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                     verticalAlignment = Alignment.CenterVertically
                 ) {
                     Icon(Icons.Rounded.Computer, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                     Spacer(Modifier.width(10.dp))
                     Column(Modifier.weight(1f)) {
                         Text(
                             if (pc.playing) "Sonando en" else "En pausa en",
                             color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1
                         )
                         Text(
                             pc.pc,
                             color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1,
                             overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                         )
                         // La canción solo si el reproductor muestra otra (p. ej. no está en este teléfono)
                         val shown = playerState.currentSong?.mediaMetadata?.title?.toString()
                         if (pc.title.isNotBlank() && !com.kevshupp.kevmusicplayer.data.remote.PcRemote.matches(shown)) Text(
                             pc.title + if (pc.artist.isNotBlank()) " · ${pc.artist}" else "",
                             color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1,
                             overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                         )
                     }
                     TextButton(onClick = { com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer.handoffBackRequests.tryEmit(pc.pc) }) {
                         Text("Traer aquí")
                     }
                 }
             }

             // Bottom Action Bar (5 Action Icons: Lyrics, Like, Sleep Timer, Queue, 3 Dots)
             Row(
                 modifier = Modifier
                     .fillMaxWidth()
                     .padding(bottom = 12.dp),
                 horizontalArrangement = Arrangement.SpaceEvenly,
                 verticalAlignment = Alignment.CenterVertically
             ) {
                 // 1. Lyrics Icon
                 IconButton(onClick = { setLyricsVisible(!showLyrics) }) {
                     Icon(
                         imageVector = Icons.Rounded.ChatBubbleOutline,
                         contentDescription = "Letras",
                         tint = if (showLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }

                 // 2. Favorite Icon (Like)
                 IconButton(
                     onClick = {
                         if (favoriteId != null && viewModel != null) {
                             val favExists = viewModel.playlists.containsKey("Favoritos")
                             if (!favExists) {
                                 viewModel.createPlaylist("Favoritos")
                             }
                             if (isFavorite) {
                                 viewModel.removeSongFromPlaylist("Favoritos", favoriteId)
                             } else {
                                 viewModel.addSongToPlaylist("Favoritos", favoriteId)
                             }
                         }
                     }
                 ) {
                     Icon(
                         imageVector = if (isFavorite) com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.Favorite) else com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.FavoriteBorder),
                         contentDescription = "Favoritos",
                         tint = if (isFavorite) Color.Red else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }

                 // Temporizador de apagado (volvió a la barra al salir de ella Transmitir y Escuchar juntos)
                 IconButton(onClick = { showSleepTimerDialog = true }) {
                     Icon(
                         imageVector = Icons.Rounded.Bedtime,
                         contentDescription = "Temporizador de apagado",
                         tint = if (sleepTimerMinutes != 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }

                 // 3. Dispositivos: salidas del teléfono, PCs, TVs y Escuchar juntos (sus botones propios se quitaron)
                 IconButton(onClick = { showDevicesDialog = true }) {
                     Icon(
                         imageVector = when {
                             castState.device != null -> Icons.Rounded.CastConnected
                             pcPlayback != null -> Icons.Rounded.Computer
                             togetherState.active -> Icons.Rounded.Groups
                             else -> Icons.Rounded.Devices
                         },
                         contentDescription = "Dispositivos",
                         tint = if (pcPlayback != null || castState.device != null || togetherState.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }

                 // 4. Queue Icon
                 IconButton(onClick = { showQueueSheet = true }) {
                     Icon(
                         imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                         contentDescription = "Cola",
                         tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }

                 // 5. 3 Dots / More Options Icon
                 IconButton(onClick = { showMoreOptions = true }) {
                     Icon(
                         imageVector = Icons.Rounded.MoreHoriz,
                         contentDescription = "Más opciones",
                         tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                         modifier = Modifier.size(24.dp)
                     )
                 }
             }
         }

        // Gorgeous Modal Bottom Sheet matching reference menu
        if (showMoreOptions) {
            ModalBottomSheet(
                onDismissRequest = { showMoreOptions = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
                dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.3f)) }
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp)
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    item {
                        // Header of Bottom Sheet
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            val artBytes = rememberAlbumArt(currentSongUriString)
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(if (com.kevshupp.kevmusicplayer.ui.theme.LocalSongImageRounded.current) RoundedCornerShape(14.dp) else androidx.compose.ui.graphics.RectangleShape)
                                    .background(artGradient),
                                contentAlignment = Alignment.Center
                            ) {
                                AlbumArtImage(
                                    bitmap = artBytes,
                                    modifier = Modifier.fillMaxSize(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    placeholder = {
                                        Icon(
                                            imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.MusicNote),
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                )
                            }
                            
                            Spacer(modifier = Modifier.width(16.dp))
                            
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = title,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = artist,
                                    fontSize = 13.sp,
                                    color = Color.White.copy(alpha = 0.6f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(bottom = 6.dp))
                    }

                    // Canción: listas y navegación
                    // Agregar a una lista
                    item { MoreOptionRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Agregar a lista de reproducción") { showMoreOptions = false; showAddToPlaylistDialog = true } }
                    item {
                        MoreOptionRow(Icons.Rounded.Album, "Ir al álbum") {
                            showMoreOptions = false
                            val albumName = playerState.currentSong?.mediaMetadata?.albumTitle?.toString() ?: "Unknown Album"
                            onNavigateToAlbum(albumName)
                            onBack()
                        }
                    }
                    // Ir al artista (con colaboradores pregunta a cuál)
                    item { MoreOptionRow(Icons.Rounded.Person, "Ir al artista") { showMoreOptions = false; goToArtist(artist) } }
                    item {
                        MoreOptionRow(Icons.Rounded.Folder, "Ir a la carpeta") {
                            showMoreOptions = false
                            if ((currentSongFile?.folderName ?: "").isNotBlank()) viewModel?.requestedTab?.value = "Carpetas"
                            onBack()
                        }
                    }
                    item { HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 6.dp)) }
                    // Compartir
                    // Fragmento en video (Mis videos se abre desde el creador o Inicio)
                    item { MoreOptionRow(Icons.Rounded.MovieFilter, "Crear video para historias") { showMoreOptions = false; showShareClipDialog = true } }
                    item { MoreOptionRow(Icons.Rounded.Share, "Compartir archivo") { showMoreOptions = false;
                        try {
                            val uri = Uri.parse(currentSongUriString ?: "")
                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "audio/*"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(android.content.Intent.createChooser(shareIntent, "Compartir pista"))
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    } }
                    item { HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 6.dp)) }
                    // Reproducción
                    // Guardar cola
                    item { MoreOptionRow(Icons.Rounded.BookmarkAdd, "Guardar cola como lista") { showMoreOptions = false; showSaveQueueDialog = true } }
                    // Limpiar cola
                    item { MoreOptionRow(Icons.AutoMirrored.Rounded.QueueMusic, "Limpiar cola") { showMoreOptions = false; player.clearMediaItems(); com.kevshupp.kevmusicplayer.data.remote.PcRemote.cleared() } }
                    item { HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 6.dp)) }
                    // Editar
                    // Editor de etiquetas
                    item { MoreOptionRow(Icons.Rounded.Edit, "Editar información") { showMoreOptions = false; showTagEditorDialog = true } }
                    // Letras
                    item { MoreOptionRow(Icons.Rounded.EditNote, "Editar letras") { showMoreOptions = false; showEditLyricsDialog = true } }
                    // Detalles
                    item { MoreOptionRow(Icons.Rounded.Info, "Detalles del archivo") { showMoreOptions = false; showFileInfoDialog = true } }
                    item { HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 6.dp)) }

                    // Option: Delete Track
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showMoreOptions = false
                                    showDeleteDialog = true
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(16.dp))
                            Text("Eliminar pista", color = MaterialTheme.colorScheme.error, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    // Option: Delete Translation (only shown if translation exists)
                    if (translatedLyricLines != null) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showMoreOptions = false
                                        if (currentSongFile != null && viewModel != null) {
                                            viewModel.deleteSongTranslatedLyrics(currentSongFile.id)
                                        }
                                    }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Translate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                Text("Eliminar traducción", color = MaterialTheme.colorScheme.error, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }

        // Sleep Timer Dialog
        if (showSleepTimerDialog) {
            SleepTimerDialog(
                sleepTimerMinutes = sleepTimerMinutes,
                onSelectMinutes = { sleepTimerMinutes = it },
                onDismiss = { showSleepTimerDialog = false }
            )
        }

        // Save Queue as Playlist Dialog
        if (showSaveQueueDialog) {
            SaveQueueDialog(
                viewModel = viewModel,
                onDismiss = { showSaveQueueDialog = false }
            )
        }

        // Add Song to Playlist Dialog
        if (showAddToPlaylistDialog && currentSongFile != null && viewModel != null) {
            var newPlaylistInput by remember { mutableStateOf("") }
            var showCreateField by remember { mutableStateOf(false) }

            AlertDialog(
                onDismissRequest = { showAddToPlaylistDialog = false },
                title = { Text("Agregar a lista de reproducción", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showCreateField = !showCreateField }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.width(12.dp))
                                Text("Crear nueva lista...", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                            if (showCreateField) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = newPlaylistInput,
                                        onValueChange = { newPlaylistInput = it },
                                        placeholder = { Text("Nombre...") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White,
                                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                                            unfocusedBorderColor = Color.White.copy(alpha = 0.3f)
                                        )
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Button(
                                        onClick = {
                                            if (newPlaylistInput.isNotBlank()) {
                                                viewModel.createPlaylist(newPlaylistInput)
                                                viewModel.addSongToPlaylist(newPlaylistInput, currentSongFile.id)
                                                showAddToPlaylistDialog = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                    ) {
                                        Text("OK", color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                        }

                        items(viewModel.playlists.keys.toList()) { playlistName ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.addSongToPlaylist(playlistName, currentSongFile.id)
                                        showAddToPlaylistDialog = false
                                    }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(playlistName, color = Color.White, fontSize = 15.sp)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showAddToPlaylistDialog = false }) {
                        Text("Cerrar", color = Color.White.copy(alpha = 0.7f))
                    }
                },
                containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
                titleContentColor = Color.White,
                textContentColor = Color.White
            )
        }

        if (showQueueSheet) {
            ModalBottomSheet(
                onDismissRequest = { showQueueSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
                dragHandle = {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 12.dp)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.25f))
                    )
                }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val queueSongs = remember(playerState.currentSong, playerState.playlistVersion, playerState.currentMediaItemIndex, showQueueSheet) {
                        viewModel?.getPlayerQueue() ?: emptyList()
                    }
                    val queueListState = rememberLazyListState()

                    LaunchedEffect(showQueueSheet, playerState.currentMediaItemIndex) {
                        // Sin saltar a la actual mientras el usuario mueve la lista
                        if (showQueueSheet && !queueListState.isScrollInProgress && playerState.currentMediaItemIndex in queueSongs.indices) {
                            val targetIndex = (playerState.currentMediaItemIndex - 1).coerceAtLeast(0)
                            queueListState.scrollToItem(targetIndex)
                        }
                    }

                    // Lo que la lista no usa del gesto no pasa a la hoja: se lo disputaban y a veces no deslizaba.
                    // La hoja se cierra arrastrando su cabecera.
                    val keepScrollInList = remember {
                        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                            override fun onPostScroll(
                                consumed: androidx.compose.ui.geometry.Offset,
                                available: androidx.compose.ui.geometry.Offset,
                                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
                            ) = available

                            override suspend fun onPostFling(
                                consumed: androidx.compose.ui.unit.Velocity,
                                available: androidx.compose.ui.unit.Velocity
                            ) = available
                        }
                    }

                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = if (isEs) "Cola de reproducción" else "Playback Queue",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.3.sp
                                )
                                Text(
                                    text = "${queueSongs.size} ${if (isEs) "canciones en lista" else "tracks in queue"}",
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        if (queueSongs.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.25f)),
                                modifier = Modifier.clickable {
                                    viewModel?.clearQueue()
                                    showQueueSheet = false
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteSweep,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (isEs) "Limpiar" else "Clear",
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                    if (queueSongs.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.2f),
                                    modifier = Modifier.size(48.dp)
                                )
                                Text(
                                    text = if (isEs) "No hay canciones en la cola" else "No songs in queue",
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = queueListState,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 480.dp)
                                .nestedScroll(keepScrollInList)
                        ) {
                            itemsIndexed(
                                items = queueSongs,
                                key = { index, song -> "${song.id}_$index" },
                                contentType = { _, _ -> "queue_song_item" }
                            ) { index, song ->
                                val isCurrent = index == playerState.currentMediaItemIndex || (playerState.currentSong?.mediaId == song.id.toString() && queueSongs.indexOfFirst { it.id.toString() == playerState.currentSong?.mediaId } == index)
                                val songArtBytes = rememberAlbumArt(song.uriString, thumbnail = true)

                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    } else {
                                        Color.White.copy(alpha = 0.04f)
                                    },
                                    border = if (isCurrent) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                    } else {
                                        BorderStroke(1.dp, Color.White.copy(alpha = 0.05f))
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (player?.let { com.kevshupp.kevmusicplayer.data.remote.PcRemote.interceptJump(it, index) } != true) player?.seekToDefaultPosition(index)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Position indicator / Play icon
                                        Box(
                                            modifier = Modifier.width(24.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isCurrent) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                                    contentDescription = "Playing",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            } else {
                                                Text(
                                                    text = "${index + 1}",
                                                    color = Color.White.copy(alpha = 0.4f),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))

                                        // Song Artwork Thumbnail
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color.White.copy(alpha = 0.08f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (songArtBytes != null) {
                                                Image(
                                                    bitmap = songArtBytes.asImageBitmap(),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = com.kevshupp.kevmusicplayer.ui.theme.px(Icons.Rounded.MusicNote),
                                                    contentDescription = null,
                                                    tint = if (isCurrent) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(12.dp))

                                        // Title & Artist
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (isCurrent) {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                                    modifier = Modifier.padding(bottom = 3.dp)
                                                ) {
                                                    Text(
                                                        text = if (isEs) "REPRODUCIENDO" else "PLAYING NOW",
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        letterSpacing = 0.5.sp,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = song.title,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                                color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.White,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = song.artist,
                                                color = if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.55f),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))

                                        // Duration
                                        if (song.duration > 0) {
                                            Text(
                                                text = formatDuration(song.duration),
                                                color = Color.White.copy(alpha = 0.4f),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        if (!isCurrent) {
                                            IconButton(
                                                onClick = {
                                                    viewModel?.removeFromQueue(index)
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = "Remove",
                                                    tint = Color.White.copy(alpha = 0.5f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }

        // Custom dialogs for lyrics edit and song deletion
        if (showEditLyricsDialog && currentSongFile != null) {
            AlertDialog(
                onDismissRequest = { showEditLyricsDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Edit Lyrics", fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    OutlinedTextField(
                        value = editLyricsText,
                        onValueChange = { editLyricsText = it },
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        placeholder = { Text("Enter plain text or synchronized [00:12.34] LRC lyrics...") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                            cursorColor = MaterialTheme.colorScheme.primary
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showEditLyricsDialog = false
                            viewModel?.updateSongLyrics(currentSongFile.id, editLyricsText.ifBlank { null })
                        }
                    ) {
                        Text("Save", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showEditLyricsDialog = false }) {
                        Text("Cancel", color = Color.White.copy(alpha = 0.6f))
                    }
                },
                containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
                titleContentColor = Color.White,
                textContentColor = Color.White
            )
        }

        if (showSearchLyricsDialog && currentSongFile != null) {
            SearchLyricsDialog(
                song = currentSongFile,
                viewModel = viewModel,
                onDismiss = { showSearchLyricsDialog = false }
            )
        }

        if (showDeleteDialog && currentSongFile != null) {
            val context = LocalContext.current
            DeleteSongDialog(
                song = currentSongFile,
                viewModel = viewModel,
                context = context,
                onDeleted = onBack,
                onDismiss = { showDeleteDialog = false }
            )
        }

        if (showTagEditorDialog && currentSongFile != null && viewModel != null) {
            TagEditorDialog(
                song = currentSongFile,
                viewModel = viewModel,
                onDismiss = { showTagEditorDialog = false }
            )
        }

        // Technical Audio Info Dialog
        if (showFileInfoDialog) {
            AudioSpecsDialog(
                mediaId = playerState.currentSong?.mediaId,
                context = context,
                onDismiss = { showFileInfoDialog = false }
            )
        }

        // Share Video Clip Story Dialog
        LaunchedEffect(Unit) { com.kevshupp.kevmusicplayer.playback.managers.ClipHistory.load(context) }
        if (showShareClipDialog && currentSongUriString != null) {
            val songDur = if (player.duration > 0) player.duration else (currentSongFile?.duration ?: 0L)
            // Si esta canción tiene un video a medias (o creándose), se retoma
            val draft = remember {
                com.kevshupp.kevmusicplayer.playback.managers.ClipHistory.latestDraftFor(currentSongFile?.id ?: 0L)
            }
            LaunchedEffect(draft) {
                if (draft != null && !draft.generating) android.widget.Toast.makeText(context, "Retomando tu borrador", android.widget.Toast.LENGTH_SHORT).show()
            }
            ShareClipDialog(
                songTitle = title,
                artistName = artist,
                albumTitle = playerState.currentSong?.mediaMetadata?.albumTitle?.toString(),
                songDurationMs = songDur,
                currentPositionMs = player.currentPosition,
                audioUriString = currentSongUriString,
                albumArtBitmap = artBytes,
                lyrics = lyricsText,
                translatedLyrics = translatedLyricLines ?: LyricsRepository.deserializeTranslations(currentSongFile?.translatedLyrics),
                songId = currentSongFile?.id ?: 0L,
                initial = draft?.toEntry(),
                draftId = draft?.id,
                onOpenHistory = { showClipHistory = true },
                onDismiss = { showShareClipDialog = false }
            )
        }

        // Mis videos (también su "Editar"); desde el creador se abre encima y atrás vuelve a él
        com.kevshupp.kevmusicplayer.ui.screens.dialogs.ClipHistoryHost(
            viewModel = viewModel,
            show = showClipHistory,
            onDismiss = { showClipHistory = false },
            onEditStarted = { showShareClipDialog = false }
        )
    }
}

@Composable
fun rememberDominantColor(bitmap: android.graphics.Bitmap?): Color {
    val defaultColor = MaterialTheme.colorScheme.surfaceVariant
    var dominantColor by remember(bitmap) { mutableStateOf(defaultColor) }

    LaunchedEffect(bitmap) {
        if (bitmap != null) {
            withContext(Dispatchers.IO) {
                try {
                    val smallBitmap = android.graphics.Bitmap.createScaledBitmap(bitmap, 50, 50, false)
                    val palette = Palette.from(smallBitmap).generate()
                    if (smallBitmap !== bitmap) smallBitmap.recycle()
                    val color = palette.getVibrantColor(
                        palette.getDominantColor(defaultColor.toArgb())
                    )
                    dominantColor = Color(color)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } else {
            dominantColor = defaultColor
        }
    }
    return dominantColor
}

/** Fila del menú "Más opciones" del reproductor. */
@Composable
private fun MoreOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: Color? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint ?: Color.White.copy(alpha = 0.9f), modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Text(text, color = tint ?: Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
