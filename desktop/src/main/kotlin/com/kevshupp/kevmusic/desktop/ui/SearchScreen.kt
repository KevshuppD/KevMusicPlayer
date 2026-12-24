package com.kevshupp.kevmusic.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusic.desktop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private enum class SearchFilter(val label: String) { All("Todo"), Songs("Canciones"), Artists("Artistas"), Albums("Álbumes"), Playlists("Listas") }

/** Lo escrito sobrevive a abrir un artista o un álbum y volver. */
private object SearchMemory {
    var query by mutableStateOf("")
    var filter by mutableStateOf(SearchFilter.All)
    private val file = File(Config.dir, "recent_searches.txt")
    var recents by mutableStateOf(runCatching { file.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList()))
        private set

    fun save(list: List<String>) {
        recents = list.take(10)
        runCatching { file.writeText(recents.joinToString("\n")) }
    }

    fun remember() {
        val text = query.trim()
        if (text.isNotEmpty()) save(listOf(text) + recents.filterNot { it.equals(text, true) })
    }
}

/** [score]: 3 exacto, 2 empieza igual, 1 contiene las palabras. [plays] desempata lo tuyo. */
private sealed class Hit(val filter: SearchFilter, val key: String, val score: Int, val plays: Int, val online: Boolean) {
    class Local(val song: Song, score: Int) : Hit(SearchFilter.Songs, "s${song.id}", score, song.plays, false)
    class Artist(val name: String, val songs: Int, score: Int, plays: Int) : Hit(SearchFilter.Artists, "ar$name", score, plays, false)
    class LocalAlbum(val album: Album, score: Int) : Hit(SearchFilter.Albums, "al${album.name}|${album.artist}", score, album.songs.sumOf { it.plays }, false)
    class Playlist(val name: String, val songs: Int, score: Int) : Hit(SearchFilter.Playlists, "p$name", score, 0, false)
    class Track(val track: DzTrack, score: Int) : Hit(SearchFilter.Songs, "os${track.id}", score, 0, true)
    class OnlineArtist(val artist: DzArtist, score: Int) : Hit(SearchFilter.Artists, "oar${artist.id}", score, 0, true)
    class Collection(val c: OnlineCollection, score: Int) :
        Hit(if (c.isPlaylist) SearchFilter.Playlists else SearchFilter.Albums, "oc${c.album.id}", score, c.fans, true)
}

private fun matchScore(q: String, words: List<String>, name: String, by: String): Int {
    val full = "$by $name".trim()
    return when {
        name == q || full == q || "$name $by" == q -> 3
        name.startsWith(q) || full.startsWith(q) -> 2
        words.all { it in full } -> 1
        else -> 0
    }
}

private class Online(
    val tracks: List<DzTrack> = emptyList(), val artists: List<DzArtist> = emptyList(),
    val albums: List<OnlineCollection> = emptyList(), val error: String? = null
)

private val spaces = Regex("\\s+")

