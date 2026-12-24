package com.kevshupp.kevmusic.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusic.desktop.ConnStatus
import com.kevshupp.kevmusic.desktop.PlayerState
import com.kevshupp.kevmusic.desktop.formatTime
import kotlinx.coroutines.delay

enum class Section(val label: String, val icon: ImageVector) {
    Home("Inicio", Icons.Rounded.Home),
    Search("Buscar", Icons.Rounded.Search),
    NowPlaying("Reproduciendo", Icons.Rounded.GraphicEq),
    Songs("Canciones", Icons.Rounded.MusicNote),
    Artists("Artistas", Icons.Rounded.Person),
    Albums("Álbumes", Icons.Rounded.Album),
    Playlists("Listas", Icons.Rounded.QueueMusic),
    Queue("Cola", Icons.Rounded.FormatListNumbered),
    Download("Descargar", Icons.Rounded.CloudDownload),
    Settings("Ajustes", Icons.Rounded.Settings)
}

/** Posición interpolada desde el último mensaje del teléfono, recalculada cada [periodMs] solo mientras suena. */
@Composable
fun rememberPosition(state: PlayerState?, periodMs: Long): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state) {
        now = System.currentTimeMillis()
        while (state?.playing == true) { delay(periodMs); now = System.currentTimeMillis() }
    }
    return state?.positionAt(now) ?: 0L
}

/** Vista de detalle abierta encima de una sección (artista, álbum o lista). */
sealed interface Detail {
    data class Artist(val name: String) : Detail
    data class AlbumDetail(val album: Album) : Detail
    data class PlaylistDetail(val name: String) : Detail
    data object History : Detail
    data object NewSongs : Detail
    data class Online(val collection: com.kevshupp.kevmusic.desktop.OnlineCollection) : Detail
}

