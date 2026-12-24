package com.kevshupp.kevmusicplayer.data

import java.nio.ByteBuffer
import java.nio.charset.Charset

/**
 * Android indexa mal algunas etiquetas (p. ej. UTF-16BE con un BOM de sobra): el título queda como sus bytes UTF-8
 * leídos como Windows-1252 ("ï»¿Youâ€™re" en vez de "You’re"). Se corrige al leer; el archivo no se toca.
 */
object TagText {
    private val windows1252 = Charset.forName("windows-1252")

    fun repair(text: String): String {
        // Solo con huellas inequívocas: un "Ã" suelto puede ser un nombre de verdad
        if ("ï»¿" !in text && "â€" !in text) return text.removePrefix("\uFEFF")
        return runCatching {
            // Estrictos: si algo no encaja se deja como estaba
            val bytes = windows1252.newEncoder().encode(java.nio.CharBuffer.wrap(text))
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.array(), 0, bytes.limit())).toString().removePrefix("\uFEFF")
        }.getOrDefault(text)
    }
}
