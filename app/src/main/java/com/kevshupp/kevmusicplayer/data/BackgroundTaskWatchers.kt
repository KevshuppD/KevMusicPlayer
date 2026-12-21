package com.kevshupp.kevmusicplayer.data

import com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus
import com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Conecta con [BackgroundTasks] los objetos globales que ya publican su estado en un flujo. */
object BackgroundTaskWatchers {
    private var started = false

    fun start() {
        if (started) return
        started = true
        val t = BackgroundTasks::t

        // Normalizar biblioteca
        BackgroundTasks.scope.launch {
            LibraryNormalizer.state.collect { s ->
                when (s) {
                    is LibraryNormalizer.State.Scanning -> BackgroundTasks.progress("normalize", t("Normalizando biblioteca", "Normalizing library"),
                        s.done, s.total, t("${s.found} con cambios", "${s.found} with changes"), stop = { LibraryNormalizer.reset() })
                    is LibraryNormalizer.State.Applying -> BackgroundTasks.progress("normalize", t("Aplicando cambios a las canciones", "Applying changes to songs"), s.done, s.total)
                    is LibraryNormalizer.State.Review -> BackgroundTasks.finish("normalize",
                        t("${s.proposals.size} cambios propuestos. Toca para revisarlos.", "${s.proposals.size} proposed changes. Tap to review."),
                        t("Normalizar: revisión lista", "Normalize: review ready"), openTool = "normalize")
                    is LibraryNormalizer.State.Done -> BackgroundTasks.finish("normalize",
                        t("${s.updated} canciones actualizadas · ${s.failed.size} fallaron", "${s.updated} songs updated · ${s.failed.size} failed"),
                        t("Normalizar terminó", "Normalize finished"), openTool = "normalize")
                    LibraryNormalizer.State.Idle -> BackgroundTasks.finish("normalize")
                }
            }
        }

        // Descargas de Telegram de esta sesión
        BackgroundTasks.scope.launch {
            var active = false
            var lastDone = 0
            var lastFailed = 0
            combine(TelegramDownloadQueue.downloads, TelegramDownloadQueue.statuses) { list, st -> list to st }.collect { (list, st) ->
                val finished = list.count { st[it.id] is DownloadStatus.Done || st[it.id] is DownloadStatus.Failed }
                val failed = list.count { st[it.id] is DownloadStatus.Failed }
                if (list.isNotEmpty() && finished < list.size) {
                    active = true
                    val now = list.firstOrNull { st[it.id] is DownloadStatus.Downloading || st[it.id] is DownloadStatus.Requesting }
                    BackgroundTasks.progress("telegram", t("Descargando de Telegram", "Downloading from Telegram"), finished, list.size,
                        now?.let { "${it.artist} - ${it.title}" }.orEmpty())
                    lastDone = finished - failed; lastFailed = failed
                } else if (active) {
                    active = false
                    val ok = list.size - failed
                    BackgroundTasks.finish("telegram", t("$ok descargadas" + if (failed > 0) " · $failed fallaron" else "", "$ok downloaded" + if (failed > 0) " · $failed failed" else ""),
                        t("Descargas terminadas", "Downloads finished"))
                }
            }
        }
    }
}