@Composable
fun MainScreen(status: ConnStatus, section: Section, onSection: (Section) -> Unit) {
    val client = LocalClient.current
    // El estado llega cada segundo (posición): aquí solo interesa la canción actual, para que esa llegada no
    // recomponga toda la pantalla; la posición la leen solo la barra inferior y Reproduciendo
    val stateFlow = client.state.collectAsState()
    val currentId by remember { derivedStateOf { stateFlow.value?.id } }
    val queue by client.queue.collectAsState()
    val lyrics by client.lyrics.collectAsState()
    val library by client.library.collectAsState()
    val loading by client.libraryLoading.collectAsState()
    var detail by remember { mutableStateOf<Detail?>(null) }
    // Pantallas de detalle anteriores (artista → álbum → atrás vuelve al artista)
    val history = remember { mutableStateListOf<Detail>() }
    fun open(d: Detail) { detail?.let { if (it != d) history.add(it) }; detail = d }
    fun back() { detail = history.removeLastOrNull() }
    fun clearDetail() { history.clear(); detail = null }
    val nav = remember(library) {
        Navigation(
            openArtist = { open(Detail.Artist(it)) },
            openAlbum = { name, artist ->
                val lib = library ?: return@Navigation
                val wanted = normalize(name)
                val artists = splitArtists(artist).map(::normalize)
                albumsOf(lib).filter { normalize(it.name) == wanted }
                    .let { list -> list.firstOrNull { a -> normalize(a.artist) in artists } ?: list.firstOrNull() }
                    ?.let { open(Detail.AlbumDetail(it)) }
            }
        )
    }
    val edits = remember { LibraryEdits() }


    CompositionLocalProvider(LocalEdits provides edits, LocalNav provides nav) {
    LibraryEditDialogs(library)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.weight(1f)) {
            Sidebar(status, section) { clearDetail(); onSection(it) }
            Box(Modifier.weight(1f).fillMaxHeight().padding(start = 28.dp, end = 28.dp, top = 24.dp)) {
                val lib = library
                if (section in setOf(Section.Home, Section.Search, Section.Songs, Section.Artists, Section.Albums, Section.Playlists) && lib == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (loading) CircularProgressIndicator()
                        else TextButton(onClick = { client.reload() }) { Text("Cargar la biblioteca") }
                    }
                    return@Box
                }
                when (val d = detail) {
                    is Detail.Artist -> ArtistScreen(d.name, lib!!, currentId, onOpenAlbum = { open(Detail.AlbumDetail(it)) }) { back() }
                    is Detail.AlbumDetail -> {
                        // El álbum guardado al abrirlo no se entera de lo borrado: se recalcula con la biblioteca actual
                        val album = remember(lib, d) { albumsOf(lib!!).firstOrNull { it.name == d.album.name && it.artist == d.album.artist } }
                        if (album == null) { LaunchedEffect(Unit) { back() }; return@Box }
                        SongCollectionScreen(
                            album.name,
                            listOfNotNull(album.artist, album.songs.first().year.takeIf { it.isNotBlank() }, "${album.songs.size} canciones").joinToString(" · "),
                            album.songs.first().id, album.songs, currentId, true,
                            extraActions = { CollectionMenu(album.songs, "el álbum \"${album.name}\"") }
                        ) { back() }
                    }
                    is Detail.PlaylistDetail -> {
                        val pl = lib!!.playlists.firstOrNull { it.name == d.name }
                        val songs = pl?.songIds?.mapNotNull { lib.byId[it] } ?: emptyList()
                        SongCollectionScreen(
                            d.name, (if (pl?.smart == true) "Inteligente · " else "") + "${songs.size} canciones · ${formatTime(songs.sumOf { it.duration })}",
                            songs.firstOrNull()?.id, songs, currentId, true,
                            playlist = d.name.takeIf { pl?.smart == false },
                            extraActions = {
                                if (pl != null && d.name != "Favoritos") {
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(onClick = { edits.deletePlaylist(d.name) }, shape = RoundedCornerShape(14.dp)) {
                                        Icon(Icons.Rounded.Delete, null); Spacer(Modifier.width(6.dp)); Text("Eliminar lista")
                                    }
                                }
                            }
                        ) { back() }
                    }
                    Detail.History -> {
                        val songs = remember(lib) { lib!!.songs.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.take(200) }
                        SongCollectionScreen("Historial", "Últimas ${songs.size} canciones escuchadas", songs.firstOrNull()?.id, songs, currentId, true) { back() }
                    }
                    Detail.NewSongs -> {
                        val songs = remember(lib) { lib!!.songs.sortedByDescending { it.added }.take(100) }
                        SongCollectionScreen("Nuevas", "Las ${songs.size} canciones agregadas más recientemente", songs.firstOrNull()?.id, songs, currentId, true) { back() }
                    }
                    is Detail.Online -> OnlineCollectionScreen(d.collection, lib) { back() }
                    null -> when (section) {
                        Section.Search -> SearchScreen(
                            lib!!, currentId,
                            onOpenPlaylist = { open(Detail.PlaylistDetail(it)) },
                            onOpenOnline = { open(Detail.Online(it)) }
                        )
                        Section.Home -> HomeScreen(
                            lib!!, currentId,
                            onOpenPlaylist = { open(Detail.PlaylistDetail(it)) },
                            onOpenArtist = { open(Detail.Artist(it)) },
                            onOpenHistory = { open(Detail.History) },
                            onOpenNew = { open(Detail.NewSongs) },
                            onOpenSettings = { onSection(Section.Settings) },
                            onOpenOnline = { open(Detail.Online(it)) }
                        )
                        Section.NowPlaying -> StateReader(stateFlow) { NowPlayingScreen(it, lyrics) }
                        Section.Songs -> SongsScreen(lib!!, currentId)
                        Section.Artists -> ArtistsScreen(lib!!) { open(Detail.Artist(it)) }
                        Section.Albums -> AlbumsScreen(lib!!) { open(Detail.AlbumDetail(it)) }
                        Section.Playlists -> PlaylistsScreen(lib!!) { open(Detail.PlaylistDetail(it)) }
                        Section.Queue -> QueueScreen(queue, lib)
                        Section.Download -> DownloadsScreen()
                        Section.Settings -> SettingsScreen(status)
                    }
                }
            }
        }
        StateReader(stateFlow) { PlayerBar(it) { clearDetail(); onSection(Section.NowPlaying) } }
    }
    Box(Modifier.fillMaxSize().padding(bottom = 108.dp), contentAlignment = Alignment.BottomCenter) { NoticeBanner() }
    }
}

/** Botón "Más" de la cabecera de un álbum o artista: añadir todo a una lista o borrarlo del teléfono. */
@Composable
private fun CollectionMenu(songs: List<com.kevshupp.kevmusic.desktop.Song>, what: String) {
    val edits = LocalEdits.current
    var open by remember { mutableStateOf(false) }
    Spacer(Modifier.width(8.dp))
    Box {
        OutlinedIconButton(onClick = { open = true }, enabled = songs.isNotEmpty()) { Icon(Icons.Rounded.MoreHoriz, "Más") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text("Añadir a una lista…") }, leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, null) },
                onClick = { open = false; edits.addToPlaylist(songs.map { it.id }) }
            )
            val onPc by LocalClient.current.onPc.collectAsState()
            if (!onPc) DropdownMenuItem(
                text = { Text("Eliminar del teléfono…", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Rounded.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { open = false; edits.deleteSongs(songs, what) }
            )
        }
    }
}

