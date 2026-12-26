package com.kevshupp.kevmusicplayer.ui.theme

import android.content.Context
import android.content.res.Configuration
import kotlin.math.roundToInt

/**
 * Tamaño de la interfaz y de la letra (Ajustes › Apariencia). Se aplica a la configuración de la actividad entera
 * (`attachBaseContext`), así alcanza también a diálogos y hojas; cambiarlo recrea la actividad.
 */
object UiScale {
    const val KEY_INTERFACE = "ui_scale" // 0 = automático
    const val KEY_TEXT = "text_scale"

    /** Ancho para el que está dibujada la app; en pantallas más angostas «automático» la encoge (máx. un 12 %). */
    private const val DESIGN_WIDTH_DP = 411f

    fun wrap(base: Context): Context {
        val prefs = base.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
        val current = base.resources.configuration
        val chosen = prefs.getFloat(KEY_INTERFACE, 0f)
        val scale = if (chosen > 0f) chosen else (current.smallestScreenWidthDp / DESIGN_WIDTH_DP).coerceIn(0.88f, 1f)
        val text = prefs.getFloat(KEY_TEXT, 1f)
        if (scale == 1f && text == 1f) return base
        val config = Configuration(current).apply {
            densityDpi = (current.densityDpi * scale).roundToInt()
            screenWidthDp = (current.screenWidthDp / scale).roundToInt()
            screenHeightDp = (current.screenHeightDp / scale).roundToInt()
            smallestScreenWidthDp = (current.smallestScreenWidthDp / scale).roundToInt()
            fontScale = current.fontScale * text
        }
        return base.createConfigurationContext(config)
    }
}
