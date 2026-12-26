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

data class BlendPick(val song: TasteSong, val from: BlendFrom)

/** Mezcla de gustos de dos personas. Lógica pura: ver `BlendTest`. */
object Blend {
    const val TASTE_SIZE = 150
    const val SIZE = 40
    private const val LIKED_WEIGHT = 20
    private const val ROTATION_POOL = 60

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

    /**
     * Hasta la mitad, canciones que están en los dos gustos; el resto, alternando las de cada uno, con preferencia
     * por artistas que el otro también escucha. [day] rota la selección: mismo día, misma mezcla.
     */
    fun mix(mine: List<TasteSong>, theirs: List<TasteSong>, day: Long, size: Int = SIZE): List<BlendPick> {
        val random = Random(day)
        val myKeys = mine.associateBy { it.key }
        val theirKeys = theirs.mapTo(HashSet()) { it.key }
        val shared = theirs.filter { it.key in myKeys }
            .sortedByDescending { weight(it) + weight(myKeys.getValue(it.key)) }
            .take(ROTATION_POOL).shuffled(random).take(size / 2)
            .map { BlendPick(it, BlendFrom.BOTH) }

        fun own(list: List<TasteSong>, other: List<TasteSong>, otherKeys: Set<String>, from: BlendFrom): List<BlendPick> {
            val otherArtists = other.mapTo(HashSet()) { LibraryMatcher.normalize(it.artist) }
            val pool = list.filter { it.key !in otherKeys }.sortedByDescending { weight(it) }
                .take(ROTATION_POOL).shuffled(random)
            return pool.sortedByDescending { LibraryMatcher.normalize(it.artist) in otherArtists }
                .map { BlendPick(it, from) }
        }

        val friendOnly = own(theirs, mine, myKeys.keys, BlendFrom.FRIEND)
        val mineOnly = own(mine, theirs, theirKeys, BlendFrom.MINE)
        val alternated = (0 until maxOf(friendOnly.size, mineOnly.size))
            .flatMap { listOfNotNull(friendOnly.getOrNull(it), mineOnly.getOrNull(it)) }
        return (shared + alternated.take(size - shared.size)).shuffled(random)
    }
}
