package com.kevshupp.kevmusicplayer.data.telegram

import com.kevshupp.kevmusicplayer.data.HttpClients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class DeezerTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int,
    val coverSmall: String,
    val coverXl: String,
    val link: String,
    val albumId: Long = 0
)

data class DeezerAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val cover: String,
    val trackCount: Int,
    val recordType: String,
    val year: String = "",
    val releaseDate: String = "",
    /** Fans ("me gusta") de una lista; 0 si no se conoce. */
    val fans: Int = 0
)

data class DeezerArtist(
    val id: Long,
    val name: String,
    val picture: String,
    val albumCount: Int,
    val fans: Int
)

/** Búsqueda de canciones, álbumes y artistas en la API pública de Deezer (la misma fuente que usa el bot). */
object DeezerTrackSearch {
    private const val API = "https://api.deezer.com"
    private const val ARTIST_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
    /** Búsquedas de canciones, álbumes y artistas: se reutilizan 12 h (también sin red) en vez de pedirlas cada vez. */
    private const val SEARCH_CACHE_TTL_MS = 12L * 60 * 60 * 1000

    /** Carpeta de la caché en disco de los perfiles de artista; la asigna la Application al arrancar. */
    @Volatile
    var cacheDir: java.io.File? = null

    /** Artista de Deezer con ese nombre (normalizado), o null. Nunca toma "el primer resultado" sin más. */
    suspend fun findArtist(name: String): DeezerArtist? {
        if (name.isBlank()) return null
        val data = getData("$API/search/artist", "q" to name.trim(), "limit" to "10", cacheTtlMs = ARTIST_CACHE_TTL_MS)
        val wanted = LibraryMatcher.normalize(name)
        return (0 until data.length()).mapNotNull { i -> data.optJSONObject(i) }
            .filter { LibraryMatcher.normalize(it.optString("name")) == wanted }
            .maxByOrNull { it.optInt("nb_fan") }
            ?.let { a ->
                DeezerArtist(
                    id = a.optLong("id"),
                    name = a.optString("name"),
                    picture = a.optString("picture_medium"),
                    albumCount = a.optInt("nb_album"),
                    fans = a.optInt("nb_fan")
                )
            }
    }

    /**
     * [includeUnavailable]: incluye las de `readable: false` (BAE BAE de BIGBANG, Catch Catch de YENA). Sus datos
     * son válidos, así que sirven para etiquetar; las descargas siguen sin verlas.
     */
    suspend fun search(query: String, limit: Int = 30, includeUnavailable: Boolean = false): List<DeezerTrack> =
        if (query.isBlank()) emptyList()
        else getData("$API/search", "q" to query.trim(), "limit" to "$limit", cacheTtlMs = SEARCH_CACHE_TTL_MS).let { parseTracks(it, includeUnavailable) }

    suspend fun searchAlbums(query: String, limit: Int = 30): List<DeezerAlbum> {
        if (query.isBlank()) return emptyList()
        val data = getData("$API/search/album", "q" to query.trim(), "limit" to "$limit", cacheTtlMs = SEARCH_CACHE_TTL_MS)
        return (0 until data.length()).mapNotNull { i -> data.optJSONObject(i)?.let(::parseAlbum) }.distinctBy { it.id }
    }

    /**
     * Listas públicas de Deezer (oficiales y de usuarios) como [DeezerAlbum] de tipo `playlist`, ordenadas por fans.
     * La búsqueda no trae los fans: se piden en paralelo a `/playlist/{id}` (en caché) para las primeras [limit].
     */
    suspend fun searchPlaylists(query: String, limit: Int = 12): List<DeezerAlbum> {
        if (query.isBlank()) return emptyList()
        val data = getData("$API/search/playlist", "q" to query.trim(), "limit" to "$limit", cacheTtlMs = SEARCH_CACHE_TTL_MS)
        val found = (0 until data.length()).mapNotNull { i ->
            val p = data.optJSONObject(i) ?: return@mapNotNull null
            if (p.optInt("nb_tracks") <= 0 || p.optString("title").isBlank()) return@mapNotNull null
            DeezerAlbum(
                p.optLong("id"), p.optString("title"), p.optJSONObject("user")?.optString("name").orEmpty().ifBlank { "Deezer" },
                p.optString("picture_medium"), p.optInt("nb_tracks"), "playlist", fans = p.optInt("fans")
            )
        }.distinctBy { it.id }
        return kotlinx.coroutines.coroutineScope {
            found.map { l ->
                async {
                    if (l.fans > 0) l else try {
                        l.copy(fans = getObject("$API/playlist/${l.id}", cacheTtlMs = SEARCH_CACHE_TTL_MS).optInt("fans"))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) { l }
                }
            }.awaitAll()
        }.sortedByDescending { it.fans }
    }

