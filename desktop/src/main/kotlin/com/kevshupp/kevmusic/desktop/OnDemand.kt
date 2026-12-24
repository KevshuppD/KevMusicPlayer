package com.kevshupp.kevmusic.desktop

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Bajo demanda del modo PC: el archivo de una canción del teléfono que el PC no tiene, por orden:
 * 1. **El teléfono conectado** (`/audio/<id>`, el archivo original).
 * 2. **Telegram del PC** ([TelegramPc], el mismo bot que la app): la canción en Deezer por título, artista y duración.
 * 3. **YouTube Music** ([YtMusic], yt-dlp): la primera con el mismo título y ±5 s.
 *
 * Se guarda en `<caché>/ondemand/` (máx. [MAX_CACHE_BYTES], se borran las usadas hace más tiempo) con el id del
 * teléfono, así una canción ya escuchada vuelve a sonar sin red.
 */
object OnDemand {
    private const val MAX_CACHE_BYTES = 1024L * 1024 * 1024
    private val dir = File(Platform.cacheDir, "ondemand")
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    // Una descarga por canción aunque se pida dos veces (la actual y la precarga)
    private val locks = ConcurrentHashMap<Long, Mutex>()

    suspend fun resolve(client: RemoteClient, song: Song): Result<File> = locks.getOrPut(song.id) { Mutex() }.withLock {
        cached(song.id)?.let { it.setLastModified(System.currentTimeMillis()); return Result.success(it) }
        dir.mkdirs()
        val reasons = mutableListOf<String>()

        fromBetterSource(client, song, reasons)?.let { return Result.success(it) }

        if (Settings.odYoutube) {
            runCatching {
                val artist = mainArtist(song.artist)
                val results = YtMusic.search("$artist ${song.title}", 5).take(5).toList()
                // Siempre del mismo artista: "People Pt.2" de un canal de covers en piano tenía el mismo título y
                // duración. YouTube Music a veces da el título en el idioma original ("사람 Pt.2"): con el artista
                // igual basta la duración casi exacta (±2 s).
                fun dur(t: YtTrack) = kotlin.math.abs(t.durationSec * 1000L - song.duration)
                val own = results.filter { r -> r.artist.split(",", "&").any { YtMusic.sameText(mainArtist(it), artist) } }
                val pick = own.firstOrNull { YtMusic.sameText(it.title, song.title) && dur(it) <= 5000 }
                    ?: own.firstOrNull { song.duration > 0 && dur(it) <= 2000 }
                    ?: own.firstOrNull { YtMusic.sameText(it.title, song.title) && song.duration <= 0 }
                    ?: throw NoSuchElementException("no se encontró")
                val got = YtMusic.download(pick) {}
                val dest = File(dir, "${song.id}.yt.m4a")
                got.copyTo(dest, overwrite = true)
                got.delete()
                return Result.success(done(dest))
            }.onFailure { reasons += "YouTube: ${it.message}" }
        }
        Result.failure(Exception(if (reasons.isEmpty()) "Conecta el teléfono o activa una fuente bajo demanda en Ajustes" else reasons.joinToString(" · ")))
    }

    /** El archivo guardado de la canción; si hay dos (mientras se mejora), el que no es de YouTube. */
    fun cached(id: Long): File? = dir.listFiles { f -> f.name.substringBefore('.') == id.toString() && !f.name.endsWith(".part") && f.length() > 0 }
        ?.minByOrNull { if (fromYoutube(it)) 1 else 0 }

    // `<id>.yt.m4a`, o `<id>.m4a` de versiones anteriores (el teléfono guarda `.audio` y Telegram `.mp3`/`.flac`/`.tg.m4a`)
    private fun fromYoutube(f: File) = f.name.endsWith(".yt.m4a") || (f.extension == "m4a" && f.name.count { it == '.' } == 1)

