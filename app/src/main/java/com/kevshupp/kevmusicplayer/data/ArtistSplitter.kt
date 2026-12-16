package com.kevshupp.kevmusicplayer.data

import java.text.Normalizer

/**
 * Separa las colaboraciones del campo artista para agrupar la biblioteca por artista real: "Bad Bunny & Jhay
 * Cortez" y "Bad Bunny feat. Drake" cuentan para Bad Bunny (y para el otro), en lugar de ser artistas aparte.
 *
 * - `feat.`, `ft.`, `featuring`, `with` siempre separan (también entre paréntesis: "X (feat. Y)").
 * - `,` `&` `/` `;` ` x ` ` y ` ` and ` solo separan si alguna de las partes ya aparece sola como artista en la
 *   biblioteca: así "Simon & Garfunkel", "Earth, Wind & Fire" o "Los Bunkers y ..." sin canciones sueltas de sus
 *   miembros siguen enteros. También cuenta como conocido quien ya salió separado en otra canción: con
 *   "Bad Bunny, DUKI, Pablo Chill-E" (Bad Bunny tiene canciones solo), "Polima WestCoast, Pablo Chill-E" se separa
 *   aunque ninguno de los dos tenga una canción en solitario.
 *
 * Un grupo con "y"/"&"/"and" en el nombre sigue entero también acompañado: en "Kidd Voodoo, Macha Y El Bloque
 * Depresivo" no salen "Macha" y "El Bloque Depresivo". Ver [bandNames].
 *
 * El nombre que se muestra es el de la canción en solitario si existe (su forma de escribirlo), si no la primera
 * que aparece.
 */
class ArtistSplitter(artistFields: Collection<String>) {
    private val bands: Set<String> = bandNames(artistFields)
    private val soloKeys: Set<String> = knownArtists(artistFields, bands)
    private val displayByKey = HashMap<String, String>()
    // La biblioteca repite mucho el mismo campo: cada uno se separa una sola vez (antes, en cada fila y cuadro)
    private val splitCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    init {
        // Forma de escribir: la del artista en solitario tiene prioridad
        artistFields.forEach { a -> if (a.isNotBlank()) displayByKey.putIfAbsent(key(a), a.trim()) }
    }

    /** Artistas de una canción, en orden (el principal primero). Nunca vacía. */
    fun split(artist: String): List<String> = splitCache.getOrPut(artist) { splitUncached(artist) }

