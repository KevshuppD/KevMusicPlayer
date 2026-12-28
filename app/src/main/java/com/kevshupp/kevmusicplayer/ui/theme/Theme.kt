package com.kevshupp.kevmusicplayer.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import android.content.Context

private val CyberpunkPurpuraColorScheme = darkColorScheme(
    primary = Color(0xFFD000FF),
    onPrimary = Color(0xFF1A0033),
    primaryContainer = Color(0xFF4D007A),
    onPrimaryContainer = Color(0xFFF3E5F5),
    secondary = Color(0xFFFF007F),
    onSecondary = Color(0xFF2D0014),
    secondaryContainer = Color(0xFF5A002C),
    onSecondaryContainer = Color(0xFFFFD8E4),
    tertiary = Color(0xFF00F0FF),
    onTertiary = Color(0xFF00363C),
    tertiaryContainer = Color(0xFF004F58),
    onTertiaryContainer = Color(0xFFCBF8FF),
    background = Color(0xFF0F0620),
    onBackground = Color(0xFFF4EEFF),
    surface = Color(0xFF200F3F),
    onSurface = Color(0xFFEBE1FA),
    surfaceVariant = Color(0xFF321B5C),
    onSurfaceVariant = Color(0xFFEBE1FA)
)

private val PetrolColorScheme = darkColorScheme(
    primary = Color(0xFF00E5FF),
    onPrimary = Color(0xFF00363C),
    primaryContainer = Color(0xFF004F58),
    onPrimaryContainer = Color(0xFFCBF8FF),
    secondary = Color(0xFF80F1FF),
    onSecondary = Color(0xFF00363A),
    secondaryContainer = Color(0xFF12505F),
    onSecondaryContainer = Color(0xFFCBF8FF),
    tertiary = Color(0xFFFFB86B),
    onTertiary = Color(0xFF3D2100),
    background = Color(0xFF04141C),
    onBackground = Color(0xFFE0ECEF),
    surface = Color(0xFF0A2B39),
    onSurface = Color(0xFFE0ECEF),
    surfaceVariant = Color(0xFF134052),
    onSurfaceVariant = Color(0xFFE0ECEF)
)

private val ObsidianColorScheme = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF1C1C1C),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFFB0B3C6),
    onSecondary = Color(0xFF000000),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF0E0E0E),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFFFFFFFF)
)

private val MonochromeColorScheme = lightColorScheme(
    primary = Color(0xFF000000),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5E5E5),
    onPrimaryContainer = Color(0xFF000000),
    secondary = Color(0xFF555555),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF000000),
    surface = Color(0xFFF6F6F6),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFEEEEEE),
    onSurfaceVariant = Color(0xFF000000)
)

private val TurquoiseColorScheme = darkColorScheme(
    primary = Color(0xFF00F5D4),
    onPrimary = Color(0xFF003830),
    primaryContainer = Color(0xFF005A4E),
    onPrimaryContainer = Color(0xFFB3FFF5),
    secondary = Color(0xFF8FFFEF),
    onSecondary = Color(0xFF003830),
    secondaryContainer = Color(0xFF0F5244),
    onSecondaryContainer = Color(0xFFB3FFF5),
    tertiary = Color(0xFFC6FF6B),
    onTertiary = Color(0xFF203600),
    background = Color(0xFF031812),
    onBackground = Color(0xFFE0F7F4),
    surface = Color(0xFF093329),
    onSurface = Color(0xFFE0F7F4),
    surfaceVariant = Color(0xFF114A3D),
    onSurfaceVariant = Color(0xFFE0F7F4)
)

private val DarkColorScheme = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = OnPrimaryDark,
    primaryContainer = PrimaryContainerDark,
    onPrimaryContainer = OnPrimaryContainerDark,
    secondary = SecondaryDark,
    onSecondary = OnSecondaryDark,
    secondaryContainer = SecondaryContainerDark,
    onSecondaryContainer = OnSecondaryContainerDark,
    tertiary = TertiaryDark,
    onTertiary = OnTertiaryDark,
    tertiaryContainer = TertiaryContainerDark,
    onTertiaryContainer = OnTertiaryContainerDark,
    background = DarkBg,
    onBackground = DarkOnBg,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurface
)

