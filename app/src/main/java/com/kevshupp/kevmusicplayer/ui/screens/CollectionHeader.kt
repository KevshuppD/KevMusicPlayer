package com.kevshupp.kevmusicplayer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Portada grande de las listas (las propias y las de Deezer). */
internal val COLLECTION_COVER = 160.dp

/** Una sola fila: Reproducir, Aleatorio y los botones propios de cada lista ([extras]). */
@Composable
internal fun CollectionActions(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    getLocalized: (String, String) -> String,
    extras: @Composable RowScope.() -> Unit = {}
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onPlay, shape = RoundedCornerShape(50), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(getLocalized("Reproducir", "Play"), fontWeight = FontWeight.Bold, maxLines = 1)
        }
        FilledTonalIconButton(onClick = onShuffle) {
            Icon(Icons.Rounded.Shuffle, contentDescription = getLocalized("Aleatorio", "Shuffle"))
        }
        extras()
    }
}
