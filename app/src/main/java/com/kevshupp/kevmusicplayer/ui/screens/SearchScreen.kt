package com.kevshupp.kevmusicplayer.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import coil.compose.SubcomposeAsyncImage
import com.kevshupp.kevmusicplayer.data.ArtistSplitter
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.LibraryNormalizer
import com.kevshupp.kevmusicplayer.data.telegram.DeezerAlbum
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import com.kevshupp.kevmusicplayer.ui.screens.dialogs.TagEditorDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private enum class SearchFilter(val es: String, val en: String) {
    ALL("Todo", "All"), SONGS("Canciones", "Songs"), ARTISTS("Artistas", "Artists"),
    ALBUMS("Álbumes", "Albums"), PLAYLISTS("Listas", "Playlists")
}

/** Un resultado de la lista mezclada. [score] es qué tan bien responde al texto; [plays] desempata lo tuyo. */
private sealed class Hit(val filter: SearchFilter, val key: String, val score: Int, val plays: Int, val online: Boolean) {
    class Song(val song: AudioFile, score: Int) : Hit(SearchFilter.SONGS, "s${song.id}", score, song.playCount, false)
    class Artist(val name: String, val songs: Int, score: Int, plays: Int) : Hit(SearchFilter.ARTISTS, "ar$name", score, plays, false)
    class Album(val name: String, val artist: String, val cover: String, score: Int, plays: Int) : Hit(SearchFilter.ALBUMS, "al$name", score, plays, false)
    class Playlist(val name: String, val songs: Int, score: Int) : Hit(SearchFilter.PLAYLISTS, "p$name", score, 0, false)
    /** [cached]: ya está en la caché temporal, cuenta como tuya. */
    class OnlineSong(val track: com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack, score: Int, cached: Boolean = false) :
        Hit(SearchFilter.SONGS, "os${track.id}", score, 0, !cached)
    class OnlineArtist(val artist: com.kevshupp.kevmusicplayer.data.telegram.DeezerArtist, score: Int) : Hit(SearchFilter.ARTISTS, "oar${artist.id}", score, 0, true)
    class OnlineAlbum(val album: DeezerAlbum, score: Int) : Hit(SearchFilter.ALBUMS, "oal${album.id}", score, 0, true)
    class OnlinePlaylist(val list: DeezerAlbum) : Hit(SearchFilter.PLAYLISTS, "opl${list.id}", 1, list.fans, true)
}

private fun plain(text: String) = text.stripAccents().lowercase().trim()

/** 3 exacto, 2 empieza igual, 1 contiene todas las palabras, 0 nada. Los textos llegan ya por [plain]. */
private fun matchScore(q: String, words: List<String>, name: String, by: String): Int {
    val full = "$by $name".trim()
    return when {
        name == q || full == q || "$name $by" == q -> 3
        name.startsWith(q) || full.startsWith(q) -> 2
        words.all { it in full } -> 1
        else -> 0
    }
}

private fun fansText(fans: Int) = when {
    fans <= 0 -> ""
    fans >= 1_000_000 -> " · ♥ %.1fM".format(fans / 1_000_000.0)
    fans >= 1_000 -> " · ♥ ${fans / 1_000}k"
    else -> " · ♥ $fans"
}

private val spaces = Regex("\\s+")

