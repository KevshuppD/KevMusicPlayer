package com.kevshupp.kevmusicplayer.data.remote

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Mientras la música suena en un PC (KevMusic Desktop, "Sonar en este PC"), el reproductor del teléfono es su
 * control remoto, como con Chromecast: no suena, reproducir/pausa, cambiar de canción y la barra se envían al PC
 * (`pcCmd`), y sigue la canción que suena allí. El estado llega en [RemoteControlServer.pcPlayback].
 */
object PcRemote {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var localPlayer: Player? = null
    private var restoreJob: kotlinx.coroutines.Job? = null

    /** Busca en la biblioteca la canción del PC cuando no está en la cola del teléfono. */
    var findSong: (suspend (title: String, artist: String) -> MediaItem?)? = null

    /** El despertador suena en el teléfono aunque haya un PC sonando: mientras, no se controla nada. */
    var localOnly = false

    /** Lo que suena en el PC sin posición ni volumen: la interfaz no se redibuja cada vez que cambian. */
    val nowPlaying = RemoteControlServer.pcPlayback
        .map { it?.copy(pos = 0, at = 0, volume = -1, shuffle = false, repeat = 0) }.distinctUntilChanged()

    private val state get() = if (localOnly) null else RemoteControlServer.pcPlayback.value
    val isActive: Boolean get() = state != null

    fun isPlaying(): Boolean? = state?.playing

    fun remotePosition(): Long? = state?.let { s ->
        if (s.playing) s.pos + (SystemClock.elapsedRealtime() - s.at) else s.pos
    }

    private fun send(cmd: JSONObject) {
        val pc = state?.pc ?: return
        RemoteControlServer.pcCommands.tryEmit(pc to cmd)
    }

    /** Volumen del reproductor del PC (0–100), o -1 si no lo informa. */
    fun volume(): Int = state?.volume ?: -1

    private var lastVolumeSent = 0L

    /** [last] = soltó la barra: se envía siempre; al arrastrar, como mucho cada 150 ms (por la nube cada envío cuesta). */
    fun setVolume(value: Int, last: Boolean = true) {
        val current = state ?: return
        val volume = value.coerceIn(0, 100)
        RemoteControlServer.pcPlayback.value = current.copy(volume = volume)
        val now = SystemClock.elapsedRealtime()
        if (!last && now - lastVolumeSent < 150) return
        lastVolumeSent = now
        send(JSONObject().put("cmd", "volume").put("value", volume))
    }

    /** Último cambio con los botones físicos (nivel 0–1 y cuándo), para dibujar la barra: el sistema no la muestra. */
    val volumeChange = kotlinx.coroutines.flow.MutableStateFlow<Pair<Float, Long>?>(null)

    /** Botones físicos: de 5 en 5. false si no hay PC o no informa su volumen. */
    fun adjustVolume(up: Boolean): Boolean {
        val volume = volume()
        if (volume < 0) return false
        val next = (volume + if (up) 5 else -5).coerceIn(0, 100)
        setVolume(next)
        volumeChange.value = next / 100f to SystemClock.elapsedRealtime()
        return true
    }

    /** El usuario movió la barra o tocó una línea de la letra. */
    fun interceptSeek(positionMs: Long): Boolean {
        val current = state ?: return false
        RemoteControlServer.pcPlayback.value = current.copy(pos = positionMs, at = SystemClock.elapsedRealtime())
        send(JSONObject().put("cmd", "seek").put("position", positionMs))
        return true
    }

    /** Siguiente/anterior: la cola que manda es la del PC. */
    fun interceptSkip(next: Boolean): Boolean {
        if (!isActive) return false
        send(JSONObject().put("cmd", if (next) "next" else "prev"))
        return true
    }

    /** Se tocó una canción de la cola del teléfono: la pone el PC, con esa cola. */
    fun interceptJump(player: Player, index: Int): Boolean {
        if (!isActive || index !in 0 until player.mediaItemCount) return false
        sendPicked(player, index)
        return true
    }

    /* Cambios de la cola hechos en el teléfono: se repiten en la del PC */
    fun queued(item: MediaItem, next: Boolean) = send(songJson(item).put("cmd", "enqueue").put("next", next))
    fun removed(item: MediaItem) = send(songJson(item).put("cmd", "removeSong"))
    fun cleared() = send(JSONObject().put("cmd", "clear"))
    /** Canción borrada del teléfono: el PC la quita de su cola y, si era la que sonaba, pasa a la siguiente. */
    fun deleted(title: String, artist: String) = send(JSONObject().put("cmd", "deleted").put("title", title).put("artist", artist))

    fun interceptShuffle(): Boolean {
        val current = state ?: return false
        RemoteControlServer.pcPlayback.value = current.copy(shuffle = !current.shuffle)
        send(JSONObject().put("cmd", "shuffle"))
        return true
    }

