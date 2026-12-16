package com.kevshupp.kevmusicplayer.data.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kevshupp.kevmusicplayer.MainActivity
import com.kevshupp.kevmusicplayer.data.TelemetryLogger
import com.kevshupp.kevmusicplayer.playback.PlaybackService
import java.util.Calendar

/** Despertador con música: una alarma del sistema que hace sonar una lista (o toda la biblioteca) en aleatorio. */
object MusicAlarm {
    const val ACTION_RING = "com.kevshupp.kevmusicplayer.ALARM_RING"
    /** Repetición tras posponer: suena aunque la alarma fuera de una sola vez y ya esté apagada. */
    const val ACTION_SNOOZED = "com.kevshupp.kevmusicplayer.ALARM_SNOOZED"
    private const val PREFS = "alarm_prefs"

    data class Config(
        val enabled: Boolean = false,
        val hour: Int = 7,
        val minute: Int = 0,
        /** Días como `Calendar.DAY_OF_WEEK` (1 = domingo); vacío = solo una vez. */
        val days: Set<Int> = emptySet(),
        /** null = toda la biblioteca. */
        val playlist: String? = null,
        /** Volumen final, de 0 a 1 sobre el volumen de alarma del teléfono. */
        val volume: Float = 0.7f
    )

    fun load(context: Context): Config {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Config(
            enabled = p.getBoolean("enabled", false),
            hour = p.getInt("hour", 7),
            minute = p.getInt("minute", 0),
            days = p.getString("days", "").orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet(),
            playlist = p.getString("playlist", null),
            volume = p.getFloat("volume", 0.7f)
        )
    }

    fun save(context: Context, config: Config) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", config.enabled)
            .putInt("hour", config.hour).putInt("minute", config.minute)
            .putString("days", config.days.joinToString(","))
            .putString("playlist", config.playlist)
            .putFloat("volume", config.volume)
            .apply()
        schedule(context)
    }

    /** Próxima vez que debe sonar, estrictamente después de [now]. */
    fun nextTrigger(config: Config, now: Long = System.currentTimeMillis()): Long {
        val time = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, config.hour)
            set(Calendar.MINUTE, config.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        while (time.timeInMillis <= now || (config.days.isNotEmpty() && time.get(Calendar.DAY_OF_WEEK) !in config.days)) {
            time.add(Calendar.DAY_OF_MONTH, 1)
        }
        return time.timeInMillis
    }

    fun snooze(context: Context, minutes: Int = 10) {
        val app = context.applicationContext
        val ring = PendingIntent.getBroadcast(
            app, 1, Intent(app, MusicAlarmReceiver::class.java).setAction(ACTION_SNOOZED),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            app.getSystemService(AlarmManager::class.java)
                .setAlarmClock(AlarmManager.AlarmClockInfo(System.currentTimeMillis() + minutes * 60_000L, open), ring)
        } catch (e: SecurityException) {
            TelemetryLogger.logError(app, "Alarm", "No se pudo posponer", e)
        }
    }

    fun schedule(context: Context) {
        val app = context.applicationContext
        val manager = app.getSystemService(AlarmManager::class.java)
        val ring = PendingIntent.getBroadcast(
            app, 0, Intent(app, MusicAlarmReceiver::class.java).setAction(ACTION_RING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val config = load(app)
        if (!config.enabled) return manager.cancel(ring)
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.setAlarmClock(AlarmManager.AlarmClockInfo(nextTrigger(config), open), ring)
        } catch (e: SecurityException) {
            TelemetryLogger.logError(app, "Alarm", "Sin permiso de alarmas exactas", e)
        }
    }
}

/** Suena la alarma, y la vuelve a programar tras reiniciar el teléfono o actualizar la app. */
class MusicAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val snoozed = intent.action == MusicAlarm.ACTION_SNOOZED
        if (!snoozed && intent.action != MusicAlarm.ACTION_RING) return MusicAlarm.schedule(context)
        val config = MusicAlarm.load(context)
        if (!snoozed && !config.enabled) return
        try {
            context.startForegroundService(Intent(context, PlaybackService::class.java).setAction(MusicAlarm.ACTION_RING))
        } catch (e: Exception) {
            TelemetryLogger.logError(context, "Alarm", "No se pudo iniciar la reproducción", e)
        }
        if (snoozed) return
        // Sin días elegidos suena una sola vez
        if (config.days.isEmpty()) MusicAlarm.save(context, config.copy(enabled = false)) else MusicAlarm.schedule(context)
    }
}