    /** Del teléfono (archivo original) o, si no, de Telegram; null si ninguno la da (el motivo, en [reasons]). */
    private suspend fun fromBetterSource(client: RemoteClient, song: Song, reasons: MutableList<String>): File? {
        dir.mkdirs()
        val fromPhone = File(dir, "${song.id}.audio")
        if (client.downloadFromPhone(song.id, fromPhone)) return done(fromPhone)
        if (!Settings.odTelegram) return null
        if (!TelegramPc.ready) { reasons += "Telegram sin sesión en el PC"; return null }
        return runCatching {
            val dz = deezerTrack(song) ?: throw NoSuchElementException("no está en Deezer")
            val got = TelegramPc.request(dz.first, dz.second)
            val ext = got.extension.ifBlank { "mp3" }.let { if (it == "m4a") "tg.m4a" else it }
            val dest = File(dir, "${song.id}.$ext")
            val part = File(dir, "${dest.name}.part")
            got.copyTo(part, overwrite = true)
            got.delete()
            check(part.renameTo(dest)) { "no se pudo guardar" }
            done(dest)
        }.getOrElse { reasons += "Telegram: ${it.message}"; null }
    }

    // ---------- Mejora de calidad ----------

    private val upgrading = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Las que ya se intentaron sin éxito en esta apertura (no están en Deezer o el bot no las tiene). */
    private val notBetter = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Cambia, de una en una, lo que se bajó de YouTube por el archivo del teléfono o de Telegram. Se llama al
     * cambiar la biblioteca o las fuentes; sin nada que mejorar no hace nada.
     */
    suspend fun upgrade(client: RemoteClient, phoneOnline: Boolean) {
        if (!phoneOnline && !(Settings.odTelegram && TelegramPc.ready)) return
        if (!upgrading.compareAndSet(false, true)) return
        try {
            var count = 0
            while (true) {
                val (file, song) = dir.listFiles().orEmpty().filter(::fromYoutube).firstNotNullOfOrNull { f ->
                    val id = f.name.substringBefore('.').toLongOrNull()?.takeIf { it !in notBetter }
                    id?.let { client.songById(it) }?.let { f to it }
                } ?: break
                if (fromBetterSource(client, song, mutableListOf()) != null) { file.delete(); count++ }
                else notBetter += song.id
                // Sin prisa: el bot limita las peticiones seguidas
                kotlinx.coroutines.delay(5000)
            }
            if (count > 0) client.showNotice(if (count == 1) "1 canción mejorada de calidad" else "$count canciones mejoradas de calidad")
        } finally {
            upgrading.set(false)
        }
    }

    private fun done(f: File): File {
        trim()
        return f
    }

    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES) break
            total -= f.length(); f.delete()
        }
    }

    fun clearCache() { dir.deleteRecursively() }

    /** (id de Deezer, duración en s) de la misma canción: título y artista iguales, la de duración más parecida. */
    private fun deezerTrack(song: Song): Pair<Long, Int>? {
        val artist = mainArtist(song.artist)
        for (q in listOf("$artist ${song.title}", "artist:\"$artist\" track:\"${song.title}\"")) {
            val url = "https://api.deezer.com/search".toHttpUrl().newBuilder().addQueryParameter("q", q).addQueryParameter("limit", "15").build()
            val data = http.newCall(Request.Builder().url(url).build()).execute().use { JSONObject(it.body!!.string()).optJSONArray("data") } ?: continue
            val best = (0 until data.length()).map { data.getJSONObject(it) }
                .filter { o ->
                    YtMusic.sameText(o.optString("title_short").ifBlank { o.optString("title") }, song.title) ||
                        YtMusic.sameText(o.optString("title"), song.title)
                }
                .filter { o -> YtMusic.sameText(o.optJSONObject("artist")?.optString("name").orEmpty(), artist) }
                .minByOrNull { o -> kotlin.math.abs(o.optInt("duration") * 1000L - song.duration) }
            if (best != null && (song.duration <= 0 || kotlin.math.abs(best.optInt("duration") * 1000L - song.duration) <= 8000))
                return best.optLong("id") to best.optInt("duration")
        }
        return null
    }

    private val featTail = Regex("""\s*[(\[]?\s*(feat|ft|with)\.?\s.*$""", RegexOption.IGNORE_CASE)

    /** Primer artista sin "feat. …": "Agust D feat. 아이유" → "Agust D". */
    private fun mainArtist(a: String) = a.substringBefore(",").replace(featTail, "").trim()
}
