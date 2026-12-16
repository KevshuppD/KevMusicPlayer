package com.kevshupp.kevmusicplayer.data

import android.content.Context
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrackSearch
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.random.Random

/**
 * "Descubrimiento semanal": canciones que no tienes, de artistas parecidos (según Deezer) a los que más
 * escuchas. La lista es la misma toda la semana, cambia el lunes y no repite las de semanas anteriores.
 */
object WeeklyDiscovery {
    private const val SIZE = 30
    private const val PER_ARTIST = 2
    private const val HISTORY = 600
    private const val PREFS = "discovery_prefs"

    suspend fun load(context: Context, songs: List<AudioFile>): List<DeezerTrack> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val week = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()
        if (prefs.getString("week", null) == week) return decode(prefs.getString("tracks", "[]").orEmpty())

        val history = prefs.getString("history", "").orEmpty().split(",").mapNotNull { it.toLongOrNull() }
        val tracks = generate(songs, history.toHashSet(), Random(week.hashCode()))
        // Sin red o sin resultados no se guarda: se reintenta la próxima vez
        if (tracks.isNotEmpty()) {
            prefs.edit()
                .putString("week", week)
                .putString("tracks", encode(tracks))
                .putString("history", (history + tracks.map { it.id }).takeLast(HISTORY).joinToString(","))
                .apply()
        }
        return tracks
    }

    private suspend fun generate(songs: List<AudioFile>, seen: Set<Long>, random: Random): List<DeezerTrack> {
        val matcher = LibraryMatcher(songs)
        val owned = songs.mapTo(HashSet()) { LibraryMatcher.normalize(it.artist) }
        val related = NewReleases.topArtists(songs).take(8).flatMap { name ->
            quietly { DeezerTrackSearch.findArtist(name)?.let { DeezerTrackSearch.relatedArtists(it.id) } }.orEmpty().take(8)
        }.distinctBy { it.id }.shuffled(random)
        // Primero artistas que no están en la biblioteca; los que sí, solo para completar
        val artists = related.sortedBy { LibraryMatcher.normalize(it.name) in owned }

        val result = ArrayList<DeezerTrack>()
        val ids = HashSet<Long>()
        for (artist in artists) {
            if (result.size >= SIZE) break
            quietly { DeezerTrackSearch.artistTopTracks(artist.id, 10, cached = true) }.orEmpty()
                .filter { it.id !in seen && matcher.findTrack(it) == null }
                .shuffled(random).take(PER_ARTIST)
                .forEach { if (ids.add(it.id)) result += it }
        }
        return result.take(SIZE).shuffled(random)
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun encode(tracks: List<DeezerTrack>) = JSONArray().apply {
        tracks.forEach {
            put(
                JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist).put("album", it.album)
                    .put("duration", it.durationSec).put("coverSmall", it.coverSmall).put("coverXl", it.coverXl).put("link", it.link)
            )
        }
    }.toString()

    private fun decode(raw: String): List<DeezerTrack> = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val j = array.getJSONObject(i)
            DeezerTrack(
                id = j.getLong("id"), title = j.optString("title"), artist = j.optString("artist"),
                album = j.optString("album"), durationSec = j.optInt("duration"), coverSmall = j.optString("coverSmall"),
                coverXl = j.optString("coverXl"), link = j.optString("link")
            )
        }
    }.getOrDefault(emptyList())
}