    private fun splitUncached(artist: String): List<String> {
        if (artist.isBlank()) return listOf(artist)
        val parts = mutableListOf<String>()
        // 1. Colaboraciones explícitas
        strong.split(artist.replace(brackets, " ")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { chunk ->
            // 2. Separadores ambiguos, solo si alguna parte es un artista conocido
            val weakParts = weakSplit(chunk, bands)
            if (weakParts.size > 1 && weakParts.any { key(it) in soloKeys }) {
                parts += weakParts
            } else {
                parts += chunk
            }
        }
        return parts.map { display(it) }.distinctBy { key(it) }.ifEmpty { listOf(artist.trim()) }
    }

    /** El artista principal (para abrir su perfil desde el reproductor). */
    fun primary(artist: String): String = split(artist).first()

    /** Igual que [split] pero comparando sin tildes ni mayúsculas. */
    fun matches(artistField: String, name: String): Boolean {
        val k = key(name)
        return split(artistField).any { key(it) == k }
    }

    private fun display(name: String) = displayByKey[key(name)] ?: name

    companion object {
        /** Los que aparecen solos y, por cadena, los que salen separados gracias a ellos (hasta no cambiar). */
        private fun knownArtists(fields: Collection<String>, bands: Set<String>): Set<String> {
            val known = fields.mapTo(HashSet()) { key(it) }
            KnownArtists.all().forEach { known += key(it) }
            val chunks = fields.flatMap { f ->
                strong.split(f.replace(brackets, " ")).map { it.trim() }.filter { it.isNotEmpty() }
                    .also { parts -> if (parts.size > 1) parts.forEach { known += key(it) } }
            }.map { weakSplit(it, bands) }.filter { it.size > 1 }
            var changed = true
            var rounds = 0
            while (changed && rounds++ < 10) {
                changed = false
                for (parts in chunks) {
                    if (parts.any { key(it) in known }) parts.forEach { if (known.add(key(it))) changed = true }
                }
            }
            return known
        }

        /**
         * Nombres que no se parten: los confirmados como un solo artista ([KnownArtists]) y los que están solos en la
         * biblioteca unidos por "y"/"&"/"and" sin que ninguna de sus partes tenga canciones por su cuenta.
         */
        private fun bandNames(fields: Collection<String>): Set<String> {
            val solo = fields.mapTo(HashSet()) { key(it) }
            val confirmed = KnownArtists.all().mapTo(HashSet()) { key(it) }
            val bands = confirmed.filterTo(HashSet()) { weak.containsMatchIn(it) }
            fields.forEach { field ->
                if (!joiner.containsMatchIn(field) || listMarks.containsMatchIn(field) || strong.containsMatchIn(field)) return@forEach
                val parts = weak.split(field).map { key(it) }.filter { it.isNotEmpty() }
                if (parts.none { it in solo } && !parts.all { it in confirmed }) bands += key(field)
            }
            return bands
        }

        /** Parte por los separadores ambiguos, sin cortar los nombres de [bands] (se prueba primero el más largo). */
        private fun weakSplit(chunk: String, bands: Set<String>): List<String> {
            val cuts = weak.findAll(chunk).toList()
            val starts = listOf(0) + cuts.map { it.range.last + 1 }
            val ends = cuts.map { it.range.first } + chunk.length
            val parts = mutableListOf<String>()
            var i = 0
            while (i < starts.size) {
                val j = (ends.lastIndex downTo i + 1).firstOrNull { key(chunk.substring(starts[i], ends[it])) in bands } ?: i
                chunk.substring(starts[i], ends[j]).trim().takeIf { it.isNotEmpty() }?.let { parts += it }
                i = j + 1
            }
            return parts
        }

        private val joiner = Regex("\\s*&\\s*|\\s+(?:y|and)\\s+", RegexOption.IGNORE_CASE)
        private val listMarks = Regex("[,;/]")
        /** El texto podría ser más de un artista (o un grupo con separador en el nombre). */
        fun looksJoined(artist: String): Boolean = strong.containsMatchIn(artist) || weak.containsMatchIn(artist)

        /**
         * Parte [field] con los nombres que Deezer da por separado, en su orden. null si no lo explican entero
         * (queda texto además de separadores), para no perder un artista que Deezer no liste.
         */
        fun splitByNames(field: String, names: List<String>): List<String>? {
            var rest = key(field)
            val used = names.distinctBy { key(it) }.filter { it.isNotBlank() }.sortedByDescending { it.length }.filter { name ->
                val k = key(name)
                (k in rest).also { found -> if (found) rest = rest.replaceFirst(k, " | ") }
            }.toSet()
            val leftover = rest.replace(brackets, " ").replace(strong, " ").replace(weak, " ").replace("|", " ")
            return names.filter { it in used }.takeIf { it.isNotEmpty() && leftover.isBlank() }
        }

        private val strong = Regex("\\s+(?:feat\\.?|ft\\.?|featuring|with)\\s+", RegexOption.IGNORE_CASE)
        private val weak = Regex("\\s*(?:,|&|/|;|\\s+x\\s+|\\s+y\\s+|\\s+and\\s+)\\s*", RegexOption.IGNORE_CASE)

        private val brackets = Regex("[()\\[\\]]")
        private val marks = Regex("\\p{M}+")
        private val spaces = Regex("\\s+")
        private val keyCache = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun key(s: String): String = keyCache[s] ?: Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD)
            .replace(marks, "").replace(spaces, " ").also { if (keyCache.size < 20_000) keyCache[s] = it }
    }
}
