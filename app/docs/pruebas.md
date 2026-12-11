# Pruebas en el teléfono y medición (complemento de `app.md`)

> Cómo verificar cambios de la app con adb sin tocar la release del usuario. Medido el 11/12/2026 en el moto g35 (Android 15).

## Reglas
- **La release (`com.kevshupp.kevmusicplayer`) es la del uso diario:** no desinstalarla, no `pm clear`, no pasarle `connectedAndroidTest`. Todo se prueba con la debug (`com.kevshupp.kevmusicplayer.debug`, firma `shared.keystore`, se instala con `adb install -r` sin perder datos).
- **Variantes:** `installDebug` (depurable: `run-as` lee `files/telemetry_errors.log`) · `installBenchmarkRelease` (minificada, mismo paquete que la debug: para medir rendimiento real; **no** es depurable). Al terminar, `installDebug` para volver a la normal (con tuerca).
- **Pantalla encendida:** `adb shell input keyevent KEYCODE_WAKEUP`; el gestor de energía mata el proceso con la pantalla apagada. Un teclado abierto se come los toques: cerrarlo con atrás antes de tocar otras zonas.
- **No elegir cuentas por el usuario:** el onboarding de la debug abre el selector de cuentas de Google; eso lo toca el dueño. Atrás desde allí puede dejar a la vista otra app: no leer ni tocar su contenido.
- **Coordenadas (1080×2400):** pestaña Biblioteca ≈ (800, 2205), Inicio ≈ (300, 2205); filas de pestañas de la biblioteca en y ≈ 603. El orden de pestañas **difiere entre release y debug** (depende de los ajustes): mirar antes con una captura.

## Medir fluidez
1. `adb shell dumpsys gfxinfo <pkg> reset`, hacer la acción, `adb shell dumpsys gfxinfo <pkg>` (cuadros totales, "Janky frames", percentiles).
2. Para ver qué fase falla: `dumpsys gfxinfo <pkg> framestats`. Columnas (base 1 en awk): 3 IntendedVsync, 6 HandleInputStart, 7 AnimationStart, 8 PerformTraversalsStart, 9 DrawStart, 13 SyncQueued, 14 SyncStart, 15 IssueDrawCommandsStart, 16 SwapBuffers, 17 FrameCompleted. Total = 17−3; "recomposición de Compose" = 8−7 (fase de animación).
3. **Comparar con el proceso reiniciado** (`am force-stop` antes de cada pasada): la segunda vuelta en el mismo proceso sale casi sin jank y engaña. Pocos cuadros por acción inflan el porcentaje: mirar el cuadro más lento y el exceso sobre 16,7 ms.
4. Antes/después: guardar el archivo nuevo, `git checkout` del original, `installBenchmarkRelease`, medir, restaurar, volver a instalar, medir.
- **Referencias (benchmarkRelease, 5 rondas × 4 pestañas):** antes del arreglo de pestañas retenidas ~1460 ms de exceso y 11–14 cuadros de más de 50 ms; después ~190 ms y 2–3. Desplazar una lista de 1009 canciones: 0,39 % de cuadros con jank, p99 8 ms.

## Qué pasó cada pausa y cierre
- Pausa sin causa aparente: `dumpsys audio` (peticiones de foco por uid; el de la app es 10370 en este teléfono), `dumpsys bluetooth_manager` (eventos A2DP/AVRCP) y `dumpsys media_session`. Un "Stream stopped" de A2DP es consecuencia de la pausa, no su causa. El log de la app es `filesDir/telemetry_errors.log` (solo la debug lo deja leer).
- Cierres: `dumpsys activity exit-info <pkg>` (`OTHER KILLS BY SYSTEM` suele ser una instalación o el gestor de energía).

## Tests
- **Unitarios (JVM):** `./gradlew :app:testDebugUnitTest` (81 pasan el 11/12/2026; ~3 min en frío). Con `--tests '*Clase*'` para uno solo, y comprobar en `app/build/test-results/` que de verdad corrió (un build de 3 s puede ser "up to date").
- **De dispositivo:** `adb shell am instrument -w -e class com.kevshupp.kevmusicplayer.<Test> com.kevshupp.kevmusicplayer.debug.test/androidx.test.runner.AndroidJUnitRunner`. **Cuidado: "OK" no basta.** `VideoClipSpeedTest` y `AudioWriteSafetyTest` usan `assumeTrue` y salen "OK" en 0,03–0,2 s cuando se saltan (la debug sin permisos o biblioteca no ve canciones de más de 70 s; `AudioWriteSafetyTest` exige `-e testDir <carpeta con varios mp3>`). Mirar `adb logcat -d | grep "assumption failed"`. Para que corran de verdad: completar el onboarding de la debug y copiar varios MP3 a una carpeta de prueba.
