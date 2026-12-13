package com.kevshupp.kevmusicplayer.data.share

import android.content.Context
import android.net.Uri
import com.kevshupp.kevmusicplayer.data.AppDatabase
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrack
import com.kevshupp.kevmusicplayer.data.telegram.DeezerTrackSearch
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Audio de una canción de Deezer para compartirla: el de la biblioteca si ya está, o pedido al bot de Telegram. */
object SongShare {
    /** Diferencia máxima con Deezer para usar el archivo local: con otra versión el fragmento no coincidiría. */
    private const val MAX_DURATION_DIFF_SEC = 5

    suspend fun resolve(context: Context, deezerId: Long): Uri = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        OnDemandTracks.readyFile(app, deezerId)?.let { return@withContext Uri.fromFile(it) }
        val track = OnDemandTracks.track(app, deezerId) ?: DeezerTrackSearch.track(deezerId)
        libraryUri(app, track) ?: run {
            OnDemandTracks.register(app, track)
            Uri.fromFile(OnDemandTracks.ensureFile(app, deezerId))
        }
    }

    private suspend fun libraryUri(context: Context, track: DeezerTrack): Uri? {
        val songs = AppDatabase.getDatabase(context).audioDao().getAllAudioFilesLightweight().filter { it.id > 0 }
        val song = LibraryMatcher(songs).findTrack(track) ?: return null
        if (abs(song.duration / 1000 - track.durationSec) > MAX_DURATION_DIFF_SEC) return null
        // La fila puede quedar de un archivo ya borrado
        val exists = runCatching { context.contentResolver.openFileDescriptor(song.uri, "r")?.use { true } }.getOrNull() == true
        return if (exists) song.uri else null
    }
}
