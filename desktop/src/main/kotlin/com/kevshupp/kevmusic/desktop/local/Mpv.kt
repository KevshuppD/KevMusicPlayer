package com.kevshupp.kevmusic.desktop.local

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.StringArray

/**
 * Motor de audio del modo local: libmpv (`libmpv.so.2`, viene con Linux Mint y se declara como dependencia del .deb)
 * por JNA, sin ventana de video. Reproduce un archivo a la vez; la cola la lleva [LocalPlayer].
 * Los eventos (fin de pista, posición, pausa) llegan por un hilo propio que llama a [listener].
 */
class Mpv private constructor(private val lib: LibMpv, private val ctx: Pointer) {
    interface Listener {
        fun onPosition(seconds: Double)
        fun onDuration(seconds: Double)
        fun onPause(paused: Boolean)
        /** La pista terminó sola (no por cambiarla). */
        fun onEndOfFile()
        fun onError(message: String)
    }

    @Volatile var listener: Listener? = null
    @Volatile private var closed = false

    private interface LibMpv : Library {
        fun mpv_create(): Pointer?
        fun mpv_initialize(ctx: Pointer): Int
        fun mpv_set_option_string(ctx: Pointer, name: String, value: String): Int
        fun mpv_set_property_string(ctx: Pointer, name: String, value: String): Int
        fun mpv_command(ctx: Pointer, args: StringArray): Int
        fun mpv_observe_property(ctx: Pointer, userdata: Long, name: String, format: Int): Int
        fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer
        fun mpv_terminate_destroy(ctx: Pointer)
        fun mpv_error_string(error: Int): String
        fun mpv_get_property_string(ctx: com.sun.jna.Pointer, name: String): com.sun.jna.Pointer?
        fun mpv_free(data: com.sun.jna.Pointer)
    }

    private interface LibC : Library {
        fun setlocale(category: Int, locale: String): String?
        fun setenv(name: String, value: String, overwrite: Int): Int
    }

    fun load(path: String, startPaused: Boolean = false) {
        set("pause", if (startPaused) "yes" else "no")
        command("loadfile", path, "replace")
    }

    fun stop() = command("stop")

    /** Ecualizador de 5 bandas (las de la app), refuerzo de graves, sonido envolvente y normalización ReplayGain. */
    fun applyEffects() {
        val s = com.kevshupp.kevmusic.desktop.Settings
        set("replaygain", if (s.normalizeVolume) "track" else "no")
        val filters = mutableListOf<String>()
        if (s.eqEnabled) EQ_BANDS.forEachIndexed { i, f ->
            val gain = s.eqBands.getOrElse(i) { 0 }
            if (gain != 0) filters += "equalizer=f=$f:width_type=o:width=2:g=$gain"
        }
        if (s.bassBoost > 0) filters += "bass=g=${s.bassBoost}:f=100"
        val boosts = filters.isNotEmpty()
        if (s.surround) filters += "extrastereo=m=1.6"
        // Sin esto las ganancias positivas saturan
        if (boosts || s.surround) filters += "alimiter=limit=0.95:level=false"
        set("af", if (filters.isEmpty()) "" else "lavfi=[${filters.joinToString(",")}]")
    }
    /** El valor actual, no el del último aviso (que puede llegar tarde). */
    fun isPaused(): Boolean {
        val p = lib.mpv_get_property_string(ctx, "pause") ?: return false
        return try { p.getString(0) == "yes" } finally { lib.mpv_free(p) }
    }

    fun setPaused(paused: Boolean) = set("pause", if (paused) "yes" else "no")
    fun seek(seconds: Double) = command("seek", "%.3f".format(java.util.Locale.ROOT, seconds), "absolute")
    fun setVolume(percent: Int) = set("volume", percent.coerceIn(0, 100).toString())

    private fun set(name: String, value: String) {
        if (closed) return
        val r = lib.mpv_set_property_string(ctx, name, value)
        if (r < 0) listener?.onError("mpv $name: ${lib.mpv_error_string(r)}")
    }

    private fun command(vararg args: String) {
        if (closed) return
        val r = lib.mpv_command(ctx, StringArray(arrayOf(*args, null)))
        if (r < 0) listener?.onError("mpv ${args.first()}: ${lib.mpv_error_string(r)}")
    }

    fun close() {
        if (closed) return
        closed = true
        lib.mpv_terminate_destroy(ctx)
    }

    private fun eventLoop() {
        while (!closed) {
            val ev = lib.mpv_wait_event(ctx, 1.0)
            if (closed) break
            // struct mpv_event { int event_id; int error; uint64_t reply_userdata; void *data; }
            when (ev.getInt(0)) {
                EVENT_SHUTDOWN -> break
                EVENT_END_FILE -> {
                    // struct mpv_event_end_file { int reason; int error; ... }
                    val data = ev.getPointer(16) ?: continue
                    when (data.getInt(0)) {
                        END_EOF -> listener?.onEndOfFile()
                        END_ERROR -> {
                            listener?.onError("No se pudo reproducir: ${lib.mpv_error_string(data.getInt(4))}")
                            listener?.onEndOfFile()
                        }
                    }
                }
                EVENT_PROPERTY_CHANGE -> {
                    // struct mpv_event_property { const char *name; mpv_format format; void *data; }
                    val prop = ev.getPointer(16) ?: continue
                    val format = prop.getInt(Native.POINTER_SIZE.toLong())
                    val value = prop.getPointer(Native.POINTER_SIZE.toLong() * 2) ?: continue
                    when (ev.getLong(8)) {
                        OBS_TIME -> if (format == FORMAT_DOUBLE) listener?.onPosition(value.getDouble(0))
                        OBS_DURATION -> if (format == FORMAT_DOUBLE) listener?.onDuration(value.getDouble(0))
                        OBS_PAUSE -> if (format == FORMAT_FLAG) listener?.onPause(value.getInt(0) != 0)
                    }
                }
            }
        }
    }