val LocalDisableAnimations = androidx.compose.runtime.staticCompositionLocalOf { false }
val LocalSongImageRounded = androidx.compose.runtime.staticCompositionLocalOf { true }
val LocalTransparencyEnabled = androidx.compose.runtime.staticCompositionLocalOf { true }
val LocalCardTransparencyEnabled = androidx.compose.runtime.staticCompositionLocalOf { true }
val LocalNavBarTransparencyEnabled = androidx.compose.runtime.staticCompositionLocalOf { true }
/** Iconos en pixel art (corazón, aleatorio, reproducir…): solo con un tema Pixel Retro y `pixel_icons` activo. */
val LocalPixelIcons = androidx.compose.runtime.staticCompositionLocalOf { false }
/**
 * Carátulas convertidas a pixel art (`pixel_album_art`), en cualquier tema: [level] 0 suave … 3 extremo
 * (`pixel_album_art_level`) y [palette] con los colores de la paleta Pixel Retro (`pixel_album_art_palette`).
 * Null = desactivado.
 */
data class PixelCoverStyle(val level: Int, val palette: Boolean)
val LocalPixelArtCovers = androidx.compose.runtime.staticCompositionLocalOf<PixelCoverStyle?> { null }

/** Colores de un tema de la app (`settings_prefs/app_theme`); también los usan los widgets. */
fun appColorScheme(theme: String): androidx.compose.material3.ColorScheme = when (theme) {
    "petrol" -> PetrolColorScheme
    "obsidian" -> ObsidianColorScheme
    "turquoise" -> TurquoiseColorScheme
    "monochrome" -> MonochromeColorScheme
    "cyberpunk_purpura" -> CyberpunkPurpuraColorScheme
    else -> if (isPixelTheme(theme)) pixelPalette(theme).scheme else DarkColorScheme
}

@Composable
fun KevMusicPlayerTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE) }
    // Observe dynamic changes instantly
    val initialLegacyTrans = prefs.getBoolean("enable_transparency", true)
    var currentTheme by remember { mutableStateOf(prefs.getString("app_theme", "cyberpunk") ?: "cyberpunk") }
    var currentDisableAnimations by remember { mutableStateOf(prefs.getBoolean("disable_animations", false)) }
    var currentSongImageRounded by remember { mutableStateOf(prefs.getBoolean("song_image_rounded", true)) }
    var currentTransparencyEnabled by remember { mutableStateOf(initialLegacyTrans) }
    var currentCardTransparencyEnabled by remember { mutableStateOf(prefs.getBoolean("enable_card_transparency", initialLegacyTrans)) }
    var currentNavBarTransparencyEnabled by remember { mutableStateOf(prefs.getBoolean("enable_navbar_transparency", initialLegacyTrans)) }
    var currentPixelFont by remember { mutableStateOf(prefs.getString("pixel_font", "pixelify") ?: "pixelify") }
    var currentPixelIcons by remember { mutableStateOf(prefs.getBoolean("pixel_icons", true)) }
    var currentPixelArtCovers by remember { mutableStateOf(prefs.getBoolean("pixel_album_art", false)) }
    var currentPixelArtLevel by remember { mutableStateOf(prefs.getInt("pixel_album_art_level", 1)) }
    var currentPixelArtPalette by remember { mutableStateOf(prefs.getBoolean("pixel_album_art_palette", false)) }
    var neutralScreens by remember { mutableStateOf(prefs.getString("screen_background", "theme") == "neutral") }
    var tintedWindows by remember { mutableStateOf(prefs.getBoolean("window_background_theme", false)) }
    
    // Store strong references to the change listeners so they are not garbage collected
    val listener = remember {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == "app_theme") {
                currentTheme = p.getString("app_theme", "cyberpunk") ?: "cyberpunk"
                // Los widgets toman los colores del tema
                com.kevshupp.kevmusicplayer.widget.WidgetTheme.refreshAll(context.applicationContext)
            } else if (key == "disable_animations") {
                currentDisableAnimations = p.getBoolean("disable_animations", false)
            } else if (key == "song_image_rounded") {
                currentSongImageRounded = p.getBoolean("song_image_rounded", true)
            } else if (key == "enable_transparency") {
                currentTransparencyEnabled = p.getBoolean("enable_transparency", true)
            } else if (key == "enable_card_transparency") {
                currentCardTransparencyEnabled = p.getBoolean("enable_card_transparency", true)
            } else if (key == "enable_navbar_transparency") {
                currentNavBarTransparencyEnabled = p.getBoolean("enable_navbar_transparency", true)
            } else if (key == "pixel_font") {
                currentPixelFont = p.getString("pixel_font", "pixelify") ?: "pixelify"
            } else if (key == "pixel_icons") {
                currentPixelIcons = p.getBoolean("pixel_icons", true)
            } else if (key == "pixel_album_art") {
                currentPixelArtCovers = p.getBoolean("pixel_album_art", false)
            } else if (key == "pixel_album_art_level") {
                currentPixelArtLevel = p.getInt("pixel_album_art_level", 1)
            } else if (key == "screen_background") {
                neutralScreens = p.getString("screen_background", "theme") == "neutral"
            } else if (key == "window_background_theme") {
                tintedWindows = p.getBoolean("window_background_theme", false)
            } else if (key == "pixel_album_art_palette") {
                currentPixelArtPalette = p.getBoolean("pixel_album_art_palette", false)
            }
        }
    }
    
    // Lifecycle-controlled registration to avoid memory leaks and maintain strong reference
    DisposableEffect(prefs) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    val colorScheme = appColorScheme(currentTheme).withBackgrounds(neutralScreens, tintedWindows)

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val darkTheme = currentTheme != "monochrome"
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }
    // Las letras pixel son más anchas que la del sistema: cada una trae su escala del texto (sp) para que quepa igual
    val pixelFontChoice = pixelFont(currentPixelFont)
    val pixelTypo = remember(currentPixelFont) { if (pixelFontChoice.key == "pixelify") PixelTypography else pixelTypography(pixelFontChoice) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val themedDensity = if (isPixelTheme(currentTheme)) androidx.compose.ui.unit.Density(density.density, density.fontScale * pixelFontChoice.scale) else density
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides themedDensity,
        LocalPixelPalette provides (if (isPixelTheme(currentTheme)) pixelPalette(currentTheme) else null),
        LocalDisableAnimations provides currentDisableAnimations,
        LocalSongImageRounded provides currentSongImageRounded,
        LocalTransparencyEnabled provides currentTransparencyEnabled,
        LocalCardTransparencyEnabled provides currentCardTransparencyEnabled,
        LocalNavBarTransparencyEnabled provides currentNavBarTransparencyEnabled,
        LocalPixelIcons provides (isPixelTheme(currentTheme) && currentPixelIcons),
        LocalPixelArtCovers provides (if (currentPixelArtCovers) PixelCoverStyle(currentPixelArtLevel.coerceIn(0, 3), currentPixelArtPalette && isPixelTheme(currentTheme)) else null)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (isPixelTheme(currentTheme)) pixelTypo else Typography,
            content = content
        )
    }
}