    fun interceptRepeat(mode: Int): Boolean {
        val current = state ?: return false
        RemoteControlServer.pcPlayback.value = current.copy(repeat = mode)
        send(JSONObject().put("cmd", "repeat").put("mode", mode))
        return true
    }

    fun pause() { if (state?.playing == true) send(JSONObject().put("cmd", "toggle")) }

    private fun songJson(item: MediaItem) = JSONObject().put("title", item.mediaMetadata.title?.toString().orEmpty())
        .put("artist", item.mediaMetadata.artist?.toString().orEmpty())

    /** La canción cargada en el teléfono es la que suena en el PC. */
    fun matches(title: String?): Boolean = norm(title.orEmpty()) == norm(state?.title.orEmpty())

    /** Botón de reproducir: el teléfono está en pausa, así que la orden va al PC. */
    fun interceptToggle(): Boolean {
        if (!isActive) return false
        send(JSONObject().put("cmd", "toggle"))
        return true
    }

    fun bindPlayer(player: Player) {
        localPlayer = player
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady || !isActive) return
                player.pause()
                // Eligió otra canción (en la biblioteca, una lista…): la pone el PC, con su cola
                val picked = player.currentMediaItem?.mediaMetadata?.title?.toString()
                if (picked != null && !matches(picked)) { sendPicked(player); return }
                // Reproducir desde la notificación, los auriculares o la biblioteca: suena en el PC
                if (state?.playing != true) send(JSONObject().put("cmd", "toggle"))
            }

            /*
             * Los saltos del reproductor NO se reenvían: al abrirse, la app restaura su cola con `seekTo` y eso
             * reiniciaba la canción en el PC. Lo que hace el usuario llega por [interceptSeek], [interceptSkip] y,
             * al elegir una canción, por `play()`.
             */
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                restoreJob?.cancel()
                if (!isActive || mediaItem == null || matches(mediaItem.mediaMetadata.title?.toString())) return
                // Cola restaurada o reemplazada sin reproducir: al rato se vuelve a la canción del PC
                restoreJob = scope.launch {
                    kotlinx.coroutines.delay(4000)
                    val s = state ?: return@launch
                    if (!player.playWhenReady) follow(player, s.title, s.artist)
                }
            }
        })
        // Sigue la canción del PC (sin sonar) para que el reproductor muestre la misma
        scope.launch {
            var last: Pair<String, String>? = null
            RemoteControlServer.pcPlayback.collect { s ->
                if (s == null || localOnly) { last = null; return@collect }
                val key = s.title to s.artist
                if (key == last) return@collect
                last = key
                if (player.isPlaying) player.pause()
                follow(player, s.title, s.artist)
            }
        }
    }

    private fun sendPicked(player: Player, current: Int = player.currentMediaItemIndex) {
        if (current !in 0 until player.mediaItemCount) return
        val from = (current - 20).coerceAtLeast(0)
        val songs = org.json.JSONArray()
        for (i in from until minOf(player.mediaItemCount, from + 200)) songs.put(songJson(player.getMediaItemAt(i)))
        val item = player.getMediaItemAt(current)
        send(
            songJson(item).put("cmd", "play").put("id", item.mediaId.toLongOrNull() ?: 0L)
                .put("songs", songs).put("index", current - from)
        )
    }

    private val marks = Regex("\\p{M}+")
    private val symbols = Regex("[^\\p{L}\\p{N}]+")
    /** Solo se usa desde el hilo principal. */
    private val normalized = HashMap<String, String>()

    private fun norm(t: String): String {
        normalized[t]?.let { return it }
        if (normalized.size > 5000) normalized.clear()
        val repaired = com.kevshupp.kevmusicplayer.data.TagText.repair(t).lowercase()
        return java.text.Normalizer.normalize(repaired, java.text.Normalizer.Form.NFD).replace(marks, "").replace(symbols, "")
            .also { normalized[t] = it }
    }

    private suspend fun follow(player: Player, title: String, artist: String) {
        val cur = player.currentMediaItem?.mediaMetadata
        if (cur != null && norm(cur.title?.toString().orEmpty()) == norm(title)) return
        val index = (0 until player.mediaItemCount).firstOrNull { i ->
            val md = player.getMediaItemAt(i).mediaMetadata
            norm(md.title?.toString().orEmpty()) == norm(title) &&
                norm(md.artist?.toString().orEmpty()).let { a -> a.isEmpty() || norm(artist).startsWith(a.take(6)) || a.startsWith(norm(artist).take(6)) }
        }
        if (index == null) {
            // No está en la cola (o está vacía): se añade tras la actual, sin reemplazar nada
            val item = findSong?.invoke(title, artist) ?: return
            if (state?.title != title) return
            val at = if (player.mediaItemCount == 0) 0 else player.currentMediaItemIndex + 1
            player.addMediaItem(at, item)
            player.seekTo(at, 0L)
            return
        }
        player.seekTo(index, 0L)
    }
}
