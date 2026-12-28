package com.kevshupp.kevmusicplayer.ui.screens.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Elegir qué carpetas ocultar, con buscador (hay una por álbum: cientos). Nada cambia hasta «Guardar». */
@Composable
fun ExcludeFoldersDialog(folders: List<String>, excluded: List<String>, onSave: (List<String>) -> Unit, onDismiss: () -> Unit) {
    val isEs = LocalContext.current.resources.configuration.locales[0].language == "es"
    fun getLocalized(es: String, en: String) = if (isEs) es else en
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(excluded.toSet()) }
    // Las ya excluidas primero; el orden se fija al abrir para que las filas no salten al marcarlas
    val all = remember(folders, excluded) {
        (excluded + folders).distinct().sortedWith(compareBy({ it !in excluded }, { it.lowercase() }))
    }
    val visible = all.filter { it.contains(query.trim(), ignoreCase = true) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.85f)
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(getLocalized("Excluir carpetas", "Exclude folders"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text(getLocalized("Buscar carpeta, artista o álbum", "Search folder, artist or album"), fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(visible, key = { it }) { path ->
                        val checked = path in selected
                        val toggle = { selected = if (checked) selected - path else selected + path }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = toggle).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { toggle() })
                            Column(Modifier.weight(1f)) {
                                Text(path.substringAfterLast('/'), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    path.substringBeforeLast('/').removePrefix("/storage/emulated/0/"),
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text(getLocalized("Cancelar", "Cancel")) }
                    Button(onClick = { onSave(selected.toList()); onDismiss() }, modifier = Modifier.weight(1f)) {
                        Text(getLocalized("Guardar (${selected.size})", "Save (${selected.size})"), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