    suspend fun searchArtists(query: String, limit: Int = 20): List<DeezerArtist> {
        if (query.isBlank()) return emptyList()
        val data = getData("$API/search/artist", "q" to query.trim(), "limit" to "$limit", cacheTtlMs = SEARCH_CACHE_TTL_MS)
        return (0 until data.length()).mapNotNull { i ->
            val a = data.optJSONObject(i) ?: return@mapNotNull null
            DeezerArtist(
                id = a.optLong("id"),
                name = a.optString("name"),
                picture = a.optString("picture_medium"),
                albumCount = a.optInt("nb_album"),
                fans = a.optInt("nb_fan")
            )
        }.distinctBy { it.id }
    }

    /** Pistas de un álbum; las de `/album/{id}` no traen todos los datos del álbum, se completan con los del padre. */
    /** Artistas parecidos según Deezer. */
    suspend fun relatedArtists(artistId: Long): List<DeezerArtist> {
        val data = getData("$API/artist/$artistId/related", "limit" to "10", cacheTtlMs = ARTIST_CACHE_TTL_MS)
        return (0 until data.length()).mapNotNull { i ->
            data.optJSONObject(i)?.let {
                DeezerArtist(it.optLong("id"), it.optString("name"), it.optString("picture_medium"), it.optInt("nb_album"), it.optInt("nb_fan"))
            }
        }
    }

    /**
     * Las listas que Deezer arma sobre un artista ("100% X", setlists). Van como [DeezerAlbum] con tipo
     * `playlist`; el endpoint devuelve además muchas genéricas donde solo aparece, que se descartan.
     */
    suspend fun artistPlaylists(artistId: Long, artistName: String): List<DeezerAlbum> {
        val data = getData("$API/artist/$artistId/playlists", "limit" to "100", cacheTtlMs = ARTIST_CACHE_TTL_MS)
        val name = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(artistName) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        return (0 until data.length()).mapNotNull { i ->
            val p = data.optJSONObject(i) ?: return@mapNotNull null
            val owner = p.optJSONObject("user")?.optString("name").orEmpty()
            if (!owner.contains("Deezer", true) || !name.containsMatchIn(p.optString("title"))) return@mapNotNull null
            DeezerAlbum(p.optLong("id"), p.optString("title"), "Deezer", p.optString("picture_medium"), p.optInt("nb_tracks"), "playlist")
        }.distinctBy { it.id }.take(10)
    }

    /** Las listas de ranking ([com.kevshupp.kevmusicplayer.data.Charts] decide cuáles). */
    private const val CHART_CACHE_TTL_MS = 24L * 60 * 60 * 1000

