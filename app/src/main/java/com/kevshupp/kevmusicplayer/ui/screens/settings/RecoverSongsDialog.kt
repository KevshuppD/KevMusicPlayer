package com.kevshupp.kevmusicplayer.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.rounded.Close
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.data.cloud.SongRecovery
import com.kevshupp.kevmusicplayer.data.telegram.TelegramMusicClient

/**
 * Diálogo de «Recuperar mis canciones» (ver [SongRecovery]). El trabajo lo hace `BackgroundTasks`, así que se puede cerrar:
 * sigue en segundo plano con una notificación de progreso.
 */
@Composable
fun RecoverSongsDialog(local: List<AudioFile>, getLocalized: (String, String) -> String, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var missing by remember { mutableStateOf<List<SongRecovery.Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val run by SongRecovery.run.collectAsState()
    val telegramReady = TelegramMusicClient.isReady
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    LaunchedEffect(Unit) {
        // Un resumen anterior ya se avisó por notificación: se empieza de cero
        if (SongRecovery.run.value is SongRecovery.Run.Finished) SongRecovery.run.value = SongRecovery.Run.Idle
        if (SongRecovery.active) return@LaunchedEffect
        try { missing = SongRecovery.missing(context, local) } catch (e: Exception) { error = e.message ?: "error" }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(getLocalized("Recuperar mis canciones", "Recover my songs")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val list = missing
                when (val r = run) {
                    is SongRecovery.Run.Searching -> {
                        Text(getLocalized("Buscando ${r.done} de ${r.total} · ${r.queued} en cola", "Searching ${r.done} of ${r.total} · ${r.queued} queued"), fontSize = 13.sp)
                        LinearProgressIndicator(progress = { r.done / r.total.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
                        Text(getLocalized("Puedes cerrar esto: sigue en segundo plano y la notificación muestra el avance.", "You can close this: it keeps going in the background and the notification shows progress."), fontSize = 12.sp, color = muted)
                    }
                    is SongRecovery.Run.Downloading -> {
                        Text(getLocalized("Descargando ${r.finished} de ${r.total}", "Downloading ${r.finished} of ${r.total}") +
                            if (r.failed > 0) getLocalized(" · ${r.failed} fallaron", " · ${r.failed} failed") else "", fontSize = 13.sp)
                        LinearProgressIndicator(progress = { r.finished / r.total.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
                        Text(getLocalized("Puedes cerrar esto: sigue en segundo plano.", "You can close this: it keeps going in the background."), fontSize = 12.sp, color = muted)
                    }
                    is SongRecovery.Run.Finished -> {
                        Text(getLocalized("Listo: ${r.queued - r.failed} descargadas, ${r.failed} fallaron, ${r.alreadyHad} ya las tenías con otro nombre.", "Done: ${r.queued - r.failed} downloaded, ${r.failed} failed, ${r.alreadyHad} already in your library."), fontSize = 14.sp)
                        if (r.notFound.isNotEmpty()) Text(
                            getLocalized("No encontré ${r.notFound.size}: ", "Couldn't find ${r.notFound.size}: ") +
                                r.notFound.take(5).joinToString { "${it.artist} - ${it.title}" } + if (r.notFound.size > 5) "…" else "",
                            fontSize = 12.sp, color = muted
                        )
                    }
                    SongRecovery.Run.Idle -> when {
                        error != null -> Text(getLocalized("No se pudo leer la nube: ", "Couldn't read the cloud: ") + error, fontSize = 13.sp)
                        list == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(getLocalized("Leyendo tu historial de la nube…", "Reading your history from the cloud…"), fontSize = 13.sp)
                        }
                        list.isEmpty() -> Text(getLocalized("No falta ninguna: todo lo que has escuchado ya está en este teléfono.", "Nothing missing: everything you've played is already on this phone."), fontSize = 14.sp)
                        else -> {
                            Text(getLocalized("Te faltan ${list.size} canciones que has escuchado.", "You're missing ${list.size} songs you've played."), fontSize = 14.sp)
                            // Cada fila se puede descartar para siempre (×): temporales, de otro disco, que ya no quieres…
                            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                                items(list.size, key = { list[it].key }) { i ->
                                    val e = list[i]
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("${e.artist} - ${e.title}", fontSize = 12.sp, color = muted, maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        IconButton(onClick = {
                                            missing = list - e
                                            scope.launch { runCatching { SongRecovery.ignore(listOf(e.key)) } }
                                        }, modifier = Modifier.size(32.dp)) {
                                            Icon(androidx.compose.material.icons.Icons.Rounded.Close, getLocalized("No pedir más", "Don't ask again"), Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                            TextButton(onClick = {
                                val all = list
                                missing = emptyList()
                                scope.launch { runCatching { SongRecovery.ignore(all.map { it.key }) } }
                            }) { Text(getLocalized("Ignorarlas todas (no son mías)", "Ignore all (not mine)"), fontSize = 12.sp) }
                            Text(
                                if (telegramReady) getLocalized("Se buscan en Deezer y se descargan con tu bot de Telegram, en segundo plano y con notificación. Solo cubre lo que has reproducido; lo que nunca escuchaste no está en la nube.", "They're searched on Deezer and downloaded through your Telegram bot, in the background with a notification. It only covers what you've played.")
                                else getLocalized("Primero inicia sesión en Telegram (Ajustes › Complementos).", "Sign in to Telegram first (Settings › Add-ons)."),
                                fontSize = 12.sp, color = muted
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val list = missing
            if (run is SongRecovery.Run.Idle && !list.isNullOrEmpty() && error == null) {
                TextButton(enabled = telegramReady, onClick = { SongRecovery.start(context, local, list) }) {
                    Text(getLocalized("Descargar ${list.size}", "Download ${list.size}"))
                }
            } else TextButton(onClick = onDismiss) { Text(if (SongRecovery.active) getLocalized("Segundo plano", "Background") else getLocalized("Cerrar", "Close")) }
        },
        dismissButton = {
            if (run is SongRecovery.Run.Idle && !missing.isNullOrEmpty() && error == null) TextButton(onClick = onDismiss) { Text(getLocalized("Cancelar", "Cancel")) }
        }
    )
}
