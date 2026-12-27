package com.kevshupp.kevmusicplayer.ui.screens

import androidx.compose.foundation.gestures.detectTapGestures
import com.kevshupp.kevmusicplayer.ui.screens.dialogs.*
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.net.Uri
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import android.util.LruCache
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.graphics.SolidColor
import coil.compose.SubcomposeAsyncImage
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import com.kevshupp.kevmusicplayer.playback.getPhysicalPath
import com.kevshupp.kevmusicplayer.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val WHITESPACE_REGEX = Regex("\\s+")

@Immutable
sealed interface SubView {
    data class AlbumDetail(val albumName: String) : SubView
    data class ArtistDetail(val artistName: String) : SubView
    data class GenreDetail(val genreName: String) : SubView
    data class FolderDetail(val folderName: String) : SubView
    data class PlaylistDetail(val playlistName: String) : SubView
    data object HistoryDetail : SubView
    data object RecentlyAddedDetail : SubView
}

val SubViewSaver = Saver<SubView?, Any>(
    save = { subView ->
        when (subView) {
            is SubView.AlbumDetail -> listOf("Album", subView.albumName)
            is SubView.ArtistDetail -> listOf("Artist", subView.artistName)
            is SubView.GenreDetail -> listOf("Genre", subView.genreName)
            is SubView.FolderDetail -> listOf("Folder", subView.folderName)
            is SubView.PlaylistDetail -> listOf("Playlist", subView.playlistName)
            is SubView.HistoryDetail -> listOf("History", "")
            is SubView.RecentlyAddedDetail -> listOf("RecentlyAdded", "")
            null -> null
        }
    },
    restore = { value ->
        val list = value as? List<*> ?: return@Saver null
        val type = list.getOrNull(0) as? String
        val name = list.getOrNull(1) as? String
        if (type != null && name != null) {
            when (type) {
                "Album" -> SubView.AlbumDetail(name)
                "Artist" -> SubView.ArtistDetail(name)
                "Genre" -> SubView.GenreDetail(name)
                "Folder" -> SubView.FolderDetail(name)
                "Playlist" -> SubView.PlaylistDetail(name)
                "History" -> SubView.HistoryDetail
                "RecentlyAdded" -> SubView.RecentlyAddedDetail
                else -> null
            }
        } else null
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    audioFiles: List<AudioFile>,
    onFileClick: (AudioFile, List<AudioFile>?) -> Unit,
    player: Player?,
    onMiniPlayerClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onNavigateToHome: () -> Unit,
    onNavigateToSearch: () -> Unit = {},
    enabledTabs: List<String>,
    sortBy: String,
    viewModel: MediaBrowserViewModel? = null,
    onShuffleClick: ((List<AudioFile>?, AudioFile?) -> Unit)? = null,
    isActive: Boolean = true,
    modifier: Modifier = Modifier,
    /** Solo el panel de esta lista, encima de otra pantalla (Inicio) sin cambiar de pestaña. */
    panelPlaylist: String? = null,
    onPanelClosed: () -> Unit = {},
    onNavigateToLibrary: () -> Unit = {}
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val songsListState = rememberLazyListState()
    val subViewSongsListState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val context = LocalContext.current
    val systemLang = remember { context.resources.configuration.locales[0].language }
    val isEs = systemLang == "es"
    val getLocalized = { es: String, en: String ->
        if (systemLang == "es") es else en
    }
    val settingsPrefs = remember { context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE) }
    var libraryLayoutMode by remember {
        mutableStateOf(settingsPrefs.getString("library_layout_mode", "normal") ?: "normal")
    }
    var librarySongStyle by remember {
        mutableStateOf(settingsPrefs.getString("library_song_style", "modern") ?: "modern")
    }

    // Keep preference in sync if updated elsewhere
    DisposableEffect(isActive) {
        if (isActive) {
            libraryLayoutMode = settingsPrefs.getString("library_layout_mode", "normal") ?: "normal"
            librarySongStyle = settingsPrefs.getString("library_song_style", "modern") ?: "modern"
        }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "library_layout_mode") {
                libraryLayoutMode = settingsPrefs.getString("library_layout_mode", "normal") ?: "normal"
            }
            if (key == "library_song_style") {
                librarySongStyle = settingsPrefs.getString("library_song_style", "modern") ?: "modern"
            }
        }
        settingsPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            settingsPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    val isCompact = libraryLayoutMode == "compact"

    var selectedTab by rememberSaveable { mutableStateOf("Songs") }
    var currentSubView by rememberSaveable(stateSaver = SubViewSaver) { mutableStateOf<SubView?>(panelPlaylist?.let { SubView.PlaylistDetail(it) }) }
    var showInsights by remember { mutableStateOf(false) }

    var isMultiSelectMode by remember { mutableStateOf(false) }
    val selectedSongs = remember { mutableStateListOf<AudioFile>() }

    val subViewHistory = remember { mutableStateListOf<SubView>() }

    val navigateToSubView: (SubView) -> Unit = { newSubView ->
        currentSubView?.let { subViewHistory.add(it) }
        currentSubView = newSubView
    }

    val navigateBack: () -> Unit = {
        if (subViewHistory.isNotEmpty()) {
            currentSubView = subViewHistory.removeAt(subViewHistory.size - 1)
        } else if (panelPlaylist != null) {
            onPanelClosed()
        } else if (viewModel?.returnToPlayerOnDetailBack?.value == true) {
            // Se abrió desde el reproductor: se vuelve a él, y debajo queda la categoría (Artistas o Álbumes)
            viewModel.returnToPlayerOnDetailBack.value = false
            onMiniPlayerClick()
            currentSubView = null
        } else if (viewModel?.returnToSearchOnDetailBack?.value == true) {
            viewModel.returnToSearchOnDetailBack.value = false
            onNavigateToSearch()
        } else if (viewModel?.returnToHomeScreenOnDetailBack?.value == true) {
            // Se vuelve a Inicio sin cerrar antes la vista: si no, durante la transición se veía la biblioteca.
            // La pantalla sale de la pila, así que la próxima vez abre sin vista
            viewModel.returnToHomeScreenOnDetailBack.value = false
            onNavigateToHome()
        } else {
            currentSubView = null
        }
    }

    // Intercept system back gestures to exit active subview details, clear search queries, exit multi-select, or return to Home
    // Sin nada abierto, atrás vuelve a Inicio: Biblioteca reemplaza a Inicio en la pila y, si no, la app se cerraba
    BackHandler(enabled = isActive) {
        if (isMultiSelectMode) {
            isMultiSelectMode = false
            selectedSongs.clear()
        } else if (showInsights) {
            showInsights = false
        } else if (currentSubView != null) {
            // Antes que la búsqueda: dentro de un artista o álbum la búsqueda no se ve, y atrás parecía no
            // hacer nada (la borraba). Así se vuelve a la lista con la búsqueda intacta
            navigateBack()
        } else if (searchQuery.isNotEmpty()) {
            searchQuery = ""
        } else {
            viewModel?.returnToHomeScreenOnDetailBack?.value = false
            viewModel?.returnToPlayerOnDetailBack?.value = false
            onNavigateToHome()
        }
    }

    LaunchedEffect(Unit) {
        if (audioFiles.isEmpty()) {
            viewModel?.scanFiles(isManual = false)
        }
    }

    var songToDelete by remember { mutableStateOf<AudioFile?>(null) }
    var albumToDelete by remember { mutableStateOf<Pair<String, List<AudioFile>>?>(null) }
    var albumForPlaylist by remember { mutableStateOf<Pair<String, List<AudioFile>>?>(null) }
    var albumToEdit by remember { mutableStateOf<Pair<String, List<AudioFile>>?>(null) }
    var albumToShowInfo by remember { mutableStateOf<Pair<String, List<AudioFile>>?>(null) }
    var songForPlaylist by remember { mutableStateOf<AudioFile?>(null) }
    var showSelectionMenu by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var songForTagEditing by remember { mutableStateOf<AudioFile?>(null) }
    var albumForCoverEditing by remember { mutableStateOf<String?>(null) }
    var albumForEditing by remember { mutableStateOf<String?>(null) }
    var songForOptionsSheet by remember { mutableStateOf<AudioFile?>(null) }
    var playlistContextForOptionsSheet by remember { mutableStateOf<String?>(null) }
    var playlistSortBy by remember { mutableStateOf("Date") }

    // Colaboraciones separadas ("Bad Bunny & Jhay Cortez" cuenta para los dos); ver ArtistSplitter
    val artistSplitter by remember(audioFiles) {
        derivedStateOf { com.kevshupp.kevmusicplayer.data.ArtistSplitter(audioFiles.map { it.artist }.distinct()) }
    }

    // Solo la Biblioteca visible consume la petición: si la consumía una instancia que salía de pantalla, la
    // nueva restauraba su vista guardada (p. ej. el último álbum abierto) en lugar del artista pedido
    if (viewModel != null && isActive && panelPlaylist == null) {
        // Se aplica durante la composición, no en un LaunchedEffect: el efecto corre después de dibujar el primer
        // cuadro y al abrir Favoritos, Nuevas o Historial desde Inicio se veía la lista de la biblioteca un instante
        run {
            val reqTab = viewModel.requestedTab.value
            val reqType = viewModel.requestedSubViewType.value
            val reqName = viewModel.requestedSubViewName.value
            if (reqTab != null) {
                selectedTab = reqTab
                viewModel.requestedTab.value = null
            }
            if (reqType != null && reqName != null) {
                subViewHistory.clear()
                currentSubView = when (reqType) {
                    "Album" -> SubView.AlbumDetail(reqName)
                    // Desde el reproductor llega el campo completo ("Bad Bunny & Jhay Cortez"): se abre el principal
                    "Artist" -> SubView.ArtistDetail(artistSplitter.primary(reqName))
                    "Genre" -> SubView.GenreDetail(reqName)
                    "Folder" -> SubView.FolderDetail(reqName)
                    "Playlist" -> SubView.PlaylistDetail(reqName)
                    "History" -> SubView.HistoryDetail
                    "RecentlyAdded" -> SubView.RecentlyAddedDetail
                    else -> null
                }
                viewModel.requestedSubViewType.value = null
                viewModel.requestedSubViewName.value = null
            }
        }
    }
    
    // Enforce selectedTab is always visible
    val activeTab = remember(selectedTab, enabledTabs) {
        if (selectedTab in enabledTabs) selectedTab else enabledTabs.firstOrNull() ?: "Songs"
    }

    // Filtro, orden y agrupados de la biblioteca en segundo plano: con miles de canciones, hacerlo en la
    // composición (con cada letra del buscador o cambio de la biblioteca) daba tirones. El primer cuadro se
    // calcula en el acto para no mostrar la lista vacía al abrir.
    val currentSortBy by rememberUpdatedState(sortBy)
    val libraryView by produceState(
        initialValue = remember { computeLibraryView(audioFiles.toList(), searchQuery, sortBy, viewModel?.searchIndex, artistSplitter) }
    ) {
        snapshotFlow { LibraryViewInput(audioFiles.toList(), searchQuery, currentSortBy, viewModel?.searchIndex, artistSplitter) }
            .distinctUntilChanged()
            .collectLatest { input ->
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    computeLibraryView(input.files, input.query, input.sortBy, input.searchIndex, input.splitter)
                }
            }
    }
    val filteredFiles = libraryView.filtered

    // Active song target index calculations for scrolling
    val currentPlayingMediaId = rememberPlayerState(player).currentSong?.mediaId?.toLongOrNull()
    // Antes de reproducir desde una lista, se anota cuál es (ver MediaBrowserViewModel.playingFrom)
    fun markPlaylistSource() {
        (currentSubView as? SubView.PlaylistDetail)?.let { viewModel?.playingFrom(it.playlistName, it.playlistName) }
    }
    val scrollTargetIndex by remember(filteredFiles, currentPlayingMediaId, currentSubView, selectedTab, viewModel?.playlists, viewModel?.smartPlaylists) {
        derivedStateOf {
            if (currentPlayingMediaId == null) return@derivedStateOf -1

            if (currentSubView == null) {
                if (selectedTab == "Songs") {
                    filteredFiles.indexOfFirst { it.id == currentPlayingMediaId }
                } else -1
            } else {
                val subSongs = when (val sv = currentSubView) {
                    is SubView.AlbumDetail -> audioFiles.filter { com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(it.album) == com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(sv.albumName) }
                        .sortedWith(
                            compareBy<AudioFile> { if (it.track > 0) it.track else Int.MAX_VALUE }
                                .thenBy { it.title.lowercase() }
                        )
                    is SubView.ArtistDetail -> audioFiles.filter { artistSplitter.matches(it.artist, sv.artistName) }
                    is SubView.GenreDetail -> filteredFiles.filter { it.genre == sv.genreName }
                    is SubView.FolderDetail -> filteredFiles.filter { it.folderName == sv.folderName }
                    is SubView.PlaylistDetail -> {
                        viewModel?.smartPlaylists?.get(sv.playlistName)
                            ?: viewModel?.playlists?.get(sv.playlistName) ?: emptyList()
                    }
                    is SubView.HistoryDetail -> {
                        filteredFiles.map { viewModel?.withStats(it) ?: it }
                            .filter { it.lastPlayed > 0L }
                            .sortedByDescending { it.lastPlayed }
                    }
                    else -> emptyList()
                }
                subSongs.indexOfFirst { it.id == currentPlayingMediaId }
            }
        }
    }

    val albums = libraryView.albums
    val artists = libraryView.artists
    val genres = libraryView.genres
    val folders = libraryView.folders

    Box(
        modifier = modifier
            // Abierta sobre Inicio: que los toques no pasen a lo de detrás
            .then(if (panelPlaylist != null) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.background
                    )
                )
            )
            .statusBarsPadding()
    ) {
        // La barra inferior y el mini-reproductor flotan sobre la lista y se colocan por encima de
        // la barra de navegación del sistema (navigationBarsPadding), así que la lista debe dejar
        // también ese hueco o la última canción queda tapada a medias.
        val navBarInset = androidx.compose.foundation.layout.WindowInsets.navigationBars
            .asPaddingValues().calculateBottomPadding()
        val bottomBarPadding = (if (player?.currentMediaItem != null) 176.dp else 104.dp) + navBarInset

        // La barra de selección va en la pantalla o, con una lista abierta, dentro de su panel
        val selectionBar: @Composable BoxScope.(androidx.compose.ui.unit.Dp) -> Unit = { bottom ->
            // Floating glassmorphic multi-select bar
            val context = LocalContext.current
            val disableAnims = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
            AnimatedVisibility(
                visible = isMultiSelectMode,
                enter = if (disableAnims) EnterTransition.None else (slideInVertically(initialOffsetY = { it }) + fadeIn()),
                exit = if (disableAnims) ExitTransition.None else (slideOutVertically(targetOffsetY = { it }) + fadeOut()),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottom)
                    .padding(horizontal = 24.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp),
                    shape = RoundedCornerShape(30.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    shadowElevation = 8.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Cancelar la selección
                        IconButton(
                            onClick = {
                                isMultiSelectMode = false
                                selectedSongs.clear()
                            }
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancelar selección", tint = MaterialTheme.colorScheme.onSurface)
                        }

                        Text(
                            text = if (selectedSongs.size == 1) "1 canción seleccionada" else "${selectedSongs.size} canciones seleccionadas",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        // Menú con lo que se puede hacer con las seleccionadas
                        Box {
                            IconButton(onClick = { showSelectionMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Más opciones", tint = MaterialTheme.colorScheme.primary)
                            }
                            DropdownMenu(
                                expanded = showSelectionMenu,
                                onDismissRequest = { showSelectionMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Agregar a la cola") },
                                    leadingIcon = { Icon(Icons.Rounded.Queue, contentDescription = null) },
                                    onClick = {
                                        showSelectionMenu = false
                                        selectedSongs.forEach { viewModel?.addToQueue(it) }
                                        isMultiSelectMode = false
                                        selectedSongs.clear()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Agregar a una lista") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
                                    onClick = {
                                        showSelectionMenu = false
                                        if (selectedSongs.isNotEmpty()) songForPlaylist = selectedSongs.first()
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Eliminar del dispositivo", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        showSelectionMenu = false
                                        if (selectedSongs.isNotEmpty()) confirmDeleteSelected = true
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            if (panelPlaylist == null && currentSubView == null) {
                // Primary Header
                if (isCompact) {
                    // Compact Single-Row Header with standard 48.dp buttons
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Kev Music",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.5).sp
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isScanning = viewModel?.isScanning?.value == true
                            IconButton(
                                onClick = { viewModel?.scanFiles(isManual = true) },
                                enabled = !isScanning,
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Reload Library",
                                        tint = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showInsights = true },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Insights,
                                    contentDescription = "Estadísticas",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }

                            IconButton(
                                onClick = onSettingsClick,
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        }
                    }
                } else {
                    // Normal Spacious Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Kev Music",
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-1).sp
                                ),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = if (systemLang == "es") "Tu música, a tu manera" else "Your music, your way",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isScanning = viewModel?.isScanning?.value == true
                            IconButton(
                                onClick = { viewModel?.scanFiles(isManual = true) },
                                enabled = !isScanning,
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Reload Library",
                                        tint = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showInsights = true },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Insights,
                                    contentDescription = "Estadísticas",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }

                            IconButton(
                                onClick = onSettingsClick,
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        }
                    }
                }

                // Custom Sleek Search Bar & Shuffle Play Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (isCompact) 16.dp else 20.dp, vertical = if (isCompact) 4.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Folders and Playlists don't filter by text: hide the field there instead of showing one that does nothing
                    if (activeTab != "Folders" && activeTab != "Playlists") OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { 
                            Text(
                                stringResource(R.string.search_placeholder), 
                                fontSize = 14.sp,
                                maxLines = 1
                            ) 
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Clear,
                                        contentDescription = "Clear",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = MaterialTheme.colorScheme.onBackground,
                            unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
                            focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                            unfocusedBorderColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) else Spacer(Modifier.weight(1f))

                    val showLocateButtonMain = activeTab == "Songs" && scrollTargetIndex != -1
                    val disableAnims = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
                    AnimatedVisibility(
                        visible = showLocateButtonMain,
                        // Appears only on the Songs tab: no resize animation, or the search bar stretches on every tab switch
                        enter = EnterTransition.None,
                        exit = ExitTransition.None
                    ) {
                        IconButton(
                            onClick = {
                                coroutineScope.launch {
                                    if (disableAnims) {
                                        songsListState.scrollToItem(scrollTargetIndex)
                                    } else {
                                        songsListState.animateScrollToItem(scrollTargetIndex)
                                    }
                                }
                            },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            ),
                            modifier = Modifier.size(if (isCompact) 36.dp else 40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = "Ir a canción actual",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(if (isCompact) 16.dp else 18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            if (filteredFiles.isNotEmpty()) {
                                if (onShuffleClick != null) {
                                    onShuffleClick(filteredFiles, null)
                                } else if (viewModel != null) {
                                    val started = viewModel.shuffleAll(filteredFiles, null)
                                    if (started != null) {
                                        onFileClick(started, filteredFiles)
                                    }
                                }
                            }
                        },
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier.size(if (isCompact) 36.dp else 40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle Play",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(if (isCompact) 16.dp else 18.dp)
                        )
                    }
                }

                // Category Selection Pills. Up to 4 tabs share the width so all of them are visible without
                // scrolling (the label shrinks if it does not fit); with more, the row scrolls.
                val visibleTabCount = enabledTabs.count { it in listOf("Songs", "Albums", "Artists", "Genres", "Folders", "Playlists") }
                val tabsFitWidth = visibleTabCount in 1..4
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (isCompact) 14.dp else 16.dp, vertical = if (isCompact) 4.dp else 12.dp)
                        .then(if (tabsFitWidth) Modifier else Modifier.horizontalScroll(rememberScrollState())),
                    horizontalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 8.dp)
                ) {
                    val tabLabelMap = mapOf(
                        "Songs" to stringResource(R.string.category_songs),
                        "Albums" to stringResource(R.string.category_albums),
                        "Artists" to stringResource(R.string.category_artists),
                        "Genres" to stringResource(R.string.category_genres),
                        "Folders" to stringResource(R.string.category_folders),
                        "Playlists" to stringResource(R.string.category_playlists)
                    )
                    val allTabs = listOf("Songs", "Albums", "Artists", "Genres", "Folders", "Playlists")
                    val tabs = enabledTabs.filter { it in allTabs }
                    tabs.forEach { tab ->
                        val isSelected = activeTab == tab
                        if (tabsFitWidth) {
                            var labelSize by remember(tab, isCompact) { mutableStateOf(if (isCompact) 11.sp else 12.sp) }
                            Surface(
                                onClick = { selectedTab = tab },
                                shape = RoundedCornerShape(if (isCompact) 14.dp else 20.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(if (isCompact) 32.dp else 40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                    Text(
                                        text = (tabLabelMap[tab] ?: tab).uppercase(),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = labelSize,
                                        letterSpacing = 0.2.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                                        onTextLayout = { result ->
                                            if (result.hasVisualOverflow && labelSize.value > 8f) labelSize = (labelSize.value - 0.5f).sp
                                        }
                                    )
                                }
                            }
                            return@forEach
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedTab = tab },
                            label = {
                                Text(
                                    text = (tabLabelMap[tab] ?: tab).uppercase(),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (isCompact) 11.sp else 12.sp,
                                    letterSpacing = if (isCompact) 0.3.sp else 0.5.sp
                                )
                            },
                            shape = RoundedCornerShape(if (isCompact) 14.dp else 20.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                labelColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isSelected,
                                selectedBorderColor = Color.Transparent,
                                borderColor = Color.Transparent
                            ),
                            modifier = if (isCompact) Modifier.height(32.dp) else Modifier
                        )
                    }
                }

                // Dynamic Main Library Lists
                if (audioFiles.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        if (viewModel?.isScanning?.value == true) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
                                val selectedFolder = prefs.getString("music_folder_path", null)
                                val folderDisplayName = if (!selectedFolder.isNullOrBlank()) {
                                    selectedFolder.substringAfterLast("/")
                                } else null

                                Text(
                                    text = if (folderDisplayName != null) {
                                        getLocalized("Buscando música en carpeta $folderDisplayName...", "Scanning folder $folderDisplayName...")
                                    } else {
                                        getLocalized("Buscando música en la biblioteca...", "Scanning music library...")
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)
                                )
                            }
                        } else {
                            Text(
                                text = getLocalized("No se encontraron archivos de música.", "No music files found."),
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        val disableAnimations = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
                        // Tabs already visited stay composed (hidden at 0x0, so their lists lay out no rows) instead of being
                        // rebuilt on every switch: composing Songs/Albums from scratch cost 90-150 ms in the first frame.
                        var visitedTabs by remember { mutableStateOf(setOf(activeTab)) }
                        LaunchedEffect(activeTab) { if (activeTab !in visitedTabs) visitedTabs = visitedTabs + activeTab }
                        (visitedTabs + activeTab).forEach { tab ->
                          key(tab) {
                            val isActiveTab = tab == activeTab
                            val tabAlpha by androidx.compose.animation.core.animateFloatAsState(
                                targetValue = if (isActiveTab) 1f else 0f,
                                animationSpec = androidx.compose.animation.core.tween(if (disableAnimations) 0 else 150),
                                label = "library_tab_alpha"
                            )
                            Box(
                                modifier = Modifier
                                    .layout { measurable, constraints ->
                                        if (!isActiveTab) {
                                            layout(0, 0) {}
                                        } else {
                                            val placeable = measurable.measure(constraints)
                                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                        }
                                    }
                                    .graphicsLayer { alpha = tabAlpha }
                            ) {
                            when (tab) {
                                "Songs" -> {
                                    // Solo lo tuyo: la biblioteca y las canciones temporales (lo en línea se busca en Buscar)
                                    val context = androidx.compose.ui.platform.LocalContext.current
                                    val temporary = remember(searchQuery, audioFiles.size) {
                                        val words = com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher.normalize(searchQuery).split(' ').filter { it.isNotBlank() }
                                        if (words.isEmpty()) emptyList() else com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.temporarySongs(context).filter {
                                            val text = com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher.normalize("${it.title} ${it.artist} ${it.album}")
                                            words.all { w -> w in text }
                                        }
                                    }
                                    val shownSongs = if (temporary.isEmpty()) filteredFiles else filteredFiles + temporary
                                    SongListView(
                                        currentSongId = currentPlayingMediaId,
                                        songs = shownSongs,
                                        listState = songsListState,
                                        isCompact = isCompact,
                                        songStyle = librarySongStyle,
                                        bottomPadding = bottomBarPadding,
                                        onSongClick = { song ->
                                            songForOptionsSheet = song
                                            playlistContextForOptionsSheet = null
                                        },
                                        onEditTagsClick = { songForTagEditing = it },
                                        onSongLongClick = { song ->
                                            if (!isMultiSelectMode) {
                                                isMultiSelectMode = true
                                            }
                                            if (selectedSongs.contains(song)) {
                                                selectedSongs.remove(song)
                                                if (selectedSongs.isEmpty()) {
                                                    isMultiSelectMode = false
                                                }
                                            } else {
                                                selectedSongs.add(song)
                                            }
                                        },
                                        onPlayNextClick = { viewModel?.playNext(it) },
                                        onAddToQueueClick = { viewModel?.addToQueue(it) },
                                        onAddToPlaylistClick = { songForPlaylist = it },
                                        selectedSongs = selectedSongs.toSet(),
                                        isMultiSelectMode = isMultiSelectMode,
                                        onSongSelectToggle = { song ->
                                            if (selectedSongs.contains(song)) {
                                                selectedSongs.remove(song)
                                                if (selectedSongs.isEmpty()) {
                                                    isMultiSelectMode = false
                                                }
                                            } else {
                                                selectedSongs.add(song)
                                            }
                                        },
                                        onSelectionChanged = { newSelection ->
                                            selectedSongs.clear()
                                            selectedSongs.addAll(newSelection)
                                            isMultiSelectMode = newSelection.isNotEmpty()
                                        },
                                        onPlayDirectly = { song ->
                                            onFileClick(song, shownSongs)
                                        }
                                    )
                                }
                                "Albums" -> {
                                    AlbumGridView(
                                        albums = albums,
                                        bottomPadding = bottomBarPadding,
                                        onAlbumClick = { navigateToSubView(SubView.AlbumDetail(it)) },
                                        onDeleteAlbum = { name, songs -> albumToDelete = Pair(name, songs) },
                                        onAddAlbumToPlaylist = { name, songs -> albumForPlaylist = Pair(name, songs) },
                                        onEditAlbum = { name, songs -> albumToEdit = Pair(name, songs) },
                                        onShowAlbumInfo = { name, songs -> albumToShowInfo = Pair(name, songs) }
                                    )
                                }
                                "Artists" -> {
                                    ArtistListView(
                                        artists = artists,
                                        query = searchQuery,
                                        bottomPadding = bottomBarPadding,
                                        onArtistClick = { navigateToSubView(SubView.ArtistDetail(it)) }
                                    )
                                }
                                "Genres" -> {
                                    GenreGridView(
                                        genres = genres,
                                        bottomPadding = bottomBarPadding,
                                        onGenreClick = { navigateToSubView(SubView.GenreDetail(it)) }
                                    )
                                }
                                "Folders" -> {
                                    FolderGridView(
                                        folders = folders,
                                        bottomPadding = bottomBarPadding,
                                        onFolderClick = { navigateToSubView(SubView.FolderDetail(it)) }
                                    )
                                }
                                "Playlists" -> {
                                    val allPlaylists by remember {
                                        derivedStateOf {
                                            val map = mutableMapOf<String, List<AudioFile>>()
                                            viewModel?.smartPlaylists?.forEach { (name, list) ->
                                                map[name] = list
                                            }
                                            viewModel?.playlists?.forEach { (name, list) ->
                                                map[name] = list
                                            }
                                            map
                                        }
                                    }
                                    PlaylistGridView(
                                        viewModel = viewModel,
                                        playlists = allPlaylists,
                                        playlistCovers = viewModel?.playlistCovers ?: emptyMap(),
                                        bottomPadding = bottomBarPadding,
                                        onCreatePlaylist = { viewModel?.createPlaylist(it) },
                                        onCreateSmartPlaylist = { name, rule, limit, isAdvanced, advRule ->
                                            viewModel?.createSmartPlaylist(name, rule, limit, isAdvanced, advRule)
                                        },
                                        onPlaylistClick = { navigateToSubView(SubView.PlaylistDetail(it)) },
                                        onDeletePlaylist = { viewModel?.deletePlaylist(it) }
                                    )
                                }
                            }
                            }
                          }
                        }
                    }
                }
            }
            if (currentSubView != null) {
                // Sub-View Detail Mode (e.g. Songs inside album/artist/genre/folder)
                val subView = currentSubView!!
                val title = when (subView) {
                    is SubView.AlbumDetail -> subView.albumName
                    is SubView.ArtistDetail -> subView.artistName
                    is SubView.GenreDetail -> subView.genreName
                    is SubView.FolderDetail -> subView.folderName
                    is SubView.PlaylistDetail -> subView.playlistName
                    is SubView.HistoryDetail -> if (systemLang == "es") "Historial de Reproducción" else "Playback History"
                    is SubView.RecentlyAddedDetail -> if (systemLang == "es") "Canciones Nuevas" else "Recently Added"
                }
                val typeLabel = when (subView) {
                    is SubView.AlbumDetail -> if (systemLang == "es") "Álbum" else "Album"
                    is SubView.ArtistDetail -> if (systemLang == "es") "Artista" else "Artist"
                    is SubView.GenreDetail -> if (systemLang == "es") "Género" else "Genre"
                    is SubView.FolderDetail -> if (systemLang == "es") "Carpeta" else "Folder"
                    is SubView.PlaylistDetail -> if (systemLang == "es") "Lista" else "Playlist"
                    is SubView.HistoryDetail -> if (systemLang == "es") "Historial" else "History"
                    is SubView.RecentlyAddedDetail -> if (systemLang == "es") "Nuevas" else "New Added"
                }
                 // Modo bajo demanda: populares y discografía de Deezer del artista (en caché 7 días)
                 val artistOnline = rememberArtistOnline((subView as? SubView.ArtistDetail)?.artistName, audioFiles)
                 // Con el perfil en línea, el artista se divide en pestañas: Resumen, En tu biblioteca y Discografía
                 val artistTabbed = subView is SubView.ArtistDetail && artistOnline != null
                 var artistTab by remember(subView) { mutableStateOf(ArtistTab.OVERVIEW) }
                 // Play stats live outside the song list, so only the history view needs to follow them
                 val historyStatsVersion = if (subView is SubView.HistoryDetail) viewModel?.statsVersion?.intValue ?: 0 else 0
                 val subSongs = remember(filteredFiles, audioFiles, subView, viewModel?.playlists, viewModel?.smartPlaylists, playlistSortBy, historyStatsVersion, artistOnline?.topTracks, artistOnline?.matcher) {
                    val baseList = when (subView) {
                        is SubView.AlbumDetail -> {
                            audioFiles.filter { com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(it.album) == com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(subView.albumName) }
                                .sortedWith(
                                    compareBy<AudioFile> { if (it.track > 0) it.track else Int.MAX_VALUE }
                                        .thenBy { it.title.lowercase() }
                                )
                        }
                        is SubView.ArtistDetail -> {
                            // Toda la biblioteca, no la lista filtrada por la búsqueda: si se entra al artista con algo
                            // escrito en el buscador, el perfil solo mostraba las canciones que coincidían (WINGS de BTS)
                            val own = audioFiles.filter { artistSplitter.matches(it.artist, subView.artistName) }
                            // Colaboraciones que Deezer atribuye al artista pero cuya etiqueta solo nombra a otro
                            // (MY BLOOD de Polima WestCoast con Pablo Chill-E): también son suyas en el perfil.
                            val ownIds = own.mapTo(HashSet()) { it.id }
                            val visibleIds = audioFiles.mapTo(HashSet()) { it.id }
                            val collabs = artistOnline?.let { st -> st.topTracks.mapNotNull { st.matcher.findTrack(it) } }.orEmpty()
                                .filter { it.id !in ownIds && it.id in visibleIds }.distinctBy { it.id }
                            own + collabs
                        }
                        is SubView.GenreDetail -> filteredFiles.filter { it.genre == subView.genreName }
                        is SubView.FolderDetail -> filteredFiles.filter { it.folderName == subView.folderName }
                        is SubView.PlaylistDetail -> {
                            viewModel?.smartPlaylists?.get(subView.playlistName)
                                ?: viewModel?.playlists?.get(subView.playlistName) ?: emptyList()
                        }
                        is SubView.HistoryDetail -> {
                            filteredFiles.map { viewModel?.withStats(it) ?: it }
                                .filter { it.lastPlayed > 0L }
                                .sortedByDescending { it.lastPlayed }
                        }
                        is SubView.RecentlyAddedDetail -> {
                            filteredFiles.sortedByDescending { it.dateAdded }
                        }
                    }
                    if (subView is SubView.PlaylistDetail) {
                        when (playlistSortBy) {
                            "Name" -> baseList.sortedBy { it.title.lowercase() }
                            "Artist" -> baseList.sortedBy { it.artist.lowercase() }
                            else -> baseList
                        }
                    } else {
                        baseList
                    }
                }

                val coverPickerLauncher = rememberLauncherForActivityResult(
                    contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null && subView is SubView.PlaylistDetail) {
                        val isSmart = viewModel?.smartPlaylists?.containsKey(subView.playlistName) == true || subView.playlistName == "Más Escuchadas" || subView.playlistName.startsWith("Recomendaciones")
                        if (!isSmart) {
                            val savedPath = savePlaylistCoverLocally(context, subView.playlistName, uri)
                            if (savedPath != null) {
                                viewModel?.setPlaylistCover(subView.playlistName, savedPath)
                            }
                        }
                    }
                }

                val artistImagePickerLauncher = rememberLauncherForActivityResult(
                    contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null && subView is SubView.ArtistDetail) {
                        try {
                            val destFile = com.kevshupp.kevmusicplayer.data.ArtistImageHelper.getArtistImageFile(context, subView.artistName)
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                java.io.FileOutputStream(destFile).use { output ->
                                    input.copyTo(output)
                                }
                            }
                            com.kevshupp.kevmusicplayer.data.ArtistImageHelper.markChanged()
                            // Re-assign to force reload UI
                            val temp = currentSubView
                            currentSubView = null
                            currentSubView = temp
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }

                var showAddSongsDialog by remember(subView) { mutableStateOf(false) }
                Column(modifier = Modifier.fillMaxSize()) {
                    val isSmart = subView is SubView.PlaylistDetail && (viewModel?.smartPlaylists?.containsKey(subView.playlistName) == true || subView.playlistName == "Más Escuchadas" || subView.playlistName.startsWith("Recomendaciones"))
                    
                    // Top Navigation Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { navigateBack() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                        
                        Spacer(modifier = Modifier.weight(1f))
                        
                        // Actions on top right
                        if (subView is SubView.PlaylistDetail) {
                            var showSortMenu by remember { mutableStateOf(false) }
                            
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box {
                                    IconButton(onClick = { showSortMenu = true }) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                                            contentDescription = "Sort Playlist",
                                            tint = MaterialTheme.colorScheme.onBackground
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showSortMenu,
                                        onDismissRequest = { showSortMenu = false },
                                        containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogPanelColor()
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Fecha de agregado", color = Color.White) },
                                            onClick = {
                                                playlistSortBy = "Date"
                                                showSortMenu = false
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.CalendarToday,
                                                    contentDescription = null,
                                                    tint = if (playlistSortBy == "Date") MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.6f)
                                                )
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Nombre", color = Color.White) },
                                            onClick = {
                                                playlistSortBy = "Name"
                                                showSortMenu = false
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.SortByAlpha,
                                                    contentDescription = null,
                                                    tint = if (playlistSortBy == "Name") MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.6f)
                                                )
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Artista", color = Color.White) },
                                            onClick = {
                                                playlistSortBy = "Artist"
                                                showSortMenu = false
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Person,
                                                    contentDescription = null,
                                                    tint = if (playlistSortBy == "Artist") MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.6f)
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                            
                            if (showAddSongsDialog) {
                                AddSongsToPlaylistDialog(
                                    playlistName = subView.playlistName,
                                    audioFiles = audioFiles,
                                    viewModel = viewModel,
                                    onDismiss = { showAddSongsDialog = false }
                                )
                            }
                        } else if (subView is SubView.AlbumDetail) {
                            // Normalizar solo este álbum: mismo análisis y revisión que en Ajustes
                            var showAlbumNormalizer by remember { mutableStateOf(false) }
                            IconButton(
                                enabled = viewModel != null && subSongs.isNotEmpty(),
                                onClick = {
                                    viewModel?.startNormalizeScan(subSongs)
                                    showAlbumNormalizer = true
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoFixHigh,
                                    contentDescription = if (isEs) "Normalizar álbum" else "Normalize album",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }
                            if (showAlbumNormalizer && viewModel != null) {
                                com.kevshupp.kevmusicplayer.ui.screens.dialogs.LibraryNormalizerDialog(
                                    viewModel = viewModel,
                                    title = if (isEs) "Normalizar álbum" else "Normalize album",
                                    onDismiss = {
                                        showAlbumNormalizer = false
                                        com.kevshupp.kevmusicplayer.data.LibraryNormalizer.reset()
                                    }
                                )
                            }
                            IconButton(onClick = { albumForEditing = subView.albumName }) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Edit Album",
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        } else if (subView is SubView.ArtistDetail) {
                            var showArtistMenu by remember { mutableStateOf(false) }
                            val coroutineScope = rememberCoroutineScope()

                            Box {
                                IconButton(onClick = { showArtistMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Edit Artist Cover",
                                        tint = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                                DropdownMenu(
                                    expanded = showArtistMenu,
                                    onDismissRequest = { showArtistMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (isEs) "Elegir de la galería" else "Choose from gallery") },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.Image, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        },
                                        onClick = {
                                            showArtistMenu = false
                                            artistImagePickerLauncher.launch("image/*")
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (isEs) "Buscar foto en línea" else "Search photo online") },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        },
                                        onClick = {
                                            showArtistMenu = false
                                            coroutineScope.launch {
                                                val file = com.kevshupp.kevmusicplayer.data.ArtistImageHelper.downloadArtistImage(context, subView.artistName, force = true)
                                                if (file != null && file.exists()) {
                                                    android.widget.Toast.makeText(context, if (isEs) "Foto actualizada" else "Photo updated", android.widget.Toast.LENGTH_SHORT).show()
                                                } else {
                                                    android.widget.Toast.makeText(context, if (isEs) "No se encontró foto coincidente" else "No matching photo found", android.widget.Toast.LENGTH_SHORT).show()
                                                }
                                                val temp = currentSubView
                                                currentSubView = null
                                                currentSubView = temp
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (isEs) "Eliminar foto" else "Remove photo", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        },
                                        onClick = {
                                            showArtistMenu = false
                                            com.kevshupp.kevmusicplayer.data.ArtistImageHelper.deleteArtistImage(context, subView.artistName)
                                            android.widget.Toast.makeText(context, if (isEs) "Foto eliminada" else "Photo removed", android.widget.Toast.LENGTH_SHORT).show()
                                            val temp = currentSubView
                                            currentSubView = null
                                            currentSubView = temp
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Songs listing under the sub-view
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val origins = remember(subView, viewModel?.blends?.value) {
                            val blend = (subView as? SubView.PlaylistDetail)?.let { viewModel?.blends?.value?.get(it.playlistName) }
                            blend?.from?.mapValues { (_, from) ->
                                when (from) {
                                    com.kevshupp.kevmusicplayer.data.social.BlendFrom.BOTH -> "De ambos"
                                    com.kevshupp.kevmusicplayer.data.social.BlendFrom.MINE -> "Tuya"
                                    com.kevshupp.kevmusicplayer.data.social.BlendFrom.FRIEND -> "De ${blend.friend.name.substringBefore(' ')}"
                                }
                            }.orEmpty()
                        }
                        androidx.compose.runtime.CompositionLocalProvider(LocalSongOrigins provides origins) {
                        SongListView(
                            currentSongId = currentPlayingMediaId,
                            songs = if (artistTabbed && artistTab != ArtistTab.LOCAL) emptyList() else subSongs,
                            showTrackNumbers = subView is SubView.AlbumDetail,
                            listState = subViewSongsListState,
                            isCompact = isCompact,
                            songStyle = librarySongStyle,
                            bottomPadding = bottomBarPadding,
                            // El índice A-Z solo tiene sentido con la lista en orden alfabético
                            showIndex = subView !is SubView.PlaylistDetail || playlistSortBy == "Name",
                            onSongClick = { song ->
                                songForOptionsSheet = song
                                playlistContextForOptionsSheet = if (subView is SubView.PlaylistDetail) {
                                    val isSmart = viewModel?.smartPlaylists?.containsKey(subView.playlistName) == true || subView.playlistName == "Más Escuchadas" || subView.playlistName.startsWith("Recomendaciones")
                                    if (isSmart) null else subView.playlistName
                                } else null
                            },
                            onEditTagsClick = { songForTagEditing = it },
                            onSongLongClick = { song ->
                                if (!isMultiSelectMode) {
                                    isMultiSelectMode = true
                                }
                                if (selectedSongs.contains(song)) {
                                    selectedSongs.remove(song)
                                    if (selectedSongs.isEmpty()) {
                                        isMultiSelectMode = false
                                    }
                                } else {
                                    selectedSongs.add(song)
                                }
                            },
                            playlistContextName = if (subView is SubView.PlaylistDetail) subView.playlistName else null,
                            onPlayNextClick = { viewModel?.playNext(it) },
                            onAddToQueueClick = { viewModel?.addToQueue(it) },
                            onAddToPlaylistClick = { songForPlaylist = it },
                            onRemoveFromPlaylistClick = { viewModel?.removeSongFromPlaylist((subView as? SubView.PlaylistDetail)?.playlistName ?: "", it.id) },
                            selectedSongs = selectedSongs.toSet(),
                            isMultiSelectMode = isMultiSelectMode,
                            onSongSelectToggle = { song ->
                                if (selectedSongs.contains(song)) {
                                    selectedSongs.remove(song)
                                    if (selectedSongs.isEmpty()) {
                                        isMultiSelectMode = false
                                    }
                                } else {
                                    selectedSongs.add(song)
                                }
                            },
                            onSelectionChanged = { newSelection ->
                                selectedSongs.clear()
                                selectedSongs.addAll(newSelection)
                                isMultiSelectMode = newSelection.isNotEmpty()
                            },
                            onPlayDirectly = { song ->
                                markPlaylistSource()
                                onFileClick(song, subSongs)
                            },
                            headerContent = {
                                item {
                                    // Centered Spacious Header
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), Color.Transparent)), RoundedCornerShape(28.dp))
                                            .padding(top = 16.dp, bottom = 24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        // Large Header Image
                                        if (subView is SubView.PlaylistDetail) {
                                            val currentCover = viewModel?.playlistCovers?.get(subView.playlistName)
                                            Box(
                                                modifier = Modifier
                                                    .size(220.dp)
                                                    .shadow(16.dp, RoundedCornerShape(24.dp))
                                                    .clip(RoundedCornerShape(24.dp))
                                                    .background(if (currentCover != null) SolidColor(Color.Transparent) else getGradientForString(subView.playlistName))
                                                    .clickable(enabled = !isSmart) {
                                                        coverPickerLauncher.launch("image/*")
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (currentCover != null) {
                                                    coil.compose.SubcomposeAsyncImage(
                                                        model = java.io.File(currentCover),
                                                        contentDescription = "Playlist Cover",
                                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize(),
                                                        error = {
                                                            Icon(Icons.Rounded.Image, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                                                        }
                                                    )
                                                } else if (subSongs.isNotEmpty()) {
                                                    SongMosaic(subSongs, Modifier.fillMaxSize())
                                                } else {
                                                    Icon(
                                                        imageVector = if (isSmart) Icons.Rounded.AutoAwesome else Icons.Rounded.Edit,
                                                        contentDescription = if (isSmart) "Smart Playlist" else "Edit Cover",
                                                        tint = Color.White.copy(alpha = 0.8f),
                                                        modifier = Modifier.size(48.dp)
                                                    )
                                                }
                                            }
                                        } else if (subView is SubView.AlbumDetail) {
                                            val firstSong = subSongs.firstOrNull()
                                            val artBytes = rememberAlbumArt(firstSong?.uriString)
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .shadow(8.dp, RoundedCornerShape(24.dp))
                                                    .clip(RoundedCornerShape(24.dp))
                                                    .background(getGradientForString(subView.albumName))
                                                    .clickable { albumForCoverEditing = subView.albumName },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                AlbumArtImage(
                                                    bitmap = artBytes,
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentDescription = "Album Cover",
                                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                                    placeholder = {
                                                        Icon(
                                                            imageVector = Icons.Rounded.MusicNote,
                                                            contentDescription = null,
                                                            tint = Color.White.copy(alpha = 0.8f),
                                                            modifier = Modifier.size(48.dp)
                                                        )
                                                    }
                                                )
                                                // Sleek edit overlay icon
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(Color.Black.copy(alpha = 0.2f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Edit,
                                                        contentDescription = "Edit Album Cover",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                            }
                                        } else if (subView is SubView.ArtistDetail) {
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .shadow(8.dp, CircleShape)
                                                    .clip(CircleShape)
                                                    .background(getGradientForString(subView.artistName))
                                                    .clickable { artistImagePickerLauncher.launch("image/*") },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                ArtistImage(
                                                    artist = subView.artistName,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                // Sleek edit overlay icon
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(Color.Black.copy(alpha = 0.2f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Edit,
                                                        contentDescription = "Edit Artist Image",
                                                        tint = Color.White.copy(alpha = 0.8f),
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                            }
                                        } else if (subView is SubView.HistoryDetail) {
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .shadow(8.dp, RoundedCornerShape(24.dp))
                                                    .clip(RoundedCornerShape(24.dp))
                                                    .background(Brush.linearGradient(listOf(Color(0xFF00F0FF), Color(0xFF0083B0)))),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.History,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(64.dp)
                                                )
                                            }
                                        } else if (subView is SubView.RecentlyAddedDetail) {
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .shadow(8.dp, RoundedCornerShape(24.dp))
                                                    .clip(RoundedCornerShape(24.dp))
                                                    .background(Brush.linearGradient(listOf(Color(0xFF11998E), Color(0xFF38EF7D)))),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.NewReleases,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(64.dp)
                                                )
                                            }
                                        } else {
                                            val placeholderText = title.firstOrNull()?.uppercase() ?: "?"
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .shadow(8.dp, RoundedCornerShape(24.dp))
                                                    .clip(RoundedCornerShape(24.dp))
                                                    .background(getGradientForString(title)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = placeholderText,
                                                    fontSize = 48.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                        
                                        Spacer(modifier = Modifier.height(16.dp))
                                        
                                        Text(
                                            text = typeLabel.uppercase(),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            letterSpacing = 1.5.sp
                                        )
                                        
                                        Spacer(modifier = Modifier.height(4.dp))
                                        
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.padding(horizontal = 32.dp)
                                        )
                                        
                                        val songCountText = "${subSongs.size} ${if (subSongs.size == 1) "canción" else "canciones"}"
                                        val totalDurationMs = subSongs.sumOf { it.duration }
                                        val durationText = formatDuration(totalDurationMs)
                                        val subtitleText = when (subView) {
                                            is SubView.AlbumDetail -> {
                                                val artistName = subSongs.firstOrNull()?.artist ?: "Artista Desconocido"
                                                "$artistName • $songCountText • $durationText"
                                            }
                                            else -> "$songCountText • $durationText"
                                        }
                                        
                                        Spacer(modifier = Modifier.height(6.dp))
                                        
                                        Text(
                                            text = subtitleText,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            modifier = Modifier.padding(horizontal = 32.dp)
                                        )
                                        
                                        val blend = (subView as? SubView.PlaylistDetail)?.let { viewModel?.blends?.value?.get(it.playlistName) }
                                        if (blend != null) {
                                            val counts = blend.from.values.groupingBy { it }.eachCount()
                                            val friendName = blend.friend.name.substringBefore(' ')
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(
                                                    "Tuyas" to com.kevshupp.kevmusicplayer.data.social.BlendFrom.MINE,
                                                    "De $friendName" to com.kevshupp.kevmusicplayer.data.social.BlendFrom.FRIEND,
                                                    "De ambos" to com.kevshupp.kevmusicplayer.data.social.BlendFrom.BOTH
                                                ).forEach { (label, from) ->
                                                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)) {
                                                        Text(
                                                            "$label ${counts[from] ?: 0}",
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = MaterialTheme.colorScheme.onBackground,
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(16.dp))
                                        
                                        CollectionActions(
                                            onPlay = {
                                                if (subSongs.isNotEmpty()) {
                                                    markPlaylistSource()
                                                    onFileClick(subSongs.first(), subSongs)
                                                }
                                            },
                                            onShuffle = {
                                                if (subSongs.isNotEmpty()) {
                                                    markPlaylistSource()
                                                    if (onShuffleClick != null) onShuffleClick(subSongs, null)
                                                    else viewModel?.shuffleAll(subSongs, null)?.let { onFileClick(it, subSongs) }
                                                }
                                            },
                                            getLocalized = getLocalized,
                                        ) {
                                            if (subView is SubView.PlaylistDetail && !isSmart) FilledTonalIconButton(onClick = { showAddSongsDialog = true }) {
                                                Icon(Icons.Rounded.Add, contentDescription = getLocalized("Agregar canciones", "Add songs"))
                                            }
                                        }
                                    }
                                }
                                
                                val showLocateButtonSub = scrollTargetIndex != -1
                                if (showLocateButtonSub) {
                                    item {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 4.dp),
                                            contentAlignment = Alignment.CenterEnd
                                        ) {
                                            val disableAnims = com.kevshupp.kevmusicplayer.ui.theme.LocalDisableAnimations.current
                                            IconButton(
                                                onClick = {
                                                    coroutineScope.launch {
                                                        if (disableAnims) {
                                                            subViewSongsListState.scrollToItem(scrollTargetIndex)
                                                        } else {
                                                            subViewSongsListState.animateScrollToItem(scrollTargetIndex)
                                                        }
                                                    }
                                                },
                                                colors = IconButtonDefaults.iconButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                                ),
                                                modifier = Modifier.size(40.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.MusicNote,
                                                    contentDescription = "Ir a canción actual",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                
                                if (artistTabbed) {
                                    artistTabsRow(artistTab, subSongs.size, { artistTab = it }, getLocalized)
                                }
                                if (subView is SubView.ArtistDetail && (!artistTabbed || artistTab != ArtistTab.DISCOGRAPHY)) {
                                    item {
                                        val artistAlbums = remember(subSongs) {
                                            groupByAlbum(subSongs).filterKeys { it.isNotBlank() }
                                        }
                                        if (artistAlbums.isNotEmpty()) {
                                            Text(
                                                text = if (artistTabbed) getLocalized("Tus álbumes", "Your albums") else getLocalized("Álbumes", "Albums"),
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onBackground,
                                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                                            )
                                            LazyRow(
                                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                                contentPadding = PaddingValues(horizontal = 16.dp),
                                                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                                            ) {
                                                items(artistAlbums.keys.toList()) { albumName ->
                                                    val albumSongs = artistAlbums[albumName] ?: emptyList()
                                                    // El álbum completo (como al abrirlo): incluye las colaboraciones,
                                                    // que tienen otro artista ("Bad Bunny, Daddy Yankee")
                                                    val albumTrackCount = (albums[albumName] ?: albums.entries.firstOrNull { com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(it.key) == com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(albumName) }?.value)?.size ?: albumSongs.size
                                                    val firstSong = albumSongs.firstOrNull()
                                                    val artBytes = rememberAlbumArt(firstSong?.uriString)
                                                    
                                                    Column(
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        modifier = Modifier
                                                            .width(100.dp)
                                                            .clickable {
                                                                navigateToSubView(SubView.AlbumDetail(albumName))
                                                            }
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(100.dp)
                                                                .shadow(4.dp, RoundedCornerShape(16.dp))
                                                                .clip(RoundedCornerShape(16.dp))
                                                                .background(getGradientForString(albumName)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            AlbumArtImage(
                                                                bitmap = artBytes,
                                                                modifier = Modifier.fillMaxSize(),
                                                                contentDescription = null,
                                                                contentScale = ContentScale.Crop,
                                                                placeholder = {
                                                                    Icon(
                                                                        imageVector = Icons.Rounded.MusicNote,
                                                                        contentDescription = null,
                                                                        tint = Color.White.copy(alpha = 0.8f),
                                                                        modifier = Modifier.size(32.dp)
                                                                    )
                                                                }
                                                            )
                                                        }
                                                        Spacer(modifier = Modifier.height(6.dp))
                                                        Text(
                                                            text = albumName,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            color = MaterialTheme.colorScheme.onBackground
                                                        )
                                                        Text(
                                                            text = "$albumTrackCount ${if (albumTrackCount == 1) getLocalized("Tema", "Track") else getLocalized("Temas", "Tracks")}",
                                                            fontSize = 10.sp,
                                                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (subView is SubView.ArtistDetail) {
                                    artistOnlineSection(artistOnline, artistTab, viewModel, { onFileClick(it, subSongs) }, { artistTab = it }, getLocalized)
                                }
                            }
                        )
                        }
                        ArtistOnlineAlbumDialog(artistOnline, viewModel, { onFileClick(it, subSongs) }, getLocalized)
                    }
                }
            }
        }

        // Glassmorphic Unified Bottom Navigation & Player Bar
        BottomNavBar(
            // Un artista, álbum o lista abierto desde el buscador sigue siendo "Buscar" para quien lo usa
            currentScreen = if (panelPlaylist != null) "home"
                else if (currentSubView != null && viewModel?.returnToSearchOnDetailBack?.value == true) "search" else "library",
            player = player,
            onMiniPlayerClick = onMiniPlayerClick,
            onTabSelected = { tab ->
                if (panelPlaylist != null) {
                    onPanelClosed()
                    if (tab == "search") onNavigateToSearch() else if (tab == "library") onNavigateToLibrary()
                } else if (tab == "home") {
                    viewModel?.returnToSearchOnDetailBack?.value = false
                    onNavigateToHome()
                } else if (tab == "search") {
                    viewModel?.returnToSearchOnDetailBack?.value = false
                    onNavigateToSearch()
                } else if (viewModel?.returnToSearchOnDetailBack?.value == true) {
                    // "Biblioteca" desde un detalle abierto por el buscador: a la biblioteca de verdad
                    viewModel.returnToSearchOnDetailBack.value = false
                    subViewHistory.clear()
                    currentSubView = null
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        // Settings are now handled by full screen SettingsScreen

        selectionBar(if (player?.currentMediaItem != null) 172.dp else 92.dp)
    }

    if (confirmDeleteSelected) {
        val context = LocalContext.current
        val count = selectedSongs.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text(getLocalized("¿Eliminar $count canciones?", "Delete $count songs?"), fontWeight = FontWeight.Bold) },
            text = { Text(getLocalized("Se borrarán los archivos del dispositivo. No se puede deshacer.", "The files will be deleted from the device. This can't be undone.")) },
            confirmButton = {
                TextButton(onClick = {
                    val ids = selectedSongs.map { it.id }
                    confirmDeleteSelected = false
                    isMultiSelectMode = false
                    selectedSongs.clear()
                    viewModel?.deleteSongs(context, ids) {}
                }) { Text(getLocalized("Eliminar", "Delete"), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) { Text(getLocalized("Cancelar", "Cancel")) }
            }
        )
    }

    if (albumToDelete != null) {
        val context = LocalContext.current
        val albumName = albumToDelete!!.first
        val albumSongs = albumToDelete!!.second
        AlertDialog(
            onDismissRequest = { albumToDelete = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(getLocalized("¿Eliminar álbum?", "Delete Album?"), fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column {
                    Text(getLocalized("¿Estás seguro de que deseas eliminar permanentemente todas las canciones de este álbum de tu dispositivo?", "Are you sure you want to permanently delete all tracks from this album from your device?"), color = Color.White.copy(alpha = 0.8f))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(albumName, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("${albumSongs.size} ${if (albumSongs.size == 1) getLocalized("Tema", "Track") else getLocalized("Temas", "Tracks")}", fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val songIds = albumSongs.map { it.id }
                        albumToDelete = null
                        viewModel?.deleteSongs(context, songIds) {
                            android.widget.Toast.makeText(context, getLocalized("Álbum eliminado", "Album deleted"), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(getLocalized("Eliminar", "Delete"), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { albumToDelete = null }) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (albumForPlaylist != null && viewModel != null) {
        val albumSongs = albumForPlaylist!!.second
        AlertDialog(
            onDismissRequest = { albumForPlaylist = null },
            title = { Text(getLocalized("Agregar álbum a playlist", "Add Album to Playlist"), color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                val list = viewModel.playlists.keys.toList()
                if (list.isEmpty()) {
                    Text(getLocalized("No tienes listas de reproducción creadas. Crea una primero en la pestaña 'PLAYLISTS'.", "You don't have any playlists created. Create one first in the 'PLAYLISTS' tab."), color = Color.White.copy(alpha = 0.7f))
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
                    ) {
                        items(list, key = { it }) { name ->
                            Card(
                                onClick = {
                                    val songIds = albumSongs.map { it.id }
                                    viewModel.addSongsToPlaylist(name, songIds)
                                    albumForPlaylist = null
                                    android.widget.Toast.makeText(context, getLocalized("Álbum agregado a playlist", "Album added to playlist"), android.widget.Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.05f))
                            ) {
                                Text(
                                    text = name,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { albumForPlaylist = null }) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (albumToEdit != null && viewModel != null) {
        val oldAlbumName = albumToEdit!!.first
        val albumSongs = albumToEdit!!.second
        val initialArtist = remember(albumSongs) { albumSongs.firstOrNull()?.artist ?: "" }
        var newAlbumName by remember { mutableStateOf(oldAlbumName) }
        var newArtistName by remember { mutableStateOf(initialArtist) }
        AlertDialog(
            onDismissRequest = { albumToEdit = null },
            title = { Text(getLocalized("Editar metadatos del álbum", "Edit Album Metadata"), color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextField(
                        value = newAlbumName,
                        onValueChange = { newAlbumName = it },
                        label = { Text(getLocalized("Nombre del Álbum", "Album Name")) },
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.White.copy(alpha = 0.05f),
                            unfocusedContainerColor = Color.White.copy(alpha = 0.05f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = newArtistName,
                        onValueChange = { newArtistName = it },
                        label = { Text(getLocalized("Nombre del Artista", "Artist Name")) },
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.White.copy(alpha = 0.05f),
                            unfocusedContainerColor = Color.White.copy(alpha = 0.05f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newAlbumName
                        val artist = newArtistName
                        val songs = albumSongs
                        albumToEdit = null
                        viewModel.updateAlbumMetadata(context, oldAlbumName, songs, name, artist) {
                            android.widget.Toast.makeText(context, getLocalized("Metadatos de álbum actualizados", "Album metadata updated"), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text(getLocalized("Guardar", "Save"), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { albumToEdit = null }) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (albumToShowInfo != null) {
        val albumName = albumToShowInfo!!.first
        val albumSongs = albumToShowInfo!!.second
        val artist = remember(albumSongs) { albumSongs.firstOrNull()?.artist ?: "Unknown Artist" }
        val totalSize = remember(albumSongs) {
            var sumBytes = 0L
            albumSongs.forEach { song ->
                try {
                    val path = getPhysicalPath(context, song.id, song.uriString)
                    if (!path.isNullOrBlank()) {
                        val file = java.io.File(path)
                        if (file.exists()) {
                            sumBytes += file.length()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            if (sumBytes > 0) {
                val units = arrayOf("B", "KB", "MB", "GB")
                val digitGroups = (Math.log10(sumBytes.toDouble()) / Math.log10(1024.0)).toInt()
                String.format(java.util.Locale.US, "%.2f %s", sumBytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
            } else {
                "Unknown Size"
            }
        }
        val totalDuration = remember(albumSongs) {
            val sumMs = albumSongs.sumOf { it.duration }
            val hrs = sumMs / 3600000
            val mins = (sumMs % 3600000) / 60000
            val secs = (sumMs % 60000) / 1000
            if (hrs > 0) {
                String.format(java.util.Locale.US, "%d:%02d:%02d", hrs, mins, secs)
            } else {
                String.format(java.util.Locale.US, "%d:%02d", mins, secs)
            }
        }
        val formats = remember(albumSongs) {
            albumSongs.map { song ->
                val path = getPhysicalPath(context, song.id, song.uriString)
                path?.substringAfterLast('.', "MP3")?.uppercase() ?: "MP3"
            }.distinct().joinToString(", ")
        }
        val paths = remember(albumSongs) {
            albumSongs.map { song ->
                val path = getPhysicalPath(context, song.id, song.uriString)
                path?.substringBeforeLast('/', "") ?: ""
            }.distinct().filter { it.isNotEmpty() }.joinToString("\n")
        }

        AlertDialog(
            onDismissRequest = { albumToShowInfo = null },
            title = { Text(getLocalized("Información del Álbum", "Album Information"), color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(getLocalized("Álbum: $albumName", "Album: $albumName"), fontWeight = FontWeight.Bold, color = Color.White)
                    Text(getLocalized("Artista: $artist", "Artist: $artist"), color = Color.White.copy(alpha = 0.8f))
                    Text(getLocalized("Temas: ${albumSongs.size}", "Tracks: ${albumSongs.size}"), color = Color.White.copy(alpha = 0.8f))
                    Text(getLocalized("Duración Total: $totalDuration", "Total Duration: $totalDuration"), color = Color.White.copy(alpha = 0.8f))
                    Text(getLocalized("Tamaño Total: $totalSize", "Total Size: $totalSize"), color = Color.White.copy(alpha = 0.8f))
                    Text(getLocalized("Formatos: $formats", "Formats: $formats"), color = Color.White.copy(alpha = 0.8f))
                    if (paths.isNotEmpty()) {
                        Text(getLocalized("Ubicaciones:\n$paths", "Locations:\n$paths"), fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { albumToShowInfo = null }) {
                    Text(getLocalized("Cerrar", "Close"), fontWeight = FontWeight.Bold)
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (songToDelete != null) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { songToDelete = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(getLocalized("¿Eliminar canción?", "Delete Track?"), fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column {
                    Text(getLocalized("¿Estás seguro de que deseas eliminar permanentemente esta canción de tu dispositivo?", "Are you sure you want to permanently delete this track from your device?"), color = Color.White.copy(alpha = 0.8f))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(songToDelete!!.title, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(songToDelete!!.artist, fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toDelete = songToDelete!!
                        songToDelete = null
                        viewModel?.deleteSong(context, toDelete.id)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(getLocalized("Eliminar", "Delete"), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { songToDelete = null }) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (songForPlaylist != null && viewModel != null) {
        AlertDialog(
            onDismissRequest = { songForPlaylist = null },
            title = { Text("Agregar a playlist", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                val list = viewModel.playlists.keys.toList()
                if (list.isEmpty()) {
                    Text("No tienes listas de reproducción creadas. Crea una primero en la pestaña 'PLAYLISTS'.", color = Color.White.copy(alpha = 0.7f))
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
                    ) {
                        items(list, key = { it }) { name ->
                            Card(
                                onClick = {
                                    if (isMultiSelectMode) {
                                        selectedSongs.forEach { viewModel.addSongToPlaylist(name, it.id) }
                                        isMultiSelectMode = false
                                        selectedSongs.clear()
                                    } else {
                                        viewModel.addSongToPlaylist(name, songForPlaylist!!.id)
                                    }
                                    songForPlaylist = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(name, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { songForPlaylist = null }) {
                    Text("Cancelar", color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor()
        )
    }

    if (songForTagEditing != null) {
        TagEditorDialog(
            song = songForTagEditing!!,
            viewModel = viewModel,
            onDismiss = { songForTagEditing = null }
        )
    }


    if (songForOptionsSheet != null) {
        SongOptionsBottomSheet(
            song = songForOptionsSheet!!,
            playlistContextName = playlistContextForOptionsSheet,
            // La lista abierta o, fuera de una, aquella desde la que está sonando
            sourceName = (currentSubView as? SubView.PlaylistDetail)?.playlistName
                ?: viewModel?.playSource?.takeIf { songForOptionsSheet!!.id == currentPlayingMediaId && currentPlayingMediaId.toString() in it.ids }?.title,
            onDismissRequest = { songForOptionsSheet = null },
            onPlayNextClick = {
                val s = songForOptionsSheet!!
                songForOptionsSheet = null
                viewModel?.playNext(s)
            },
            onAddToQueueClick = {
                val s = songForOptionsSheet!!
                songForOptionsSheet = null
                viewModel?.addToQueue(s)
            },
            onAddToPlaylistClick = {
                val s = songForOptionsSheet!!
                songForOptionsSheet = null
                songForPlaylist = s
            },
            onRemoveFromPlaylistClick = {
                val s = songForOptionsSheet!!
                val ctx = playlistContextForOptionsSheet!!
                songForOptionsSheet = null
                viewModel?.removeSongFromPlaylist(ctx, s.id)
            },
            onEditMetadataClick = {
                val s = songForOptionsSheet!!
                songForOptionsSheet = null
                songForTagEditing = s
            },
            onDeleteClick = {
                val s = songForOptionsSheet!!
                songForOptionsSheet = null
                songToDelete = s
            }
        )
    }

    if (albumForCoverEditing != null) {
        AlbumCoverEditorDialog(
            albumName = albumForCoverEditing!!,
            viewModel = viewModel,
            onDismiss = { albumForCoverEditing = null }
        )
    }

    if (albumForEditing != null) {
        AlbumEditorDialog(
            albumName = albumForEditing!!,
            viewModel = viewModel,
            onDismiss = { newName ->
                if (newName != null && currentSubView is SubView.AlbumDetail) {
                    currentSubView = SubView.AlbumDetail(newName)
                }
                albumForEditing = null
            }
        )
    }

    MusicInsightsScreen(
        visible = showInsights,
        onDismiss = { showInsights = false },
        audioFiles = if (showInsights) viewModel?.listenedSongs ?: audioFiles else audioFiles,
        getLocalized = getLocalized,
        onResetStats = viewModel?.let { vm -> { vm.resetPlayStats() } },
        onPlaySongs = { songs, startIndex ->
            val first = songs.getOrNull(startIndex) ?: songs.firstOrNull()
            if (first != null) {
                onFileClick(first, songs)
            }
        },
        onCreatePlaylist = { name, songs ->
            if (viewModel != null) {
                viewModel.createPlaylist(name)
                songs.forEach { s ->
                    viewModel.addSongToPlaylist(name, s.id)
                }
                android.widget.Toast.makeText(
                    context,
                    getLocalized("Playlist '$name' creada", "Playlist '$name' created"),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    )

}

/** 0 = mejor. Título exacto, empieza, palabra, contiene; luego artista; luego el resto. */
internal fun searchRelevance(song: AudioFile, query: String): Int {
    val q = query.lowercase()
    val title = song.title.stripAccents().lowercase().trim()
    val artist = song.artist.stripAccents().lowercase().trim()
    fun wordStart(text: String, t: String = q) = text.split(SEARCH_WORD_SPLIT).any { it.startsWith(t) }
    val terms = q.split(' ').filter { it.isNotBlank() }
    if (terms.size > 1) {
        // "run bts": el título "Run" y el artista "BTS" reparten las palabras.
        val inTitle = terms.filter { wordStart(title, it) }
        val rest = terms - inTitle.toSet()
        val restInArtist = rest.all { wordStart(artist, it) || artist.contains(it) }
        return when {
            inTitle.size == terms.size -> if (title == q) 0 else 1
            inTitle.isNotEmpty() && restInArtist -> if (inTitle.joinToString(" ") == title) 0 else 2
            inTitle.isNotEmpty() -> 3
            else -> 5
        }
    }
    return when {
        title == q -> 0
        title.startsWith(q) -> 1
        wordStart(title) -> 2
        title.contains(q) -> 3
        artist == q -> 4
        artist.startsWith(q) || wordStart(artist) -> 5
        artist.contains(q) -> 6
        else -> 7
    }
}

private val SEARCH_WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")

fun String.stripAccents(): String {
    val normalized = java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD)
    return COMBINING_MARKS.replace(normalized, "")
}

private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")

/**
 * Agrupa por álbum sin distinguir mayúsculas ni tildes ("WINGS" y "wings" son uno). El nombre que se muestra es
 * el más repetido entre sus canciones.
 */
internal fun groupByAlbum(songs: List<com.kevshupp.kevmusicplayer.data.AudioFile>): Map<String, List<com.kevshupp.kevmusicplayer.data.AudioFile>> =
    songs.groupBy { com.kevshupp.kevmusicplayer.data.LibraryNormalizer.albumKey(it.album) }.values.associate { group ->
        group.groupingBy { it.album }.eachCount().maxByOrNull { it.value }!!.key to group
    }


private data class LibraryViewInput(
    val files: List<AudioFile>,
    val query: String,
    val sortBy: String,
    val searchIndex: Map<Long, String>?,
    val splitter: com.kevshupp.kevmusicplayer.data.ArtistSplitter
)

private class LibraryView(
    val filtered: List<AudioFile>,
    val albums: Map<String, List<AudioFile>>,
    val artists: Map<String, List<AudioFile>>,
    val genres: Map<String, List<AudioFile>>,
    val folders: Map<String, List<AudioFile>>
)

private fun computeLibraryView(
    files: List<AudioFile>,
    query: String,
    sortBy: String,
    searchIndex: Map<Long, String>?,
    artistSplitter: com.kevshupp.kevmusicplayer.data.ArtistSplitter
): LibraryView {
            val queryClean = query.stripAccents().trim()
            val filtered = if (queryClean.isEmpty()) {
                files
            } else {
                val terms = queryClean.split(WHITESPACE_REGEX)
                val sIndex = searchIndex
                files.filter { song ->
                    val fullText = sIndex?.get(song.id) ?: "${song.title.stripAccents()} ${song.artist.stripAccents()} ${song.album.stripAccents()} ${song.genre.stripAccents()}"
                    terms.all { term -> fullText.contains(term, ignoreCase = true) }
                }
            }
            val sorted = when (sortBy) {
                "Alphabetical" -> filtered.sortedWith { songA, songB ->
                    val charA = songA.title.firstOrNull()?.uppercaseChar() ?: '#'
                    val charB = songB.title.firstOrNull()?.uppercaseChar() ?: '#'
                    
                    val typeA = when {
                        charA.isDigit() -> 0  // '#'
                        charA in 'A'..'Z' -> 1 // Letters
                        else -> 2             // '?'
                    }
                    val typeB = when {
                        charB.isDigit() -> 0
                        charB in 'A'..'Z' -> 1
                        else -> 2
                    }
                    
                    if (typeA != typeB) {
                        typeA.compareTo(typeB)
                    } else {
                        songA.title.lowercase().compareTo(songB.title.lowercase())
                    }
                }
                "Artist" -> filtered.sortedBy { it.artist.lowercase() }
                "Duration" -> filtered.sortedByDescending { it.duration }
                else -> filtered
            }
            // Al buscar: primero coincidencias de título, luego de artista (orden estable).
            val result = if (queryClean.isEmpty()) sorted else sorted.sortedBy { searchRelevance(it, queryClean) }

            return LibraryView(
                filtered = result,
                albums = groupByAlbum(result).mapValues { (_, songs) ->
                    songs.sortedWith(
                        compareBy<AudioFile> { if (it.track > 0) it.track else Int.MAX_VALUE }
                            .thenBy { it.title.lowercase() }
                    )
                },
                artists = result.flatMap { file -> artistSplitter.split(file.artist).map { it to file } }
                    .groupBy({ it.first }, { it.second }),
                genres = result.groupBy { it.genre },
                folders = result.groupBy { it.folderName }
            )
}
