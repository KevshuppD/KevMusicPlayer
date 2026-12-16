package com.kevshupp.kevmusicplayer.data.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevshupp.kevmusicplayer.playback.PlaybackService
import com.kevshupp.kevmusicplayer.ui.theme.KevMusicPlayerTheme
import com.kevshupp.kevmusicplayer.ui.theme.px
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pantalla y aviso de la alarma que está sonando: apagar o posponer. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val es = Locale.getDefault().language == "es"
        setContent {
            val on by ringing.collectAsState()
            LaunchedEffect(on) { if (!on) finish() }
            KevMusicPlayerTheme {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(px(Icons.Rounded.Alarm), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(72.dp))
                    Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), fontSize = 64.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(48.dp))
                    Button(onClick = { send(ACTION_STOP) }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                        Text(if (es) "Apagar" else "Stop", fontSize = 22.sp)
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = { send(ACTION_SNOOZE) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        Text(if (es) "Posponer 10 min" else "Snooze 10 min", fontSize = 16.sp)
                    }
                }
            }
        }
    }

    private fun send(action: String) {
        startService(Intent(this, PlaybackService::class.java).setAction(action))
        finish()
    }

    companion object {
        const val ACTION_STOP = "com.kevshupp.kevmusicplayer.ALARM_STOP"
        const val ACTION_SNOOZE = "com.kevshupp.kevmusicplayer.ALARM_SNOOZE"
        private const val CHANNEL = "alarm_channel"
        private const val NOTIFICATION_ID = 2001

        /** Lo pone el servicio; la pantalla se cierra sola al dejar de sonar (p. ej. pausado desde otro sitio). */
        val ringing = MutableStateFlow(false)

        fun show(context: Context) {
            ringing.value = true
            val manager = context.getSystemService(NotificationManager::class.java)
            // Sin sonido propio: lo que suena es la música
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Despertador", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) }
            )
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val screen = PendingIntent.getActivity(context, 0, Intent(context, AlarmActivity::class.java), flags)
            fun action(code: Int, name: String, label: String) = Notification.Action.Builder(
                null, label, PendingIntent.getService(context, code, Intent(context, PlaybackService::class.java).setAction(name), flags)
            ).build()
            val es = Locale.getDefault().language == "es"
            manager.notify(
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
                    .setContentTitle(if (es) "Despertador" else "Alarm")
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setOngoing(true)
                    .setContentIntent(screen)
                    .setFullScreenIntent(screen, true)
                    .addAction(action(1, ACTION_STOP, if (es) "Apagar" else "Stop"))
                    .addAction(action(2, ACTION_SNOOZE, if (es) "Posponer 10 min" else "Snooze 10 min"))
                    .build()
            )
        }

        fun dismiss(context: Context) {
            ringing.value = false
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }
}
