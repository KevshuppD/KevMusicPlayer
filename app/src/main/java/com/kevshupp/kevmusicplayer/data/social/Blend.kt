package com.kevshupp.kevmusicplayer.data.social

import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.cloud.RealtimePlaylistSync
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import kotlin.random.Random

/** Una canción del resumen de gustos que ven los amigos (`tastes/<uid>`). Sin letras ni historial. */
data class TasteSong(
    val artist: String,
    val title: String,
    val album: String = "",
    val durationMs: Long = 0,
    val plays: Int = 0,
    val liked: Boolean = false
) {
    val key: String get() = RealtimePlaylistSync.songKey(artist, title)
}

enum class BlendFrom { BOTH, MINE, FRIEND }

/** Cómo se reparte: cuánto como mucho de lo que comparten y, del resto, cuánto del amigo. */
enum class BlendStyle(val sharedShare: Float, val friendShare: Float) {
    BALANCED(0.3f, 0.5f),
    FRIEND(0.2f, 0.75f),
    SHARED(0.7f, 0.5f)
}

/** Candidatas de cada grupo, en orden de preferencia. Hay más de las que caben: unas pueden no encontrarse. */
data class BlendCandidates(val shared: List<TasteSong>, val friend: List<TasteSong>, val mine: List<TasteSong>)

/** Cuántas del amigo y cuántas mías entran además de las compartidas. */
data class BlendQuota(val friend: Int, val mine: Int)

/** Mezcla de gustos de dos personas. Lógica pura: ver `BlendTest`. */
object Blend {
    const val TASTE_SIZE = 150
    const val DEFAULT_SIZE = 50
    private const val LIKED_WEIGHT = 20
    private const val ROTATION_POOL = 80
    private const val MIN_MINE = 5

    private fun weight(song: TasteSong) = song.plays + if (song.liked) LIKED_WEIGHT else 0

    /** Las canciones que me representan: con "me gusta" o escuchadas, las de más peso primero. */
    fun taste(songs: List<AudioFile>, likedIds: Set<Long>): List<TasteSong> =
        songs.asSequence()
            .filter { it.playCount > 0 || it.id in likedIds }
            .map { TasteSong(it.artist, it.title, it.album, it.duration, it.playCount, it.id in likedIds) }
            .sortedByDescending { weight(it) }
            .distinctBy { it.key }
            .take(TASTE_SIZE)
            .toList()

    /** [day] rota la selección: mismo día, mismo orden. Los artistas que el otro también escucha van antes. */
    fun candidates(mine: List<TasteSong>, theirs: List<TasteSong>, day: Long): BlendCandidates {
        val random = Random(day)
        val myKeys = mine.associateBy { it.key }
        val theirKeys = theirs.mapTo(HashSet()) { it.key }
        val shared = theirs.filter { it.key in myKeys }
            .sortedByDescending { weight(it) + weight(myKeys.getValue(it.key)) }
            .take(ROTATION_POOL).shuffled(random)

        fun own(list: List<TasteSong>, other: List<TasteSong>, otherKeys: Set<String>): List<TasteSong> {
            val otherArtists = other.mapTo(HashSet()) { LibraryMatcher.normalize(it.artist) }
            return list.filter { it.key !in otherKeys }.sortedByDescending { weight(it) }
                .take(ROTATION_POOL).shuffled(random)
                .sortedByDescending { LibraryMatcher.normalize(it.artist) in otherArtists }
        }

        return BlendCandidates(shared, own(theirs, mine, myKeys.keys), own(mine, theirs, theirKeys))
    }

    fun sharedCount(available: Int, size: Int, style: BlendStyle) = minOf(available, (size * style.sharedShare).toInt())

    /** Cuántas del amigo intentar encontrar, con [shared] compartidas ya dentro. */
    fun friendTarget(shared: Int, size: Int, style: BlendStyle) = ((size - shared) * style.friendShare).toInt()

    /**
     * Las mías acompañan a las del amigo que sí se encontraron, para que la lista no sea casi toda mía.
     * Si de él no hay casi nada (sin bajo demanda), entran unas pocas.
     */
    fun quota(shared: Int, friendFound: Int, size: Int, style: BlendStyle): BlendQuota {
        val friend = minOf(friendFound, friendTarget(shared, size, style))
        val mine = (friend * (1 - style.friendShare) / style.friendShare).toInt().coerceAtLeast(MIN_MINE)
        return BlendQuota(friend, minOf(mine, size - shared - friend))
    }
}
