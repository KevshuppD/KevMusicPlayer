package com.kevshupp.kevmusicplayer.data.cloud

import android.content.Context
import com.kevshupp.kevmusicplayer.data.BackgroundTasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.kevshupp.kevmusicplayer.data.TelemetryLogger
import com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrackSearch
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await

/**
 * «Recuperar mis canciones» en un teléfono nuevo: `users/<uid>/songs` guarda artista, título y reproducciones de lo que
 * has escuchado (la nube no tiene tus archivos ni un catálogo de lo nunca escuchado). Aquí se leen esos documentos, se
 * quitan las que ya están en la biblioteca y las que faltan se buscan en Deezer y entran en la cola de descargas de Telegram.
 */
object SongRecovery {
    data class Entry(val key: String, val artist: String, val title: String, val playCount: Long)

    /** Lo escuchado en cualquier dispositivo que no está en [local]; las más escuchadas primero. */
    suspend fun missing(context: Context, local: List<AudioFile>): List<Entry> {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return emptyList()
        val have = local.filter { it.id >= 0 }.mapTo(HashSet()) { RealtimePlaylistSync.songKey(it) }
        // Claves que Normalizar o una edición ya renombraron: su documento viejo no es una canción que falte
        val renamed = RealtimePlaylistSync.keyAliases(context).keys
        // Canciones que este teléfono sabe que solo sonaron como temporales (bajo demanda): no se piden
        val temporaryKeys = com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.temporarySongs(context)
            .mapTo(HashSet()) { RealtimePlaylistSync.songKey(it) }
        // Los documentos de la nube nunca se borran: si Normalizar o una edición cambió «Seven (feat. Latto)» por «Seven»,
        // el documento viejo seguiría contando como faltante. Se compara también sin paréntesis, «feat.» ni «with»
        val localByLooseTitle = HashMap<String, MutableList<List<String>>>()
        local.filter { it.id >= 0 }.forEach { localByLooseTitle.getOrPut(looseTitle(it.title)) { ArrayList() } += artistParts(it.artist) }
        val docs = FirebaseFirestore.getInstance().collection("users").document(uid).collection("songs")
            .get(Source.SERVER).await()
        return docs.documents.mapNotNull { d ->
            val artist = d.getString("artist").orEmpty()
            val title = d.getString("title").orEmpty()
            val plays = d.getLong("playCount") ?: 0L
            if (title.isBlank() || plays <= 0L) return@mapNotNull null
            // Solo sonaron como temporales (bajo demanda) o las descartaste a mano
            if (d.getBoolean("temporary") == true || d.getBoolean("recoveryIgnored") == true) return@mapNotNull null
            // Etiquetas mal codificadas que ya se corrigieron en los archivos («FrÃ­a»): el documento viejo no sirve
            if (MOJIBAKE.containsMatchIn(title) || MOJIBAKE.containsMatchIn(artist)) return@mapNotNull null
            val key = d.getString("key").orEmpty().ifBlank { LibraryMatcher.normalize(artist) + "|" + LibraryMatcher.normalizeTitle(title) }
            // Un archivo de descarga a medias que llegó a contar como reproducción
            if (title.startsWith(".kmp_dl_") || artist.equals("Unknown Artist", ignoreCase = true) && title.contains("kmp_dl_")) return@mapNotNull null
            if (key in temporaryKeys) return@mapNotNull null
            if (key in have || key in renamed || alreadyHave(localByLooseTitle, artist, title)) null else Entry(key, artist, title, plays)
        }.sortedByDescending { it.playCount }
    }

    /** No volver a pedir estas canciones (se guarda en la nube, así vale para todos tus teléfonos). */
    suspend fun ignore(keys: List<String>) = RealtimeSongSync.ignoreForRecovery(keys)

    private fun looseTitle(title: String): String =
        LibraryMatcher.normalizeTitle(title.replace(Regex("""\s*[(\[].*?[)\]]"""), "").replace(Regex("""(?i)\s+(feat|ft|with)\.?\s.*$"""), ""))

    private val MOJIBAKE = Regex("[ÃÂÌ]|ï»¿")

    /** «Milo j, Soledad», «Agust D feat. IU» o «CODE KUNST x Jungkook» → cada artista suelto, normalizado. */
    private fun artistParts(artist: String): List<String> =
        artist.split(Regex("""(?i)\s*(?:,|&|;|\bfeat\.?|\bft\.?|\bwith\b|\bof\b|\bx\b|\by\b)\s*"""))
            .map { LibraryMatcher.normalize(it) }.filter { it.isNotBlank() }

    /** Mismo título «limpio» y algún artista en común (uno puede traer colaboradores y el otro no). */
    private fun alreadyHave(byTitle: Map<String, List<List<String>>>, artist: String, title: String): Boolean {
        val t = looseTitle(title)
        if (t.length < 2) return false
        val mine = artistParts(artist).ifEmpty { return false }
        return byTitle[t]?.any { theirs ->
            mine.any { a -> theirs.any { b -> a == b || (a.length >= 4 && b.length >= 4 && (a.contains(b) || b.contains(a))) } }
        } == true
    }

    /** El resultado de Deezer con el mismo artista y título, o null si no hay uno claro (mejor no descargar otra canción). */
    suspend fun resolve(entry: Entry): DeezerTrack? {
        val title = LibraryMatcher.normalizeTitle(entry.title)
        val artist = LibraryMatcher.normalize(entry.artist)
        val results = runCatching { DeezerTrackSearch.search("${entry.artist} ${entry.title}".trim(), limit = 10) }.getOrNull() ?: return null
        return results.firstOrNull { LibraryMatcher.normalizeTitle(it.title) == title && LibraryMatcher.normalize(it.artist) == artist }
            ?: results.firstOrNull { LibraryMatcher.normalizeTitle(it.title) == title && artist.isNotBlank() && LibraryMatcher.normalize(it.artist).contains(artist) }
    }