@Composable
fun SearchScreen(lib: Library, currentId: Long?, onOpenPlaylist: (String) -> Unit, onOpenOnline: (OnlineCollection) -> Unit) {
    val client = LocalClient.current
    val nav = LocalNav.current
    val downloads by client.downloads.collectAsState()
    val statusById = remember(downloads) { downloads.associateBy { it.track.id } }
    val query = SearchMemory.query
    val filter = SearchMemory.filter
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val local by produceState(emptyList<Hit>(), lib, query) {
        if (query.isNotBlank()) delay(150)
        value = withContext(Dispatchers.Default) {
            val q = normalize(query.trim())
            if (q.isEmpty()) return@withContext emptyList()
            val words = q.split(spaces)
            fun score(name: String, by: String = "") = matchScore(q, words, normalize(name), normalize(by))
            buildList<Hit> {
                lib.songs.forEach { s ->
                    val text = normalize("${s.title} ${s.artist} ${s.album} ${s.genre}")
                    if (words.all { it in text }) add(Hit.Local(s, score(s.title, s.artist)))
                }
                lib.songs.flatMap { s -> splitArtists(s.artist).map { it to s } }.groupBy({ it.first }, { it.second }).forEach { (name, songs) ->
                    score(name).takeIf { it > 0 }?.let { add(Hit.Artist(name, songs.size, it, songs.sumOf { s -> s.plays })) }
                }
                albumsOf(lib).filter { it.name.isNotBlank() }.forEach { a ->
                    score(a.name, a.artist).takeIf { it > 0 }?.let { add(Hit.LocalAlbum(a, it)) }
                }
                lib.playlists.forEach { p -> score(p.name).takeIf { it > 0 }?.let { add(Hit.Playlist(p.name, p.songIds.size, it)) } }
            }
        }
    }

    var loading by remember { mutableStateOf(false) }
    val online by produceState(Online(), query) {
        val q = query.trim()
        value = Online()
        loading = q.length >= 2
        if (q.length < 2) return@produceState
        delay(500)
        value = try {
            coroutineScope {
                val tracks = async { DeezerBrowse.tracks(q) }
                val artists = async { DeezerBrowse.artists(q) }
                val albums = async { DeezerBrowse.albums(q) }
                Online(tracks.await(), artists.await(), albums.await())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Online(error = "No se pudo buscar en Deezer: ${e.message}")
        }
        loading = false
    }
    // Las listas se piden solo con su filtro: cada una cuesta otra consulta
    val playlists by produceState(emptyList<OnlineCollection>(), query, filter) {
        value = emptyList()
        val q = query.trim()
        if (filter != SearchFilter.Playlists || q.length < 2) return@produceState
        delay(500)
        value = try { DeezerBrowse.playlists(q) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
    }

    val owned = remember(lib) { DeezerBrowse.ownedIndex(lib.songs) }
    val results = remember(local, online, playlists, filter, query, owned) {
        val q = normalize(query.trim())
        if (q.isEmpty()) return@remember emptyList<Hit>()
        val words = q.split(spaces)
        fun score(name: String, by: String = "") = matchScore(q, words, normalize(name), normalize(by)).coerceAtLeast(1)
        val albumNames = albumsOf(lib).map { normalize(it.name) + "|" + normalize(it.artist) }.toSet()
        val found: List<Hit> =
            DeezerBrowse.mark(online.tracks, owned).filterNot { it.owned }.map { Hit.Track(it, score(it.title, it.artist)) } +
                online.artists.distinctBy { normalize(it.name) }.map { Hit.OnlineArtist(it, score(it.name)) } +
                online.albums.filterNot { normalize(it.album.title) + "|" + normalize(it.album.artist) in albumNames }
                    .map { Hit.Collection(it, score(it.album.title, it.album.artist)) } +
                playlists.map { Hit.Collection(it, 1) }
        // Mismo orden que la app: lo tuyo que empieza como lo escrito gana a un exacto en línea
        val ranked = (local + found).sortedWith(
            compareByDescending<Hit> { if (!it.online && it.score >= 2) it.score + 2 else it.score }
                .thenBy { it.online }.thenByDescending { it.plays }
        )
        if (filter != SearchFilter.All) ranked.filter { it.filter == filter }
        else {
            val seen = HashMap<Pair<SearchFilter, Boolean>, Int>()
            ranked.filter { hit ->
                val cap = when (hit.filter) {
                    SearchFilter.Songs -> if (hit.online) 10 else 30
                    SearchFilter.Albums -> if (hit.online) 5 else 8
                    else -> if (hit.online) 3 else 5
                }
                val n = (seen[hit.filter to hit.online] ?: 0) + 1
                seen[hit.filter to hit.online] = n
                n <= cap
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        SectionTitle("Buscar")
        SearchField(
            query, { SearchMemory.query = it }, "Canciones, artistas, álbumes…",
            Modifier.fillMaxWidth().focusRequester(focus)
                .onPreviewKeyEvent { if (it.key == Key.Enter) { SearchMemory.remember(); true } else false }
        )
        Spacer(Modifier.height(8.dp))
        if (query.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            SearchFilter.entries.forEach { f -> FilterChip(selected = filter == f, onClick = { SearchMemory.filter = f }, label = { Text(f.label) }) }
        }
        val state = rememberLazyListState()
        LaunchedEffect(query, filter, results.firstOrNull()?.key) { state.scrollToItem(0) }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().padding(end = 12.dp)) {
                if (query.isBlank()) {
                    val top = lib.songs.filter { it.plays > 0 }.groupBy { splitArtists(it.artist).first() }
                        .entries.sortedByDescending { e -> e.value.sumOf { it.plays } }.take(6).map { it.key }
                    val last = lib.songs.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.take(8)
                    if (SearchMemory.recents.isNotEmpty()) item { Header("Búsquedas recientes") }
                    items(SearchMemory.recents, key = { "r$it" }) { text ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { SearchMemory.query = text }.padding(start = 8.dp)
                        ) {
                            Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Text(text, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { SearchMemory.save(SearchMemory.recents - text) }) { Icon(Icons.Rounded.Close, "Quitar") }
                        }
                    }
                    if (top.isNotEmpty()) {
                        item { Header("Tus artistas") }
                        items(top, key = { "top$it" }) { name ->
                            ResultRow(name, "Artista", onClick = { nav.openArtist(name) }) { ArtistThumb(name) }
                        }
                    }
                    if (last.isNotEmpty()) item { Header("Escuchado hace poco") }
                    items(last, key = { "last${it.id}" }) { song ->
                        ResultRow(song.title, song.artist, current = song.id == currentId, onClick = {
                            client.playSongs(last.map { it.id }, last.indexOf(song))
                        }) { AlbumArt(song.id, 44.dp, seed = song.album) }
                    }
                } else {
                    val queue = results.filterIsInstance<Hit.Local>().map { it.song.id }
                    items(results, key = { it.key }) { hit ->
                        when (hit) {
                            is Hit.Local -> ResultRow(hit.song.title, "Canción · ${hit.song.artist}", current = hit.song.id == currentId, onClick = {
                                SearchMemory.remember(); client.playSongs(queue, queue.indexOf(hit.song.id))
                            }) { AlbumArt(hit.song.id, 44.dp, seed = hit.song.album) }
                            is Hit.Artist -> ResultRow(hit.name, "Artista · ${hit.songs} canciones", onClick = {
                                SearchMemory.remember(); nav.openArtist(hit.name)
                            }) { ArtistThumb(hit.name) }
                            is Hit.LocalAlbum -> ResultRow(hit.album.name, "Álbum · ${hit.album.artist}", onClick = {
                                SearchMemory.remember(); nav.openAlbum(hit.album.name, hit.album.artist)
                            }) { AlbumArt(hit.album.songs.first().id, 44.dp, seed = hit.album.name) }
                            is Hit.Playlist -> ResultRow(hit.name, "Lista · ${hit.songs} canciones", onClick = {
                                SearchMemory.remember(); onOpenPlaylist(hit.name)
                            }) { Icon(Icons.Rounded.QueueMusic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp).padding(8.dp)) }
                            is Hit.Track -> TrackRow(hit.track, statusById[hit.track.id])
                            is Hit.OnlineArtist -> ResultRow(hit.artist.name, "Artista · En línea", online = true, onClick = {
                                SearchMemory.remember(); nav.openArtist(hit.artist.name)
                            }) { UrlImage(hit.artist.picture, 44.dp, round = true) }
                            is Hit.Collection -> ResultRow(
                                hit.c.album.title,
                                if (hit.c.isPlaylist) "Lista · ${hit.c.album.artist} · ${hit.c.album.tracks} canciones" + (if (hit.c.fans > 0) " · ♥ ${"%,d".format(hit.c.fans)}" else "")
                                else "Álbum · ${hit.c.album.artist}",
                                online = true, onClick = { SearchMemory.remember(); onOpenOnline(hit.c) }
                            ) { UrlImage(hit.c.album.cover, 44.dp, corner = 10.dp) }
                        }
                    }
                    if (loading) item { Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) } }
                    online.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) } }
                    if (results.isEmpty() && !loading) item { Text("Sin resultados", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
private fun Header(text: String) = Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))

