package com.kevshupp.kevmusic.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File

/** Preferencias del PC (~/.config/kevmusic-desktop/settings.json), como estado de Compose. */
object Settings {
    /** Igual que el teléfono. */
    const val THEME_PHONE = "phone"

    private val file = File(Config.dir, "settings.json")

    var theme by mutableStateOf(THEME_PHONE)
    var showTranslation by mutableStateOf(true)
    /** 0 pequeña, 1 normal, 2 grande. */
    var lyricsSize by mutableStateOf(1)
    var autoCheckUpdates by mutableStateOf(true)
    /** Carátulas grandes en cuadrículas e Inicio: más nítidas, más trabajo para la gráfica. */
    var hdGridArt by mutableStateOf(false)
    /** Botón X de la ventana: [CLOSE_EXIT], [CLOSE_MINIMIZE] o [CLOSE_TRAY] (seguir en la bandeja del sistema). */
    var closeAction by mutableStateOf(CLOSE_EXIT)
    const val CLOSE_EXIT = "exit"
    const val CLOSE_MINIMIZE = "minimize"
    const val CLOSE_TRAY = "tray"
    /** Cómo dibuja Skiko la ventana: [RENDER_AUTO], [RENDER_HARDWARE] (OpenGL / Direct3D) o [RENDER_SOFTWARE]. Se aplica al abrir. */
    var renderer by mutableStateOf(RENDER_AUTO)
    const val RENDER_AUTO = "auto"
    const val RENDER_HARDWARE = "hardware"
    const val RENDER_SOFTWARE = "software"

    /** Abrir oculta en la bandeja al iniciar sesión (ver [Autostart]); obliga a [CLOSE_TRAY]. */
    var startWithSystem by mutableStateOf(false)

    /** Modo local: el audio suena en este PC con la música de [localFolders] (si no, en el teléfono). */
    var playOnPc by mutableStateOf(false)
    /** @usuario del bot de Telegram del PC; vacío = el del teléfono. */
    var telegramBot by mutableStateOf("")
    /** Fuentes del bajo demanda del PC (canciones del teléfono que el PC no tiene). */
    var odTelegram by mutableStateOf(true)
    var odYoutube by mutableStateOf(true)
    /** Carpetas de música del PC para el modo local; vacía = la carpeta de música del usuario. */
    var localFolders by mutableStateOf<List<String>>(emptyList())

    /** Audio de "Este PC" (ver [com.kevshupp.kevmusic.desktop.local.Mpv.applyEffects]). Ganancias en dB. */
    var eqEnabled by mutableStateOf(false)
    var eqBands by mutableStateOf(listOf(0, 0, 0, 0, 0))
    var bassBoost by mutableStateOf(0)
    var surround by mutableStateOf(false)
    var normalizeVolume by mutableStateOf(true)

    /** Contador de cuadros por segundo de Skiko en una esquina de la ventana (para medir la fluidez). */
    var showFps by mutableStateOf(false)

    /** Antes de crear la ventana: Skiko lee `skiko.renderApi` y `skiko.fps.enabled` una sola vez. */
    fun applyRenderer() {
        if (showFps) System.setProperty("skiko.fps.enabled", "true")
        when (renderer) {
            RENDER_HARDWARE -> System.setProperty("skiko.renderApi", if (Platform.isWindows) "DIRECT3D" else "OPENGL")
            RENDER_SOFTWARE -> System.setProperty("skiko.renderApi", "SOFTWARE_FAST")
        }
        if (renderer != RENDER_SOFTWARE) syncWithGpu()
    }

    /**
     * Linux: Skiko, además de sincronizar con la pantalla, frena los cuadros con un temporizador impreciso: en un
     * monitor de 100 Hz salían a 66 fps (15,3 ms en vez de 10) y el desplazamiento iba a tirones (medido el
     * 24/12/2026). Se apaga ese freno y la sincronía la impone Mesa (`vblank_mode=3`): 100 fps fijos. Con el
     * controlador de NVIDIA, que no lee esa variable, se deja como estaba: sin ella dibujaría sin tope.
     */
    private fun syncWithGpu() {
        if (Platform.isWindows || File("/sys/module/nvidia").exists()) return
        if (com.kevshupp.kevmusic.desktop.local.Mpv.setNativeEnv("vblank_mode", "3")) {
            System.setProperty("skiko.vsync.enabled", "false")
        }
    }

    fun load() {
        runCatching {
            val j = JSONObject(file.readText())
            theme = j.optString("theme", THEME_PHONE)
            showTranslation = j.optBoolean("showTranslation", true)
            lyricsSize = j.optInt("lyricsSize", 1).coerceIn(0, 2)
            autoCheckUpdates = j.optBoolean("autoCheckUpdates", true)
            hdGridArt = j.optBoolean("hdGridArt", false)
            closeAction = j.optString("closeAction", CLOSE_EXIT).takeIf { it in setOf(CLOSE_EXIT, CLOSE_MINIMIZE, CLOSE_TRAY) } ?: CLOSE_EXIT
            showFps = j.optBoolean("showFps", false)
            startWithSystem = j.optBoolean("startWithSystem", false)
            playOnPc = j.optBoolean("playOnPc", false)
            telegramBot = j.optString("telegramBot", "")
            odTelegram = j.optBoolean("odTelegram", true)
            odYoutube = j.optBoolean("odYoutube", true)
            localFolders = j.optJSONArray("localFolders")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            eqEnabled = j.optBoolean("eqEnabled", false)
            eqBands = j.optJSONArray("eqBands")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: listOf(0, 0, 0, 0, 0)
            bassBoost = j.optInt("bassBoost", 0).coerceIn(0, 12)
            surround = j.optBoolean("surround", false)
            normalizeVolume = j.optBoolean("normalizeVolume", true)
            renderer = j.optString("renderer", RENDER_AUTO).takeIf { it in setOf(RENDER_AUTO, RENDER_HARDWARE, RENDER_SOFTWARE) } ?: RENDER_AUTO
        }
    }

    fun save() {
        runCatching {
            Config.dir.mkdirs()
            file.writeText(
                JSONObject().put("theme", theme).put("showTranslation", showTranslation).put("lyricsSize", lyricsSize)
                    .put("autoCheckUpdates", autoCheckUpdates).put("hdGridArt", hdGridArt).put("closeAction", closeAction)
                    .put("renderer", renderer).put("showFps", showFps).put("startWithSystem", startWithSystem)
                    .put("playOnPc", playOnPc).put("telegramBot", telegramBot).put("odTelegram", odTelegram).put("odYoutube", odYoutube).put("eqEnabled", eqEnabled).put("eqBands", org.json.JSONArray(eqBands)).put("bassBoost", bassBoost).put("surround", surround).put("normalizeVolume", normalizeVolume).put("localFolders", org.json.JSONArray(localFolders)).toString(2)
            )
        }
    }
}
