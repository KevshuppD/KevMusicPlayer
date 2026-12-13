package com.kevshupp.kevmusicplayer.data.share

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import com.kevshupp.kevmusicplayer.data.TelemetryLogger
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * Entrega al Diario el audio de una canción: `content://<paquete>.songshare/track/<idDeezer>`.
 * `openFileDescriptor` espera (en el hilo de quien llama) mientras se descarga del bot.
 */
class SongShareProvider : ContentProvider() {
    private val allowedCallers = setOf("calendario.kevshupp.diariokevinali", "calendario.kevshupp.diariokevinali.debug")

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = openFile(uri, mode, null)

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("No disponible")
        if (callingPackage !in allowedCallers) throw SecurityException("App no autorizada")
        if (mode != "r") throw SecurityException("Solo lectura")
        val id = uri.pathSegments.takeIf { it.size == 2 && it[0] == "track" }?.get(1)?.toLongOrNull()?.takeIf { it > 0 }
            ?: throw FileNotFoundException("Dirección no válida")

        // A partir de aquí se lee con los permisos de KevMusic, no con los del Diario
        val identity = Binder.clearCallingIdentity()
        try {
            val audio = runBlocking {
                val request = async { SongShare.resolve(context, id) }
                signal?.setOnCancelListener { request.cancel() }
                request.await()
            }
            return if (audio.scheme == "file") {
                ParcelFileDescriptor.open(File(audio.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                context.contentResolver.openFileDescriptor(audio, "r") ?: throw FileNotFoundException("Sin archivo")
            }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            TelemetryLogger.logError(context, "SongShare", "No se pudo entregar $id: ${e.message}", e)
            throw FileNotFoundException(e.message ?: "No se pudo conseguir la canción")
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun getType(uri: Uri) = "audio/*"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