@Composable
private fun ArtistThumb(name: String) {
    val photo by produceState<String?>(null, name) { value = ArtistPhotos.url(name) }
    UrlImage(photo.orEmpty(), 44.dp, round = true)
}

@Composable
private fun ResultRow(title: String, subtitle: String, onClick: () -> Unit, online: Boolean = false, current: Boolean = false, image: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        image()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (online) {
                    Icon(Icons.Rounded.Cloud, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Álbum o lista de Deezer (desde Buscar, novedades o rankings). */
@Composable
fun OnlineCollectionScreen(c: OnlineCollection, lib: Library?, onBack: () -> Unit) {
    val client = LocalClient.current
    val downloads by client.downloads.collectAsState()
    val statusById = remember(downloads) { downloads.associateBy { it.track.id } }
    var error by remember(c.album.id) { mutableStateOf<String?>(null) }
    val raw by produceState<List<DzTrack>?>(null, c.album.id) {
        value = try { DeezerBrowse.tracksOf(c) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            error = "No se pudo abrir: ${e.message}"; emptyList()
        }
    }
    val tracks = remember(raw, lib) { raw?.let { DeezerBrowse.mark(it, DeezerBrowse.ownedIndex(lib?.songs.orEmpty())) } }
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, null); Spacer(Modifier.width(6.dp)); Text("Volver") }
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(bottom = 14.dp)) {
            UrlImage(c.album.cover, 130.dp, corner = 16.dp)
            Spacer(Modifier.width(20.dp))
            Column {
                Text(c.album.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(c.album.artist, c.album.year).filter { it.isNotBlank() }.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val missing = tracks.orEmpty().filter { !it.owned && statusById[it.id].let { s -> s == null || s.status == DlStatus.Failed } }
                if (missing.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { client.tgDownload(missing) }, shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(6.dp)); Text("Descargar ${missing.size}")
                    }
                }
            }
        }
        val list = tracks
        val state = rememberLazyListState()
        when {
            list == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
            else -> LazyColumn(state = state, modifier = Modifier.fillMaxSize()) { items(list, key = { it.id }) { TrackRow(it, statusById[it.id]) } }
        }
    }
}
