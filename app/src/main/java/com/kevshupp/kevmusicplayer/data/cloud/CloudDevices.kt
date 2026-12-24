package com.kevshupp.kevmusicplayer.data.cloud

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.kevshupp.kevmusicplayer.BuildConfig
import com.kevshupp.kevmusicplayer.data.AppDatabase
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.TelemetryLogger
import com.kevshupp.kevmusicplayer.data.remote.RemoteControlServer
import com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Control entre dispositivos por Firebase Realtime Database, sin conexión directa ni emparejar: basta la misma
 * cuenta. Cada uno publica `users/<uid>/devices/<id>` (qué suena y `seen`) y recibe órdenes en
 * `users/<uid>/commands/<id>`, con el mismo formato que los mensajes de `RemoteControlServer`.
 *
 * Lo que llega de un PC alimenta los mismos flujos que la conexión local ([RemoteControlServer.pcPlayback],
 * `handoffTargets`), así el reproductor y Dispositivos no distinguen por dónde llegó. Si ese PC también está
 * conectado por la red local, manda la local. Vive lo que viva [com.kevshupp.kevmusicplayer.playback.PlaybackService].
 */
class CloudDevices(
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerProvider: () -> Player?,
    private val onSkip: (next: Boolean) -> Unit
) {
    private class Pc(val id: String, val name: String, val data: JSONObject)

    private val deviceId = run {
        val android = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        "phone-" + android + if (BuildConfig.DEBUG) "-debug" else ""
    }
    private val deviceName = Build.MODEL + if (BuildConfig.DEBUG) " (debug)" else ""

    private var root: DatabaseReference? = null
    private var devicesListener: ValueEventListener? = null
    private var commandsListener: ValueEventListener? = null
    private var pcs: List<Pc> = emptyList()
    private val commands = Channel<JSONObject>(Channel.UNLIMITED)
    private val jobs = mutableListOf<Job>()
    private var listeningPlayer: Player? = null
    /** El PC cuya reproducción se muestra por la nube (null si ninguno o si la puso la red local). */
    private var shownPc: String? = null
    /** Tras traer la música aquí, el estado viejo del PC aún llega unos segundos. */
    private var ignorePlaybackUntil = 0L
    /** Última cola subida: solo se vuelve a subir si cambia. */
    private var sentQueue: List<Map<String, Any>>? = null
    /** Había algún PC en línea la última vez: sin ninguno no se sube nada. */
    private var watched = false
    private var connectedListener: ValueEventListener? = null
    private var offsetListener: ValueEventListener? = null
    /** Diferencia con la hora del servidor: `seen` viene con la suya y el plazo es corto. */
    private var serverOffset = 0L
    /** Índice de la biblioteca para [resolve]; se descarta cuando cambia. */
    private var libraryIndex: Pair<Map<Long, AudioFile>, Map<String, AudioFile>>? = null

    private val authListener = FirebaseAuth.AuthStateListener { auth -> connect(auth.currentUser?.uid) }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_TIMELINE_CHANGED
                )
            ) publish()
        }
    }

    fun start() {
        FirebaseAuth.getInstance().addAuthStateListener(authListener)
        jobs += scope.launch(Dispatchers.Main) {
            // De una en una: "traer aquí" manda cola, posición y pausa seguidas
            for (msg in commands) runCatching { handle(msg) }
                .onFailure { TelemetryLogger.logWarn(context, "CloudDevices", "Orden ${msg.optString("type")}: ${it.message}") }
        }
        jobs += scope.launch(Dispatchers.Main) {
            while (isActive) {
                playerProvider()?.let { if (it !== listeningPlayer) { listeningPlayer = it; it.addListener(playerListener) } }
                publish()
                refresh()
                // Mostrando un PC se revisa seguido, para notar pronto que se cerró
                delay(if (shownPc != null) 5_000 else if (playerProvider()?.isPlaying == true) 10_000 else 30_000)
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            AppDatabase.getDatabase(context).audioDao().observeLibrarySignature().distinctUntilChanged().collect { libraryIndex = null }
        }
        jobs += scope.launch { RemoteControlServer.handoffRequests.collect { send(it, JSONObject().put("type", "handoff")) } }
        jobs += scope.launch(Dispatchers.Main) {
            RemoteControlServer.handoffBackRequests.collect {
                send(it, JSONObject().put("type", "handoffBack"))
                // El teléfono se suelta ya: si el PC no responde (se cerró) no queda atrapado como control remoto
                release(8_000)
            }
        }
        jobs += scope.launch {
            RemoteControlServer.pcCommands.collect { (name, cmd) -> send(name, JSONObject(cmd.toString()).put("type", "pcCmd")) }
        }
    }

    fun stop() {
        FirebaseAuth.getInstance().removeAuthStateListener(authListener)
        root?.child("devices/$deviceId")?.removeValue()
        connect(null)
        listeningPlayer?.removeListener(playerListener)
        listeningPlayer = null
        jobs.forEach { it.cancel() }
        jobs.clear()
    }

    private fun connect(uid: String?) {
        root?.let { r ->
            devicesListener?.let { r.child("devices").removeEventListener(it) }
            commandsListener?.let { r.child("commands/$deviceId").removeEventListener(it) }
            connectedListener?.let { r.root.child(".info/connected").removeEventListener(it) }
            offsetListener?.let { r.root.child(".info/serverTimeOffset").removeEventListener(it) }
        }
        root = null
        pcs = emptyList()
        refresh()
        if (uid == null) return
        val r = runCatching { FirebaseDatabase.getInstance(DATABASE_URL).reference.child("users/$uid") }.getOrNull() ?: return
        root = r
        // Al reconectar, el servidor ya borró este nodo: se vuelve a pedir el borrado y se sube entero
        connectedListener = r.root.child(".info/connected").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (snapshot.value != true) return
                r.child("devices/$deviceId").onDisconnect().removeValue()
                sentQueue = null
                publish()
            }

            override fun onCancelled(error: DatabaseError) {}
        })
        offsetListener = r.root.child(".info/serverTimeOffset").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                serverOffset = (snapshot.value as? Number)?.toLong() ?: 0L
            }

            override fun onCancelled(error: DatabaseError) {}
        })
        devicesListener = r.child("devices").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                pcs = snapshot.children.mapNotNull { child ->
                    val data = (child.value as? Map<*, *>)?.let { JSONObject(it) } ?: return@mapNotNull null
                    if (data.optString("kind") != "pc") return@mapNotNull null
                    Pc(child.key.orEmpty(), data.optString("name"), data)
                }
                refresh()
                // Apareció un PC: necesita ya lo que suena aquí
                if (!watched && pcs.any(::online)) publish()
            }

            override fun onCancelled(error: DatabaseError) {
                TelemetryLogger.logWarn(context, "CloudDevices", "Sin acceso a la base en tiempo real: ${error.message}")
            }
        })
        commandsListener = r.child("commands/$deviceId").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                snapshot.children.sortedBy { it.key }.forEach { child ->
                    val data = (child.value as? Map<*, *>)?.let { JSONObject(it) }
                    child.ref.removeValue()
                    // Una orden vieja (el teléfono estaba apagado) no se ejecuta después
                    if (data != null && System.currentTimeMillis() - data.optLong("at") < 30_000) commands.trySend(data)
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        })
        publish()
    }

    private fun publish() {
        val r = root ?: return
        watched = pcs.any(::online)
        if (!watched) return
        scope.launch(Dispatchers.Main) {
            val player = playerProvider() ?: return@launch
            val md = player.currentMediaItem?.mediaMetadata
            val am = context.getSystemService(AudioManager::class.java)
            val state = mapOf(
                "id" to (player.currentMediaItem?.mediaId?.toLongOrNull() ?: 0L),
                "title" to (md?.title?.toString() ?: ""),
                "artist" to (md?.artist?.toString() ?: ""),
                "album" to (md?.albumTitle?.toString() ?: ""),
                "duration" to (player.duration.takeIf { it > 0 } ?: 0L),
                "position" to player.currentPosition.coerceAtLeast(0L),
                "playing" to player.isPlaying,
                "index" to player.currentMediaItemIndex,
                "repeat" to player.repeatMode,
                "shuffle" to (RemoteControlServer.shuffleEnabled.value == true),
                "volume" to am.getStreamVolume(AudioManager.STREAM_MUSIC),
                "volumeMax" to am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                "at" to ServerValue.TIMESTAMP
            )
            // La cola desde un poco antes de la actual: suficiente para "traer aquí"
            // En tramos de 50 para que la ventana no se mueva (y se resuba) con cada canción
            val from = (player.currentMediaItemIndex - 20).coerceAtLeast(0) / 50 * 50
            val queue = (from until minOf(player.mediaItemCount, from + 200)).map { i ->
                val item = player.getMediaItemAt(i)
                mapOf(
                    "id" to (item.mediaId.toLongOrNull() ?: 0L),
                    "title" to (item.mediaMetadata.title?.toString() ?: ""),
                    "artist" to (item.mediaMetadata.artist?.toString() ?: "")
                )
            }
            val node = mutableMapOf<String, Any>(
                "kind" to "phone", "name" to deviceName, "seen" to ServerValue.TIMESTAMP, "state" to state, "queueFrom" to from
            )
            if (queue != sentQueue) {
                node["queue"] = queue
                sentQueue = queue
            }
            r.child("devices/$deviceId").updateChildren(node)
        }
    }

    /** Un PC con algo cargado avisa cada 10 s; si se cerró de golpe, a los 45 s deja de contar. */
    private fun online(pc: Pc) =
        System.currentTimeMillis() + serverOffset - pc.data.optLong("seen") < if (pc.data.optBoolean("active")) 45_000 else 90_000

    private fun release(ignoreMs: Long) {
        ignorePlaybackUntil = System.currentTimeMillis() + ignoreMs
        RemoteControlServer.pcPlayback.value = null
        shownPc = null
    }
    private fun onLan(name: String) = name in RemoteControlServer.connectedClients.value

    /** Lleva a los flujos de la interfaz los PCs en línea y lo que suena en ellos. */
    private fun refresh() {
        val online = pcs.filter(::online)
        RemoteControlServer.cloudTargets = online.map { it.name }
        RemoteControlServer.publishTargets()

        val now = System.currentTimeMillis()
        val active = online.firstOrNull { pc ->
            val s = pc.data.optJSONObject("state") ?: return@firstOrNull false
            // Sonando, o en pausa hace poco: una pausa olvidada no debe convertir el teléfono en control remoto
            !onLan(pc.name) && pc.data.optBoolean("active") && (s.optBoolean("playing") || now - s.optLong("at") < 10 * 60_000)
        }
        val takingOver = active != null && shownPc == null && playerProvider()?.isPlaying == true
        if (active == null || takingOver || now < ignorePlaybackUntil) {
            // Si el teléfono ya está sonando no se le quita el reproductor
            // Si ahora está por la red local, lo que se muestra ya lo puso esa conexión: no se borra
            shownPc?.let { name -> if (!onLan(name) && RemoteControlServer.pcPlayback.value?.pc == name) RemoteControlServer.pcPlayback.value = null }
            shownPc = null
            return
        }
        val s = active.data.getJSONObject("state")
        shownPc = active.name
        RemoteControlServer.pcPlayback.value = RemoteControlServer.Companion.PcPlayback(
            active.name, s.optBoolean("playing"), s.optString("title"), s.optString("artist"),
            s.optLong("position"), SystemClock.elapsedRealtime() - (now - s.optLong("at")).coerceIn(0, 3_600_000),
            s.optInt("volume", -1), s.optBoolean("shuffle"), s.optInt("repeat")
        )
    }

    private fun send(pcName: String, cmd: JSONObject) {
        if (onLan(pcName)) return
        val pc = pcs.firstOrNull { it.name == pcName && online(it) } ?: return
        val map = cmd.keys().asSequence().associateWith { plain(cmd.get(it)) } + ("at" to ServerValue.TIMESTAMP)
        root?.child("commands/${pc.id}")?.push()?.setValue(map)
    }

    /** Firebase no admite `JSONObject` ni `JSONArray`: se pasan a mapas y listas. */
    private fun plain(value: Any): Any = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        else -> value
    }

    private suspend fun handle(msg: JSONObject) {
        val player = playerProvider() ?: return
        val am = context.getSystemService(AudioManager::class.java)
        when (msg.optString("type")) {
            "toggle" -> if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
            "pause" -> player.pause()
            "next" -> onSkip(true)
            "prev" -> onSkip(false)
            "seek" -> player.seekTo(msg.optLong("position").coerceAtLeast(0L))
            "repeat" -> player.repeatMode = msg.optInt("mode").coerceIn(0, 2)
            "jump" -> msg.optInt("index", -1).takeIf { it in 0 until player.mediaItemCount }?.let { player.seekTo(it, 0L); player.play() }
            "volume" -> am.setStreamVolume(
                AudioManager.STREAM_MUSIC, msg.optInt("value").coerceIn(0, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0
            )
            "shuffle" -> RemoteControlServer.shuffleToggleRequests.tryEmit(Unit)
            "remove" -> msg.optInt("index", -1).takeIf { it in 0 until player.mediaItemCount && it != player.currentMediaItemIndex }
                ?.let { player.removeMediaItem(it) }
            "move" -> {
                val from = msg.optInt("from", -1)
                val to = msg.optInt("to", -1)
                if (from in 0 until player.mediaItemCount && to in 0 until player.mediaItemCount) player.moveMediaItem(from, to)
            }
            "enqueue" -> {
                val items = withContext(Dispatchers.IO) { resolve(msg.optJSONArray("songs") ?: JSONArray(), 0).first }
                if (items.isEmpty()) return
                if (msg.optBoolean("next") && player.mediaItemCount > 0) player.addMediaItems(player.currentMediaItemIndex + 1, items)
                else player.addMediaItems(items)
            }
            "playIds" -> {
                // La música vuelve al teléfono: deja de ser control remoto antes de que suene
                release(5_000)
                val (items, index) = withContext(Dispatchers.IO) { resolve(msg.optJSONArray("songs") ?: JSONArray(), msg.optInt("index")) }
                if (items.isEmpty()) return
                player.shuffleModeEnabled = false
                player.setMediaItems(items, index, 0L)
                player.prepare()
                player.play()
            }
        }
        publish()
    }

    /** La canción de la biblioteca (o bajo demanda) con ese título y artista, si la hay. */
    suspend fun find(title: String, artist: String): MediaItem? = withContext(Dispatchers.IO) {
        resolve(JSONArray().put(JSONObject().put("title", title).put("artist", artist)), 0).first.firstOrNull()
    }

    /** Las canciones viajan por artista y título: los ids de un PC no valen aquí. */
    private suspend fun resolve(songs: JSONArray, index: Int): Pair<List<MediaItem>, Int> {
        val (byId, byKey) = libraryIndex ?: AppDatabase.getDatabase(context).audioDao().getAllAudioFilesLightweight()
            .let { library -> library.associateBy { it.id } to library.associateBy { RealtimePlaylistSync.songKey(it) } }
            .also { libraryIndex = it }
        val items = mutableListOf<MediaItem>()
        var start = 0
        for (i in 0 until songs.length()) {
            val o = songs.getJSONObject(i)
            val id = o.optLong("id")
            val key = RealtimePlaylistSync.songKey(o.optString("artist"), o.optString("title"))
            val file = byKey[key] ?: byId[id]?.takeIf { RealtimePlaylistSync.songKey(it) == key }
                ?: OnDemandTracks.audioFileFor(context, id) ?: continue
            if (i == index) start = items.size
            val uri = Uri.parse(file.uriString)
            items += MediaItem.Builder()
                .setMediaId(file.id.toString())
                .setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(file.title).setArtist(file.artist).setAlbumTitle(file.album)
                        .setIsPlayable(true).setIsBrowsable(false).build()
                )
                .build()
        }
        return items to start
    }

    companion object {
        const val DATABASE_URL = "https://kevmusicplayer-default-rtdb.firebaseio.com"
    }
}
