package com.kevshupp.kevmusicplayer.ui.screens.settings

import com.kevshupp.kevmusicplayer.ui.screens.AlbumArtImage
import androidx.compose.foundation.border
import com.kevshupp.kevmusicplayer.ui.theme.pixelPalette
import com.kevshupp.kevmusicplayer.ui.theme.isPixelTheme
import com.kevshupp.kevmusicplayer.ui.theme.PixelPalettes
import com.kevshupp.kevmusicplayer.ui.screens.*

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import coil.compose.SubcomposeAsyncImage
import com.kevshupp.kevmusicplayer.R
import com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel
import com.kevshupp.kevmusicplayer.data.AudioFile
import kotlinx.coroutines.*
import kotlin.math.*
/** Pestaña abierta de Apariencia; la fija también el buscador de Ajustes. */
internal var appearanceTab by mutableIntStateOf(0)

@Composable
fun GeneralSettingsSection(
    selectedTheme: String,
    onThemeSelected: (String) -> Unit,
    selectedLanguage: String,
    applyLanguage: (String) -> Unit,
    sortBy: String,
    onSortByChanged: (String) -> Unit,
    getLocalized: (String, String) -> String,
    settingsPrefs: android.content.SharedPreferences,
    viewModel: com.kevshupp.kevmusicplayer.playback.MediaBrowserViewModel,
    onPreviewHome: () -> Unit
) {
    var showPlayerCustomizer by remember { mutableStateOf(false) }
    var themesExpanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(getLocalized("Colores", "Colors"), getLocalized("Estilo", "Style"), getLocalized("General", "General"))
            .forEachIndexed { i, label ->
                FilterChip(
                    colors = accentChipColors(),
                    selected = appearanceTab == i,
                    onClick = { appearanceTab = i },
                    label = { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    modifier = Modifier.weight(1f)
                )
            }
    }

    if (appearanceTab == 0) {
        // 1. Temas de colores (Aesthetic Color Themes Selector)
        Column {
            Text(
                text = getLocalized("TEMA DE COLORES", "COLOR THEME"),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = settingsCardContainerColor()
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    val themes = listOf(
                        "cyberpunk" to getLocalized("Cyberpunk Rosa", "Cyberpunk Pink"),
                        "cyberpunk_purpura" to getLocalized("Cyberpunk Púrpura", "Cyberpunk Purple"),
                        "petrol" to getLocalized("Azul Petróleo", "Petrol Blue"),
                        "turquoise" to getLocalized("Turquesa", "Turquoise"),
                        "obsidian" to getLocalized("Obsidiana", "Obsidian"),
                        "monochrome" to getLocalized("Blanco y Negro", "Monochrome")
                    )
                    // Cada paleta de Pixel Retro es un tema más (su propia clave de `app_theme`)
                    val pixelThemes = PixelPalettes.map { it.key to getLocalized(it.nameEs, it.nameEn) }
                    val select: (String) -> Unit = { tag ->
                        onThemeSelected(tag)
                        settingsPrefs.edit().putString("app_theme", tag).apply()
                    }

                    // Plegable: la lista de temas ocupaba media pantalla; cerrada muestra solo el tema actual
                    val currentName = themes.firstOrNull { it.first == selectedTheme }?.second
                        ?: if (isPixelTheme(selectedTheme)) "Pixel Retro · " + pixelPalette(selectedTheme).let { getLocalized(it.nameEs, it.nameEn) }
                        else themes.first().second
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .clickable { themesExpanded = !themesExpanded }.padding(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(
                                Brush.linearGradient(listOf(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.primary))
                            )
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(currentName, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                if (themesExpanded) getLocalized("Toca para cerrar", "Tap to collapse") else getLocalized("Toca para cambiar el tema", "Tap to change the theme"),
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        Icon(
                            if (themesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }

                    if (themesExpanded) {
                        ThemeGrid(themes, selectedTheme, select)
                        Text(
                            "Pixel Retro",
                            fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp)
                        )
                        ThemeGrid(pixelThemes, selectedTheme, select)
                    }
                }
            }
        }

        BackgroundOptions(settingsPrefs, getLocalized)

        val initialLegacyTrans = settingsPrefs.getBoolean("enable_transparency", true)
        var enableNavBarTransparency by remember { mutableStateOf(settingsPrefs.getBoolean("enable_navbar_transparency", initialLegacyTrans)) }
        var enableCardTransparency by remember { mutableStateOf(settingsPrefs.getBoolean("enable_card_transparency", initialLegacyTrans)) }

        Spacer(modifier = Modifier.height(8.dp))

        // 1.5. Transparencia y Glassmorphism
        Column {
            Text(
                text = getLocalized("TRANSPARENCIA Y EFECTOS", "TRANSPARENCY & EFFECTS"),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = settingsCardContainerColor()
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    // Barra Inferior y Mini Reproductor
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BlurOn,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = getLocalized("Barra Inferior y Mini-reproductor", "Bottom Bar & Mini-Player"),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = getLocalized(
                                    "Fondo translúcido con efecto cristal (Glassmorphism) en la barra de navegación y reproductor acoplado.",
                                    "Translucent glass effect on the navigation bar and docked mini-player."
                                ),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }

                        Switch(
                            checked = enableNavBarTransparency,
                            onCheckedChange = { checked ->
                                enableNavBarTransparency = checked
                                settingsPrefs.edit()
                                    .putBoolean("enable_navbar_transparency", checked)
                                    .putBoolean("enable_transparency", checked && enableCardTransparency)
                                    .apply()
                            }
                        )
                    }

                    HorizontalDivider(
                        color = settingsDividerColor(),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    // Tarjetas y Paneles
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Layers,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = getLocalized("Tarjetas y Paneles", "Cards & Panels"),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = getLocalized(
                                    "Fondo semi-transparente en tarjetas de ajustes, listas y cuadrículas. Desactívalo para colores sólidos y mayor contraste.",
                                    "Semi-transparent background on settings cards, lists, and grids. Disable for solid colors and higher contrast."
                                ),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }

                        Switch(
                            checked = enableCardTransparency,
                            onCheckedChange = { checked ->
                                enableCardTransparency = checked
                                settingsPrefs.edit()
                                    .putBoolean("enable_card_transparency", checked)
                                    .putBoolean("enable_transparency", checked && enableNavBarTransparency)
                                    .apply()
                            }
                        )
                    }
                }
            }
        }
    }

    if (appearanceTab == 1) {
        var launcherIconFollowsTheme by remember {
            mutableStateOf(settingsPrefs.getBoolean(com.kevshupp.kevmusicplayer.data.LauncherIcon.KEY_ENABLED, false))
        }
        // Icono de la app y pixel art en una sola tarjeta (antes, una tarjeta por ajuste y mucho scroll)
        val pixelTheme = isPixelTheme(selectedTheme)
        var pixelFontKey by remember { mutableStateOf(settingsPrefs.getString("pixel_font", "pixelify") ?: "pixelify") }
        var pixelIcons by remember { mutableStateOf(settingsPrefs.getBoolean("pixel_icons", true)) }
        var pixelCovers by remember { mutableStateOf(settingsPrefs.getBoolean("pixel_album_art", false)) }
        var pixelLevel by remember { mutableStateOf(settingsPrefs.getInt("pixel_album_art_level", 1)) }
        var pixelPalette by remember { mutableStateOf(settingsPrefs.getBoolean("pixel_album_art_palette", false)) }
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = settingsCardContainerColor()),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                CompactSwitchRow(
                    Icons.Rounded.Apps,
                    getLocalized("Icono a juego con el tema", "Icon matches the theme"),
                    getLocalized("Cambia al salir de la app; algunos launchers quitan el acceso directo", "Changes when you leave the app; some launchers remove the shortcut"),
                    launcherIconFollowsTheme
                ) { checked ->
                    launcherIconFollowsTheme = checked
                    settingsPrefs.edit().putBoolean(com.kevshupp.kevmusicplayer.data.LauncherIcon.KEY_ENABLED, checked).apply()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                if (pixelTheme) {
                    Text(
                        getLocalized("Tipo de letra", "Font"),
                        fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        com.kevshupp.kevmusicplayer.ui.theme.PixelFonts.forEach { f ->
                            FilterChip(
                                colors = accentChipColors(),
                                selected = pixelFontKey == f.key,
                                onClick = { pixelFontKey = f.key; settingsPrefs.edit().putString("pixel_font", f.key).apply() },
                                label = { Text(f.name, fontFamily = f.family, fontSize = 12.sp) }
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    CompactSwitchRow(
                        com.kevshupp.kevmusicplayer.ui.theme.PixelIcons.Heart,
                        getLocalized("Iconos pixel art", "Pixel art icons"),
                        getLocalized("Corazón, reproducir, Inicio y Biblioteca en píxeles", "Heart, play, Home and Library in pixels"),
                        pixelIcons
                    ) { pixelIcons = it; settingsPrefs.edit().putBoolean("pixel_icons", it).apply() }
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                }
                CompactSwitchRow(
                    Icons.Rounded.GridOn,
                    getLocalized("Carátulas en pixel art", "Pixel art covers"),
                    getLocalized("Solo cambia cómo se ven; tus archivos no", "Only changes how they look, not your files"),
                    pixelCovers
                ) { pixelCovers = it; settingsPrefs.edit().putBoolean("pixel_album_art", it).apply() }
                if (pixelCovers) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 50.dp, bottom = 6.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(getLocalized("Suave", "Subtle"), getLocalized("Medio", "Medium"), getLocalized("Fuerte", "Strong"), getLocalized("Extremo", "Extreme"))
                            .forEachIndexed { i, label ->
                                FilterChip(
                                    colors = accentChipColors(),
                                    selected = pixelLevel == i,
                                    onClick = { pixelLevel = i; settingsPrefs.edit().putInt("pixel_album_art_level", i).apply() },
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                    }
                    if (pixelTheme) {
                        CompactSwitchRow(
                            Icons.Rounded.Palette,
                            getLocalized("Con los colores de la paleta", "Use the palette colors"),
                            getLocalized("Cada bloque toma un color de la paleta Pixel Retro", "Each block takes a Pixel Retro palette color"),
                            pixelPalette
                        ) { pixelPalette = it; settingsPrefs.edit().putBoolean("pixel_album_art_palette", it).apply() }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Column {
            Text(
                text = getLocalized("PERSONALIZACIÓN DEL REPRODUCTOR", "PLAYER CUSTOMIZATION"),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = settingsCardContainerColor()
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .clickable { showPlayerCustomizer = true }
                        .padding(20.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Palette,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = getLocalized("Personalizar Reproductor", "Customize Player"),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = getLocalized(
                                    "Configura y previsualiza el fondo dinámico, el visualizador y los bordes de la portada.",
                                    "Configure and preview the dynamic background, visualizer, and cover borders."
                                ),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        }

        if (showPlayerCustomizer) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { showPlayerCustomizer = false }) {
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = com.kevshupp.kevmusicplayer.ui.theme.dialogColor()
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(20.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = getLocalized("Personalizar Reproductor", "Customize Player"),
                            fontWeight = FontWeight.Black,
                            fontSize = 18.sp,
                            color = Color.White
                        )

                        // --- PREVIEW PLAYER CARD ---
                        var glowEnabled by remember { mutableStateOf(settingsPrefs.getBoolean("ambient_glow_enabled", true)) }
                        var glowIntensity by remember { mutableStateOf(settingsPrefs.getString("ambient_glow_intensity", "normal") ?: "normal") }
                        var visualizerEnabled by remember { mutableStateOf(settingsPrefs.getBoolean("show_visualizer", false)) }
                        var imageRounded by remember { mutableStateOf(settingsPrefs.getBoolean("song_image_rounded", true)) }

                        val mockSongs = remember {
                            listOf(
                                MockSongItem("Femme Fatale", "Mon Laferte", listOf(Color(0xFFE91E63), Color(0xFF880E4F))),
                                MockSongItem("Acuario", "Manuel García", listOf(Color(0xFF00BCD4), Color(0xFF006064))),
                                MockSongItem("Purple Haze", "Jimi Hendrix", listOf(Color(0xFF9C27B0), Color(0xFF4A148C))),
                                MockSongItem("Neon Lights", "Kraftwerk", listOf(Color(0xFF4CAF50), Color(0xFF1B5E20))),
                                MockSongItem("Acid Rain", "Lorn", listOf(Color(0xFF607D8B), Color(0xFF263238))),
                                MockSongItem("Golden Years", "David Bowie", listOf(Color(0xFFFFC107), Color(0xFFFF8F00)))
                            )
                        }

                        val localSongs = viewModel.localAudioFiles
                        val hasLocalSongs = localSongs.isNotEmpty()

                        var currentMockIndex by remember { mutableStateOf(0) }
                        var currentLocalIndex by remember { mutableStateOf(0) }

                        val currentTitle = if (hasLocalSongs) localSongs[currentLocalIndex].title else mockSongs[currentMockIndex].title
                        val currentArtist = if (hasLocalSongs) localSongs[currentLocalIndex].artist else mockSongs[currentMockIndex].artist
                        val currentUriString = if (hasLocalSongs) localSongs[currentLocalIndex].uriString else null
                        val currentMockColors = if (hasLocalSongs) null else mockSongs[currentMockIndex].colors

                        val artBytes = rememberAlbumArt(currentUriString)
                        val realDominantColor = rememberDominantColor(artBytes)
                        val mockDominantColor = if (currentMockColors != null && currentMockColors.isNotEmpty()) currentMockColors[0] else Color(0xFFFF4081)
                        val dominantColor = if (hasLocalSongs) realDominantColor else mockDominantColor

                        Card(
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(380.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                        ) {
                            val intensityAlpha = if (glowIntensity == "strong") 0.85f else 0.35f
                            val previewBrush = if (glowEnabled) {
                                Brush.verticalGradient(
                                    colors = listOf(
                                        dominantColor.copy(alpha = intensityAlpha),
                                        Color(0xFF0C0514)
                                    )
                                )
                            } else {
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0xFF121422),
                                        Color(0xFF0C0514)
                                    )
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(previewBrush)
                                    .padding(20.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    // 1. Large Cover Art Card
                                    Card(
                                        modifier = Modifier
                                            .size(160.dp)
                                            .shadow(
                                                elevation = 16.dp,
                                                shape = if (imageRounded) RoundedCornerShape(20.dp) else RectangleShape,
                                                clip = false,
                                                ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                                                spotColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
                                            ),
                                        shape = if (imageRounded) RoundedCornerShape(20.dp) else RectangleShape,
                                        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(if (hasLocalSongs) getGradientForString(currentTitle) else Brush.linearGradient(currentMockColors!!)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (hasLocalSongs) {
                                                AlbumArtImage(
                                                    bitmap = artBytes,
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    placeholder = {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize(0.9f)
                                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                                .background(Color.Black.copy(alpha = 0.08f)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Rounded.MusicNote,
                                                                contentDescription = null,
                                                                modifier = Modifier.size(60.dp),
                                                                tint = Color.White.copy(alpha = 0.95f)
                                                            )
                                                        }
                                                    }
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Rounded.MusicNote,
                                                    contentDescription = null,
                                                    tint = Color.White.copy(alpha = 0.8f),
                                                    modifier = Modifier.size(60.dp)
                                                )
                                            }
                                        }
                                    }

                                    // 2. Title and Artist
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = currentTitle,
                                            fontWeight = FontWeight.Black,
                                            fontSize = 16.sp,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = currentArtist,
                                            fontSize = 13.sp,
                                            color = Color.White.copy(alpha = 0.6f),
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                    }

                                    // 3. Seekbar Representation
                                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(Color.White.copy(alpha = 0.15f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(0.35f)
                                                    .fillMaxHeight()
                                                    .background(MaterialTheme.colorScheme.primary)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "01:24",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White.copy(alpha = 0.5f)
                                            )
                                            Text(
                                                text = "03:45",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White.copy(alpha = 0.5f)
                                            )
                                        }
                                    }

                                    // 4. Playback Controls Row
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(onClick = {}) {
                                            Icon(
                                                imageVector = Icons.Rounded.SkipPrevious,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.7f),
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                .background(Color.White),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = Color(0xFF0C0514),
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        IconButton(onClick = {}) {
                                            Icon(
                                                imageVector = Icons.Rounded.SkipNext,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.7f),
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    }

                                    // 5. Visualizer Section
                                    if (visualizerEnabled) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.Bottom,
                                            modifier = Modifier
                                                .height(30.dp)
                                                .padding(vertical = 4.dp)
                                        ) {
                                            listOf(0.4f, 0.9f, 0.6f, 0.8f, 0.3f, 0.7f, 0.5f, 0.8f, 0.4f, 0.6f).forEach { scale ->
                                                Box(
                                                    modifier = Modifier
                                                        .width(3.dp)
                                                        .fillMaxHeight(scale)
                                                        .background(MaterialTheme.colorScheme.primary)
                                                )
                                            }
                                        }
                                    } else {
                                        Spacer(modifier = Modifier.height(1.dp))
                                    }
                                }
                            }
                        }

                        // --- BUTTON TO CHANGE ARTWORK RANDOM / CYCLE ---
                        Button(
                            onClick = {
                                if (hasLocalSongs) {
                                    currentLocalIndex = (currentLocalIndex + 1) % localSongs.size
                                } else {
                                    currentMockIndex = (currentMockIndex + 1) % mockSongs.size
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.1f),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(getLocalized("Probar otra carátula", "Try another cover"), fontSize = 13.sp)
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.1f))

                        // --- CONTROLS ---

                        // 1. Palette background switch
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = getLocalized("Fondo de Paleta de Colores", "Palette Color Background"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = getLocalized("Fondo dinámico según carátula", "Dynamic background based on art"),
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.6f)
                                )
                            }
                            Switch(
                                checked = glowEnabled,
                                onCheckedChange = { checked ->
                                    glowEnabled = checked
                                    settingsPrefs.edit().putBoolean("ambient_glow_enabled", checked).apply()
                                }
                            )
                        }

                        // 2. Intensity selection (if background enabled)
                        if (glowEnabled) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = getLocalized("Intensidad del Fondo", "Background Intensity"),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    listOf(
                                        "normal" to getLocalized("Normal (Suave)", "Normal (Soft)"),
                                        "strong" to getLocalized("Fuerte (Intenso)", "Strong (Intense)")
                                    ).forEach { (tag, label) ->
                                        val isSelected = glowIntensity == tag
                                        Surface(
                                            onClick = {
                                                glowIntensity = tag
                                                settingsPrefs.edit().putString("ambient_glow_intensity", tag).apply()
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.05f),
                                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.6f),
                                            modifier = Modifier.weight(1f).height(38.dp)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                Text(text = label, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 3. Audio visualizer switch
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = getLocalized("Visualizador de Audio", "Audio Visualizer"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = getLocalized("Barras al ritmo de la música", "Animated bars to the beat"),
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.6f)
                                )
                            }
                            Switch(
                                checked = visualizerEnabled,
                                onCheckedChange = { checked ->
                                    visualizerEnabled = checked
                                    settingsPrefs.edit().putBoolean("show_visualizer", checked).apply()
                                }
                            )
                        }

                        // 4. Rounded borders switch
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = getLocalized("Bordes de Portadas Redondeados", "Rounded Cover Borders"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = getLocalized("Bordes redondeados vs cuadrados", "Rounded borders vs square"),
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.6f)
                                )
                            }
                            Switch(
                                checked = imageRounded,
                                onCheckedChange = { checked ->
                                    imageRounded = checked
                                    settingsPrefs.edit().putBoolean("song_image_rounded", checked).apply()
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Close button
                        TextButton(
                            onClick = { showPlayerCustomizer = false },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(getLocalized("Cerrar", "Close"), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Tamaño de la interfaz y de la letra
        Column {
            Text(
                text = getLocalized("TAMAÑO", "SIZE"),
                fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = settingsCardContainerColor()),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    SizeOptions(settingsPrefs, getLocalized)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onPreviewHome, modifier = Modifier.fillMaxWidth()) {
                        Text(getLocalized("Ver cómo queda en Inicio", "Preview on Home"))
                    }
                }
            }
        }
    }

    if (appearanceTab == 2) {
        // 2. Language Settings Section
        Column {
            Text(
                text = stringResource(R.string.language_title),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = settingsCardContainerColor()
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val languages = listOf(
                        "es" to R.string.language_spanish,
                        "en" to R.string.language_english
                    )
                    languages.forEachIndexed { idx, (tag, resId) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { applyLanguage(tag) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedLanguage == tag,
                                onClick = { applyLanguage(tag) },
                                colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(resId),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = settingsTextColor()
                            )
                        }
                        if (idx < languages.lastIndex) {
                            HorizontalDivider(color = settingsDividerColor())
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 3. Track Sorting Settings Section
        Column {
            Text(
                text = getLocalized("PREFERENCIA DE ORDENACIÓN", "DEFAULT SORT PREFERENCE"),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
            )
            
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = settingsCardContainerColor()
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    val sortPreferences = listOf(
                        SortPrefItem("Alphabetical", getLocalized("Alfabético", "Alphabetical"), getLocalized("Ordenar alfabéticamente por título de canción", "Sort alphabetically by song title"), Icons.Rounded.SortByAlpha),
                        SortPrefItem("Artist", getLocalized("Nombre de Artista", "Artist Name"), getLocalized("Ordenar alfabéticamente por nombre de artista", "Sort alphabetically by artist name"), Icons.Rounded.Person),
                        SortPrefItem("Duration", getLocalized("Duración de Pista", "Track Duration"), getLocalized("Ordenar por duración (más largas primero)", "Sort by track length (longest first)"), Icons.Rounded.HourglassEmpty)
                    )
                    
                    sortPreferences.forEachIndexed { index, pref ->
                        val isSelected = sortBy == pref.value
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSortByChanged(pref.value) }
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSortByChanged(pref.value) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = MaterialTheme.colorScheme.primary
                                )
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = pref.icon,
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else settingsTextMutedColor(),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = pref.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = settingsTextColor()
                                    )
                                    Text(
                                        text = pref.desc,
                                        fontSize = 12.sp,
                                        color = settingsTextMutedColor()
                                    )
                                }
                            }
                        }
                        if (index < sortPreferences.size - 1) {
                            HorizontalDivider(
                                color = settingsDividerColor(),
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                    }
                }
            }
        }
    }


}