    /**
     * Como [resolve] pero admite colaboraciones escritas de otra forma («A, B» frente a «A») y «(feat. …)» en el
     * título. Para la fusión con amigos, donde una versión parecida vale y no se descarga nada a la biblioteca.
     */
    suspend fun resolveLoose(artist: String, title: String): DeezerTrack? {
        val mine = artistParts(artist)
        val wanted = looseTitle(title)
        if (mine.isEmpty() || wanted.isBlank()) return null
        val cleanTitle = title.substringBefore('(').substringBefore('[').trim().ifBlank { title }
        val firstArtist = artist.split(',', ';', '&').first().trim()
        val results = runCatching { DeezerTrackSearch.search("$firstArtist $cleanTitle", limit = 10) }.getOrNull() ?: return null
        return results.firstOrNull { track ->
            looseTitle(track.title) == wanted && artistParts(track.artist).any { a ->
                mine.any { b -> a == b || (a.length >= 4 && b.length >= 4 && (a.contains(b) || b.contains(a))) }
            }
        }
    }

    /** Estado de la recuperación en curso; lo ve el diálogo y lo muestra [BackgroundTasks] en su notificación. */
    sealed interface Run {
        data object Idle : Run
        data class Searching(val done: Int, val total: Int, val queued: Int) : Run
        data class Downloading(val total: Int, val finished: Int, val failed: Int) : Run
        data class Finished(val queued: Int, val failed: Int, val alreadyHad: Int, val notFound: List<Entry>, val cancelled: Boolean = false) : Run
    }

    val run = MutableStateFlow<Run>(Run.Idle)
    val active: Boolean get() = run.value.let { it is Run.Searching || it is Run.Downloading }

    private var pendingLocal: List<AudioFile> = emptyList()
    private var pendingEntries: List<Entry> = emptyList()

    /** Arranca el servicio en primer plano: sigue con la app cerrada y avisa del progreso con una notificación. */
    fun start(context: Context, local: List<AudioFile>, entries: List<Entry>) {
        if (active || entries.isEmpty()) return
        pendingLocal = local
        pendingEntries = entries
        run.value = Run.Searching(0, entries.size, 0)
        val app = context.applicationContext
        // En el scope de la aplicación: sigue con el diálogo y la pantalla cerrados
        val job = BackgroundTasks.scope.launch(Dispatchers.IO) { execute(app) }
        BackgroundTasks.progress(TASK, title(), 0, entries.size, stop = { job.cancel() })
    }

    private const val TASK = "recovery"
    private fun title() = BackgroundTasks.t("Recuperando tus canciones", "Recovering your songs")

    /** Corre en el scope de [BackgroundTasks]: busca y encola una por una (sin saturar Deezer) y espera a que terminen las descargas. */
    suspend fun execute(context: Context) {
        val entries = pendingEntries
        val matcher = LibraryMatcher(pendingLocal.filter { it.id >= 0 })
        val notFound = ArrayList<Entry>()
        val ids = LinkedHashSet<Long>()
        var had = 0
        try {
            entries.forEachIndexed { i, e ->
                currentCoroutineContext().ensureActive()
                val track = resolve(e)
                when {
                    track == null -> notFound += e
                    // Deezer sabe el álbum y la duración: si ya la tienes con otro nombre, no se vuelve a bajar
                    matcher.hasTrack(track) -> had++
                    else -> { TelegramDownloadQueue.enqueue(context, track); ids += track.id }
                }
                run.value = Run.Searching(i + 1, entries.size, ids.size)
                BackgroundTasks.progress(TASK, title(), i + 1, entries.size, BackgroundTasks.t("${ids.size} en cola", "${ids.size} queued"))
                delay(120)
            }
            // Las descargas las muestra la tarea de Telegram; esta ya cumplió con buscar
            BackgroundTasks.finish(TASK)
            if (ids.isNotEmpty()) {
                // Cada descarga termina en Done o Failed (una atascada falla a los 45 s), así que esto no espera para siempre
                TelegramDownloadQueue.statuses.first { m ->
                    val finished = ids.count { m[it] is DownloadStatus.Done || m[it] is DownloadStatus.Failed }
                    run.value = Run.Downloading(ids.size, finished, ids.count { m[it] is DownloadStatus.Failed })
                    finished >= ids.size
                }
            }
            val failed = ids.count { TelegramDownloadQueue.statuses.value[it] is DownloadStatus.Failed }
            run.value = Run.Finished(ids.size, failed, had, notFound)
            BackgroundTasks.finish(TASK, BackgroundTasks.t("${ids.size - failed} descargadas · $failed fallaron · $had ya las tenías · ${notFound.size} sin encontrar",
                "${ids.size - failed} downloaded · $failed failed · $had already owned · ${notFound.size} not found"), BackgroundTasks.t("Canciones recuperadas", "Songs recovered"), openTool = "recover")
        } catch (c: CancellationException) {
            // Lo ya encolado sigue en la cola de Telegram; solo se detiene la búsqueda
            run.value = Run.Finished(ids.size, 0, had, notFound, cancelled = true)
            BackgroundTasks.finish(TASK, BackgroundTasks.t("Detenida: ${ids.size} quedaron en la cola de Telegram", "Stopped: ${ids.size} stay in the Telegram queue"), BackgroundTasks.t("Recuperación detenida", "Recovery stopped"))
            throw c
        } catch (e: Exception) {
            TelemetryLogger.logError(context, "SongRecovery", "Recuperar canciones: ${e.message}", e)
            run.value = Run.Finished(ids.size, 0, had, notFound)
            BackgroundTasks.finish(TASK)
        }
    }
}
