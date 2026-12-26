package com.kevshupp.kevmusicplayer.data.social

import android.content.Context
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.HomeMixes
import com.kevshupp.kevmusicplayer.data.cloud.RealtimePlaylistSync
import com.kevshupp.kevmusicplayer.data.cloud.SongRecovery
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
import com.kevshupp.kevmusicplayer.data.telegram.TelegramMusicClient
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** [from]: de quién es cada canción de la mezcla, por id. */
/** [problem]: por qué todavía no tiene canciones; se muestra en la tarjeta. */
data class BlendList(
    val friend: FriendProfile,
    val songs: List<AudioFile> = emptyList(),
    val from: Map<Long, BlendFrom> = emptyMap(),
    val problem: String? = null
)

/**
 * Convierte la mezcla de gustos en canciones que se pueden reproducir: las locales y, para las del amigo que no
 * tengo, bajo demanda. Se guarda por día (`blend_prefs`): los cambios del amigo entran al día siguiente.
 */
object BlendBuilder {
    private const val PREFS = "blend_prefs"
    private const val VERSION = 1
    private const val MIN_SONGS = 1

    /** Las fusiones que creó el usuario (uid de cada amigo). Solo esas se muestran. */
    fun chosen(context: Context, uid: String): Set<String> = prefs(context).getStringSet("chosen_$uid", emptySet()).orEmpty().toSet()

    fun setChosen(context: Context, uid: String, friendUid: String, chosen: Boolean) {
        val current = chosen(context, uid)
        prefs(context).edit().putStringSet("chosen_$uid", if (chosen) current + friendUid else current - friendUid).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Publica mi resumen como mucho una vez al día (o al cambiar de amigos). */
    suspend fun publishTaste(context: Context, uid: String, friendCount: Int, taste: List<TasteSong>) {
        if (taste.isEmpty()) return
        val stamp = "$VERSION:${HomeMixes.localDay(System.currentTimeMillis())}:$friendCount"
        if (prefs(context).getString("published_$uid", null) == stamp) return
        Friends.publishTaste(uid, taste)
        prefs(context).edit().putString("published_$uid", stamp).apply()
    }

    suspend fun build(context: Context, uid: String, friend: FriendProfile, mine: List<TasteSong>, local: List<AudioFile>): BlendList {
        val day = HomeMixes.localDay(System.currentTimeMillis())
        val enabled = OnDemandTracks.isEnabled(context)
        val ready = enabled && TelegramMusicClient.isReady
        val key = "blend_${uid}_${friend.uid}"
        val byId = local.associateBy { it.id }

        stored(context, key, friend, day, byId)?.let { (list, withRemote) ->
            // Con Telegram todavía arrancando vale la de hoy con canciones remotas; al estar listo se completa si hace falta
            val usable = if (!enabled) !withRemote else withRemote || !ready
            if (usable) return list
        }

        val theirs = Friends.fetchTaste(friend.uid)
        if (theirs.isEmpty()) return BlendList(friend, problem = "Falta que ${friend.name.substringBefore(' ')} abra la app")
        // Que la rotación sea distinta con cada amigo
        val picks = Blend.mix(mine, theirs, day * 31 + friend.uid.hashCode())

        val localByKey = local.associateBy { RealtimePlaylistSync.songKey(it) }
        val matcher = LibraryMatcher(local)
        val songs = ArrayList<AudioFile>()
        val from = HashMap<Long, BlendFrom>()
        var remoteWanted = 0
        var remoteFound = 0
        for (pick in picks) {
            val song = localByKey[pick.song.key] ?: if (!ready) null else {
                remoteWanted++
                SongRecovery.resolve(SongRecovery.Entry(pick.song.key, pick.song.artist, pick.song.title, 0))?.let { track ->
                    remoteFound++
                    matcher.findTrack(track) ?: OnDemandTracks.register(context, track)
                }
            }
            // La búsqueda se traga la cancelación: sin esto se guardaría una mezcla a medias
            currentCoroutineContext().ensureActive()
            if (song != null && song.id !in from) {
                songs += song
                from[song.id] = pick.from
            }
        }
        if (songs.size < MIN_SONGS) {
            return BlendList(friend, problem = if (!enabled) "Activa bajo demanda" else if (!ready) "Esperando a Telegram" else "No se encontraron canciones")
        }
        // Si no se encontró ninguna de las remotas, seguramente no había red: no se guarda y se reintenta
        if (remoteWanted == 0 || remoteFound > 0) {
            val ids = songs.joinToString(",") { "${it.id}:${from.getValue(it.id).name}" }
            prefs(context).edit().putString(key, "$VERSION;$day;$ready;$ids").apply()
        }
        return BlendList(friend, songs, from)
    }

    private fun stored(context: Context, key: String, friend: FriendProfile, day: Long, byId: Map<Long, AudioFile>): Pair<BlendList, Boolean>? {
        val parts = prefs(context).getString(key, null)?.split(';') ?: return null
        if (parts.size != 4 || parts[0] != "$VERSION" || parts[1] != "$day") return null
        val songs = ArrayList<AudioFile>()
        val from = HashMap<Long, BlendFrom>()
        parts[3].split(',').forEach { item ->
            val id = item.substringBefore(':').toLongOrNull() ?: return@forEach
            val origin = BlendFrom.entries.firstOrNull { it.name == item.substringAfter(':') } ?: return@forEach
            // Una temporal que ya se guardó en la biblioteca pasa a ser la local
            val song = byId[id]
                ?: OnDemandTracks.takeIf { it.isRemoteId(id) }?.localIdFor(context, OnDemandTracks.deezerIdOf(id))?.let { byId[it] }
                ?: OnDemandTracks.audioFileFor(context, id)
                ?: return@forEach
            songs += song
            from[song.id] = origin
        }
        if (songs.size < MIN_SONGS) return null
        return BlendList(friend, songs, from) to parts[2].toBoolean()
    }
}
