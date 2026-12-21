package com.kevshupp.kevmusicplayer.data

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kevshupp.kevmusicplayer.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Registro de las tareas largas (Normalizar, organizar archivos, integridad, descargas de Telegram, recuperar canciones…).
 * Mientras haya alguna, [BackgroundTasksService] se mantiene en primer plano y muestra su avance en una notificación;
 * con la app cerrada, el proceso sigue vivo y el trabajo continúa. Al terminar deja un resumen.
 *
 * - [progress] crea o actualiza una tarea (`total` = 0: sin porcentaje). [finish] la quita y, si trae resumen, lo publica.
 * - [scope] es de la aplicación (no del ViewModel): lo que corre aquí no se cancela al cerrar la pantalla.
 */
object BackgroundTasks {
    class Task(val id: String, val title: String, val detail: String, val done: Int, val total: Int, val stop: (() -> Unit)?)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var app: Application? = null
    private val _tasks = MutableStateFlow<Map<String, Task>>(emptyMap())
    val tasks: StateFlow<Map<String, Task>> = _tasks

    const val CHANNEL = "background_tasks"

    fun init(application: Application) { app = application }

    fun t(es: String, en: String) = if (Locale.getDefault().language == "es") es else en

    fun progress(id: String, title: String, done: Int, total: Int, detail: String = "", stop: (() -> Unit)? = null) {
        val context = app ?: return
        val wasEmpty = _tasks.value.isEmpty()
        _tasks.update { it + (id to Task(id, title, detail, done, total, stop ?: it[id]?.stop)) }
        if (wasEmpty) {
            try { ContextCompat.startForegroundService(context, Intent(context, BackgroundTasksService::class.java)) }
            catch (e: Exception) { TelemetryLogger.logError(context, "BackgroundTasks", "No se pudo iniciar el servicio: ${e.message}", e) }
        }
    }

    /** Quita la tarea; con [summary] publica una notificación final que se puede descartar. */
    fun finish(id: String, summary: String? = null, title: String? = null, openTool: String? = null) {
        val context = app ?: return
        val old = _tasks.value[id]
        _tasks.update { it - id }
        val text = summary ?: return
        val name = title ?: old?.title ?: return
        // Con [openTool], tocar el aviso abre Ajustes con ese diálogo para seguir donde quedó (resultados ya guardados)
        val intent = if (openTool != null) MainActivity.openToolIntent(context, openTool) else Intent(context, MainActivity::class.java)
        val open = PendingIntent.getActivity(context, 100 + (openTool?.hashCode()?.and(0xff) ?: 0), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(iconFor(id)).setContentTitle(name).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open).build()
        runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(3000 + (id.hashCode() and 0xff), n) }
    }

    /** Icono de la notificación según la tarea: buscar, descargar, normalizar, mover archivos, verificar, borrar… */
    fun iconFor(id: String): Int = when (id) {
        "covers_scan", "recovery" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_search
        "covers_dl", "telegram" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_download
        "normalize" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_sync
        "organize", "migrate", "rename", "deepscan" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_folder
        "integrity" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_shield
        "covers_del", "nomedia", "lyrics_del" -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_delete
        else -> com.kevshupp.kevmusicplayer.R.drawable.ic_task_sync
    }

    fun stop(id: String) { _tasks.value[id]?.stop?.invoke() }

    fun ensureChannel(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL, t("Tareas en segundo plano", "Background tasks"), NotificationManager.IMPORTANCE_LOW))
    }
}
