package com.kevshupp.kevmusicplayer.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusicplayer.R

// Set of Material typography styles to start with
val Typography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    )
    /* Other default text styles to override
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
    */
)
// Tema Pixel Retro: letra elegible (`settings_prefs/pixel_font`). Todas con licencia OFL.
// Pixelify Sans es variable: los pesos pedidos se aflojan un escalón (Bold se dibuja a 500, SemiBold a 400) porque en negrita
// los huecos de 5, 6, 8, 0 y C se rellenaban y «WF-C510» se leía «WF-0S10».
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun pixelify(weight: FontWeight, drawn: Int) = Font(
    R.font.pixelify_sans,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(drawn))
)

val PixelFontFamily = FontFamily(
    pixelify(FontWeight.Normal, 400),
    pixelify(FontWeight.Medium, 400),
    pixelify(FontWeight.SemiBold, 450),
    pixelify(FontWeight.Bold, 500)
)

/** Letras disponibles con un tema Pixel: clave guardada, nombre, familia y escala del texto (cada una ocupa distinto). */
class PixelFont(
    val key: String, val name: String, val family: FontFamily, val scale: Float,
    /** Multiplica el alto de línea de Material (VT323 dibuja pequeño en su caja y las líneas quedaban muy separadas). */
    val lineFactor: Float = 1f,
    /** Separación entre letras en sp que sustituye a la de Material, o null para dejarla. */
    val tracking: Float? = null
)

val PixelFonts = listOf(
    PixelFont("pixelify", "Pixelify Sans", PixelFontFamily, 0.9f),
    PixelFont("silkscreen", "Silkscreen", FontFamily(
        Font(R.font.silkscreen_regular, FontWeight.Normal), Font(R.font.silkscreen_regular, FontWeight.Medium),
        Font(R.font.silkscreen_bold, FontWeight.SemiBold), Font(R.font.silkscreen_bold, FontWeight.Bold)), 0.8f),
    PixelFont("vt323", "VT323", FontFamily(Font(R.font.vt323, FontWeight.Normal)), 1.2f, lineFactor = 0.78f, tracking = -0.7f),
    PixelFont("press_start", "Press Start 2P", FontFamily(Font(R.font.press_start_2p, FontWeight.Normal)), 0.62f)
)

fun pixelFont(key: String): PixelFont = PixelFonts.firstOrNull { it.key == key } ?: PixelFonts.first()

/** Todos los estilos de Material con la fuente pixel; los Text sin estilo propio heredan bodyLarge. */
fun pixelTypography(font: PixelFont): Typography {
    val t = Typography()
    fun TextStyle.px() = copy(
        fontFamily = font.family,
        lineHeight = if (lineHeight.isSpecified) lineHeight * font.lineFactor else lineHeight,
        letterSpacing = font.tracking?.sp ?: letterSpacing
    )
    return Typography(
        displayLarge = t.displayLarge.px(), displayMedium = t.displayMedium.px(), displaySmall = t.displaySmall.px(),
        headlineLarge = t.headlineLarge.px(), headlineMedium = t.headlineMedium.px(), headlineSmall = t.headlineSmall.px(),
        titleLarge = t.titleLarge.px(), titleMedium = t.titleMedium.px(), titleSmall = t.titleSmall.px(),
        bodyLarge = Typography.bodyLarge.px(), bodyMedium = t.bodyMedium.px(), bodySmall = t.bodySmall.px(),
        labelLarge = t.labelLarge.px(), labelMedium = t.labelMedium.px(), labelSmall = t.labelSmall.px()
    )
}

val PixelTypography: Typography = pixelTypography(PixelFonts.first())
