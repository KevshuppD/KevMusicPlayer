package com.kevshupp.kevmusicplayer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Fondo de ventanas emergentes y de sus paneles, según el tema. En Blanco y Negro siguen oscuras (gris neutro):
 * sus textos están escritos en blanco.
 */
@Composable
fun dialogColor(): Color =
    MaterialTheme.colorScheme.let { if (it.background.luminance() > 0.5f) Color(0xFF161616) else it.surface }

@Composable
fun dialogPanelColor(): Color =
    MaterialTheme.colorScheme.let { if (it.background.luminance() > 0.5f) Color(0xFF242424) else it.surfaceVariant }