@Composable
private fun Sidebar(status: ConnStatus, section: Section, onSection: (Section) -> Unit) {
    val client = LocalClient.current
    val loading by client.libraryLoading.collectAsState()
    Column(
        Modifier.width(220.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("KevMusic", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(8.dp, 6.dp, 8.dp, 18.dp))
        Section.entries.forEach { s ->
            val selected = s == section
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { onSection(s) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(s.icon, null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(s.label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        Spacer(Modifier.weight(1f))
        val account by com.kevshupp.kevmusic.desktop.CloudSession.account.collectAsState()
        val waiting by com.kevshupp.kevmusic.desktop.WebLogin.waiting.collectAsState()
        if (account == null) {
            TextButton(onClick = { com.kevshupp.kevmusic.desktop.WebLogin.start() }) {
                Icon(Icons.Rounded.Cloud, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (waiting) "Esperando al navegador…" else "Iniciar sesión", fontSize = 12.sp)
            }
        }
        val hasPhone = remember(status) { com.kevshupp.kevmusic.desktop.Config.load() != null }
        if (!hasPhone) {
            // Sin teléfono: la app funciona con la música del PC; emparejar es opcional
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.Rounded.Computer, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Música de este PC", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { client.reload() }) { Text("Recargar", fontSize = 12.sp) }
            TextButton(onClick = { com.kevshupp.kevmusic.desktop.ConnectRequest.open = true }) {
                Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Conectar teléfono", fontSize = 12.sp)
            }
        } else {
            val phoneOptional by client.onPc.collectAsState()
            val (dot, label) = if (phoneOptional && status !is ConnStatus.Connected) Color.Gray to "Música de este PC" else when (status) {
                is ConnStatus.Connected -> Color(0xFF00E676) to status.device
                is ConnStatus.Connecting -> Color(0xFFFFC400) to "Conectando…"
                is ConnStatus.Failed -> Color(0xFFFF5252) to "Teléfono sin conexión"
                ConnStatus.Disconnected -> Color.Gray to "Desconectado"
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            // El detalle técnico del fallo solo si se está usando el teléfono
            val onPc by client.onPc.collectAsState()
            if (status is ConnStatus.Failed && !onPc) {
                Text(status.message, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
            }
            Row {
                TextButton(onClick = { client.reload() }, enabled = !loading) { Text(if (loading) "Cargando…" else "Recargar", fontSize = 12.sp) }
                TextButton(onClick = { client.disconnect(forget = true) }) { Text("Desvincular", fontSize = 12.sp) }
            }
        }
        Text(
            "Versión ${com.kevshupp.kevmusic.desktop.BuildInfo.VERSION}" + if (com.kevshupp.kevmusic.desktop.Updater.isInstalledBuild) "" else " (desarrollo)",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun PlayerBar(state: PlayerState?, onOpenNowPlaying: () -> Unit) {
    val client = LocalClient.current
    Row(
        Modifier.fillMaxWidth().height(92.dp).background(MaterialTheme.colorScheme.surface).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Canción actual
        Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpenNowPlaying).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            AlbumArt(state?.id?.takeIf { it != 0L }, 60.dp, corner = 10.dp, seed = state?.album ?: "")
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Text(state?.title?.ifBlank { null } ?: "Sin reproducción", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ArtistLinks(state?.artist ?: "")
            }
            val id = state?.id ?: 0L
            if (id != 0L) {
                val lib by client.library.collectAsState()
                val favorite = remember(id, lib) { client.isFavorite(id, lib) }
                Spacer(Modifier.width(6.dp))
                IconButton(onClick = { client.toggleFavorite(id) }) {
                    Icon(
                        if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favorita",
                        tint = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Controles y progreso
        Column(Modifier.weight(1.4f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val repeat = state?.repeat ?: 0
                val shuffle = state?.shuffle == true
                IconButton(onClick = { client.toggleShuffle() }) {
                    Icon(
                        Icons.Rounded.Shuffle, if (shuffle) "Aleatorio activado" else "Aleatorio",
                        tint = if (shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { client.previous() }) { Icon(Icons.Rounded.SkipPrevious, "Anterior", Modifier.size(30.dp)) }
                FilledIconButton(onClick = { client.toggle() }, modifier = Modifier.size(48.dp)) {
                    if (state?.buffering == true) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    else Icon(if (state?.playing == true) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir/Pausa", Modifier.size(30.dp))
                }
                IconButton(onClick = { client.next() }) { Icon(Icons.Rounded.SkipNext, "Siguiente", Modifier.size(30.dp)) }
                IconButton(onClick = { client.cycleRepeat() }) {
                    Icon(
                        if (repeat == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repetir",
                        tint = if (repeat == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                    )
                }
            }
            val duration = state?.duration ?: 0L
            var dragging by remember { mutableStateOf<Float?>(null) }
            // Un tic por segundo: cada tic redibuja la ventana entera, y a 5 por segundo se notaba en gráficas integradas
            val pos = rememberPosition(state, 1000)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(dragging?.let { (it * duration).toLong() } ?: pos), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp))
                Slider(
                    value = dragging ?: if (duration > 0) (pos.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { client.seek((it * duration).toLong()) }; dragging = null },
                    enabled = duration > 0,
                    modifier = Modifier.weight(1f).height(20.dp)
                )
                Text(formatTime(duration), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp).padding(start = 6.dp))
            }
        }

        // Dónde suena (teléfono o este PC) y volumen de ese lado
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            val onPc by client.onPc.collectAsState()
            val status by client.status.collectAsState()
            var menu by remember { mutableStateOf(false) }
            val elsewhere by client.phoneNowPlaying.collectAsState()
            val localPlaying = state?.playing == true
            if (onPc && !localPlaying) elsewhere?.let { (title, _) ->
                TextButton(onClick = { client.takeOver() }) {
                    Text("Teléfono: $title · Traer aquí", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                }
            }
            SleepTimerButton()
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(if (onPc) Icons.Rounded.Computer else Icons.Rounded.PhoneAndroid, if (onPc) "Suena en este PC" else "Suena en el teléfono", tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Column { Text("En el teléfono"); val cloud by client.cloudPhone.collectAsState(); Text(if (status is ConnStatus.Connected) "Control remoto" else cloud?.let { "Por la nube · ${it.name}" } ?: "Sin conexión", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                        leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, null) },
                        trailingIcon = { if (!onPc) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                        onClick = {
                            menu = false
                            // Sin teléfono emparejado: abrir la pantalla para emparejar
                            if (com.kevshupp.kevmusic.desktop.Config.load() == null && client.cloudPhone.value == null) com.kevshupp.kevmusic.desktop.ConnectRequest.open = true
                            else client.setPlayOnPc(false)
                        }
                    )
                    DropdownMenuItem(
                        text = { Column { Text("En este PC"); Text("Tu música de este equipo", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                        leadingIcon = { Icon(Icons.Rounded.Computer, null) },
                        trailingIcon = { if (onPc) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                        onClick = { menu = false; client.setPlayOnPc(true) }
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            val max = if (onPc) 100 else state?.volumeMax ?: 15
            val pcVolume by client.local.volumeLevel.collectAsState()
            val vol = if (onPc) pcVolume else state?.volume ?: 0
            // La rueda sobre el icono o la barra sube y baja el volumen; el panel táctil manda fracciones, se acumulan
            var wheel by remember { mutableStateOf(0f) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.onPointerEvent(PointerEventType.Scroll) { event ->
                    wheel += event.changes.first().scrollDelta.y
                    val steps = wheel.toInt()
                    if (steps != 0) {
                        wheel -= steps
                        client.setVolume((vol - steps * if (max > 30) 5 else 1).coerceIn(0, max))
                    }
                }
            ) {
            Icon(if (vol == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Slider(
                value = vol.toFloat(), onValueChange = { client.setVolume(it.toInt()) },
                valueRange = 0f..max.toFloat(), steps = if (max > 30) 0 else (max - 1).coerceAtLeast(0),
                modifier = Modifier.width(140.dp)
            )
            }
        }
    }
}

@Composable
private fun SleepTimerButton() {
    val client = LocalClient.current
    val timer by client.sleepTimer.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.Bedtime, "Temporizador de apagado", tint = if (timer != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            timer?.let { DropdownMenuItem(text = { Text("Quitar ($it)") }, onClick = { client.setSleepTimer(null); open = false }) }
            listOf(15, 30, 45, 60, 90).forEach { m -> DropdownMenuItem(text = { Text("$m minutos") }, onClick = { client.setSleepTimer(m); open = false }) }
            DropdownMenuItem(text = { Text("Al terminar la canción") }, onClick = { client.setSleepTimer(0); open = false })
        }
    }
}

/** Lee el estado del reproductor en su propio ámbito: cada segundo solo se recompone [content]. */
@Composable
private fun StateReader(state: State<PlayerState?>, content: @Composable (PlayerState?) -> Unit) = content(state.value)