private fun localHits(
    files: List<AudioFile>, splitter: ArtistSplitter, playlists: List<Pair<String, Int>>,
    searchIndex: Map<Long, String>?, query: String
): List<Hit> {
    val q = plain(query)
    if (q.isEmpty()) return emptyList()
    val words = q.split(spaces)
    fun score(name: String, by: String = "") = matchScore(q, words, plain(name), plain(by))

    val hits = mutableListOf<Hit>()
    files.forEach { song ->
        // El índice ya trae título, artista, álbum y género sin tildes: descarta rápido
        val text = searchIndex?.get(song.id) ?: plain("${song.title} ${song.artist} ${song.album} ${song.genre}")
        if (words.all { text.contains(it, ignoreCase = true) }) hits += Hit.Song(song, score(song.title, song.artist))
    }
    files.flatMap { f -> splitter.split(f.artist).map { it to f } }.groupBy({ it.first }, { it.second }).forEach { (name, songs) ->
        val s = score(name)
        if (s > 0) hits += Hit.Artist(name, songs.size, s, songs.sumOf { it.playCount })
    }
    files.groupBy { LibraryNormalizer.albumKey(it.album) }.values.forEach { songs ->
        val name = songs.first().album
        if (LibraryNormalizer.isUnknown(name)) return@forEach
        val artist = splitter.primary(songs.first().artist)
        val s = score(name, artist)
        if (s > 0) hits += Hit.Album(name, artist, songs.first().uriString, s, songs.sumOf { it.playCount })
    }
    playlists.forEach { (name, size) ->
        val s = score(name)
        if (s > 0) hits += Hit.Playlist(name, size, s)
    }
    return hits
}

/** Lo que sale de recorrer toda la biblioteca. Se calcula fuera del hilo principal: al abrir Buscar se notaba. */
private class SearchData(
    val splitter: ArtistSplitter,
    val libraryArtists: Set<String>,
    val topArtists: List<String>,
    val lastPlayed: List<AudioFile>
)

/** La última calculada: al volver a Buscar se pinta al momento mientras se rehace. */
private var cachedSearchData: SearchData? = null

private fun searchData(songs: List<AudioFile>): SearchData {
    val splitter = ArtistSplitter(songs.map { it.artist }.distinct())
    val split = songs.map { splitter.split(it.artist) to it.playCount }
    val top = split.flatMap { (names, plays) -> names.map { it to plays } }
        .filterNot { LibraryNormalizer.isUnknown(it.first) }
        .groupBy({ it.first }, { it.second })
        .entries.sortedByDescending { it.value.sum() }.take(6).map { it.key }
    return SearchData(
        splitter, split.flatMap { it.first }.toSet(), top,
        songs.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.take(8)
    )
}

private object RecentSearches {
    private const val KEY = "recent"
    private fun prefs(context: Context) = context.getSharedPreferences("search_prefs", Context.MODE_PRIVATE)

