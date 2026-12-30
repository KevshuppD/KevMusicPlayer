package com.kevshupp.kevmusicplayer.data

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.kevshupp.kevmusicplayer.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Notificación en primer plano de [BackgroundTasks]: una tarea muestra su barra; varias, un resumen. */
class BackgroundTasksService : Service() {
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        BackgroundTasks.ensureChannel(this)
        if (intent?.action == ACTION_STOP) {
            intent.getStringExtra("id")?.let { BackgroundTasks.stop(it) }
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        val first = build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, first)
        job = BackgroundTasks.scope.launch {
            var last = 0L
            BackgroundTasks.tasks.collect { tasks ->
                if (tasks.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                val now = System.currentTimeMillis()
                // Android descarta las actualizaciones demasiado seguidas
                if (now - last >= 700) {
                    last = now
                    (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build())
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ limita `dataSync` a 6 h cada 24 h en segundo plano; si el servicio no se detiene al avisar,
     * el sistema cierra la app con error. Las tareas siguen mientras viva el proceso, sin notificación.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        TelemetryLogger.logWarn(this, "BackgroundTasks", "Android agotó el tiempo de dataSync: se quita la notificación de tareas")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }

    private fun build(): Notification {
        val tasks = BackgroundTasks.tasks.value.values.toList()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(this, BackgroundTasks.CHANNEL)
            .setSmallIcon(if (tasks.size == 1) BackgroundTasks.iconFor(tasks[0].id) else BackgroundTasks.iconFor("")).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
        fun line(t: BackgroundTasks.Task) = if (t.total > 0) "${t.title} ${t.done}/${t.total}" else t.title
        when {
            tasks.isEmpty() -> b.setContentTitle(BackgroundTasks.t("Trabajando en segundo plano", "Working in the background"))
            tasks.size == 1 -> {
                val t = tasks[0]
                b.setContentTitle(t.title)
                    .setContentText(if (t.total > 0) "${t.done} / ${t.total}" + if (t.detail.isNotBlank()) " · ${t.detail}" else "" else t.detail.ifBlank { BackgroundTasks.t("En curso…", "In progress…") })
                if (t.total > 0) b.setProgress(t.total, t.done.coerceAtMost(t.total), false) else b.setProgress(0, 0, true)
                if (t.stop != null) b.addAction(0, BackgroundTasks.t("Detener", "Stop"),
                    PendingIntent.getService(this, 1, Intent(this, BackgroundTasksService::class.java).setAction(ACTION_STOP).putExtra("id", t.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            else -> {
                b.setContentTitle(BackgroundTasks.t("${tasks.size} tareas en segundo plano", "${tasks.size} background tasks"))
                    .setContentText(tasks.joinToString(" · ") { line(it) })
                    .setStyle(NotificationCompat.InboxStyle().also { s -> tasks.forEach { s.addLine(line(it)) } })
                    .setProgress(0, 0, true)
            }
        }
        return b.build()
    }

    private companion object {
        const val ID = 1010
        const val ACTION_STOP = "stop"
    }
}
