package com.kevshupp.kevmusic.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusic.desktop.*
import kotlinx.coroutines.launch

/** Ajustes del PC, con buscador como los de la app: tema, letras, rendimiento, teléfono y actualizaciones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(status: ConnStatus) {
    val client = LocalClient.current
    val phoneTheme by client.phoneTheme.collectAsState()
    val update by Updater.state.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var checkedNoUpdate by remember { mutableStateOf(false) }
    var checkFailed by remember { mutableStateOf(false) }
    var cacheCleared by remember { mutableStateOf(false) }
    val saved = remember(status) { Config.load() }

    var category by remember { mutableStateOf(SettingsCat.General) }

    // Sin búsqueda se ve la categoría elegida; buscando, todos los bloques cuyas palabras clave coinciden
    fun show(cat: SettingsCat, vararg words: String): Boolean {
        val q = normalize(query.trim())
        return if (q.isEmpty()) cat == category else words.any { normalize(it).contains(q) }
    }

    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        SectionTitle("Ajustes", "KevMusic Desktop ${BuildInfo.VERSION}")
        SearchField(query, { query = it }, "Buscar ajuste (tema, letra, actualizaciones…)", Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxSize()) {
        // Categorías (como las secciones de Ajustes de la app); buscando se muestran todas las coincidencias
        Column(Modifier.width(210.dp).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsCat.entries.forEach { c ->
                val selected = query.isBlank() && c == category
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { category = c; query = ""; scope.launch { scroll.scrollTo(0) } }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(c.icon, null, Modifier.size(20.dp), tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(c.label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, fontSize = 14.sp)
                        Text(c.hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.fillMaxSize().padding(end = 12.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(14.dp)) {

                if (show(SettingsCat.General, "apariencia", "tema", "color", "oscuro", "claro", "cyberpunk", "petróleo", "turquesa", "obsidiana", "monocromo")) {
                    SettingsCard("Apariencia", Icons.Rounded.Palette) {
                        Text("Tema", fontWeight = FontWeight.Medium)
                        Text(
                            "\"Igual que el teléfono\" cambia solo cuando cambias el tema en la app (ahora: ${Themes.firstOrNull { it.first == phoneTheme }?.second ?: phoneTheme}).",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val chip = Modifier.width(172.dp)
                            ThemeChip("Igual que el teléfono", phoneTheme, Settings.theme == Settings.THEME_PHONE, chip) {
                                Settings.theme = Settings.THEME_PHONE; Settings.save()
                            }
                            Themes.forEach { (key, label) ->
                                ThemeChip(label, key, Settings.theme == key, chip) { Settings.theme = key; Settings.save() }
                            }
                        }
                    }
                }

                if (show(SettingsCat.Account, "nube", "cuenta", "google", "sesión", "sesion", "firebase", "estadísticas", "reproducciones")) {
                    SettingsCard("Cuenta en la nube", Icons.Rounded.Cloud) {
                        val account by CloudSession.account.collectAsState()
                        val cloudError by CloudSession.error.collectAsState()
                        val a = account
                        if (a != null) {
                            Text(a.name.ifBlank { a.email }, fontWeight = FontWeight.Medium)
                            if (a.name.isNotBlank()) Text(a.email, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "La misma cuenta de Google que el teléfono. Las reproducciones de este PC se suman a tus estadísticas aunque el teléfono esté apagado.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text("Sin sesión", fontWeight = FontWeight.Medium)
                            Text(
                                "Entra con la misma cuenta de Google que en el teléfono para tener aquí tu biblioteca, tus listas y tus reproducciones. No hace falta el teléfono.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        cloudError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val phoneUid by client.phoneCloudUid.collectAsState()
                            if (phoneUid != null && phoneUid != a?.uid) {
                                OutlinedButton(onClick = { client.relinkCloud() }) { Text("Usar la cuenta del teléfono") }
                            }
                            val waiting by WebLogin.waiting.collectAsState()
                            if (a == null) Button(onClick = { WebLogin.start() }) { Text(if (waiting) "Abrir el navegador otra vez" else "Iniciar sesión con Google") }
                            if (a == null && waiting) TextButton(onClick = { WebLogin.stop() }) { Text("Cancelar") }
                            if (a != null) OutlinedButton(onClick = { CloudLibrary.refresh() }) { Text("Actualizar biblioteca") }
                            if (a != null) OutlinedButton(onClick = { CloudSession.signOut() }) { Text("Cerrar sesión en este PC") }
                        }
                        val link by WebLogin.url.collectAsState()
                        link?.let {
                            Text("Si no se abre el navegador, entra en:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            androidx.compose.foundation.text.selection.SelectionContainer { Text(it, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                        }
                    }
                }

                if (show(SettingsCat.Music, "audio", "ecualizador", "graves", "bass", "envolvente", "virtual", "normalizar", "volumen", "sonido")) {
                    SettingsCard("Audio de este PC", Icons.Rounded.Equalizer) { AudioSettings() }
                }

                if (show(SettingsCat.Music, "bajo demanda", "telegram", "bot", "youtube", "nube", "teléfono", "streaming")) {
                    SettingsCard("Bajo demanda en este PC", Icons.Rounded.CloudDownload) {
                        Text(
                            "Con \"Sonar en este PC\", las canciones del teléfono que este PC no tiene también suenan: se piden al teléfono si está conectado, si no a Telegram o a YouTube Music. Quedan guardadas en la caché (1 GB).",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        SwitchRow("Telegram", "El mismo bot que en el teléfono, con una sesión propia de este PC.", Settings.odTelegram) {
                            Settings.odTelegram = it; Settings.save()
                        }
                        SwitchRow("YouTube Music", "Si Telegram no la encuentra (yt-dlp, AAC de ~128 kbps).", Settings.odYoutube) {
                            Settings.odYoutube = it; Settings.save()
                        }
                        if (Settings.odTelegram) {
                            Spacer(Modifier.height(10.dp))
                            TelegramLogin()
                        }
                    }
                }

                if (show(SettingsCat.Music, "pc", "local", "carpeta", "carpetas", "música", "musica", "escanear", "biblioteca", "audio", "mpv")) {
                    SettingsCard("Música en este PC", Icons.Rounded.Computer) {
                        val onPc by client.onPc.collectAsState()
                        val scanning by client.local.scanning.collectAsState()
                        val error by client.local.error.collectAsState()
                        val pcLib by client.local.library.collectAsState()
                        SwitchRow(
                            "Sonar en este PC",
                            "Reproduce la música de las carpetas de abajo en este equipo, sin el teléfono. También se cambia desde el botón junto al volumen.",
                            onPc
                        ) { client.setPlayOnPc(it) }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        Spacer(Modifier.height(8.dp))
                        Text("Carpetas", fontWeight = FontWeight.Medium)
                        val folders = client.local.folders()
                        folders.forEach { f ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text(f.absolutePath, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                if (Settings.localFolders.isNotEmpty()) IconButton(onClick = {
                                    Settings.localFolders = Settings.localFolders - f.absolutePath
                                    Settings.save(); client.local.rescan()
                                }) { Icon(Icons.Rounded.Close, "Quitar", Modifier.size(18.dp)) }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                val chooser = javax.swing.JFileChooser(folders.firstOrNull()).apply {
                                    fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
                                    dialogTitle = "Carpeta de música"
                                }
                                if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                                    val path = chooser.selectedFile.absolutePath
                                    // La primera elegida reemplaza a la carpeta por defecto
                                    val base = Settings.localFolders.ifEmpty { folders.map { it.absolutePath } }
                                    Settings.localFolders = (base + path).distinct()
                                    Settings.save(); client.local.rescan()
                                }
                            }) { Text("Añadir carpeta") }
                            OutlinedButton(onClick = { client.local.rescan() }, enabled = scanning == null) { Text("Volver a escanear") }
                            Text(
                                scanning?.let { (done, total) -> if (total > 0) "Leyendo $done de $total…" else "Buscando canciones…" }
                                    ?: "${pcLib?.songs?.size ?: 0} canciones",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (show(SettingsCat.General, "ventana", "cerrar", "x", "bandeja", "minimizar", "segundo plano", "salir", "comportamiento", "iniciar", "inicio", "arranque", "sistema", "autostart")) {
                    SettingsCard("Ventana", Icons.Rounded.Window) {
                        Text("Al pulsar la X", fontWeight = FontWeight.Medium)
                        val trayOk = com.kevshupp.kevmusic.desktop.TrayState.active != false
                        Text(
                            when (Settings.closeAction) {
                                Settings.CLOSE_TRAY -> if (trayOk) "La ventana se oculta y KevMusic sigue en la bandeja del sistema (junto al reloj). Clic en el icono: mostrar la ventana · clic central: reproducir/pausa · rueda: volumen. Para cerrar del todo, Archivo › Salir (Ctrl+Q)."
                                    else "Este escritorio no tiene bandeja del sistema: la X minimizará la ventana."
                                Settings.CLOSE_MINIMIZE -> "La ventana se minimiza a la barra de tareas y la app sigue abierta (teclas multimedia incluidas)."
                                else -> "Cierra KevMusic Desktop. La música sigue sonando en el teléfono."
                            },
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Settings.CLOSE_EXIT to "Salir", Settings.CLOSE_MINIMIZE to "Minimizar", Settings.CLOSE_TRAY to "Seguir en la bandeja").forEach { (key, label) ->
                                FilterChip(selected = Settings.closeAction == key, onClick = {
                                    Settings.closeAction = key
                                    // Iniciar con el sistema necesita la bandeja: sin ella se quedaría oculta sin forma de abrirla
                                    if (key != Settings.CLOSE_TRAY && Settings.startWithSystem) {
                                        Settings.startWithSystem = false
                                        com.kevshupp.kevmusic.desktop.Autostart.apply(false)
                                    }
                                    Settings.save()
                                }, label = { Text(label) })
                            }
                        }
                        if (!com.kevshupp.kevmusic.desktop.Platform.isWindows) {
                            Spacer(Modifier.height(8.dp))
                            val supported = com.kevshupp.kevmusic.desktop.Autostart.supported
                            SwitchRow(
                                "Iniciar con el sistema",
                                if (supported) "Se abre oculta en la bandeja al encender el PC: después abrirla es instantáneo. Activa también \"Seguir en la bandeja\"."
                                else "Solo con la app instalada (.deb o carpeta portable).",
                                Settings.startWithSystem && supported
                            ) { on ->
                                if (!supported) return@SwitchRow
                                Settings.startWithSystem = on
                                if (on) Settings.closeAction = Settings.CLOSE_TRAY
                                com.kevshupp.kevmusic.desktop.Autostart.apply(on)
                                Settings.save()
                            }
                        }
                    }
                }

                if (show(SettingsCat.General, "letra", "letras", "traducción", "tamaño", "fuente", "karaoke")) {
                    SettingsCard("Letras", Icons.Rounded.Lyrics) {
                        SwitchRow("Mostrar traducción", "Debajo de cada línea, si la canción tiene traducción guardada", Settings.showTranslation) {
                            Settings.showTranslation = it; Settings.save()
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Tamaño de la letra", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Pequeña", "Normal", "Grande").forEachIndexed { i, label ->
                                FilterChip(selected = Settings.lyricsSize == i, onClick = { Settings.lyricsSize = i; Settings.save() }, label = { Text(label) })
                            }
                        }
                    }
                }

                if (show(SettingsCat.System, "rendimiento", "carátulas", "caratulas", "hd", "caché", "cache", "memoria", "imágenes", "lento", "fps", "fluidez", "gráfica", "grafica", "hardware", "software", "opengl", "renderizado")) {
                    SettingsCard("Rendimiento", Icons.Rounded.Speed) {
                        Text("Renderizado", fontWeight = FontWeight.Medium)
                        Text(
                            when (Settings.renderer) {
                                Settings.RENDER_HARDWARE -> "Con la tarjeta gráfica (${if (com.kevshupp.kevmusic.desktop.Platform.isWindows) "Direct3D" else "OpenGL"}). Lo más fluido si los drivers funcionan bien."
                                Settings.RENDER_SOFTWARE -> "Con el procesador. Úsalo si con la gráfica ves parpadeos, pantalla negra o cortes."
                                else -> "Elige solo: normalmente la tarjeta gráfica."
                            } + " Se aplica al volver a abrir la app.",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Settings.RENDER_AUTO to "Automático", Settings.RENDER_HARDWARE to "Hardware", Settings.RENDER_SOFTWARE to "Software").forEach { (key, label) ->
                                FilterChip(selected = Settings.renderer == key, onClick = { Settings.renderer = key; Settings.save() }, label = { Text(label) })
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        SwitchRow(
                            "Mostrar FPS",
                            "Cuadros por segundo en una esquina de la ventana, para comparar la fluidez. Se aplica al volver a abrir la app.",
                            Settings.showFps
                        ) { Settings.showFps = it; Settings.save() }
                        Spacer(Modifier.height(10.dp))
                        SwitchRow(
                            "Carátulas en alta calidad en cuadrículas",
                            "Álbumes e Inicio con imágenes de 640 px. Más nítido, pero más pesado para gráficas integradas.",
                            Settings.hdGridArt
                        ) { Settings.hdGridArt = it; Settings.save() }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Caché de carátulas", fontWeight = FontWeight.Medium)
                                Text(if (cacheCleared) "Vaciada" else "Se vuelven a pedir al teléfono la próxima vez", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(onClick = { client.clearArtCache(); cacheCleared = true }) { Text("Vaciar") }
                        }
                    }
                }

                if (show(SettingsCat.Account, "teléfono", "telefono", "conexión", "dispositivo", "ip", "desvincular", "emparejar", "reconectar", "red")) {
                    SettingsCard("Teléfono", Icons.Rounded.PhoneAndroid) {
                        val (label, color) = when (status) {
                            is ConnStatus.Connected -> "Conectado" to MaterialTheme.colorScheme.primary
                            is ConnStatus.Connecting -> "Conectando…" to MaterialTheme.colorScheme.onSurfaceVariant
                            is ConnStatus.Failed -> status.message to MaterialTheme.colorScheme.error
                            ConnStatus.Disconnected -> "Desconectado" to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        if (saved == null) {
                            Text("Opcional: sin teléfono todo funciona en este PC. Conéctalo para usarlo de control remoto.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { ConnectRequest.open = true }) { Text("Conectar teléfono") }
                            Spacer(Modifier.height(8.dp))
                        }
                        InfoRow("Dispositivo", saved?.name ?: "—")
                        InfoRow("Dirección", saved?.let { "${it.host}:${it.port}" } ?: "—", mono = true)
                        InfoRow("Estado", label, color)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { saved?.let { client.resume(it) } }, enabled = saved != null) { Text("Reconectar") }
                            OutlinedButton(onClick = { client.refreshLibrary(showProgress = true) }) { Text("Recargar biblioteca") }
                            TextButton(onClick = { client.disconnect(forget = true) }) { Text("Desvincular", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }

                if (show(SettingsCat.System, "actualizaciones", "actualizar", "versión", "version", "github", "nueva")) {
                    SettingsCard("Actualizaciones", Icons.Rounded.SystemUpdate) {
                        InfoRow("Versión instalada", BuildInfo.VERSION + if (Updater.isInstalledBuild) "" else " (desarrollo)")
                        SwitchRow("Buscar al abrir", "Comprueba en GitHub si hay una versión nueva cada vez que abres la app", Settings.autoCheckUpdates) {
                            Settings.autoCheckUpdates = it; Settings.save()
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = {
                                checking = true
                                checkedNoUpdate = false
                                scope.launch {
                                    checkFailed = !Updater.check()
                                    checking = false
                                    checkedNoUpdate = !checkFailed && Updater.state.value is UpdateState.Idle
                                }
                            }, enabled = !checking) { Text(if (checking) "Buscando…" else "Buscar ahora") }
                            Spacer(Modifier.width(12.dp))
                            if (checkFailed) Text("No se pudo comprobar: revisa la conexión", color = MaterialTheme.colorScheme.error)
                            if (checkedNoUpdate && update is UpdateState.Idle) Text("Tienes la última versión", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (show(SettingsCat.System, "atajos", "teclado", "teclas", "multimedia", "shortcut")) {
                    SettingsCard("Atajos de teclado", Icons.Rounded.Keyboard) {
                        listOf(
                            "Ctrl + P" to "Reproducir / pausa",
                            "Ctrl + → / ←" to "Siguiente / anterior",
                            "Ctrl + ↑ / ↓" to "Subir / bajar volumen del teléfono",
                            "Ctrl + 1 … 9" to "Cambiar de sección",
                            "Teclas multimedia" to "Funcionan con la ventana en segundo plano (MPRIS)"
                        ).forEach { (k, v) -> InfoRow(k, v, mono = false, keyMono = true) }
                    }
                }

                if (show(SettingsCat.System, "acerca", "licencia", "mit", "privacidad", "kevmusic")) {
                    SettingsCard("Acerca de", Icons.Rounded.Info) {
                        Text(
                            "KevMusic Desktop reproduce tu música en este PC, con tu biblioteca de la nube y bajo demanda, o hace " +
                                "de control remoto de KevMusicPlayer por tu red local. Código abierto bajo licencia MIT.",
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
        }
    }
}

private enum class SettingsCat(val label: String, val hint: String, val icon: ImageVector) {
    General("General", "Tema, letras y ventana", Icons.Rounded.Tune),
    Account("Cuenta y teléfono", "Nube y conexión", Icons.Rounded.AccountCircle),
    Music("Música y descargas", "Este PC y bajo demanda", Icons.Rounded.LibraryMusic),
    System("Sistema", "Rendimiento y versión", Icons.Rounded.Settings)
}

@Composable
private fun SettingsCard(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.width(12.dp))
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String, color: androidx.compose.ui.graphics.Color? = null, mono: Boolean = false, keyMono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = if (keyMono) FontFamily.Monospace else null, modifier = Modifier.width(200.dp))
        Text(value, color = color ?: MaterialTheme.colorScheme.onSurface, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

/** Muestra del tema: fondo, superficie y color principal, como las tarjetas de tema de la app. */
@Composable
private fun ThemeChip(label: String, themeKey: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = colorSchemeFor(themeKey)
    Column(
        modifier.clip(RoundedCornerShape(16.dp))
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp)).background(scheme.background).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(scheme.primary))
            Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(scheme.surfaceVariant))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) { Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
            Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
        }
    }
}