    fun load(context: Context): List<String> = runCatching {
        val a = JSONArray(prefs(context).getString(KEY, "[]"))
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    fun save(context: Context, list: List<String>) =
        prefs(context).edit().putString(KEY, JSONArray(list).toString()).apply()
}

/**
 * Buscador en una sola lista (botón «Buscar» de la barra inferior): canciones, artistas, álbumes y listas mezclados, y con
 * el modo bajo demanda también lo que no tienes. Primero todo lo tuyo (biblioteca y temporales en caché), después lo
 * en línea; dentro de cada grupo, lo que mejor coincide y lo que más escuchas. [onOpenLibrary] recibe el tipo de vista de la Biblioteca ("Artist", "Album", "Playlist") y su nombre.
 */
@Composable
fun SearchScreen(
    audioFiles: List<AudioFile>,
    player: Player?,
    viewModel: MediaBrowserViewModel?,
    onFileClick: (AudioFile, List<AudioFile>?) -> Unit,
    onMiniPlayerClick: () -> Unit,
    onOpenLibrary: (String, String) -> Unit,
    onTabSelected: (String) -> Unit,
    isActive: Boolean = true
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val isEs = remember { context.resources.configuration.locales[0].language == "es" }
    val getLocalized = { es: String, en: String -> if (isEs) es else en }

    // En el ViewModel: al abrir un artista la pantalla sale de la pila y al volver debe seguir la búsqueda
    var localQuery by remember { mutableStateOf("") }
    val queryState = viewModel?.searchScreenQuery
    val query = queryState?.value ?: localQuery
    fun setQuery(text: String) { if (queryState != null) queryState.value = text else localQuery = text }
    var filterName by rememberSaveable { mutableStateOf(SearchFilter.ALL.name) }
    val filter = SearchFilter.valueOf(filterName)

    var recents by remember { mutableStateOf(RecentSearches.load(context)) }
    var allRecents by rememberSaveable { mutableStateOf(false) }
    fun remember() {
        val text = query.trim()
        if (text.isEmpty()) return
        recents = (listOf(text) + recents.filterNot { it.equals(text, true) }).take(10)
        RecentSearches.save(context, recents)
    }

    BackHandler(enabled = isActive) { if (query.isNotEmpty()) setQuery("") else onTabSelected("home") }

    val songs = viewModel?.audioFilesWithStats ?: audioFiles
    val data by produceState(cachedSearchData, songs, songs.size) {
        val files = songs.toList()
        value = withContext(Dispatchers.Default) { searchData(files) }.also { cachedSearchData = it }
    }
    val playlists = viewModel?.playlists?.map { it.key to it.value.size }.orEmpty()
    val index = viewModel?.searchIndex
    val local by produceState(emptyList<Hit>(), query, songs, data, playlists, index) {
        val splitter = data?.splitter ?: return@produceState
        val files = songs.toList()
        value = withContext(Dispatchers.Default) { localHits(files, splitter, playlists, index, query) }
    }

    val onlineSongs = rememberOnDemandSearch(query, audioFiles)
    val libraryArtists = data?.libraryArtists.orEmpty()
    val onlineArtists = rememberOnDemandArtistSearch(query, libraryArtists)
    val onlineAlbums = rememberOnDemandAlbumSearch(query, audioFiles)

    val onlinePlaylists = rememberOnDemandPlaylistSearch(query, enabled = filter == SearchFilter.PLAYLISTS)

    // Las temporales que siguen en caché: se buscan aquí porque Deezer no siempre las devuelve
    val cached by produceState(emptyList<com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack>(), query) {
        value = withContext(Dispatchers.IO) {
            val words = plain(query).split(spaces).filter { it.isNotEmpty() }
            val od = com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
            if (words.isEmpty()) emptyList() else od.temporarySongs(context)
                .filter { song -> val text = plain("${song.title} ${song.artist} ${song.album}"); words.all { it in text } }
                .filter { od.isCached(context, -it.id) }
                .mapNotNull { od.track(context, -it.id) }
        }
    }

    val results = remember(local, cached, onlineSongs.tracks, onlineArtists.artists, onlineAlbums.albums, onlinePlaylists.playlists, filter, query) {
        val q = plain(query)
        if (q.isEmpty()) return@remember emptyList<Hit>()
        val words = q.split(spaces)
        // Lo que Deezer devuelve responde a la búsqueda aunque el texto no coincida (título en otro idioma)
        fun score(name: String, by: String = "") = matchScore(q, words, plain(name), plain(by)).coerceAtLeast(1)
        val cachedIds = cached.mapTo(HashSet()) { it.id }
        val online: List<Hit> = cached.map { Hit.OnlineSong(it, score(it.title, it.artist), cached = true) } +
            onlineSongs.tracks.filterNot { it.id in cachedIds }.map { Hit.OnlineSong(it, score(it.title, it.artist)) } +
            onlineArtists.artists.distinctBy { plain(it.name) }.map { Hit.OnlineArtist(it, score(it.name)) } +
            onlineAlbums.albums.filter { onlineAlbums.dialogState.matcher.albumSongCount(it) == 0 }
                .map { Hit.OnlineAlbum(it, score(it.title, it.artist)) } +
            onlinePlaylists.playlists.map { Hit.OnlinePlaylist(it) }
        // Orden estable: en línea conserva el orden de relevancia de Deezer
        val ranked = (local + online).sortedWith(
            compareBy<Hit> { it.online }.thenByDescending { it.score }.thenByDescending { it.plays }
        )
        if (filter != SearchFilter.ALL) ranked.filter { it.filter == filter }
        else ranked.filterNot { it is Hit.OnlinePlaylist }.let { ranked ->
            // En "Todo", un tope por tipo para que las canciones no tapen lo demás
            val seen = HashMap<Pair<SearchFilter, Boolean>, Int>()
            ranked.filter { hit ->
                val cap = when (hit.filter) {
                    SearchFilter.SONGS -> if (hit.online) 10 else 30
                    SearchFilter.ALBUMS -> if (hit.online) 5 else 8
                    else -> if (hit.online) 3 else 5
                }
                val n = (seen[hit.filter to hit.online] ?: 0) + 1
                seen[hit.filter to hit.online] = n
                n <= cap
            }
        }
    }
    val topArtists = data?.topArtists.orEmpty()
    val lastPlayed = data?.lastPlayed.orEmpty()
    val queue = remember(results) { results.filterIsInstance<Hit.Song>().map { it.song } }
    val loading = onlineSongs.loading || onlineArtists.loading || onlineAlbums.loading || onlinePlaylists.loading

    var optionsFor by remember { mutableStateOf<AudioFile?>(null) }
    var playlistFor by remember { mutableStateOf<AudioFile?>(null) }
    var editing by remember { mutableStateOf<AudioFile?>(null) }
    var deleting by remember { mutableStateOf<AudioFile?>(null) }

    val listState = rememberLazyListState()
    // También al cambiar el primer resultado: lo tuyo se calcula después que lo en línea en caché y la lista,
    // anclada en la fila que ya pintó, lo dejaba fuera de vista por arriba
    LaunchedEffect(query, filter, results.firstOrNull()?.key) { listState.scrollToItem(0) }
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) focus.clearFocus() }
    val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPadding = (if (player?.currentMediaItem != null) 176.dp else 104.dp) + navBarInset

    // Mismo degradado que Inicio y Biblioteca: con `background` a secas no se veía el color del tema
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.background))
        )
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Text(
                getLocalized("Buscar", "Search"),
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 8.dp)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { setQuery(it) },
                placeholder = { Text(getLocalized("Canciones, artistas, álbumes…", "Songs, artists, albums…"), fontSize = 14.sp, maxLines = 1) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.primary) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { setQuery("") }) {
                        Icon(Icons.Rounded.Close, getLocalized("Borrar", "Clear"))
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { remember(); focus.clearFocus() }),
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = MaterialTheme.colorScheme.onBackground,
                    unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                    unfocusedBorderColor = Color.Transparent
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            )
            // Sin texto no hay nada que filtrar
            if (query.isNotBlank()) LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(SearchFilter.entries, key = { it.name }) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filterName = f.name },
                        label = { Text(getLocalized(f.es, f.en), fontSize = 13.sp) },
                        shape = RoundedCornerShape(50),
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            labelColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                }
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = bottomPadding),
                modifier = Modifier.fillMaxSize()
            ) {
                if (query.isBlank()) {
                    if (recents.isNotEmpty()) item(key = "recent_header") { SearchHeader(getLocalized("Búsquedas recientes", "Recent searches")) }
                    items(if (allRecents) recents else recents.take(5), key = { "r$it" }) { text ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { setQuery(text); focus.clearFocus() }.padding(start = 8.dp)
                        ) {
                            Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                            Spacer(Modifier.width(12.dp))
                            Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { recents = recents - text; RecentSearches.save(context, recents) }) {
                                Icon(Icons.Rounded.Close, getLocalized("Quitar", "Remove"), tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                            }
                        }
                    }
                    if (recents.size > 5) item(key = "recent_more") {
                        TextButton(onClick = { allRecents = !allRecents }, modifier = Modifier.padding(start = 4.dp)) {
                            Icon(if (allRecents) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (allRecents) getLocalized("Ver menos", "Show less") else getLocalized("Ver más (${recents.size - 5})", "Show more (${recents.size - 5})"))
                        }
                    }
                    if (topArtists.isNotEmpty()) item(key = "top_header") { SearchHeader(getLocalized("Tus artistas", "Your artists")) }
                    items(topArtists.chunked(3), key = { "top_" + it.first() }) { row ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            row.forEach { name ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                        .clickable { onOpenLibrary("Artist", name) }.padding(6.dp)
                                ) {
                                    ArtistImage(name, Modifier.size(88.dp).clip(CircleShape))
                                    Spacer(Modifier.height(6.dp))
                                    Text(name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    if (lastPlayed.isNotEmpty()) item(key = "last_header") { SearchHeader(getLocalized("Escuchado hace poco", "Recently played")) }
                    items(lastPlayed, key = { "last_${it.id}" }) { song ->
                        SearchRow(
                            title = song.title,
                            subtitle = song.artist,
                            onClick = { onFileClick(song, lastPlayed) },
                            onMore = { optionsFor = song }
                        ) { SongArt(song.uriString) }
                    }
                } else {
                    items(results, key = { it.key }) { hit ->
                        when (hit) {
                            is Hit.Song -> SearchRow(
                                title = hit.song.title,
                                subtitle = getLocalized("Canción", "Song") + " · " + hit.song.artist,
                                onClick = { remember(); focus.clearFocus(); onFileClick(hit.song, queue) },
                                onMore = { focus.clearFocus(); optionsFor = hit.song }
                            ) { SongArt(hit.song.uriString) }
                            is Hit.Artist -> SearchRow(
                                title = hit.name,
                                subtitle = getLocalized("Artista · ${hit.songs} canciones", "Artist · ${hit.songs} songs"),
                                onClick = { remember(); onOpenLibrary("Artist", hit.name) }
                            ) { ArtistImage(hit.name, Modifier.size(52.dp).clip(CircleShape)) }
                            is Hit.Album -> SearchRow(
                                title = hit.name,
                                subtitle = getLocalized("Álbum", "Album") + " · " + hit.artist,
                                onClick = { remember(); onOpenLibrary("Album", hit.name) }
                            ) { SongArt(hit.cover) }
                            is Hit.Playlist -> SearchRow(
                                title = hit.name,
                                subtitle = getLocalized("Lista · ${hit.songs} canciones", "Playlist · ${hit.songs} songs"),
                                onClick = { remember(); onOpenLibrary("Playlist", hit.name) }
                            ) {
                                Box(
                                    Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) { Icon(Icons.Rounded.QueueMusic, null, tint = MaterialTheme.colorScheme.primary) }
                            }
                            is Hit.OnlineSong -> OnDemandSearchResultItem(
                                track = hit.track,
                                status = onlineSongs.statuses[hit.track.id],
                                getLocalized = getLocalized,
                                songStyle = "modern",
                                onPlay = { remember(); focus.clearFocus(); viewModel?.playOnDemand(hit.track) },
                                onQueue = { next -> viewModel?.queueOnDemand(hit.track, next) }
                            )
                            is Hit.OnlineArtist -> SearchRow(
                                title = hit.artist.name,
                                subtitle = getLocalized("Artista · En línea", "Artist · Online"),
                                online = true,
                                onClick = { remember(); onOpenLibrary("Artist", hit.artist.name) }
                            ) { OnlineArt(hit.artist.picture, CircleShape) }
                            is Hit.OnlineAlbum -> SearchRow(
                                title = hit.album.title,
                                subtitle = getLocalized("Álbum", "Album") + " · " + hit.album.artist,
                                online = true,
                                onClick = { remember(); focus.clearFocus(); onlineAlbums.dialogState.openAlbum = hit.album }
                            ) { OnlineArt(hit.album.cover, RoundedCornerShape(12.dp)) }
                            is Hit.OnlinePlaylist -> SearchRow(
                                title = hit.list.title,
                                subtitle = getLocalized("Lista · ${hit.list.artist} · ${hit.list.trackCount} canciones" + fansText(hit.list.fans), "Playlist · ${hit.list.artist} · ${hit.list.trackCount} songs" + fansText(hit.list.fans)),
                                online = true,
                                onClick = { remember(); focus.clearFocus(); onlineAlbums.dialogState.openAlbum = hit.list }
                            ) { OnlineArt(hit.list.cover, RoundedCornerShape(12.dp)) }
                        }
                    }
                    if (loading) item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                    if (results.isEmpty() && !loading) item(key = "empty") {
                        Text(
                            getLocalized("Sin resultados", "No results"),
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }

        BottomNavBar(
            currentScreen = "search",
            player = player,
            onMiniPlayerClick = onMiniPlayerClick,
            onTabSelected = onTabSelected,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    ArtistOnlineAlbumDialog(onlineAlbums.dialogState, viewModel, { onFileClick(it, listOf(it)) }, getLocalized)

    optionsFor?.let { song ->
        SongOptionsBottomSheet(
            song = song,
            sourceName = viewModel?.playSource?.takeIf { song.id.toString() == viewModel.browser.value?.currentMediaItem?.mediaId && song.id.toString() in it.ids }?.title,
            onDismissRequest = { optionsFor = null },
            onPlayNextClick = { optionsFor = null; viewModel?.playNext(song) },
            onAddToQueueClick = { optionsFor = null; viewModel?.addToQueue(song) },
            onAddToPlaylistClick = { optionsFor = null; playlistFor = song },
            onEditMetadataClick = { optionsFor = null; editing = song },
            onDeleteClick = { optionsFor = null; deleting = song }
        )
    }
    editing?.let { TagEditorDialog(it, viewModel) { editing = null } }
    playlistFor?.let { song ->
        AlertDialog(
            onDismissRequest = { playlistFor = null },
            title = { Text(getLocalized("Agregar a una lista", "Add to playlist")) },
            text = {
                if (playlists.isEmpty()) {
                    Text(getLocalized("No tienes listas. Crea una en Biblioteca › Playlists.", "No playlists yet. Create one in Library › Playlists."))
                } else {
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(playlists, key = { it.first }) { (name, _) ->
                            Text(name, Modifier.fillMaxWidth().clickable { viewModel?.addSongToPlaylist(name, song.id); playlistFor = null }.padding(vertical = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { playlistFor = null }) { Text(getLocalized("Cancelar", "Cancel")) } }
        )
    }
    deleting?.let { song ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(getLocalized("¿Eliminar canción?", "Delete track?")) },
            text = { Text(getLocalized("Se borrará del teléfono para siempre: ", "It will be permanently deleted: ") + "${song.title} · ${song.artist}") },
            confirmButton = {
                TextButton(onClick = { deleting = null; viewModel?.deleteSong(context, song.id) }) {
                    Text(getLocalized("Eliminar", "Delete"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(getLocalized("Cancelar", "Cancel")) } }
        )
    }
}

@Composable
private fun SearchRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    online: Boolean = false,
    onMore: (() -> Unit)? = null,
    image: @Composable () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        image()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (online) {
                    Icon(Icons.Rounded.Cloud, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }
        }
        if (onMore != null) IconButton(onClick = onMore, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Rounded.MoreVert, null, tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
        }
    }
}

@Composable
private fun SongArt(uriString: String) {
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        AlbumArtImage(
            bitmap = rememberAlbumArt(uriString, thumbnail = true),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholder = { Icon(Icons.Rounded.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        )
    }
}

@Composable
private fun OnlineArt(url: String, shape: androidx.compose.ui.graphics.Shape) {
    SubcomposeAsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(52.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
    )
}
