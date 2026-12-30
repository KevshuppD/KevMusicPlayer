package com.kevshupp.kevmusicplayer.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context

/** Anota en el log de diagnóstico por qué cerró Android la app desde la última vez que se abrió. */
object ProcessExitLog {
    private const val KEY_LAST = "last_exit_logged"

    fun record(context: Context) {
        try {
            val prefs = context.getSharedPreferences("metrics_prefs", Context.MODE_PRIVATE)
            val last = prefs.getLong(KEY_LAST, 0L)
            val exits = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .filter { it.timestamp > last }
            if (exits.isEmpty()) return
            val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            exits.sortedBy { it.timestamp }.forEach {
                TelemetryLogger.logInfo(
                    context, "ProcessExit",
                    "${format.format(java.util.Date(it.timestamp))} ${reasonName(it.reason)}, importance=${it.importance}, " +
                        "status=${it.status}, rss=${it.rss / 1024} MB, ${it.description.orEmpty()}"
                )
            }
            prefs.edit().putLong(KEY_LAST, exits.maxOf { it.timestamp }).apply()
        } catch (e: Exception) {
            TelemetryLogger.logWarn(context, "ProcessExit", "No se pudo leer el historial de cierres: ${e.message}")
        }
    }

    // El límite de memoria de Android 17 llega como OTHER con "MemoryLimiter" en la descripción (motivo 17 desde 37.2)
    private fun reasonName(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        17 -> "MEMORY_LIMITER"
        else -> "REASON_$reason"
    }
}