/** Las mismas bandas y ajustes predefinidos que el ecualizador de la app. */
private val EqPresets = listOf(
    "Plano" to listOf(0, 0, 0, 0, 0), "Clásica" to listOf(4, 3, -2, 3, 4), "Dance" to listOf(5, 4, 1, 3, 0),
    "Heavy Metal" to listOf(4, 2, -1, 3, 1), "Hip Hop" to listOf(5, 3, 0, 1, 3), "Jazz" to listOf(4, 2, -3, 2, 4),
    "Pop" to listOf(-1, 1, 3, 2, -1), "Rock" to listOf(5, 3, -2, 4, 5), "Graves" to listOf(6, 4, 0, 0, 0), "Voz" to listOf(-2, -1, 3, 4, 1)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSettings() {
    val client = LocalClient.current
    fun apply() { Settings.save(); client.local.applyEffects() }
    Text("Solo para lo que suena en este PC.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    SwitchRow("Normalizar volumen", "Iguala el volumen entre canciones con las etiquetas ReplayGain", Settings.normalizeVolume) { Settings.normalizeVolume = it; apply() }
    SwitchRow("Sonido envolvente", "Ensancha el estéreo", Settings.surround) { Settings.surround = it; apply() }
    Spacer(Modifier.height(8.dp))
    Text("Refuerzo de graves: ${Settings.bassBoost} dB", fontWeight = FontWeight.Medium)
    Slider(Settings.bassBoost.toFloat(), { Settings.bassBoost = it.toInt() }, valueRange = 0f..12f, onValueChangeFinished = { apply() })
    SwitchRow("Ecualizador", "5 bandas", Settings.eqEnabled) { Settings.eqEnabled = it; apply() }
    if (!Settings.eqEnabled) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EqPresets.forEach { (label, values) ->
            FilterChip(selected = Settings.eqBands == values, onClick = { Settings.eqBands = values; apply() }, label = { Text(label) })
        }
    }
    listOf("60 Hz", "230 Hz", "910 Hz", "3,6 kHz", "14 kHz").forEachIndexed { i, label ->
        val value = Settings.eqBands.getOrElse(i) { 0 }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.sp, modifier = Modifier.width(70.dp))
            Slider(
                value.toFloat(), { v -> Settings.eqBands = Settings.eqBands.mapIndexed { j, old -> if (j == i) kotlin.math.round(v).toInt() else old } },
                valueRange = -12f..12f, onValueChangeFinished = { apply() }, modifier = Modifier.weight(1f)
            )
            Text("${if (value > 0) "+" else ""}$value dB", fontSize = 12.sp, modifier = Modifier.width(56.dp).padding(start = 8.dp))
        }
    }
}

