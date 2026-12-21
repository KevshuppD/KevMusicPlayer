package com.kevshupp.kevmusicplayer.ui.screens.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel

sealed class IntegrityScanState {
    object Scanning : IntegrityScanState()
    data class Success(val songs: List<Pair<AudioFile, String>>) : IntegrityScanState()
    data class Deleting(val count: Int) : IntegrityScanState()
    data class Complete(val deletedCount: Int) : IntegrityScanState()
    /** Terminaron todas las reparaciones pedidas: canciones reemplazadas y las que fallaron (con el motivo). */
    data class Repaired(val replaced: Int, val failed: List<Pair<AudioFile, String>>) : IntegrityScanState()
}

@Composable
fun SongIntegrityDialog(
    viewModel: MediaBrowserViewModel,
    reuseResult: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val systemLang = remember { context.resources.configuration.locales[0].language }
    val getLocalized = { es: String, en: String ->
        if (systemLang == "es") es else en
    }

    var scanState by remember { mutableStateOf<IntegrityScanState>(IntegrityScanState.Scanning) }
    val selectedIds = remember { mutableStateMapOf<Long, Boolean>() }

    LaunchedEffect(Unit) {
        val saved = viewModel.lastIntegrityResult
        when {
            // Ya hay una verificación en curso (se cerró el diálogo y se volvió a abrir): se espera a que termine
            viewModel.isVerifyingIntegrity.value -> {
                snapshotFlow { viewModel.isVerifyingIntegrity.value }.first { !it }
                viewModel.lastIntegrityResult?.let { scanState = IntegrityScanState.Success(it) }
            }
            // Desde el aviso de «terminó»: los resultados guardados
            reuseResult && saved != null -> scanState = IntegrityScanState.Success(saved)
            else -> viewModel.verifySongsIntegrity(context) { damagedSongs ->
                scanState = IntegrityScanState.Success(damagedSongs)
            }
        }
    }

    LaunchedEffect(scanState) {
        if (scanState is IntegrityScanState.Success) {
            val songs = (scanState as IntegrityScanState.Success).songs
            songs.forEach { (song, _) ->
                selectedIds[song.id] = true
            }
        }
    }

    val selectedCount = selectedIds.values.count { it }
    val repairAvailable = rememberSongRepairAvailable()
    val repairs by com.kevshupp.kevmusicplayer.data.telegram.TelegramDownloadQueue.repairs.collectAsState()
    // Canciones enviadas a reparar desde este diálogo; al terminar todas se muestra el resumen
    var repairing by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    val repairDone = repairing.count { repairs[it.id] is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Done }
    val repairFinished = repairing.count {
        repairs[it.id] is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Done ||
            repairs[it.id] is com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Failed
    }
    LaunchedEffect(repairing, repairFinished) {
        if (repairing.isNotEmpty() && repairFinished == repairing.size) {
            kotlinx.coroutines.delay(600) // deja ver el último estado
            scanState = IntegrityScanState.Repaired(
                replaced = repairDone,
                failed = repairing.mapNotNull { song ->
                    (repairs[song.id] as? com.kevshupp.kevmusicplayer.data.telegram.DownloadStatus.Failed)?.let { song to it.reason }
                }
            )
            repairing = emptyList()
        }
    }
    var showConfirmDelete by remember { mutableStateOf(false) }

    if (showConfirmDelete) {
        AlertDialog(
            onDismissRequest = { showConfirmDelete = false },
            title = {
                Text(
                    text = getLocalized("Confirmar Eliminación", "Confirm Removal"),
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = getLocalized(
                        "Se eliminarán de la biblioteca $selectedCount canciones seleccionadas.\n\nEsta acción no se puede deshacer. ¿Estás seguro?",
                        "This will remove $selectedCount selected songs from the library.\n\nThis action cannot be undone. Are you sure?"
                    ),
                    color = Color.White.copy(alpha = 0.8f)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDelete = false
                        scanState = IntegrityScanState.Deleting(selectedCount)
                        val toDeleteList = selectedIds.filter { it.value }.keys.toList()
                        viewModel.deleteSongs(context, toDeleteList) {
                            scanState = IntegrityScanState.Complete(selectedCount)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(getLocalized("Eliminar", "Delete"), color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDelete = false }) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogPanelColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (scanState is IntegrityScanState.Deleting) {
        Dialog(onDismissRequest = {}) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor()),
                modifier = Modifier.padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = getLocalized("Eliminando canciones dañadas...", "Removing damaged songs..."),
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    (scanState as? IntegrityScanState.Repaired)?.let { result ->
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    text = when {
                        result.failed.isEmpty() -> "¡Reparación completada!"
                        result.replaced == 0 -> "No se pudo reparar"
                        else -> "Reparación terminada"
                    },
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    if (result.replaced > 0) {
                        Text(
                            if (result.replaced == 1) "Se reemplazó 1 canción por una copia nueva. Conserva sus reproducciones, letras y listas."
                            else "Se reemplazaron ${result.replaced} canciones por copias nuevas. Conservan sus reproducciones, letras y listas.",
                            color = Color.White.copy(alpha = 0.8f)
                        )
                    }
                    if (result.failed.isNotEmpty()) {
                        if (result.replaced > 0) Spacer(modifier = Modifier.height(12.dp))
                        Text("No se pudieron reparar:", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        result.failed.take(8).forEach { (song, reason) ->
                            Text("• ${song.title} — $reason", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (result.failed.size > 8) Text("y ${result.failed.size - 8} más", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(onClick = onDismiss, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                    Text(getLocalized("Aceptar", "OK"), color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
        return
    }

    if (scanState is IntegrityScanState.Complete) {
        val completeState = scanState as IntegrityScanState.Complete
        AlertDialog(
            onDismissRequest = {
                scanState = IntegrityScanState.Scanning
                onDismiss()
            },
            title = {
                Text(
                    text = getLocalized("¡Limpieza Completada!", "Cleanup Complete!"),
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = getLocalized(
                        "Se han removido con éxito ${completeState.deletedCount} canciones con problemas de tu biblioteca.",
                        "Successfully removed ${completeState.deletedCount} songs with issues from your library."
                    ),
                    color = Color.White.copy(alpha = 0.8f)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scanState = IntegrityScanState.Scanning
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text(getLocalized("Aceptar", "OK"), color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    AlertDialog(
        onDismissRequest = {
            if (scanState !is IntegrityScanState.Deleting) {
                onDismiss()
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.OfflinePin,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = getLocalized("Verificador de Integridad", "Integrity Checker"),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = Color.White
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
            ) {
                when (val state = scanState) {
                    is IntegrityScanState.Scanning -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = getLocalized(
                                    "Analizando biblioteca (${viewModel.verifyIntegrityCurrent.value}/${viewModel.verifyIntegrityTotal.value})...",
                                    "Analyzing library (${viewModel.verifyIntegrityCurrent.value}/${viewModel.verifyIntegrityTotal.value})..."
                                ),
                                color = Color.White
                            )
                            if (viewModel.verifyIntegrityCurrentName.value.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = viewModel.verifyIntegrityCurrentName.value,
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    is IntegrityScanState.Success -> {
                        val songs = state.songs
                        if (songs.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(64.dp)
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = getLocalized("No se encontraron canciones dañadas o inaccesibles.", "No damaged or inaccessible songs found."),
                                    color = Color.White.copy(alpha = 0.6f),
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = getLocalized(
                                        if (repairAvailable) "Se encontraron las siguientes canciones dañadas. Puedes volver a descargarlas (se reemplazan en su sitio y conservan reproducciones, letras y listas) o removerlas de tu biblioteca."
                                        else "Se encontraron las siguientes canciones dañadas. Puedes removerlas de tu biblioteca, o iniciar sesión en \"Descargar música\" (Inicio) para volver a descargarlas.",
                                        "The following damaged songs were found. You can remove them from your library."
                                    ),
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                )

                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(songs) { (song, reason) ->
                                        val isChecked = selectedIds[song.id] ?: false
                                        Card(
                                            shape = RoundedCornerShape(16.dp),
                                            colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.05f)),
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { selectedIds[song.id] = !isChecked }
                                                    .padding(12.dp)
                                            ) {
                                                Checkbox(
                                                    checked = isChecked,
                                                    onCheckedChange = { selectedIds[song.id] = it },
                                                    colors = CheckboxDefaults.colors(
                                                        checkedColor = MaterialTheme.colorScheme.error,
                                                        uncheckedColor = Color.White.copy(alpha = 0.4f)
                                                    ),
                                                    modifier = Modifier.scale(0.85f)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = song.title,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color.White,
                                                        fontSize = 14.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = song.artist,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontSize = 12.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(
                                                        text = "${getLocalized("Problema:", "Issue:")} $reason",
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.error,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    SongRepairStatus(song.id)
                                                }
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))
                                HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = getLocalized("Seleccionadas: $selectedCount", "Selected: $selectedCount"),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                    else -> {}
                }
            }
        },
        confirmButton = {
            val state = scanState
            if (state is IntegrityScanState.Success && state.songs.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (repairAvailable) {
                        Button(
                            onClick = {
                                val selected = state.songs.map { it.first }.filter { selectedIds[it.id] == true }
                                com.kevshupp.kevmusicplayer.data.telegram.SongRepair.repair(context, selected)
                                repairing = selected
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            enabled = selectedCount > 0 && repairing.isEmpty()
                        ) {
                            if (repairing.isNotEmpty()) {
                                CircularProgressIndicator(strokeWidth = 2.dp, color = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("$repairFinished/${repairing.size}", color = Color.Black, fontWeight = FontWeight.Bold)
                            } else {
                                Text(getLocalized("Volver a descargar", "Download again"), color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Button(
                        onClick = { showConfirmDelete = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        enabled = selectedCount > 0 && repairing.isEmpty()
                    ) {
                        Text(getLocalized("Eliminar", "Delete"), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            } else if (state is IntegrityScanState.Success && state.songs.isEmpty()) {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text(getLocalized("Aceptar", "OK"), color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            val state = scanState
            if (state is IntegrityScanState.Success && state.songs.isNotEmpty()) {
                TextButton(onClick = onDismiss) {
                    Text(getLocalized("Cancelar", "Cancel"), color = Color.White.copy(alpha = 0.6f))
                }
            }
        },
        containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor(),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}
