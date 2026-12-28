package com.kevshupp.kevmusicplayer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Fondo neutro de ventanas, hojas y menús (el de la cola): el tema solo pone los acentos. Es oscuro también en
 * Blanco y Negro porque los textos de quienes usan [dialogColor] están escritos en blanco.
 */
val PopupBackground = Color(0xFF0D0F18)
val PopupPanel = Color(0xFF171A25)
/** Tarjetas con las pantallas neutras; más clara que el panel porque se dibuja con transparencia. */
val NeutralCard = Color(0xFF232735)

@Composable
fun dialogColor(): Color =
    MaterialTheme.colorScheme.let { if (it.background.luminance() > 0.5f) PopupBackground else it.surfaceContainer }

@Composable
fun dialogPanelColor(): Color =
    MaterialTheme.colorScheme.let { if (it.background.luminance() > 0.5f) PopupPanel else it.surfaceContainerHighest }