    companion object {
        /** Frecuencias centrales del ecualizador de Android, en Hz. */
        val EQ_BANDS = listOf(60, 230, 910, 3600, 14000)

        private const val EVENT_SHUTDOWN = 1
        private const val EVENT_END_FILE = 7
        private const val EVENT_PROPERTY_CHANGE = 22
        private const val END_EOF = 0
        private const val END_ERROR = 4
        private const val FORMAT_FLAG = 3
        private const val FORMAT_DOUBLE = 5
        private const val OBS_TIME = 1L
        private const val OBS_DURATION = 2L
        private const val OBS_PAUSE = 3L
        private const val LC_NUMERIC = 1

        /** El motivo si no se pudo crear (sin libmpv), para mostrarlo en la interfaz. */
        @Volatile var unavailableReason: String? = null
            private set

        @Volatile private var localeFixed = false

        /**
         * libmpv se niega a arrancar si LC_NUMERIC no es "C" (la JVM pone el del sistema: es_CL usa coma decimal).
         * Se llama **una vez al principio de `main()`**, antes de que corra ningún hilo nativo: `setlocale` no es
         * seguro con otros hilos usando el locale, y llamarlo al crear mpv mientras TDLib abría su base
         * cerraba la app (SIGSEGV en `std::ostream::_M_insert<double>` de libstdc++, 10/11/2026).
         */
        fun fixNumericLocale() {
            if (localeFixed || com.kevshupp.kevmusic.desktop.Platform.isWindows) return
            localeFixed = true
            // El toolkit X11 de AWT hace setlocale(LC_ALL, "") al iniciarse y deshacía el cambio
            // ("Non-C locale detected" y mpv no arrancaba): se inicia antes, aquí, en el hilo principal.
            runCatching {
                val libc = Native.load("c", LibC::class.java)
                // GTK/AWT vuelven a llamar a setlocale(LC_ALL, "") más tarde: con LC_NUMERIC=C en el
                // entorno ese "" sigue dando "C" para los números (antes de que haya otros hilos).
                libc.setenv("LC_NUMERIC", "C", 1)
                if (!java.awt.GraphicsEnvironment.isHeadless()) {
                    val tk = java.awt.Toolkit.getDefaultToolkit()
                    // AWT carga GTK solo cuando algo lo pide (selector de carpetas, iconos, Swing) y gtk_init hace
                    // setlocale(LC_ALL, ""): si eso pasaba con TDLib formateando un número en otro hilo, la app se
                    // cerraba (SIGSEGV en std::ostream::_M_insert<double>, 11/11/2026). Pedir un icono de GTK lo
                    // carga ya, aquí, con un solo hilo.
                    runCatching { tk.getDesktopProperty("gtk.icon.gtk-ok.4.ltr") }
                }
                libc.setlocale(LC_NUMERIC, "C")
            }
        }

        /** Variable de entorno para las bibliotecas nativas que se carguen después (no sobrescribe la del usuario). */
        fun setNativeEnv(name: String, value: String): Boolean =
            runCatching { Native.load("c", LibC::class.java).setenv(name, value, 0) == 0 }.getOrDefault(false)

        fun create(): Mpv? = runCatching {
            fixNumericLocale()
            val lib = loadLib()
            val ctx = lib.mpv_create() ?: error("mpv_create devolvió null")
            listOf(
                "vid" to "no", "video" to "no", "audio-display" to "no", "terminal" to "no", "config" to "no",
                "input-default-bindings" to "no", "idle" to "yes", "gapless-audio" to "weak",
                "audio-client-name" to "KevMusic Desktop", "replaygain" to "track"
            ).forEach { (k, v) -> lib.mpv_set_option_string(ctx, k, v) }
            val init = lib.mpv_initialize(ctx)
            if (init < 0) error("mpv_initialize: ${lib.mpv_error_string(init)}")
            lib.mpv_observe_property(ctx, OBS_TIME, "time-pos", FORMAT_DOUBLE)
            lib.mpv_observe_property(ctx, OBS_DURATION, "duration", FORMAT_DOUBLE)
            lib.mpv_observe_property(ctx, OBS_PAUSE, "pause", FORMAT_FLAG)
            Mpv(lib, ctx).also { mpv ->
                Thread(mpv::eventLoop, "mpv-events").apply { isDaemon = true }.start()
                unavailableReason = null
            }
        }.onFailure {
            unavailableReason = if (it is UnsatisfiedLinkError)
                if (com.kevshupp.kevmusic.desktop.Platform.isWindows) "Falta libmpv-2.dll. Vuelve a instalar KevMusic Desktop."
                else "Falta libmpv. Instálala con: sudo apt install libmpv2"
            else "No se pudo iniciar el audio: ${it.message}"
        }.getOrNull()

        private fun loadLib(): LibMpv {
            // En Windows la DLL viene dentro del paquete (recursos de la app); si no está, se busca en el sistema
            val bundled = System.getProperty("compose.application.resources.dir")
                ?.let { java.io.File(it, "libmpv-2.dll") }?.takeIf { it.isFile }?.absolutePath
            val names = if (com.kevshupp.kevmusic.desktop.Platform.isWindows) listOfNotNull(bundled, "libmpv-2", "mpv-2", "mpv")
            else listOf("mpv", "libmpv.so.2", "libmpv.so.1")
            var last: Throwable? = null
            for (n in names) {
                try { return Native.load(n, LibMpv::class.java) } catch (e: UnsatisfiedLinkError) { last = e }
            }
            throw last ?: UnsatisfiedLinkError("libmpv")
        }
    }
}
