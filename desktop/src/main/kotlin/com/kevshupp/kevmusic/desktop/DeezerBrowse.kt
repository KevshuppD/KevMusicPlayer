package com.kevshupp.kevmusic.desktop

import com.kevshupp.kevmusic.desktop.ui.normalize
import com.kevshupp.kevmusic.desktop.ui.splitArtists
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Una lista o álbum de Deezer. [date] (lanzamiento) solo en las novedades; [fans] solo en las listas. */
data class OnlineCollection(val album: DzAlbum, val fans: Int = 0, val date: String = "") {
    val isPlaylist get() = album.type == "playlist"
}

/**
 * Deezer directo desde el PC para Buscar, rankings y novedades (con o sin teléfono). Lo que ya está en la biblioteca
 * se marca aquí con los ids de este lado (los del PC son negativos), por artista principal y título.
 */
object DeezerBrowse {
    private const val API = "https://api.deezer.com"
    private const val WORLD = 3155776842L
    private const val LATIN = 16014323343L
    /** "Top <país>" de "Deezer Charts", como `Charts` de la app. */
    private val COUNTRIES = mapOf(
        "AR" to 1279119721L, "BO" to 1362495515L, "BR" to 1111141961L, "CL" to 1279119121L, "CO" to 1116188451L,
        "CR" to 1313618455L, "EC" to 1362501235L, "ES" to 1116190041L, "GT" to 1279118671L, "MX" to 1111142361L,
        "PE" to 1362518525L, "PY" to 1362520135L, "SV" to 1362523615L, "US" to 1313621735L, "VE" to 1362527605L
    )

    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, JSONObject>>()

