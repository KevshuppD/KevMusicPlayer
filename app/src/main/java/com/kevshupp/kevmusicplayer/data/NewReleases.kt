package com.kevshupp.kevmusicplayer.data

import com.kevshupp.kevmusicplayer.data.telegram.DeezerAlbum
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrackSearch
import kotlinx.coroutines.CancellationException
import java.time.LocalDate

/** Lanzamientos recientes en Deezer de los artistas que más escuchas. */
object NewReleases {
    private const val ARTISTS = 12
    private const val DAYS = 60L
    private const val MAX = 20
    private const val CACHE_MS = 24L * 60 * 60 * 1000

    /** "A, B" o "A feat. B" cuentan para el principal. */
    fun mainArtist(artist: String) = artist.substringBefore(", ").substringBefore(" feat").trim()

    fun topArtists(songs: List<AudioFile>, limit: Int = ARTISTS): List<String> = songs.asSequence()
        .filter { it.playCount > 0 }
        .groupBy { mainArtist(it.artist) }
        .filterKeys { it.isNotBlank() && !it.equals("unknown", true) && !it.equals("<unknown>", true) }
        .entries.sortedByDescending { e -> e.value.sumOf { it.playCount } }
        .take(limit).map { it.key }

    suspend fun fetch(artists: List<String>): List<DeezerAlbum> {
        val since = LocalDate.now().minusDays(DAYS).toString()
        val today = LocalDate.now().toString()
        return artists.flatMap { name ->
            try {
                val artist = DeezerTrackSearch.findArtist(name) ?: return@flatMap emptyList()
                DeezerTrackSearch.artistAlbums(artist.id, artist.name, cacheTtlMs = CACHE_MS)
                    .filter { it.releaseDate >= since && it.releaseDate <= today }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList() // sin red: ese artista se salta
            }
        }.distinctBy { it.id }.sortedByDescending { it.releaseDate }.take(MAX)
    }
}
