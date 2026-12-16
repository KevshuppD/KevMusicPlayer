package com.kevshupp.kevmusicplayer.ui.screens.settings

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusicplayer.data.alarm.MusicAlarm
import java.util.Calendar

@Composable
fun MusicAlarmCard(context: Context, playlists: List<String>, getLocalized: (String, String) -> String) {
    var config by remember { mutableStateOf(MusicAlarm.load(context)) }
    fun update(new: MusicAlarm.Config) {
        config = new
        MusicAlarm.save(context, new)
    }
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = settingsCardContainerColor()),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Alarm, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(getLocalized("Despertador con música", "Music alarm"), fontWeight = FontWeight.Bold, color = settingsTextColor())
                    Text(
                        getLocalized("Suena tu música, subiendo poco a poco. Se apaga o pospone desde su pantalla", "Wakes you with your music, fading in. Stop or snooze from its screen"),
                        fontSize = 12.sp, color = settingsTextMutedColor()
                    )
                }
                Switch(checked = config.enabled, onCheckedChange = { update(config.copy(enabled = it)) })
            }
            if (!config.enabled) return@Column

            TextButton(onClick = {
                TimePickerDialog(context, { _, h, m -> update(config.copy(hour = h, minute = m)) }, config.hour, config.minute, true).show()
            }) {
                Text("%02d:%02d".format(config.hour, config.minute), fontSize = 36.sp, fontWeight = FontWeight.Black)
            }

            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    Calendar.MONDAY to getLocalized("Lu", "Mo"), Calendar.TUESDAY to getLocalized("Ma", "Tu"),
                    Calendar.WEDNESDAY to getLocalized("Mi", "We"), Calendar.THURSDAY to getLocalized("Ju", "Th"),
                    Calendar.FRIDAY to getLocalized("Vi", "Fr"), Calendar.SATURDAY to getLocalized("Sá", "Sa"),
                    Calendar.SUNDAY to getLocalized("Do", "Su")
                ).forEach { (day, label) ->
                    FilterChip(
                        selected = day in config.days,
                        onClick = { update(config.copy(days = if (day in config.days) config.days - day else config.days + day)) },
                        label = { Text(label) }
                    )
                }
            }
            if (config.days.isEmpty()) {
                Text(getLocalized("Sin días: suena una sola vez", "No days: rings once"), fontSize = 12.sp, color = settingsTextMutedColor())
            }

            Text(getLocalized("Qué suena", "What plays"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = settingsTextColor())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf<String?>(null) + playlists.sorted()).forEach { name ->
                    FilterChip(
                        selected = config.playlist == name,
                        onClick = { update(config.copy(playlist = name)) },
                        label = { Text(name ?: getLocalized("Toda la biblioteca", "Whole library")) }
                    )
                }
            }

            Text(getLocalized("Volumen final", "Final volume"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = settingsTextColor())
            var volume by remember { mutableFloatStateOf(config.volume) }
            Slider(value = volume, onValueChange = { volume = it }, onValueChangeFinished = { update(config.copy(volume = volume)) }, valueRange = 0.1f..1f)
        }
    }
}