/**
 * Los temas no definían `surfaceContainer*` y Material 3 ponía su gris lila por defecto en todo lo que los usa
 * (AlertDialog, menús, hojas inferiores, barras): el diálogo de Cast o de Escuchar juntos no iba con el tema.
 * Se derivan del fondo y la superficie del tema con un toque de su color primario.
 */
private fun ColorScheme.withBackgrounds(neutralScreens: Boolean, tintedWindows: Boolean): ColorScheme {
    val light = background.luminance() > 0.5f
    fun tone(base: Color, tint: Float, lift: Float): Color {
        val tinted = androidx.compose.ui.graphics.lerp(base, primary, tint)
        return androidx.compose.ui.graphics.lerp(tinted, if (light) Color.Black else Color.White, lift)
    }
    // En los temas oscuros las ventanas, hojas y menús son neutros (ver PopupBackground) salvo que se pidan con
    // el color del tema; el claro conserva siempre su tono
    val themedWindows = light || tintedWindows
    val scheme = copy(
        surfaceContainerLowest = tone(background, 0.00f, 0.00f),
        surfaceContainerLow = if (themedWindows) tone(surface, 0.03f, 0.02f) else PopupBackground,
        surfaceContainer = if (themedWindows) tone(surface, 0.05f, 0.04f) else PopupBackground,
        surfaceContainerHigh = if (themedWindows) tone(surface, 0.07f, 0.06f) else PopupBackground,
        surfaceContainerHighest = if (themedWindows) tone(surface, 0.09f, 0.09f) else PopupPanel,
        surfaceBright = tone(surface, 0.06f, 0.12f),
        surfaceDim = background
    )
    // Pantallas neutras: se quita el tinte de fondos y tarjetas, el tema queda en los acentos
    return if (light || !neutralScreens) scheme
    else scheme.copy(background = PopupBackground, surface = PopupBackground, surfaceVariant = NeutralCard, surfaceDim = PopupBackground)
}
