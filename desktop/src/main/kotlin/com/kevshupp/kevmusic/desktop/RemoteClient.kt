package com.kevshupp.kevmusic.desktop

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit

sealed interface ConnStatus {
    data object Disconnected : ConnStatus
    data class Connecting(val host: String) : ConnStatus
    data class Connected(val device: String) : ConnStatus
    data class Failed(val message: String) : ConnStatus
}

/**
 * Cliente del servidor de control remoto de la app Android (`RemoteControlServer`).
 * WebSocket para estado y comandos; HTTP para la biblioteca y las carátulas.
 */
class RemoteClient(private val scope: CoroutineScope) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(5, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow<ConnStatus>(ConnStatus.Disconnected)
    val status: StateFlow<ConnStatus> = _status
    // Lo que dice el teléfono; lo público ([state], [queue], [lyrics], [library]) es esto o el modo local
    private val _state = MutableStateFlow<PlayerState?>(null)
    private val _queue = MutableStateFlow(QueueState())
    private val _lyrics = MutableStateFlow<Lyrics?>(null)
    private val _library = MutableStateFlow<Library?>(null)

    /** Modo local: la música del PC suena en el PC (ver [LocalPlayer]). */
    val local = com.kevshupp.kevmusic.desktop.local.LocalPlayer(scope)
    private val _onPc = MutableStateFlow(Settings.playOnPc)
    val onPc: StateFlow<Boolean> = _onPc

    val state: StateFlow<PlayerState?> = kotlinx.coroutines.flow.combine(_onPc, _state, local.state) { pc, phone, pcState -> if (pc) pcState else phone }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    val queue: StateFlow<QueueState> = kotlinx.coroutines.flow.combine(_onPc, _queue, local.queue) { pc, phone, pcQueue -> if (pc) pcQueue else phone }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, QueueState())
    val lyrics: StateFlow<Lyrics?> = kotlinx.coroutines.flow.combine(_onPc, _lyrics, local.lyrics) { pc, phone, pcLyrics -> if (pc) pcLyrics else phone }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    /** En el modo local, la biblioteca del PC con las listas del teléfono (emparejadas por artista y título). */
    val library: StateFlow<Library?> = kotlinx.coroutines.flow.combine(_onPc, _library, local.library, CloudLibrary.library, _status) { pc, phone, pcLib, cloud, conn ->
        if (!pc) phone ?: cloud else pcLib?.let {
            val online = conn is ConnStatus.Connected
            val source = if (online) phone ?: cloud else cloud?.takeIf { c -> c.songs.isNotEmpty() } ?: phone
            withPhoneSongs(it, source, if (online) null else cloud, phone)
        }
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    init {
        local.resolver = { song ->
            // Sin teléfono ni Telegram se avisa: antes sonaba de YouTube (o no sonaba) sin decir nada
            val limited = OnDemand.cached(song.id) == null && !phoneOnline() && !TelegramPc.ready
            if (limited && !warnedNoSource) {
                warnedNoSource = true
                _notice.value = Notice(
                    "Sin teléfono y sin Telegram vinculado: " +
                        (if (Settings.odYoutube) "se buscará en YouTube Music. " else "no se puede conseguir esta canción. ") +
                        "Vincula Telegram en Descargar.",
                    error = true
                )
            }
            OnDemand.resolve(this, song).onFailure { e ->
                _notice.value = Notice(
                    "No se pudo conseguir \"${song.title}\": " +
                        if (limited) "conecta el teléfono o vincula Telegram en Descargar." else e.message,
                    error = true
                )
            }
        }
        // El teléfono muestra en su reproductor que está sonando aquí (protocolo 7)
        scope.launch {
            kotlinx.coroutines.flow.combine(_onPc, local.state, _status) { pc, st, conn ->
                if (conn !is ConnStatus.Connected) null
                // La posición viaja al cambiar de canción, de estado o cada ~5 s (el teléfono interpola entre medias)
                else Triple(pc && st != null, st, (st?.position ?: 0) / 5000)
            }.distinctUntilChanged { a, b ->
                a?.first == b?.first && a?.second?.playing == b?.second?.playing && a?.second?.title == b?.second?.title &&
                    a?.second?.artist == b?.second?.artist && a?.second?.volume == b?.second?.volume && a?.second?.shuffle == b?.second?.shuffle &&
                    a?.second?.repeat == b?.second?.repeat && a?.third == b?.third
            }.collect { t ->
                if (t == null || phoneProtocol < 7) return@collect
                val (active, st, _) = t
                send(
                    JSONObject().put("type", "pcPlayback").put("active", active).put("playing", st?.playing == true)
                        .put("title", st?.title.orEmpty()).put("artist", st?.artist.orEmpty())
                        .put("pos", st?.positionAt(System.currentTimeMillis()) ?: 0L).put("volume", st?.volume ?: -1).put("shuffle", st?.shuffle == true).put("repeat", st?.repeat ?: 0)
                )
            }
        }
        PcTelegramDownloads.onSaved = { local.rescan() }
        scope.launch { CloudRemote.phone.collect(::cloudState) }
        // Las órdenes del teléfono son las mismas que las de la conexión local
        scope.launch { CloudRemote.commands.collect { if (!phoneOnline()) handle("", 0, it) } }
        scope.launch { publishToCloud() }
        // Con teléfono o Telegram disponibles, lo que se bajó de YouTube se cambia por mejor calidad
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.flow.combine(library, TelegramPc.state, _status, _onPc) { lib, _, conn, pc ->
                Triple(lib?.songs?.size ?: 0, conn is ConnStatus.Connected, pc)
            }.collect { (songs, online, pc) ->
                // En otra corrutina: tarda, y no debe frenar los siguientes avisos
                if (songs > 0 && pc) scope.launch(Dispatchers.IO) { OnDemand.upgrade(this@RemoteClient, online) }
            }
        }
        if (_onPc.value) local.start()
        // Se cortó el teléfono mientras sonaba en él: tras 8 s sin volver (no por un corte breve del Wi-Fi), pasa
        // al PC con la misma cola; lo que el PC no tiene suena bajo demanda. Al volver, [handle] regresa al teléfono
        // si en el PC no suena nada.
        scope.launch {
            var wasConnected = false
            status.collect { st ->
                if (st is ConnStatus.Connected) { wasConnected = true; return@collect }
                if (!wasConnected || _onPc.value || userClosed || CloudRemote.phone.value != null) return@collect
                wasConnected = false
                delay(8000)
                if (_status.value !is ConnStatus.Connected && !_onPc.value) {
                    val hadMusic = _state.value?.id?.let { it != 0L } == true
                    autoPc = true
                    switchTo(true, persist = false)
                    _notice.value = Notice(
                        if (hadMusic) "Teléfono sin conexión: sigue en este PC (lo que no tienes aquí suena bajo demanda)"
                        else "Teléfono sin conexión: suena la música de este PC"
                    )
                }
            }
        }
    }
    private val _libraryLoading = MutableStateFlow(false)
    val libraryLoading: StateFlow<Boolean> = _libraryLoading

    /** Tema elegido en el teléfono (settings_prefs/app_theme). */
    private val _phoneTheme = MutableStateFlow("cyberpunk")
    val phoneTheme: StateFlow<String> = _phoneTheme

    private val _telegram = MutableStateFlow(TelegramStatus(false, "Conectando con el teléfono…"))
    /** Sin teléfono, Descargar › Telegram usa la sesión de Telegram del PC ([PcTelegramDownloads]). */
    private fun phoneOnline() = _status.value is ConnStatus.Connected
    val telegram: StateFlow<TelegramStatus> = kotlinx.coroutines.flow.combine(_status, _telegram, TelegramPc.state) { st, phone, _ ->
        if (st is ConnStatus.Connected) phone else TelegramStatus(
            TelegramPc.ready,
            when {
                !TelegramPc.configured -> "Sin teléfono conectado, y esta compilación no trae Telegram para el PC."
                !TelegramPc.hasSession -> "Inicia sesión en Telegram para descargar desde este PC."
                TelegramPc.bot.isBlank() -> "Falta el bot: escríbelo en Ajustes › Bajo demanda en este PC o conecta el teléfono una vez."
                else -> ""
            }
        )
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, TelegramStatus(false, "Conectando con el teléfono…"))
    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = kotlinx.coroutines.flow.combine(_status, _downloads, PcTelegramDownloads.downloads) { st, phone, pc ->
        if (st is ConnStatus.Connected) phone else pc
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    // Peticiones a Deezer hechas por el teléfono, esperando su tgResult
    private val pending = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<DzResult>>()
    private val nextReq = java.util.concurrent.atomic.AtomicLong(1)
    // Ediciones de la biblioteca esperando su editResult (null = bien, si no el motivo)
    private val pendingEdits = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<String?>>()

    /** Aviso breve tras editar la biblioteca (lista creada, canciones eliminadas o el error). */
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice

    /** El aviso de "sin teléfono ni Telegram" sale una vez por apertura (los fallos, siempre). */
    @Volatile private var warnedNoSource = false

    private var socket: WebSocket? = null
    private var device: SavedDevice? = null
    private var reconnectJob: Job? = null
    @Volatile private var userClosed = false

    private val clientName = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.name") + "-pc")

    // ---------- Conexión ----------

    /** Empareja con el código de 6 cifras que muestra el teléfono en Ajustes › Sistema. */
    fun pair(host: String, port: Int, code: String) = open(host, port, JSONObject().put("type", "pair").put("code", code.trim()))

    /** Reconecta con el token guardado. */
    fun resume(saved: SavedDevice) {
        device = saved
        loadCachedLibrary(saved)
        trimArtDiskCache()
        open(saved.host, saved.port, JSONObject().put("type", "hello").put("token", saved.token))
    }

    /**
     * Sin conexión no se sabe qué hace el teléfono: se deja la canción en pausa en la posición estimada, para que
     * la letra, la barra y MPRIS no sigan avanzando solos. El siguiente `state` al reconectar trae la real.
     */
    private fun freezeState() {
        // El estado lo está dando la nube: los reintentos de la conexión local no deben pausarlo
        if (!phoneOnline() && CloudRemote.phone.value != null) return
        val now = System.currentTimeMillis()
        _state.value = _state.value?.let { if (it.playing) it.copy(position = it.positionAt(now), playing = false, receivedAt = now) else it }
    }

    fun disconnect(forget: Boolean) {
        freezeState()
        userClosed = true
        reconnectJob?.cancel()
        socket?.close(1000, "bye")
        socket = null
        if (forget) {
            device?.let { Config.forget(it) }
            device = null
            _library.value = null
        }
        _status.value = ConnStatus.Disconnected
    }

    private fun open(host: String, port: Int, hello: JSONObject) {
        userClosed = false
        reconnectJob?.cancel()
        socket?.cancel()
        _status.value = ConnStatus.Connecting(host)
        hello.put("name", clientName)
        // Protocolo del PC: 7 = acepta "handoff" (sonar en el PC elegido desde el teléfono)
        hello.put("proto", 7)
        val request = Request.Builder().url("ws://$host:$port/ws").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket) return
                runCatching { handle(host, port, JSONObject(text)) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== socket) return
                onLost("No se pudo conectar con $host:$port (${t.message ?: t.javaClass.simpleName})")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== socket) return
                onLost("El teléfono cerró la conexión")
            }
        })
    }

    /** Con un teléfono ya emparejado se reintenta cada 3 s (pantalla apagada, Wi-Fi caída, app cerrada). */
    private fun onLost(message: String) {
        freezeState()
        if (userClosed) return
        val saved = device
        _status.value = ConnStatus.Failed(message)
        if (saved != null) {
            reconnectJob?.cancel()
            // Con varios emparejados se van alternando: suena el que esté abierto (release, debug u otro teléfono)
            val all = Config.all()
            val next = all.getOrNull((all.indexOfFirst { it.key == saved.key } + 1) % all.size.coerceAtLeast(1)) ?: saved
            reconnectJob = scope.launch {
                delay(if (all.size > 1) 1500 else 3000)
                if (!userClosed) resume(next)
            }
        }
    }

    // Mientras suena, el teléfono manda `state` cada segundo: sin noticias en 4 s (Wi-Fi caído sin cerrar el
    // socket), se congela la posición aunque OkHttp aún no haya notado la caída
    @Volatile private var lastStateAt = 0L
    private val stallWatch = scope.launch {
        while (true) {
            delay(1000)
            val st = _state.value
            if (st != null && st.playing && lastStateAt > 0 && System.currentTimeMillis() - lastStateAt > 4000) freezeState()
        }
    }

    private fun handle(host: String, port: Int, msg: JSONObject) {
        if (msg.optString("type") == "state") lastStateAt = System.currentTimeMillis()
        when (msg.optString("type")) {
            "auth" -> {
                if (!msg.optBoolean("ok")) {
                    // Código erróneo o token revocado ("Olvidar todos" en el teléfono)
                    val rejected = device
                    val hadToken = rejected != null
                    userClosed = true
                    socket?.close(1000, "auth")
                    if (rejected != null) {
                        // Solo se olvida este emparejamiento; si hay otros (app debug/release, otro teléfono), se prueban
                        Config.forget(rejected)
                        device = null
                        Config.load()?.let { resume(it); return }
                    }
                    _status.value = ConnStatus.Failed(
                        if (hadToken) "El teléfono ya no reconoce este equipo. Vuelve a emparejar."
                        else "Código incorrecto. Revisa el que muestra el teléfono."
                    )
                    return
                }
                val name = msg.optString("device", "Teléfono")
                phoneProtocol = msg.optInt("version", 1)
                val saved = SavedDevice(host, port, msg.getString("token"), name)
                device = saved
                Config.save(saved)
                _status.value = ConnStatus.Connected(name)
                // Volvió el teléfono tras el cambio automático al PC: a él, salvo que en el PC ya suene algo
                if (autoPc) {
                    autoPc = false
                    if (_onPc.value && local.state.value?.playing != true) {
                        scope.launch { switchTo(false, persist = false, transfer = false) }
                        _notice.value = Notice("Teléfono conectado: vuelve a sonar en el teléfono")
                    }
                }
                // Siempre: mientras estaba desconectado pudo cambiar (escaneo, organizar, migrar)
                refreshLibrary()
            }
            "state" -> _state.value = PlayerState(
                id = msg.optLong("id"),
                title = msg.optString("title"),
                artist = msg.optString("artist"),
                album = msg.optString("album"),
                duration = msg.optLong("duration"),
                position = msg.optLong("position"),
                playing = msg.optBoolean("playing"),
                buffering = msg.optBoolean("buffering"),
                index = msg.optInt("index", -1),
                repeat = msg.optInt("repeat"),
                shuffle = msg.optBoolean("shuffle"),
                volume = msg.optInt("volume"),
                volumeMax = msg.optInt("volumeMax", 15).coerceAtLeast(1),
                receivedAt = System.currentTimeMillis()
            )
            "queue" -> {
                val arr = msg.optJSONArray("items") ?: JSONArray()
                _queue.value = QueueState(
                    index = msg.optInt("index", -1),
                    items = (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        QueueItem(o.optLong("id"), o.optString("title"), o.optString("artist"))
                    }
                )
            }
            "played" -> {
                // El teléfono contó una reproducción: Inicio se actualiza sin pedir otra vez la biblioteca
                val id = msg.optLong("id")
                val at = msg.optLong("at")
                _library.value?.let { lib ->
                    scope.launch(Dispatchers.Default) {
                        val next = lib.copy(songs = lib.songs.map { if (it.id == id) it.copy(plays = it.plays + 1, lastPlayed = at) else it })
                        next.warm()
                        _library.compareAndSet(lib, next)
                    }
                }
            }
            "libraryChanged" -> refreshLibrary()
            "editResult" -> pendingEdits.remove(msg.optLong("req"))?.complete(
                if (msg.optBoolean("ok")) null else msg.optString("error").ifBlank { "No se pudo hacer el cambio" }
            )
            // Las inteligentes cambian con cada reproducción: se sustituyen sin volver a pedir la biblioteca
            "smartPlaylists" -> _library.value?.let { lib ->
                val smart = parsePlaylists(msg.optJSONArray("playlists") ?: JSONArray())
                    .map { p -> p.copy(songIds = p.songIds.filter { it in lib.byId }) }
                _library.value = lib.copy(playlists = lib.playlists.filterNot { it.smart } + smart)
            }
            // Protocolo 7: cuenta de Google del teléfono; si el PC no tiene esa sesión, pide un token para abrirla
            "cloudAccount" -> {
                phoneCloud = msg
                TelegramPc.phoneBot = msg.optString("tgBot")
                _phoneCloudUid.value = msg.optString("uid").takeIf { it.isNotEmpty() }
                if (CloudSession.needsLink(msg.optString("uid"), msg.optBoolean("stats", true))) cmd("cloudLinkRequest")
            }
            "cloudLink" -> CloudSession.link(
                msg.optString("idToken"), phoneCloud?.optString("email").orEmpty(),
                phoneCloud?.optString("name").orEmpty(), phoneCloud?.optString("photo").orEmpty()
            )
            // Desde el selector de dispositivos del teléfono: lo que suena pasa a este PC
            // Si ya estaba en modo PC, setPlayOnPc no hacía nada y no sonaba: se toma igual lo del teléfono
            "handoff" -> scope.launch(Dispatchers.Main) {
                val from = _state.value
                val fromQueue = _queue.value
                _notice.value = Notice("Ahora suena en este PC")
                if (_onPc.value) {
                    autoPc = false
                    if (from?.playing == true) cmd("pause")
                    if (from != null) playOnPcFrom(from, fromQueue)
                } else setPlayOnPc(true)
            }
            // El reproductor del teléfono hace de control remoto mientras suena aquí
            "pcCmd" -> scope.launch(Dispatchers.Main) {
                if (!_onPc.value) return@launch
                when (msg.optString("cmd")) {
                    "toggle" -> if (local.state.value != null) local.toggle()
                    "seek" -> local.seek(msg.optLong("position"))
                    "volume" -> local.setVolume(msg.optInt("value"))
                    "next" -> local.next()
                    "shuffle" -> local.toggleShuffle()
                    "deleted" -> {
                        val key = songKey(msg.optString("artist"), msg.optString("title"))
                        local.drop { artist, title -> songKey(artist, title) == key }
                    }
                    "repeat" -> local.setRepeat(msg.optInt("mode"))
                    "clear" -> for (i in local.queue.value.items.indices.reversed()) local.removeFromQueue(i)
                    "removeSong", "enqueue" -> {
                        val key = songKey(msg.optString("artist"), msg.optString("title"))
                        if (msg.optString("cmd") == "removeSong") {
                            val i = local.queue.value.items.indexOfLast { songKey(it.artist, it.title) == key }
                            if (i >= 0) local.removeFromQueue(i)
                        } else {
                            val id = library.value?.songs?.firstOrNull { songKey(it.artist, it.title) == key }?.id
                            if (id != null) local.enqueue(listOf(id), msg.optBoolean("next"))
                            else _notice.value = Notice("\"${msg.optString("title")}\" no está en la biblioteca de este PC", error = true)
                        }
                    }
                    "prev" -> local.previous()
                    "play" -> {
                        val key = songKey(msg.optString("artist"), msg.optString("title"))
                        // Ya es la que suena: no volver a empezarla
                        local.state.value?.let { if (songKey(it.artist, it.title) == key) return@launch }
                        // Elegida en el teléfono: llega con su cola, y suena la parte que este PC conoce
                        val picked = msg.optJSONArray("songs")
                        if (picked != null) {
                            val lib = library.value ?: return@launch
                            val byKey = lib.songs.associateBy { songKey(it.artist, it.title) }
                            val wanted = msg.optInt("index")
                            var start = -1
                            val ids = mutableListOf<Long>()
                            for (n in 0 until picked.length()) {
                                val o = picked.getJSONObject(n)
                                val id = byKey[songKey(o.optString("artist"), o.optString("title"))]?.id ?: continue
                                if (n == wanted) start = ids.size
                                ids.add(id)
                            }
                            if (start >= 0) local.playSongs(ids, start, false)
                            else _notice.value = Notice("\"${msg.optString("title")}\" no está en la biblioteca de este PC", error = true)
                            return@launch
                        }
                        val i = local.queue.value.items.indexOfFirst { songKey(it.artist, it.title) == key }
                        if (i >= 0) local.jumpTo(i) else {
                            val lib = library.value ?: return@launch
                            val id = lib.songs.firstOrNull { songKey(it.artist, it.title) == key }?.id
                                ?: msg.optLong("id").takeIf { it in lib.byId } ?: return@launch
                            local.playSongs(listOf(id), 0, false)
                        }
                    }
                }
            }
            // "Traer al teléfono" desde su reproductor
            "handoffBack" -> scope.launch(Dispatchers.Main) {
                setPlayOnPc(false)
                _notice.value = Notice("Ahora suena en el teléfono")
            }
            "slskAccount" -> _slskAccount.value = msg.optString("username") to msg.optString("password")
            "theme" -> _phoneTheme.value = msg.optString("theme", "cyberpunk")
            "tgStatus" -> _telegram.value = TelegramStatus(msg.optBoolean("ready"), msg.optString("reason"))
            "tgQueue" -> {
                val arr = msg.optJSONArray("items") ?: JSONArray()
                _downloads.value = (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    DownloadItem(
                        parseTrack(o),
                        when (o.optString("status")) {
                            "requesting" -> DlStatus.Requesting
                            "downloading" -> DlStatus.Downloading
                            "done" -> DlStatus.Done
                            "failed" -> DlStatus.Failed
                            else -> DlStatus.Queued
                        },
                        o.optDouble("progress", 0.0).toFloat(),
                        o.optString("reason")
                    )
                }
            }
            "tgResult" -> pending.remove(msg.optLong("req"))?.complete(
                DzResult(
                    tracks = msg.optJSONArray("tracks")?.let { a -> (0 until a.length()).map { parseTrack(a.getJSONObject(it)) } } ?: emptyList(),
                    albums = msg.optJSONArray("albums")?.let { a ->
                        (0 until a.length()).map { i ->
                            val o = a.getJSONObject(i)
                            DzAlbum(o.getLong("id"), o.optString("title"), o.optString("artist"), o.optString("cover"),
                                o.optInt("tracks"), o.optString("type"), o.optString("year"), o.optInt("owned"))
                        }
                    } ?: emptyList(),
                    artists = msg.optJSONArray("artists")?.let { a ->
                        (0 until a.length()).map { i ->
                            val o = a.getJSONObject(i)
                            DzArtist(o.getLong("id"), o.optString("name"), o.optString("picture"), o.optInt("albums"), o.optInt("fans"))
                        }
                    } ?: emptyList(),
                    error = msg.optString("error").ifBlank { null }
                )
            )
            "lyrics" -> _lyrics.value = Lyrics.parse(msg.optLong("id"), msg.optString("lyrics"), msg.optString("translated"))
        }
    }

    // ---------- Control por la nube ----------

    /** Qué teléfono se ve por la nube (sin conexión directa), para la interfaz. */
    val cloudPhone: StateFlow<CloudPeer?> = CloudRemote.phone

    /** Lo que suena en el teléfono mientras aquí se está en modo PC: (título, artista) o null. */
    val phoneNowPlaying: StateFlow<Pair<String, String>?> by lazy {
        _state.map { s -> s?.takeIf { it.playing && it.title.isNotBlank() }?.let { it.title to it.artist } }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    /** "Traer aquí": sigue en el PC lo que sonaba en el teléfono. */
    fun takeOver() {
        val from = _state.value ?: return
        val queue = _queue.value
        cmd("pause")
        scope.launch(Dispatchers.Main) { playOnPcFrom(from, queue) }
    }

    private fun cloudState(peer: CloudPeer?) {
        if (phoneOnline()) return
        if (peer == null) { _state.value = _state.value?.copy(playing = false); return }
        val s = peer.data.optJSONObject("state") ?: return
        val now = System.currentTimeMillis()
        val previous = _state.value?.id
        lastStateAt = 0
        _state.value = PlayerState(
            s.optLong("id"), s.optString("title"), s.optString("artist"), s.optString("album"), s.optLong("duration"),
            s.optLong("position"), s.optBoolean("playing"), false, s.optInt("index", -1), s.optInt("repeat"),
            s.optBoolean("shuffle"), s.optInt("volume"), s.optInt("volumeMax", 15).coerceAtLeast(1),
            now - (now - s.optLong("at", now)).coerceIn(0, 3_600_000)
        )
        val items = peer.data.optJSONArray("queue") ?: JSONArray()
        _queue.value = QueueState(
            s.optInt("index", -1) - peer.data.optInt("queueFrom"),
            (0 until items.length()).map { items.getJSONObject(it) }.map { QueueItem(it.optLong("id"), it.optString("title"), it.optString("artist")) }
        )
        val id = s.optLong("id")
        if (id != previous && !_onPc.value) {
            _lyrics.value = null
            val song = Song(id, s.optString("title"), s.optString("artist"), s.optString("album"), s.optLong("duration"), 0, "", "", 0, 0)
            scope.launch(Dispatchers.IO) {
                val found = OfflineExtras.lyrics(song) ?: return@launch
                if (_state.value?.id == id) _lyrics.value = Lyrics.parse(id, found.first, found.second)
            }
        }
    }

    /** Publica lo que suena en este PC: al cambiar algo, al saltar la posición y cada cierto tiempo. */
    private suspend fun publishToCloud() {
        var last: PlayerState? = null
        var lastKey = ""
        var lastAt = 0L
        while (true) {
            val now = System.currentTimeMillis()
            val st = local.state.value
            val active = _onPc.value && st != null
            val key = "${CloudSession.uid}|$active|${st?.id}|${st?.playing}|${st?.volume}|${st?.shuffle}|${st?.repeat}|${st?.duration}"
            val jumped = last != null && st != null && kotlin.math.abs(st.positionAt(now) - last.positionAt(now)) > 3000
            if (CloudSession.uid != null && (key != lastKey || jumped || now - lastAt > if (st?.playing == true) 10_000 else 30_000)) {
                val node = JSONObject().put("kind", "pc").put("name", clientName).put("active", active)
                    .put("seen", JSONObject().put(".sv", "timestamp"))
                if (active) node.put(
                    "state", JSONObject().put("title", st!!.title).put("artist", st.artist).put("position", st.positionAt(now))
                        .put("playing", st.playing).put("volume", st.volume).put("shuffle", st.shuffle).put("repeat", st.repeat).put("at", JSONObject().put(".sv", "timestamp"))
                )
                CloudRemote.publish(node)
                last = st; lastKey = key; lastAt = now
            }
            delay(500)
        }
    }

    // ---------- Comandos ----------

    /** Cuenta de Soulseek guardada en el teléfono (viaja en su copia de la nube); null si no tiene. */
    private val _slskAccount = MutableStateFlow<Pair<String, String>?>(null)
    val slskAccount: StateFlow<Pair<String, String>?> = _slskAccount

    /** Guarda la cuenta en el teléfono (protocolo 4+); los anteriores ignoran el mensaje. */
    fun saveSlskAccount(user: String, pass: String) {
        if (phoneProtocol < 4 || _slskAccount.value == (user to pass)) return
        cmd("slskAccountSave") { put("username", user); put("password", pass) }
        _slskAccount.value = user to pass
    }

    private fun send(json: JSONObject) {
        if (phoneOnline()) { socket?.send(json.toString()); return }
        // Sin conexión directa, por la nube. Lo que suena aquí ya lo publica [publishToCloud]
        if (json.optString("type") == "pcPlayback") return
        CloudRemote.send(forCloud(json))
    }

    /** Por la nube las canciones viajan con artista y título, y los índices de la cola son los del teléfono. */
    private fun forCloud(json: JSONObject): JSONObject {
        val out = JSONObject(json.toString())
        out.optJSONArray("ids")?.let { ids ->
            val lib = _library.value ?: CloudLibrary.library.value
            val songs = JSONArray()
            for (i in 0 until ids.length()) {
                val id = ids.getLong(i)
                val song = lib?.byId?.get(id) ?: songById(id)
                songs.put(JSONObject().put("id", id).put("title", song?.title.orEmpty()).put("artist", song?.artist.orEmpty()))
            }
            out.remove("ids")
            out.put("songs", songs)
        }
        val offset = CloudRemote.phone.value?.data?.optInt("queueFrom") ?: 0
        listOf("index" to setOf("jump", "remove"), "from" to setOf("move"), "to" to setOf("move")).forEach { (key, types) ->
            if (out.optString("type") in types && out.has(key)) out.put(key, out.getInt(key) + offset)
        }
        return out
    }

    private fun cmd(type: String, build: JSONObject.() -> Unit = {}) = send(JSONObject().put("type", type).apply(build))

    fun toggle() { if (_onPc.value) local.toggle() else cmd("toggle") }
    fun next() { if (_onPc.value) local.next() else cmd("next") }
    fun previous() { if (_onPc.value) local.previous() else cmd("prev") }

    fun seek(positionMs: Long) {
        if (_onPc.value) return local.seek(positionMs)
        cmd("seek") { put("position", positionMs) }
        // Respuesta inmediata en la barra; el teléfono confirma con el siguiente "state"
        _state.value = _state.value?.copy(position = positionMs, receivedAt = System.currentTimeMillis())
    }

    fun setVolume(value: Int) {
        if (_onPc.value) return local.setVolume(value)
        cmd("volume") { put("value", value) }
        _state.value = _state.value?.copy(volume = value)
    }

    fun toggleShuffle() {
        if (_onPc.value) return local.toggleShuffle()
        cmd("shuffle")
        // Respuesta inmediata; el teléfono confirma con el siguiente "state"
        _state.value = _state.value?.let { it.copy(shuffle = !it.shuffle) }
    }

    fun setRepeat(mode: Int) { if (_onPc.value) local.setRepeat(mode) else cmd("repeat") { put("mode", mode.coerceIn(0, 2)) } }

    /** Carátula guardada en ~/.cache/kevmusic-desktop/art para MPRIS (que pide una ruta file://). */
    suspend fun artFile(id: Long): java.io.File? {
        if (com.kevshupp.kevmusic.desktop.local.LocalLibrary.isLocalId(id)) return withContext(Dispatchers.IO) {
            val t = local.track(id) ?: return@withContext null
            val f = java.io.File(Platform.cacheDir, "art/local_${-id}.jpg")
            if (f.length() > 0) return@withContext f
            com.kevshupp.kevmusic.desktop.local.LocalLibrary.artBytes(t)?.let { b -> f.parentFile.mkdirs(); f.writeBytes(b); f }
        }
        val dir = java.io.File(Platform.cacheDir, "art").apply { mkdirs() }
        val file = java.io.File(dir, "$id.jpg")
        if (file.length() > 0) return file
        val d = device?.takeIf { status.value is ConnStatus.Connected } ?: return withContext(Dispatchers.IO) {
            val song = songById(id) ?: return@withContext null
            runCatching { OfflineExtras.cover(song) }.getOrNull()?.let { b -> file.writeBytes(b); file }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("http://${d.host}:${d.port}/art/$id?token=${d.token}&size=big").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val tmp = java.io.File(dir, "$id.jpg.tmp")
                    tmp.writeBytes(resp.body!!.bytes())
                    if (tmp.renameTo(file)) file else null
                }
            }.getOrNull()
        }
    }

    /**
     * Descarga del teléfono el archivo original de una de sus canciones (`/audio/<id>`, protocolo 7) a [dest].
     * false si no está conectado, es anterior o no la tiene.
     */
    fun downloadFromPhone(id: Long, dest: java.io.File): Boolean {
        val d = device ?: return false
        if (id >= ONLINE_ID || phoneProtocol < 7 || _status.value !is ConnStatus.Connected) return false
        return runCatching {
            val req = Request.Builder().url("http://${d.host}:${d.port}/audio/$id?token=${d.token}").build()
            http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val tmp = java.io.File(dest.path + ".part")
                tmp.outputStream().use { resp.body!!.byteStream().copyTo(it) }
                tmp.length() > 0 && tmp.renameTo(dest)
            }
        }.getOrDefault(false)
    }

    /** Versión del protocolo del teléfono; la 2 (app 1.8.0) acepta canciones con `PUT /upload`. */
    @Volatile var phoneProtocol = 0
        private set
    @Volatile private var phoneCloud: JSONObject? = null

    /** Vuelve a pedir la sesión al teléfono (botón de Ajustes); false si no está conectado o es anterior al protocolo 7. */
    fun relinkCloud(): Boolean {
        val uid = phoneCloud?.optString("uid").orEmpty()
        if (phoneProtocol < 7 || socket == null || uid.isEmpty()) return false
        cmd("cloudLinkRequest")
        return true
    }
    /** Cuenta de Google del teléfono conectado (null sin sesión o sin conexión). */
    private val _phoneCloudUid = MutableStateFlow<String?>(null)
    val phoneCloudUid: StateFlow<String?> = _phoneCloudUid

    /** Por qué no se puede enviar una canción al teléfono ahora, o null si se puede. */
    fun uploadBlocker(): String? = when {
        _status.value !is ConnStatus.Connected -> "Esperando a que se conecte el teléfono"
        phoneProtocol < 2 -> "Esperando: actualiza KevMusic en el teléfono a la 1.8.0 para recibir canciones"
        else -> null
    }

    private val uploadHttp by lazy { http.newBuilder().readTimeout(2, TimeUnit.MINUTES).writeTimeout(2, TimeUnit.MINUTES).build() }

    /**
     * Sube una canción al teléfono (`PUT /upload`), que la guarda en su carpeta principal según sus etiquetas.
     * Bloqueante; devuelve la ruta donde quedó.
     */
    fun uploadSong(file: java.io.File, artistHint: String, albumHint: String, onProgress: (Long) -> Unit): String {
        val d = device ?: throw java.io.IOException("No hay teléfono emparejado")
        if (_status.value !is ConnStatus.Connected) throw java.io.IOException("El teléfono no está conectado")
        val sha = java.security.MessageDigest.getInstance("SHA-256").let { md ->
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = file.length()
            override fun writeTo(sink: okio.BufferedSink) {
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var sent = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        sent += n
                        onProgress(sent)
                    }
                }
            }
        }
        val url = okhttp3.HttpUrl.Builder().scheme("http").host(d.host).port(d.port).addPathSegment("upload")
            .addQueryParameter("token", d.token).addQueryParameter("name", file.name)
            .addQueryParameter("artist", artistHint).addQueryParameter("album", albumHint).build()
        val req = Request.Builder().url(url).put(body).header("X-Sha256", sha).build()
        uploadHttp.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 404) throw java.io.IOException("actualiza KevMusic en el teléfono a la 1.8.0 o posterior")
            if (!resp.isSuccessful) throw java.io.IOException(text.ifBlank { "HTTP ${resp.code}" })
            return JSONObject(text).optString("path")
        }
    }

    fun cycleRepeat() {
        if (_onPc.value) return local.cycleRepeat()
        val next = ((_state.value?.repeat ?: 0) + 1) % 3
        cmd("repeat") { put("mode", next) }
    }

    fun playSongs(ids: List<Long>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (ids.isEmpty()) return
        if (_onPc.value) return local.playSongs(ids, startIndex, shuffle)
        val list = if (shuffle) ids.shuffled() else ids
        cmd("playIds") {
            put("ids", JSONArray(list))
            put("index", if (shuffle) 0 else startIndex.coerceIn(0, list.size - 1))
        }
    }

    fun enqueue(ids: List<Long>, playNext: Boolean) {
        if (_onPc.value) return local.enqueue(ids, playNext)
        cmd("enqueue") {
            put("ids", JSONArray(ids))
            put("next", playNext)
        }
    }

    fun jumpTo(index: Int) { if (_onPc.value) local.jumpTo(index) else cmd("jump") { put("index", index) } }
    fun removeFromQueue(index: Int) { if (_onPc.value) local.removeFromQueue(index) else cmd("remove") { put("index", index) } }
    fun moveInQueue(from: Int, to: Int) { if (_onPc.value) local.moveInQueue(from, to) else cmd("move") { put("from", from); put("to", to) } }

    // ---------- Modo local ----------

    /**
     * Cambia dónde suena. Lo que estaba sonando sigue en el otro lado si allí está la misma canción
     * (por artista y título), en la misma posición; el lado que se deja se pausa.
     */
    /** El modo PC lo puso [fallbackToPcIfOffline] (no el usuario): al conectar el teléfono se vuelve a él. */
    @Volatile private var autoPc = false

    /** Elección del usuario (botón, Ajustes): se guarda y anula el cambio automático. */
    fun setPlayOnPc(on: Boolean) {
        autoPc = false
        switchTo(on, persist = true)
    }

    /**
     * Al abrir, si el teléfono guardado no responde: suena en el PC mientras tanto, sin guardarlo (la próxima vez
     * se vuelve a intentar con el teléfono). Al conectar, [handle] vuelve al teléfono si en el PC no suena nada.
     */
    fun fallbackToPcIfOffline() {
        if (_onPc.value || _status.value is ConnStatus.Connected || CloudRemote.phone.value != null) return
        autoPc = true
        switchTo(true, persist = false)
        _notice.value = Notice("El teléfono no responde: suena la música de este PC. Volverá al teléfono al conectarse.")
    }

    /** [transfer]: llevar lo que suena al otro lado (no al volver solo al teléfono, que tiene su propia cola). */
    private fun switchTo(on: Boolean, persist: Boolean, transfer: Boolean = true) {
        if (on == _onPc.value) return
        val from = state.value
        val fromQueue = queue.value
        if (persist) {
            Settings.playOnPc = on
            Settings.save()
        }
        if (on) {
            local.start()
            if (from?.playing == true) cmd("pause")
            _onPc.value = true
            if (from != null) scope.launch { playOnPcFrom(from, fromQueue) }
        } else {
            local.pause()
            _onPc.value = false
            if (!transfer) return
            val phoneLib = _library.value ?: CloudLibrary.library.value ?: return
            if (from == null || from.id == 0L) return
            val byKey = phoneLib.songs.associateBy { songKey(it.artist, it.title) }
            val ids = fromQueue.items.mapNotNull { byKey[songKey(it.artist, it.title)]?.id }
            val current = byKey[songKey(from.artist, from.title)]?.id ?: return
            send(JSONObject().put("type", "pcPlayback").put("active", false))
            cmd("playIds") { put("ids", JSONArray(ids.ifEmpty { listOf(current) })); put("index", ids.indexOf(current).coerceAtLeast(0)) }
            scope.launch {
                delay(600)
                cmd("seek") { put("position", from.positionAt(System.currentTimeMillis())) }
                if (!from.playing) cmd("pause")
            }
        }
    }

    /**
     * Sigue en el PC con la cola y la posición de [from] (lo que sonaba en el teléfono). Avisa si no puede, en vez
     * de quedarse callado.
     */
    private suspend fun playOnPcFrom(from: PlayerState, fromQueue: QueueState) {
        // La biblioteca del PC puede estar cargándose
        kotlinx.coroutines.withTimeoutOrNull(8000) { local.library.first { it != null } }
            ?: return run { _notice.value = Notice("La música de este PC aún se está cargando: inténtalo de nuevo", error = true) }
        // La combinada (PC + teléfono) se recalcula aparte: se espera a que ya sea la del modo PC
        val lib = kotlinx.coroutines.withTimeoutOrNull(5000) { library.first { it?.device == "Este PC" } }
            ?: return run { _notice.value = Notice("No se pudo preparar la biblioteca del PC", error = true) }
        // La del PC si la tiene; si no, la del teléfono (suena bajo demanda, ver OnDemand)
        val byKey = lib.songs.reversed().associateBy { songKey(it.artist, it.title) }
        fun idOf(id: Long, artist: String, title: String) = byKey[songKey(artist, title)]?.id ?: id.takeIf { it in lib.byId }
        val ids = fromQueue.items.mapNotNull { idOf(it.id, it.artist, it.title) }
        val current = idOf(from.id, from.artist, from.title)
            ?: return run { _notice.value = Notice("\"${from.title}\" no está en este PC ni en la biblioteca del teléfono", error = true) }
        local.playSongs(ids.ifEmpty { listOf(current) }, ids.indexOf(current).coerceAtLeast(0), false)
        local.seek(from.positionAt(System.currentTimeMillis()))
        if (!from.playing) local.toggle()
    }

    private fun songKey(artist: String, title: String) =
        com.kevshupp.kevmusic.desktop.ui.normalize(com.kevshupp.kevmusic.desktop.ui.splitArtists(artist).firstOrNull() ?: artist) + "|" +
            com.kevshupp.kevmusic.desktop.ui.normalize(title)

    /**
     * Modo PC: las canciones del PC más las del teléfono que el PC no tiene (las del teléfono conectado, su última
     * biblioteca guardada o la de la nube, [CloudLibrary]), con sus ids del teléfono; esas suenan bajo demanda
     * ([LocalPlayer.remoteSongs]). Las listas del teléfono usan la canción del PC cuando coincide por `songKey`.
     */
    private fun withPhoneSongs(pc: Library, phone: Library?, cloud: Library?, cached: Library?): Library {
        if (phone == null) { local.remoteSongs = emptyMap(); return pc }
        val pcByKey = pc.songs.associateBy { songKey(it.artist, it.title) }
        val extra = phone.songs.filter { songKey(it.artist, it.title) !in pcByKey }
        local.remoteSongs = extra.associateBy { it.id }
        val toPc = phone.songs.associate { s -> s.id to (pcByKey[songKey(s.artist, s.title)]?.id ?: s.id) }
        val lists = if (cloud == null) phone.playlists.map { pl -> pl.copy(songIds = pl.songIds.mapNotNull { toPc[it] }.distinct()) }
        else {
            // Las de la nube, resueltas por clave sobre todo lo que hay (las del PC primero); las inteligentes solo
            // las calcula el teléfono: se conservan las de su última biblioteca
            val byKey = (pc.songs + extra).reversed().associateBy { CloudSession.songKey(it.artist, it.title) }
            cloud.playlists.map { pl -> pl.copy(songIds = pl.keys.mapNotNull { byKey[it]?.id }.distinct()) } +
                cached?.playlists.orEmpty().filter { it.smart }.map { pl -> pl.copy(songIds = pl.songIds.mapNotNull { toPc[it] }.distinct()) }
        }
        return Library(pc.device, pc.songs + extra, lists).also { if (extra.isNotEmpty()) it.warm() }
    }

    /** Ids del PC → los del teléfono (para editar sus listas desde el modo local). */
    private fun toPhoneIds(ids: List<Long>): List<Long> {
        if (!_onPc.value) return ids
        val phone = _library.value ?: return emptyList()
        val pc = local.library.value ?: return emptyList()
        val phoneByKey = phone.songs.associateBy { songKey(it.artist, it.title) }
        // Las que no son del PC ya son ids del teléfono (canciones que el PC muestra desde el teléfono o la nube)
        return ids.mapNotNull { id -> if (id > 0) id else pc.byId[id]?.let { phoneByKey[songKey(it.artist, it.title)]?.id } }
    }

    // ---------- Edición de la biblioteca (protocolo 3) ----------

    /** Envía una edición y muestra [success] o el motivo del fallo en [notice]. */
    private fun edit(type: String, success: String, build: JSONObject.() -> Unit) {
        if (!phoneOnline()) {
            _notice.value = Notice("Eso necesita conexión directa con el teléfono (misma red Wi-Fi)", error = true)
            return
        }
        if (phoneProtocol < 3) {
            _notice.value = Notice("Actualiza KevMusic en el teléfono a la 1.8.4 para editar la biblioteca desde el PC", error = true)
            return
        }
        scope.launch {
            val req = nextReq.getAndIncrement()
            val deferred = kotlinx.coroutines.CompletableDeferred<String?>()
            pendingEdits[req] = deferred
            send(JSONObject().put("type", type).put("req", req).apply(build))
            // "" = bien; null = sin respuesta a tiempo
            val error = kotlinx.coroutines.withTimeoutOrNull(30_000) { deferred.await() ?: "" }
                ?: "El teléfono no respondió".also { pendingEdits.remove(req) }
            _notice.value = if (error.isEmpty()) Notice(success) else Notice(error, error = true)
        }
    }

    /** Sin teléfono las listas se escriben directamente en la nube; el teléfono las recibe al abrirse. */
    private fun viaCloud() = !phoneOnline() && CloudSession.uid != null

    fun songById(id: Long): Song? = library.value?.byId?.get(id) ?: local.songOf(id)

    private fun cloudKeys(ids: List<Long>) = ids.mapNotNull(::songById).map { CloudSession.songKey(it.artist, it.title) }.filter { it.isNotBlank() }

    private fun cloudEdit(name: String, success: String, add: List<String> = emptyList(), remove: List<String> = emptyList(), delete: Boolean = false) {
        scope.launch {
            CloudSession.writePlaylist(name, add, remove, delete).onSuccess {
                CloudLibrary.editPlaylist(name) { old -> if (delete) null else (old + add).distinct() - remove.toSet() }
                _notice.value = Notice(success)
            }.onFailure { _notice.value = Notice("No se pudo guardar la lista: ${it.message}", error = true) }
        }
    }

    fun createPlaylist(name: String, ids: List<Long> = emptyList()) {
        val n = name.trim()
        if (viaCloud()) return cloudEdit(n, "Lista \"$n\" creada", add = cloudKeys(ids))
        edit("playlistCreate", "Lista \"$n\" creada") { put("name", n); put("ids", JSONArray(toPhoneIds(ids))) }
    }

    fun addToPlaylist(name: String, ids: List<Long>) {
        val success = if (ids.size == 1) "Añadida a \"$name\"" else "${ids.size} canciones añadidas a \"$name\""
        if (viaCloud()) return cloudEdit(name, success, add = cloudKeys(ids))
        val phoneIds = toPhoneIds(ids)
        if (phoneIds.isEmpty()) { _notice.value = Notice("Esa canción no está en el teléfono: desconéctalo para guardarla en la nube", error = true); return }
        edit("playlistAdd", success) { put("name", name); put("ids", JSONArray(phoneIds)) }
    }

    fun removeFromPlaylist(name: String, ids: List<Long>) {
        if (viaCloud()) return cloudEdit(name, "Quitada de \"$name\"", remove = cloudKeys(ids))
        edit("playlistRemove", "Quitada de \"$name\"") { put("name", name); put("ids", JSONArray(toPhoneIds(ids))) }
    }

    fun deletePlaylist(name: String) {
        if (viaCloud()) return cloudEdit(name, "Lista \"$name\" eliminada", delete = true)
        edit("playlistDelete", "Lista \"$name\" eliminada") { put("name", name) }
    }

    fun deleteSongs(ids: List<Long>) =
        if (_onPc.value) _notice.value = Notice("En el modo PC no se borran archivos desde aquí", error = true) else edit("deleteSongs", if (ids.size == 1) "Canción eliminada del teléfono" else "${ids.size} canciones eliminadas del teléfono") { put("ids", JSONArray(ids)) }

    /** La canción está en Favoritos (por id o por artista y título, que es como viaja en las listas). */
    fun isFavorite(id: Long, lib: Library?): Boolean {
        val fav = lib?.playlists?.firstOrNull { it.name == "Favoritos" } ?: return false
        if (id in fav.songIds) return true
        val key = songById(id)?.let { CloudSession.songKey(it.artist, it.title) } ?: return false
        return key in fav.keys || fav.songIds.any { f -> lib.byId[f]?.let { CloudSession.songKey(it.artist, it.title) } == key }
    }

    fun toggleFavorite(id: Long) {
        if (isFavorite(id, library.value)) removeFromPlaylist("Favoritos", listOf(id)) else addToPlaylist("Favoritos", listOf(id))
    }

    /** Vuelve a leer todo: la música del PC, la nube y, si está conectado, el teléfono. */
    fun reload() {
        if (_onPc.value) local.rescan()
        CloudLibrary.refresh()
        refreshLibrary(showProgress = true)
    }

    // ---------- Temporizador de apagado ----------

    private var sleepJob: Job? = null
    /** null = apagado; si no, lo que se muestra ("30 min", "Al terminar la canción"). */
    private val _sleepTimer = MutableStateFlow<String?>(null)
    val sleepTimer: StateFlow<String?> = _sleepTimer

    private fun pausePlayback() { if (_onPc.value) local.pause() else cmd("pause") }

    /** [minutes] > 0, 0 = al terminar la canción, null = quitar. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        _sleepTimer.value = null
        if (minutes == null) return
        _sleepTimer.value = if (minutes == 0) "Al terminar la canción" else "$minutes min"
        val current = state.value?.id
        sleepJob = scope.launch {
            if (minutes > 0) delay(minutes * 60_000L)
            else while (true) {
                val st = state.value ?: break
                if (st.id != current || (st.duration > 0 && st.duration - st.positionAt(System.currentTimeMillis()) < 700)) break
                delay(250)
            }
            pausePlayback()
            _sleepTimer.value = null
        }
    }

    fun dismissNotice() { _notice.value = null }
    fun showNotice(text: String) { _notice.value = Notice(text) }

    // ---------- Telegram ----------

    private fun parseTrack(o: JSONObject) = DzTrack(
        o.getLong("id"), o.optString("title"), o.optString("artist"), o.optString("album"), o.optInt("duration"),
        o.optString("cover"), o.optString("coverXl"), o.optString("link"), o.optBoolean("owned"), o.optLong("localId")
    )

    private suspend fun request(type: String, build: JSONObject.() -> Unit): DzResult {
        val req = nextReq.getAndIncrement()
        val deferred = kotlinx.coroutines.CompletableDeferred<DzResult>()
        pending[req] = deferred
        send(JSONObject().put("type", type).put("req", req).apply(build))
        return kotlinx.coroutines.withTimeoutOrNull(30_000) { deferred.await() }
            ?: DzResult(emptyList(), emptyList(), emptyList(), "El teléfono no respondió").also { pending.remove(req) }
    }

    suspend fun tgSearch(query: String, mode: String) =
        if (!phoneOnline()) PcTelegramDownloads.search(query, mode) else request("tgSearch") { put("query", query); put("mode", mode) }

    suspend fun tgAlbum(album: DzAlbum) = if (!phoneOnline()) PcTelegramDownloads.album(album) else request("tgAlbum") {
        put("album", JSONObject().put("id", album.id).put("title", album.title).put("artist", album.artist)
            .put("cover", album.cover).put("tracks", album.tracks).put("type", album.type).put("year", album.year))
    }

    suspend fun tgArtist(artist: DzArtist) =
        if (!phoneOnline()) PcTelegramDownloads.artist(artist.id, artist.name) else request("tgArtist") { put("id", artist.id); put("name", artist.name) }

    /** Populares y discografía de un artista por su nombre (panel de artista); el teléfono lo busca en Deezer. */
    suspend fun tgArtistByName(name: String) =
        if (!phoneOnline()) PcTelegramDownloads.artist(0, name) else request("tgArtist") { put("id", 0); put("name", name) }

    // ---------- Bajo demanda (protocolo 5) ----------

    private fun odTrack(t: DzTrack) = JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist)
        .put("album", t.album).put("duration", t.durationSec).put("cover", t.cover).put("coverXl", t.coverXl).put("link", t.link)

    private fun odAvailable(): Boolean {
        if (phoneProtocol >= 5) return true
        _notice.value = Notice("Actualiza KevMusic en el teléfono para escuchar bajo demanda desde el PC", error = true)
        return false
    }

    /** Suena ya en el teléfono, en modo bajo demanda (el bot la manda; se guarda en caché o en la biblioteca). */
    fun playOnDemand(t: DzTrack) {
        if (playsHere()) return local.playSongs(listOf(onlineSong(t)), 0, false)
        if (odAvailable()) edit("odPlay", "Sonando bajo demanda: ${t.title}") { put("track", odTrack(t)) }
    }

    /** En modo PC, o sin teléfono, los resultados en línea suenan en este equipo. */
    private fun playsHere(): Boolean {
        if (!_onPc.value && phoneOnline()) return false
        if (!_onPc.value) setPlayOnPc(true)
        return true
    }

    private fun onlineSong(t: DzTrack): Long {
        val id = ONLINE_ID + t.id
        local.onlineSongs[id] = Song(id, t.title, t.artist, t.album, t.durationSec * 1000L, 0, "", "", 0, 0)
        return id
    }

    fun queueOnDemand(t: DzTrack, next: Boolean) {
        if (playsHere()) {
            local.enqueue(listOf(onlineSong(t)), next)
            _notice.value = Notice(if (next) "Sonará a continuación" else "Añadida a la cola")
            return
        }
        if (odAvailable()) edit("odQueue", if (next) "Sonará a continuación" else "Añadida a la cola") { put("track", odTrack(t)); put("next", next) }
    }

    fun tgDownload(tracks: List<DzTrack>) {
        if (tracks.isEmpty()) return
        if (!phoneOnline()) return PcTelegramDownloads.download(tracks)
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
                .put("duration", t.durationSec).put("cover", t.cover).put("coverXl", t.coverXl).put("link", t.link))
        }
        cmd("tgDownload") { put("tracks", arr) }
    }

    fun tgClearFinished() = if (!phoneOnline()) PcTelegramDownloads.clearFinished() else cmd("tgClearFinished")

    private val urlImages = object : LinkedHashMap<String, ImageBitmap?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap?>?) = size > 300
    }

    fun cachedUrlImage(url: String): ImageBitmap? = synchronized(urlImages) { urlImages[url] }

    /** Imágenes de Deezer (portadas y fotos de artista de los resultados), directas desde internet. */
    suspend fun loadUrlImage(url: String): ImageBitmap? {
        if (url.isBlank()) return null
        synchronized(urlImages) { if (urlImages.containsKey(url)) return urlImages[url] }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    scaled(org.jetbrains.skia.Image.makeFromEncoded(resp.body!!.bytes()), 640)
                }
            }
        }
        if (result.isSuccess) synchronized(urlImages) { urlImages[url] = result.getOrNull() }
        return result.getOrNull()
    }

    // ---------- HTTP ----------

    private var refreshJob: Job? = null

    /**
     * Vuelve a pedir la biblioteca. Con una ya cargada se hace en silencio: el teléfono avisa con `libraryChanged`
     * en cada escaneo o edición (con Normalizar, decenas por minuto) y "Cargando…" parpadeaba junto al nombre del
     * dispositivo como si se desconectara. Una petición nueva sustituye a la que esté en curso. [showProgress] para el
     * botón "Recargar", donde sí se espera ver que carga.
     */
    fun refreshLibrary(showProgress: Boolean = false) {
        val d = device ?: return
        refreshJob?.cancel()
        refreshJob = scope.launch {
            _libraryLoading.value = showProgress || _library.value == null
            val lib = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder().url("http://${d.host}:${d.port}/library?token=${d.token}").build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body!!.string()
                        parseLibrary(JSONObject(body)).also { libraryCacheFile(d).apply { parentFile.mkdirs(); writeText(body) } }
                    }
                }.getOrNull()
            }
            // Igual que la que ya se ve (avisos repetidos, reconexión): no se toca, así nada se recalcula
            if (lib != null && lib != _library.value) {
                withContext(Dispatchers.Default) { lib.warm() }
                _library.value = lib
            }
            _libraryLoading.value = false
        }
    }

    private fun libraryCacheFile(d: SavedDevice) =
        java.io.File(Platform.cacheDir, "library/" + d.key.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    /**
     * La última biblioteca de ese teléfono, guardada en disco: al abrir la app se ve al instante mientras llega
     * la real (que la sustituye en cuanto se conecta). Antes Inicio esperaba a conectar y descargarla.
     */
    private fun loadCachedLibrary(d: SavedDevice) {
        if (_library.value != null) return
        scope.launch(Dispatchers.IO) {
            val lib = runCatching { parseLibrary(JSONObject(libraryCacheFile(d).readText())) }.getOrNull() ?: return@launch
            lib.warm()
            _library.compareAndSet(null, lib)
        }
    }

    private fun parsePlaylists(arr: JSONArray) = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val ids = o.getJSONArray("songs")
        Playlist(o.getString("name"), (0 until ids.length()).map { ids.getLong(it) }, o.optBoolean("smart"))
    }

    private fun parseLibrary(j: JSONObject): Library {
        val songs = j.getJSONArray("songs").let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Song(
                    o.getLong("id"), o.optString("title"), o.optString("artist"), o.optString("album"),
                    o.optLong("duration"), o.optInt("track"), o.optString("year"), o.optString("genre"),
                    o.optInt("plays"), o.optLong("added"), o.optLong("last")
                )
            }
        }
        val playlists = j.optJSONArray("playlists")?.let { parsePlaylists(it) } ?: emptyList()
        return Library(j.optString("device"), songs, playlists)
    }

    private val artCache = object : LinkedHashMap<String, ImageBitmap?>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap?>?) = size > 600
    }

    fun clearArtCache() {
        synchronized(artCache) { artCache.clear() }
        synchronized(urlImages) { urlImages.clear() }
        java.io.File(Platform.cacheDir, "art").deleteRecursively()
        java.io.File(Platform.cacheDir, "art_cache").deleteRecursively()
    }

    fun cachedArt(id: Long, small: Boolean, tiny: Boolean = false): ImageBitmap? =
        synchronized(artCache) { artCache[artKey(id, small, tiny)] }

    private fun artKey(id: Long, small: Boolean, tiny: Boolean) = "$id/" + if (tiny && small) "t" else "$small"

    /**
     * Carátulas en disco (~/.cache/kevmusic-desktop/art_cache): al volver a abrir la app no se piden otra vez al
     * teléfono. El nombre lleva un resumen de artista y álbum, para que un id que MediaStore reasigne a otra
     * canción no muestre la carátula vieja. "Vaciar caché" de Ajustes las borra.
     */
    private fun artDiskFile(id: Long, small: Boolean): java.io.File {
        val tag = (_library.value?.byId?.get(id) ?: songById(id))?.let { (it.artist + "|" + it.album).hashCode().toUInt().toString(16) } ?: "x"
        return java.io.File(Platform.cacheDir, "art_cache/${id}_${tag}_${if (small) "s" else "b"}.jpg")
    }

    /** Lado en píxeles de la versión reducida para filas de lista (40–44 dp; el doble para pantallas HiDPI). */
    private val TINY_PX = 96

    /**
     * Carátula de una canción (null si no tiene). Se recuerda también la ausencia, para no repetir peticiones.
     * [tiny]: reducida a [TINY_PX] a partir de la pequeña (160 px), para que la gráfica no tenga que escalarla en
     * cada cuadro al desplazarse.
     */
    suspend fun loadArt(id: Long, small: Boolean, tiny: Boolean = false): ImageBitmap? {
        val key = artKey(id, small, tiny)
        synchronized(artCache) { if (artCache.containsKey(key)) return artCache[key] }
        if (com.kevshupp.kevmusic.desktop.local.LocalLibrary.isLocalId(id)) {
            val t = local.track(id) ?: return null
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = com.kevshupp.kevmusic.desktop.local.LocalLibrary.artBytes(t)
                        ?: OfflineExtras.cover(t.song) ?: return@runCatching null
                    val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
                    scaled(image, artSide(small, tiny))
                }.getOrNull()
            }
            synchronized(artCache) { artCache[key] = bmp }
            return bmp
        }
        val d = device
        val song = songById(id) ?: _library.value?.byId?.get(id)
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                val disk = artDiskFile(id, small)
                // Sin teléfono (o sin conexión con él): la del archivo bajo demanda o la del álbum en Deezer
                suspend fun fallback(): ByteArray? = song?.let { OfflineExtras.cover(it) }
                val bytes = if (disk.isFile && disk.length() > 0) disk.readBytes() else {
                    val fromPhone = if (d == null || status.value !is ConnStatus.Connected) null else {
                        val size = if (small) "small" else "big"
                        val req = Request.Builder().url("http://${d.host}:${d.port}/art/$id?token=${d.token}&size=$size").build()
                        http.newCall(req).execute().use { resp ->
                            if (resp.code == 404) return@use null
                            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                            resp.body!!.bytes()
                        }?.also { b -> runCatching { disk.parentFile.mkdirs(); disk.writeBytes(b) } }
                    }
                    fromPhone ?: fallback() ?: return@runCatching null
                }
                val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
                scaled(image, artSide(small, tiny))
            }
        }
        // Los errores de red no se recuerdan: se reintentará la próxima vez
        if (bmp.isSuccess) synchronized(artCache) { artCache[key] = bmp.getOrNull() }
        return bmp.getOrNull()
    }

    /** Lado máximo en píxeles: filas, cuadrículas (las tarjetas miden ~144) o carátula grande. */
    private fun artSide(small: Boolean, tiny: Boolean) = if (tiny && small) TINY_PX else if (small) 320 else 800

    private fun scaled(image: org.jetbrains.skia.Image, side: Int): ImageBitmap {
        var current = image
        while (maxOf(current.width, current.height) > side) {
            val largest = maxOf(current.width, current.height)
            val ratio = maxOf(side, largest / 2).toFloat() / largest
            val w = (current.width * ratio).toInt().coerceAtLeast(1); val h = (current.height * ratio).toInt().coerceAtLeast(1)
            val bitmap = org.jetbrains.skia.Bitmap().apply { allocN32Pixels(w, h) }
            org.jetbrains.skia.Canvas(bitmap).use { c ->
                c.drawImageRect(
                    current, org.jetbrains.skia.Rect.makeWH(current.width.toFloat(), current.height.toFloat()),
                    org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()),
                    org.jetbrains.skia.SamplingMode.LINEAR, null, true
                )
            }
            bitmap.setImmutable()
            current = org.jetbrains.skia.Image.makeFromBitmap(bitmap)
        }
        return current.toComposeImageBitmap()
    }

    private val prefetchSlots = kotlinx.coroutines.sync.Semaphore(3)

    /** Carga por adelantado las carátulas de las filas que están por aparecer (pocas a la vez, sin bloquear). */
    fun prefetchArt(ids: List<Long>, small: Boolean = true, tiny: Boolean = false) {
        ids.filter { cachedArt(it, small, tiny) == null }.forEach { id ->
            scope.launch(Dispatchers.IO) {
                prefetchSlots.acquire()
                try { loadArt(id, small, tiny) } finally { prefetchSlots.release() }
            }
        }
    }

    /** Borra del disco las carátulas más viejas si la caché pasa de 200 MB. */
    fun trimArtDiskCache() {
        scope.launch(Dispatchers.IO) {
            val files = java.io.File(Platform.cacheDir, "art_cache").listFiles()?.sortedBy { it.lastModified() } ?: return@launch
            var total = files.sumOf { it.length() }
            for (f in files) { if (total <= 200L * 1024 * 1024) break; total -= f.length(); f.delete() }
        }
    }

    private companion object {
        /** Ids de los resultados en línea: por encima de los de MediaStore. */
        const val ONLINE_ID = 1L shl 52
    }
}