/** Temas en cuadritos de tres en tres: cada uno es una miniatura con los colores reales del tema. */
@Composable
private fun ThemeGrid(themes: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        themes.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (key, name) ->
                    val scheme = com.kevshupp.kevmusicplayer.ui.theme.appColorScheme(key)
                    val active = key == selected
                    // Las paletas pixel, con esquinas casi rectas
                    val shape = RoundedCornerShape(if (isPixelTheme(key)) 4.dp else 14.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onSelect(key) }.padding(5.dp)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(58.dp)
                                .clip(shape)
                                .background(scheme.background)
                                .border(
                                    if (active) 2.dp else 1.dp,
                                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f),
                                    shape
                                )
                                .padding(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(16.dp).clip(shape).background(scheme.primary))
                                Spacer(Modifier.width(4.dp))
                                Box(Modifier.size(10.dp).clip(shape).background(scheme.secondary))
                                Spacer(Modifier.weight(1f))
                                if (active) Icon(Icons.Rounded.CheckCircle, null, tint = scheme.primary, modifier = Modifier.size(16.dp))
                            }
                            Box(Modifier.fillMaxWidth().height(12.dp).clip(shape).background(scheme.surface))
                        }
                        Text(
                            name,
                            fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Fila compacta de ajuste: icono, título, descripción corta e interruptor. */
@Composable
private fun CompactSwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Box(
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Tamaño de la interfaz y de la letra; lo usan Ajustes y la vista previa de Inicio. Elegir recrea la actividad. */
@Composable
fun SizeOptions(settingsPrefs: android.content.SharedPreferences, getLocalized: (String, String) -> String) {
    val activity = LocalContext.current as? Activity

    @Composable
    fun Options(title: String, key: String, default: Float, options: List<Pair<Float, String>>) {
        val selected = settingsPrefs.getFloat(key, default)
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, label) ->
                FilterChip(
                    colors = accentChipColors(),
                    selected = selected == value,
                    onClick = {
                        if (selected != value) {
                            settingsPrefs.edit().putFloat(key, value).apply()
                            activity?.recreate()
                        }
                    },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }
    }

    Column {
        Options(
            getLocalized("Interfaz", "Interface"), com.kevshupp.kevmusicplayer.ui.theme.UiScale.KEY_INTERFACE, 0f,
            listOf(
                0f to getLocalized("Automático", "Automatic"), 0.85f to getLocalized("Pequeña", "Small"),
                0.93f to getLocalized("Mediana", "Medium"), 1f to "Normal", 1.1f to getLocalized("Grande", "Large")
            )
        )
        Spacer(Modifier.height(8.dp))
        Options(
            getLocalized("Letra", "Text"), com.kevshupp.kevmusicplayer.ui.theme.UiScale.KEY_TEXT, 1f,
            listOf(
                0.85f to getLocalized("Pequeña", "Small"), 1f to "Normal",
                1.15f to getLocalized("Grande", "Large"), 1.3f to getLocalized("Muy grande", "Extra large")
            )
        )
    }
}

/** Cuánto color pone el tema fuera de los botones e iconos. */
@Composable
private fun BackgroundOptions(settingsPrefs: android.content.SharedPreferences, getLocalized: (String, String) -> String) {
    var screens by remember { mutableStateOf(settingsPrefs.getString("screen_background", "theme") ?: "theme") }
    var windows by remember { mutableStateOf(settingsPrefs.getBoolean("window_background_theme", false)) }
    var quick by remember { mutableStateOf(settingsPrefs.getString("home_quick_style", "colors") ?: "colors") }

    @Composable
    fun Choice(title: String, detail: String, first: String, second: String, isSecond: Boolean, onPick: (Boolean) -> Unit) {
        Column {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(first, second).forEachIndexed { i, label ->
                    FilterChip(
                        colors = accentChipColors(),
                        selected = isSecond == (i == 1),
                        onClick = { onPick(i == 1) },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }
        }
    }

    Column {
        Text(
            text = getLocalized("CUÁNTO COLOR", "HOW MUCH COLOR"),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
        )
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = settingsCardContainerColor()),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val theme = getLocalized("Del tema", "Theme color")
                val neutral = getLocalized("Neutro", "Neutral")
                Choice(
                    getLocalized("Fondo de las pantallas", "Screen background"),
                    getLocalized("Inicio, Biblioteca, Buscar y Ajustes", "Home, Library, Search and Settings"),
                    theme, neutral, screens == "neutral"
                ) {
                    screens = if (it) "neutral" else "theme"
                    settingsPrefs.edit().putString("screen_background", screens).apply()
                }
                Choice(
                    getLocalized("Fondo de las ventanas", "Window background"),
                    getLocalized("Cola, Dispositivos, menús y Wrapped", "Queue, Devices, menus and Wrapped"),
                    neutral, theme, windows
                ) {
                    windows = it
                    settingsPrefs.edit().putBoolean("window_background_theme", it).apply()
                }
                Choice(
                    getLocalized("Accesos de Inicio", "Home shortcuts"),
                    getLocalized("Aleatorio, Favoritas, Historial y Nuevas", "Shuffle, Favorites, History and New"),
                    getLocalized("De colores", "Colorful"), getLocalized("Discretos", "Subtle"), quick == "subtle"
                ) {
                    quick = if (it) "subtle" else "colors"
                    settingsPrefs.edit().putString("home_quick_style", quick).apply()
                }
            }
        }
    }
}

/** La opción elegida va rellena con el acento: con el color por defecto, las paletas pixel no la distinguían. */
@Composable
private fun accentChipColors() = FilterChipDefaults.filterChipColors(
    labelColor = MaterialTheme.colorScheme.onSurface,
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
)