    private suspend fun get(path: String, vararg params: Pair<String, String>, ttlMs: Long = 10 * 60_000): JSONObject =
        withContext(Dispatchers.IO) {
            val url = "$API$path".toHttpUrl().newBuilder().apply { params.forEach { addQueryParameter(it.first, it.second) } }.build().toString()
            cache[url]?.takeIf { System.currentTimeMillis() - it.first < ttlMs }?.let { return@withContext it.second }
            val json = http.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) throw java.io.IOException("Deezer respondió ${it.code}")
                JSONObject(it.body!!.string())
            }
            // Los errores de Deezer (cuota) llegan con 200: no se guardan
            json.optJSONObject("error")?.let { throw java.io.IOException(it.optString("message", "Deezer no respondió")) }
            if (cache.size > 300) cache.clear()
            cache[url] = System.currentTimeMillis() to json
            json
        }

    private fun JSONObject.data(): List<JSONObject> =
        optJSONArray("data")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()

    private fun track(o: JSONObject, albumTitle: String? = null, cover: String? = null): DzTrack {
        val al = o.optJSONObject("album")
        return DzTrack(
            o.getLong("id"), o.optString("title"), o.optJSONObject("artist")?.optString("name").orEmpty(),
            albumTitle ?: al?.optString("title").orEmpty(), o.optInt("duration"),
            cover ?: al?.optString("cover_medium").orEmpty(), al?.optString("cover_xl").orEmpty(),
            o.optString("link").ifBlank { "https://www.deezer.com/track/${o.getLong("id")}" }, owned = false
        )
    }

    private fun album(o: JSONObject, artist: String? = null) = OnlineCollection(
        DzAlbum(
            o.getLong("id"), o.optString("title"), artist ?: o.optJSONObject("artist")?.optString("name").orEmpty(),
            o.optString("cover_medium"), o.optInt("nb_tracks"), o.optString("record_type"), o.optString("release_date").take(4), 0
        ), date = o.optString("release_date")
    )

    private fun playlist(o: JSONObject, fans: Int = o.optInt("fans")) = OnlineCollection(
        DzAlbum(
            o.getLong("id"), o.optString("title"),
            (o.optJSONObject("user") ?: o.optJSONObject("creator"))?.optString("name").orEmpty().ifBlank { "Deezer" },
            o.optString("picture_medium"), o.optInt("nb_tracks"), "playlist", "", 0
        ), fans
    )

    suspend fun tracks(query: String) = get("/search", "q" to query, "limit" to "25").data().map { track(it) }
    suspend fun albums(query: String) = get("/search/album", "q" to query, "limit" to "15").data().map { album(it) }
    suspend fun artists(query: String) = get("/search/artist", "q" to query, "limit" to "8").data()
        .map { DzArtist(it.getLong("id"), it.optString("name"), it.optString("picture_medium"), it.optInt("nb_album"), it.optInt("nb_fan")) }

    /** La búsqueda no trae los fans: se piden a `/playlist/{id}` y se ordena por ellos, como en la app. */
    suspend fun playlists(query: String): List<OnlineCollection> = coroutineScope {
        get("/search/playlist", "q" to query, "limit" to "12").data().filter { it.optInt("nb_tracks") > 0 }
            .map { o -> async { playlist(o, runCatching { get("/playlist/${o.getLong("id")}").optInt("fans") }.getOrDefault(0)) } }
            .awaitAll().sortedByDescending { it.fans }
    }

    /**
     * "Descubrimiento semanal", como `WeeklyDiscovery` de la app: canciones que no tienes, de artistas parecidos a
     * los que más escuchas. La misma toda la semana, cambia el lunes y no repite las anteriores.
     */
    suspend fun discovery(songs: List<Song>): List<DzTrack> = withContext(Dispatchers.IO) {
        val file = java.io.File(Config.dir, "discovery.json")
        val saved = runCatching { JSONObject(file.readText()) }.getOrNull()
        val week = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()
        fun JSONObject.tracks() = optJSONArray("tracks")?.let { a -> (0 until a.length()).map { track(a.getJSONObject(it)) } }.orEmpty()
        if (saved?.optString("week") == week) return@withContext saved.tracks()

        val history = saved?.optJSONArray("history")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty()
        val seen = history.toHashSet()
        val random = Random(week.hashCode())
        val owned = ownedIndex(songs)
        val ownedArtists = songs.mapTo(HashSet()) { normalize(splitArtists(it.artist).first()) }
        val related = topArtists(songs, 8).flatMap { name ->
            quietly {
                val artist = artists(name).firstOrNull { normalize(it.name) == normalize(name) } ?: return@quietly emptyList()
                get("/artist/${artist.id}/related", "limit" to "8", ttlMs = 24L * 3_600_000).data()
            }.orEmpty()
        }.distinctBy { it.getLong("id") }.shuffled(random)
            // Primero artistas que no están en la biblioteca; los que sí, solo para completar
            .sortedBy { normalize(it.optString("name")) in ownedArtists }

        val picked = LinkedHashMap<Long, JSONObject>()
        for (artist in related) {
            if (picked.size >= 30) break
            quietly { get("/artist/${artist.getLong("id")}/top", "limit" to "10", ttlMs = 24L * 3_600_000).data() }.orEmpty()
                .filter { o -> o.getLong("id") !in seen && track(o).let { key(it.artist, it.title) } !in owned }
                .shuffled(random).take(2)
                .forEach { picked[it.getLong("id")] = it }
        }
        val result = picked.values.take(30).shuffled(random)
        // Sin red o sin resultados no se guarda: se reintenta la próxima vez
        if (result.isNotEmpty()) runCatching {
            Config.dir.mkdirs()
            file.writeText(
                JSONObject().put("week", week).put("tracks", JSONArray(result))
                    .put("history", JSONArray((history + picked.keys).takeLast(600))).toString()
            )
        }
        result.map { track(it) }
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun topArtists(songs: List<Song>, count: Int) = songs.filter { it.plays > 0 }.groupBy { splitArtists(it.artist).first() }
        .entries.sortedByDescending { e -> e.value.sumOf { it.plays } }.take(count).map { it.key }

    suspend fun tracksOf(c: OnlineCollection): List<DzTrack> = if (c.album.type == "discovery") {
        discovery(emptyList())
    } else if (c.isPlaylist) {
        val tracks = get("/playlist/${c.album.id}").optJSONObject("tracks")
        tracks?.data()?.map { track(it) }.orEmpty().distinctBy { it.id }
    } else {
        val j = get("/album/${c.album.id}")
        j.optJSONObject("tracks")?.data()?.map { track(it, j.optString("title"), j.optString("cover_medium")) }.orEmpty()
    }

    /** El país del sistema, el latino (si es de Latinoamérica) y el mundial. */
    suspend fun charts(): List<OnlineCollection> = coroutineScope {
        val own = Locale.getDefault().country.uppercase()
        val latin = own in COUNTRIES && own !in setOf("ES", "US")
        listOfNotNull(COUNTRIES[own], WORLD, LATIN.takeIf { latin })
            .map { id -> async { runCatching { playlist(get("/playlist/$id", ttlMs = 24L * 3_600_000)) }.getOrNull() } }
            .awaitAll().filterNotNull()
    }

    /** Lanzamientos de los últimos 60 días de los artistas que más se escuchan. */
    suspend fun newReleases(songs: List<Song>): List<OnlineCollection> = coroutineScope {
        val top = topArtists(songs, 12)
        val today = LocalDate.now()
        val range = today.minusDays(60).toString()..today.toString()
        top.map { name ->
            async {
                runCatching {
                    val artist = artists(name).firstOrNull { normalize(it.name) == normalize(name) } ?: return@runCatching emptyList()
                    get("/artist/${artist.id}/albums", "limit" to "100", ttlMs = 24L * 3_600_000).data()
                        .map { album(it, artist.name) }.filter { it.date in range }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten().distinctBy { it.album.id }.sortedByDescending { it.date }.take(20)
    }

    private fun key(artist: String, title: String) = normalize(splitArtists(artist).first()) + "|" + normalize(title)

    fun ownedIndex(songs: List<Song>): Map<String, Long> = songs.associate { key(it.artist, it.title) to it.id }

    fun mark(tracks: List<DzTrack>, owned: Map<String, Long>): List<DzTrack> = tracks.map { t ->
        val id = owned[key(t.artist, t.title)] ?: return@map t
        t.copy(localId = id, owned = true)
    }
}
