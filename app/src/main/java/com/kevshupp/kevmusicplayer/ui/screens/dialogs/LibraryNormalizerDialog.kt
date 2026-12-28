package com.kevshupp.kevmusicplayer.ui.screens.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kevshupp.kevmusicplayer.data.LibraryNormalizer
import com.kevshupp.kevmusicplayer.data.LibraryNormalizer.Field
import com.kevshupp.kevmusicplayer.data.LibraryNormalizer.State
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import com.kevshupp.kevmusicplayer.ui.screens.rememberAlbumArt

/**
 * "Normalizar biblioteca": analiza con Deezer, muestra los cambios por canción para revisarlos y aplica los
 * elegidos. El análisis sigue aunque se cierre el diálogo (vive en [LibraryNormalizer]).
 */
@Composable
fun LibraryNormalizerDialog(viewModel: MediaBrowserViewModel, title: String = "Normalizar biblioteca", onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by LibraryNormalizer.state.collectAsState()
    val fields = remember { mutableStateMapOf<Field, Boolean>().apply { Field.entries.forEach { put(it, true) } } }
    val unselected = remember { mutableStateMapOf<Long, Boolean>() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.9f)
        ) {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoFixHigh, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Cerrar") }
                }
                Spacer(Modifier.height(8.dp))

                when (val s = state) {
                    State.Idle -> Column(Modifier.weight(1f)) {
                        Text("Compara tus canciones con Deezer y propone las etiquetas oficiales.", fontSize = 14.sp)
                        Spacer(Modifier.height(16.dp))
                        listOf(
                            Icons.Rounded.Checklist to "Revisas cada cambio antes de aplicarlo.",
                            Icons.Rounded.MusicNote to "Solo cambian las etiquetas: el audio, las letras y las listas se conservan.",
                            Icons.Rounded.Category to "El género es el del álbum en Deezer. Puedes desmarcarlo."
                        ).forEach { (icon, text) ->
                            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        val total = viewModel.localAudioFiles.size
                        val pending by produceState<Int?>(null, total) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                LibraryNormalizer.pendingForQuick(context, viewModel.localAudioFiles.toList().filter { it.id > 0 && it.title.isNotBlank() }).size
                            }
                        }
                        Button(
                            onClick = { unselected.clear(); viewModel.startNormalizeScan(full = false) },
                            enabled = pending != null && pending!! > 0,
                            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) {
                            Text(
                                when (pending) {
                                    null -> "Calculando…"
                                    0 -> "Todo revisado"
                                    else -> "Rápida: $pending sin revisar"
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            "La rápida se salta las canciones ya revisadas que no han cambiado desde entonces.",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp)
                        )
                        OutlinedButton(
                            onClick = { unselected.clear(); viewModel.startNormalizeScan(full = true) },
                            enabled = total > 0,
                            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) { Text("Completa: revisar las $total canciones") }
                    }

                    is State.Scanning -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.weight(1f))
                        LinearProgressIndicator(
                            progress = { if (s.total > 0) s.done.toFloat() / s.total else 0f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(if (s.phase == null) "Buscando en Deezer… ${s.done} de ${s.total}" else "Completando con ${s.phase}… ${s.done} de ${s.total}", fontWeight = FontWeight.SemiBold)
                        Text(if (s.phase == null) "${s.found} encontradas · puedes cerrar, el análisis sigue" else "Las que Deezer no tenía, de una en una (límite de 1 por segundo). Puedes cerrar: el análisis sigue.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = { LibraryNormalizer.reset() }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
                    }

                    is State.Review -> {
                        val activeFields = fields.filterValues { it }.keys
                        // Las dudosas van primero y sin marcar: aplicarlas tiene que ser una decisión
                        LaunchedEffect(s) { s.proposals.filter { it.doubt != null }.forEach { unselected[it.song.id] = true } }
                        val visible = remember(s, activeFields.toSet()) {
                            s.proposals.filter { p -> p.changes.keys.any { it in activeFields } }.sortedBy { it.doubt == null }
                        }
                        val doubtful = s.proposals.count { it.doubt != null }
                        val selected = visible.filter { unselected[it.song.id] != true }
                        Text(
                            "${s.unchanged} ya correctas" +
                                (if (doubtful > 0) " · $doubtful por revisar" else "") +
                                if (s.skipped > 0) " · ${s.skipped} ya revisadas antes" else "",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        var tab by remember { mutableStateOf(0) }
                        val missing = s.notFoundSongs.size + s.errorSongs.size
                        Spacer(Modifier.height(10.dp))
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            listOf("Cambios" to s.proposals.size, "Sin hallar" to missing, "Ignoradas" to s.ignoredSongs.size)
                                .forEachIndexed { index, (name, count) ->
                                    SegmentedButton(
                                        selected = tab == index, onClick = { tab = index },
                                        shape = SegmentedButtonDefaults.itemShape(index, 3), icon = {}
                                    ) { Text("$name $count", fontSize = 12.sp, maxLines = 1) }
                                }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (tab != 0) {
                            val ignored = tab == 2
                            val songs = if (ignored) s.ignoredSongs else s.errorSongs + s.notFoundSongs
                            Text(
                                when {
                                    ignored && songs.isEmpty() -> "No has ignorado ninguna canción."
                                    ignored -> "Normalizar no revisa estas canciones."
                                    songs.isEmpty() -> "Todas se encontraron en Deezer."
                                    else -> "Deezer no tiene una coincidencia segura. No se cambia nada en ellas."
                                },
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(songs, key = { it.id }) { song ->
                                    MissingRow(
                                        song,
                                        note = if (!ignored && s.errorSongs.any { it.id == song.id }) "Error de conexión: se reintentará" else null,
                                        action = if (ignored) "Revisar" else "Ignorar",
                                        icon = if (ignored) Icons.Rounded.Refresh else Icons.Rounded.VisibilityOff
                                    ) { LibraryNormalizer.setIgnored(context, song, !ignored) }
                                }
                            }
                            return@Column
                        }
                        if (visible.isEmpty()) {
                            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(10.dp))
                                Text("No hay cambios por hacer", fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Tu biblioteca ya está normalizada." + if (missing > 0) " Deezer no tiene $missing canciones (pestaña «Sin hallar»)." else "",
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                            Button(onClick = { LibraryNormalizer.reset(); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Aceptar") }
                            return@Column
                        }
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Field.entries.forEach { f ->
                                val count = s.proposals.count { f in it.changes }
                                if (count > 0) FilterChip(
                                    selected = fields[f] == true, onClick = { fields[f] = fields[f] != true },
                                    label = { Text("${f.label} $count") },
                                    leadingIcon = if (fields[f] == true) {
                                        { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                                    } else null
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${selected.size} de ${visible.size} seleccionadas", fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                if (selected.size == visible.size) visible.forEach { unselected[it.song.id] = true } else unselected.clear()
                            }) { Text(if (selected.size == visible.size) "Ninguna" else "Todas") }
                        }
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(visible, key = { it.song.id }) { p ->
                                val checked = unselected[p.song.id] != true
                                ProposalRow(p, activeFields, checked, onIgnore = { LibraryNormalizer.setIgnored(context, p.song, true) }) { unselected[p.song.id] = checked }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { LibraryNormalizer.reset() }, modifier = Modifier.weight(1f)) { Text("Descartar") }
                            Button(
                                onClick = { viewModel.applyNormalization(context, selected, activeFields) },
                                enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f)
                            ) { Text("Aplicar (${selected.size})", fontWeight = FontWeight.Bold) }
                        }
                    }

                    is State.Applying -> Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.weight(1f))
                        LinearProgressIndicator(
                            progress = { if (s.total > 0) s.done.toFloat() / s.total else 0f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("Escribiendo etiquetas… ${s.done} de ${s.total}", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                    }

                    is State.Done -> Column(Modifier.weight(1f)) {
                        Text("${s.updated} canciones actualizadas", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        if (s.failed.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text("${s.failed.size} no se pudieron cambiar:", color = MaterialTheme.colorScheme.error)
                            LazyColumn(Modifier.weight(1f)) {
                                items(s.failed, key = { it.first.id }) { (song, reason) ->
                                    Column(Modifier.padding(vertical = 4.dp)) {
                                        Text("${song.artist} - ${song.title}", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(reason, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        } else Spacer(Modifier.weight(1f))
                        Button(onClick = { LibraryNormalizer.reset(); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Aceptar") }
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingRow(
    song: com.kevshupp.kevmusicplayer.data.AudioFile,
    note: String?,
    action: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onAction: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SongArt(song.uriString)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            note?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
        }
        Spacer(Modifier.width(8.dp))
        SmallAction(action, icon, onAction)
    }
}

@Composable
private fun SongArt(uri: String) {
    val art = rememberAlbumArt(uri, thumbnail = true)
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Color.Gray.copy(alpha = 0.2f))) {
        art?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
    }
}

/** Botón pequeño con borde e icono: un texto suelto de color no se entendía como algo que se pudiera tocar. */
@Composable
private fun SmallAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(32.dp)) {
        Icon(icon, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp)
    }
}

@Composable
private fun ProposalRow(p: LibraryNormalizer.Proposal, fields: Set<Field>, checked: Boolean, onIgnore: () -> Unit, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .clickable(onClick = onToggle).padding(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        SongArt(p.song.uriString)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(p.song.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.song.artist, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            p.doubt?.let { reason ->
                Text(
                    "Revisar · $reason", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            p.changes.filterKeys { it in fields }.forEach { (field, value) ->
                val old = p.oldValue(field).takeUnless { LibraryNormalizer.isUnknown(it) } ?: "—"
                Text(
                    "${field.label}: $old → $value", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                SmallAction("Ignorar", Icons.Rounded.VisibilityOff, onIgnore)
            }
        }
    }
}