    suspend fun charts(ids: List<Long>): List<DeezerAlbum> = ids.mapNotNull { id ->
        try {
            val p = getObject("$API/playlist/$id", cacheTtlMs = CHART_CACHE_TTL_MS)
            DeezerAlbum(id, p.optString("title"), "Deezer", p.optString("picture_medium"), p.optInt("nb_tracks"), "chart")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    suspend fun albumTracks(album: DeezerAlbum, cached: Boolean = false): List<DeezerTrack> {
        if (album.recordType == "playlist" || album.recordType == "chart") {
            val ttl = if (album.recordType == "chart") CHART_CACHE_TTL_MS else SEARCH_CACHE_TTL_MS
            val json = getObject("$API/playlist/${album.id}", cacheTtlMs = if (cached) ttl else 0)
            // Cada canción conserva su álbum y su carátula
            return parseTracks(json.optJSONObject("tracks")?.optJSONArray("data") ?: JSONArray()).distinctBy { it.id }
        }
        val json = getObject("$API/album/${album.id}", cacheTtlMs = if (cached) ARTIST_CACHE_TTL_MS else 0)
        val cover = json.optString("cover_medium").ifBlank { album.cover }
        val coverXl = json.optString("cover_xl")
        val title = json.optString("title").ifBlank { album.title }
        val data = json.optJSONObject("tracks")?.optJSONArray("data") ?: JSONArray()
        return parseTracks(data).map { it.copy(album = title, coverSmall = cover, coverXl = coverXl.ifBlank { it.coverXl }) }
    }

    /** `/track/{id}` completo (posición, fecha, colaboradores, id del álbum), en caché 7 días. */
    suspend fun trackDetails(id: Long): JSONObject = getObject("$API/track/$id", cacheTtlMs = ARTIST_CACHE_TTL_MS)

    /** La canción con ese id, o excepción si Deezer no la tiene. */
    suspend fun track(id: Long): DeezerTrack =
        parseTracks(JSONArray().put(trackDetails(id)), includeUnavailable = true).firstOrNull()
            ?: throw java.io.IOException("Deezer no tiene esa canción")

    /** `/album/{id}` completo (géneros, fecha de salida), en caché 7 días. */
    suspend fun albumDetails(id: Long): JSONObject = getObject("$API/album/$id", cacheTtlMs = ARTIST_CACHE_TTL_MS)

    suspend fun artistTopTracks(artistId: Long, limit: Int = 25, cached: Boolean = false): List<DeezerTrack> =
        parseTracks(getData("$API/artist/$artistId/top", "limit" to "$limit", cacheTtlMs = if (cached) ARTIST_CACHE_TTL_MS else 0))

    suspend fun artistAlbums(
        artistId: Long, artistName: String, limit: Int = 100, cached: Boolean = false,
        cacheTtlMs: Long = if (cached) ARTIST_CACHE_TTL_MS else 0
    ): List<DeezerAlbum> {
        val data = getData("$API/artist/$artistId/albums", "limit" to "$limit", cacheTtlMs = cacheTtlMs)
        return (0 until data.length()).mapNotNull { i ->
            data.optJSONObject(i)?.let(::parseAlbum)?.let { if (it.artist.isBlank()) it.copy(artist = artistName) else it }
        }.distinctBy { it.id }
    }

    private fun parseAlbum(a: JSONObject) = DeezerAlbum(
        id = a.optLong("id"),
        title = a.optString("title"),
        artist = a.optJSONObject("artist")?.optString("name").orEmpty(),
        cover = a.optString("cover_medium"),
        trackCount = a.optInt("nb_tracks"),
        recordType = a.optString("record_type"),
        year = a.optString("release_date").take(4),
        releaseDate = a.optString("release_date")
    )

    // Deezer a veces repite un resultado en la misma respuesta, y las listas usan el id como clave (la repetida cierra la app)
    private fun parseTracks(data: JSONArray, includeUnavailable: Boolean = false): List<DeezerTrack> = (0 until data.length()).mapNotNull { i ->
        val t = data.optJSONObject(i) ?: return@mapNotNull null
        if (t.optString("type", "track") != "track" || (!includeUnavailable && !t.optBoolean("readable", true))) return@mapNotNull null
        val album = t.optJSONObject("album")
        DeezerTrack(
            id = t.optLong("id"),
            title = t.optString("title"),
            artist = t.optJSONObject("artist")?.optString("name").orEmpty(),
            album = album?.optString("title").orEmpty(),
            durationSec = t.optInt("duration"),
            coverSmall = album?.optString("cover_medium").orEmpty(),
            coverXl = album?.optString("cover_xl").orEmpty(),
            link = t.optString("link").ifBlank { "https://www.deezer.com/track/${t.optLong("id")}" },
            albumId = album?.optLong("id") ?: 0L
        )
    }.distinctBy { it.id }

    private suspend fun getData(url: String, vararg params: Pair<String, String>, cacheTtlMs: Long = 0): JSONArray =
        getObject(url, *params, cacheTtlMs = cacheTtlMs).optJSONArray("data") ?: JSONArray()

    /**
     * Con [cacheTtlMs] > 0 la respuesta se guarda en `cacheDir/deezer_cache/` y se reutiliza durante ese tiempo;
     * si la red falla se usa la copia caducada antes que no mostrar nada.
     */
    private suspend fun getObject(url: String, vararg params: Pair<String, String>, cacheTtlMs: Long = 0): JSONObject = withContext(Dispatchers.IO) {
        val builder = url.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        val httpUrl = builder.build()
        val cacheFile = if (cacheTtlMs > 0) cacheDir?.let { dir -> java.io.File(dir, "deezer_cache/${sha1(java.util.Locale.getDefault().language + "|" + httpUrl)}.json") } else null
        if (cacheFile != null && cacheFile.length() > 0 && System.currentTimeMillis() - cacheFile.lastModified() < cacheTtlMs) {
            runCatching { return@withContext JSONObject(cacheFile.readText()) }
        }
        try {
            HttpClients.shared.newCall(Request.Builder().url(httpUrl).build()).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException("Deezer HTTP ${response.code}")
                val body = response.body?.string() ?: "{}"
                val json = JSONObject(body)
                json.optJSONObject("error")?.let { throw java.io.IOException(it.optString("message", "Deezer")) }
                if (cacheFile != null) runCatching {
                    cacheFile.parentFile?.mkdirs()
                    val tmp = java.io.File(cacheFile.parentFile, cacheFile.name + ".tmp")
                    tmp.writeText(body)
                    if (!tmp.renameTo(cacheFile)) tmp.delete()
                }
                json
            }
        } catch (e: java.io.IOException) {
            if (cacheFile != null && cacheFile.length() > 0) {
                runCatching { return@withContext JSONObject(cacheFile.readText()) }
            }
            throw e
        }
    }

    private fun sha1(text: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