/** Inicio de sesión en Telegram del PC (teléfono → código → contraseña) y el bot. */
@Composable
internal fun TelegramLogin() {
    val state by TelegramPc.state.collectAsState()
    val error by TelegramPc.error.collectAsState()
    val busy by TelegramPc.busy.collectAsState()
    var input by remember(state) { mutableStateOf("") }
    LaunchedEffect(Unit) { if (TelegramPc.configured) TelegramPc.start() }
    val s = state
    Text("Sesión de Telegram", fontWeight = FontWeight.Medium)
    val (label, hint) = when (s) {
        TgState.NotConfigured -> "Esta versión se compiló sin credenciales de Telegram." to null
        TgState.Off -> (if (TelegramPc.hasSession) "Sesión guardada (Telegram se abre al usarlo)" else "Telegram cerrado") to null
        TgState.Loading -> "Abriendo Telegram…" to null
        TgState.WaitPhone -> "Tu número con prefijo del país" to "+56912345678"
        is TgState.WaitCode -> "Código enviado a ${s.sentVia} (${s.phone})" to "12345"
        is TgState.WaitPassword -> "Contraseña de verificación en dos pasos" to s.hint.ifBlank { "Contraseña" }
        TgState.Ready -> "Sesión iniciada" to null
        is TgState.Failed -> s.message to null
    }
    Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (hint != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                input, { input = it }, singleLine = true, placeholder = { Text(hint) },
                visualTransformation = if (s is TgState.WaitPassword) androidx.compose.ui.text.input.PasswordVisualTransformation()
                else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.weight(1f)
            )
            Button(enabled = !busy && input.isNotBlank(), onClick = {
                when (s) {
                    TgState.WaitPhone -> TelegramPc.submitPhone(input)
                    is TgState.WaitCode -> TelegramPc.submitCode(input)
                    is TgState.WaitPassword -> TelegramPc.submitPassword(input)
                    else -> {}
                }
            }) { Text("Continuar") }
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    if (s == TgState.Ready) {
        Spacer(Modifier.height(8.dp))
        var bot by remember { mutableStateOf(Settings.telegramBot) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                bot, { bot = it }, singleLine = true, label = { Text("Bot") },
                placeholder = { Text(TelegramPc.phoneBot.ifBlank { "@bot" }.let { if (it.startsWith("@")) it else "@$it" }) },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = {
                Settings.telegramBot = bot.trim().removePrefix("https://t.me/").removePrefix("t.me/").removePrefix("@"); Settings.save()
            }) { Text("Guardar") }
            OutlinedButton(onClick = { TelegramPc.logOut() }, enabled = !busy) { Text("Cerrar sesión") }
        }
        Text(
            if (TelegramPc.bot.isBlank()) "Escribe el bot o conecta el teléfono para usar el mismo." else "Usando @${TelegramPc.bot}" + if (Settings.telegramBot.isBlank()) " (el del teléfono)" else "",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
