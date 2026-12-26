package com.kevshupp.kevmusicplayer.data.telegram

import com.kevshupp.kevmusicplayer.data.AudioFile
import java.text.Normalizer
import kotlin.math.abs

/**
 * Detecta qué resultados de Deezer ya están en la biblioteca aunque los nombres no coincidan letra por letra:
 * mayúsculas, tildes, puntuación ("Intro : X" / "Intro: X"), sufijos "(feat. …)" o "- Remastered".
 * Con el mismo título y artista pero en otro álbum, la duración tiene que parecerse (±5 s): si no, es otra
 * versión (un dúo, un directo) y no se da por descargada.
 * Si el título no coincide (p. ej. el archivo tiene el título en coreano y Deezer en inglés) se acepta
 * una canción del mismo álbum con la misma duración (±4 s).
 */
class LibraryMatcher(songs: List<AudioFile>) {
    private val titleArtist = HashMap<String, MutableList<AudioFile>>()
    private val titlesByAlbum = HashMap<String, MutableMap<String, AudioFile>>()
    private val durationsByAlbum = HashMap<String, MutableList<Pair<Int, AudioFile>>>()
    private val artistsByAlbum = HashMap<String, MutableSet<String>>()
    private val songsByAlbum = HashMap<String, Int>()

    init {
        for (song in songs) {
            val title = normalizeTitle(song.title)
            val artist = normalize(song.artist)
            val album = normalizeTitle(song.album)
            titleArtist.getOrPut("$title|$artist") { ArrayList(1) } += song
            if (album.isNotEmpty()) {
                titlesByAlbum.getOrPut(album) { HashMap() }.putIfAbsent(title, song)
                durationsByAlbum.getOrPut(album) { ArrayList() } += (song.duration / 1000).toInt() to song
                artistsByAlbum.getOrPut(album) { HashSet() } += artist
                songsByAlbum[album] = (songsByAlbum[album] ?: 0) + 1
            }
        }
    }

    fun hasTrack(track: DeezerTrack): Boolean = findTrack(track) != null

    /** La canción de la biblioteca que corresponde a ese resultado de Deezer, o null si no la tienes. */
    fun findTrack(track: DeezerTrack): AudioFile? {
        val title = normalizeTitle(track.title)
        val album = normalizeTitle(track.album)
        titleArtist["$title|${normalize(track.artist)}"]?.let { songs -> sameRecording(songs, track, album)?.let { return it } }
        if (album.isEmpty() || !albumBelongsTo(album, track.artist)) return null
        titlesByAlbum[album]?.get(title)?.let { return it }
        if (track.durationSec <= 0) return null
        // Solo si el título local está en otro alfabeto y no se puede comparar: con dos títulos latinos distintos son
        // canciones distintas, y en un álbum es fácil que dos duren lo mismo (Jumpsuit y Neon Gravestones de Trench)
        return durationsByAlbum[album]?.firstOrNull { abs(it.first - track.durationSec) <= 4 && !isLatin(normalizeTitle(it.second.title)) }?.second
    }

    /** De las que comparten título y artista: la del mismo álbum o, si no, la de duración más parecida. */
    private fun sameRecording(songs: List<AudioFile>, track: DeezerTrack, album: String): AudioFile? {
        songs.firstOrNull { album.isNotEmpty() && normalizeTitle(it.album) == album }?.let { return it }
        if (track.durationSec <= 0) return songs.first()
        fun diff(song: AudioFile) = if (song.duration <= 0) 0 else abs((song.duration / 1000).toInt() - track.durationSec)
        return songs.minByOrNull(::diff)?.takeIf { diff(it) <= 5 }
    }

    private fun isLatin(normalized: String): Boolean =
        normalized.isNotEmpty() && normalized.all { it.code < 0x250 }

    /** Canciones de la biblioteca en un álbum con ese nombre y artista (0 si no lo tienes). */
    fun albumSongCount(album: DeezerAlbum): Int {
        val key = normalizeTitle(album.title)
        return if (albumBelongsTo(key, album.artist)) songsByAlbum[key] ?: 0 else 0
    }

    /**
     * El álbum local es del mismo artista. Basta con que una de sus canciones lo tenga
     * (en WINGS una pista figura como "방탄소년단" y el resto como "BTS").
     */
    private fun albumBelongsTo(albumKey: String, artist: String): Boolean {
        val artists = artistsByAlbum[albumKey] ?: return false
        val wanted = normalize(artist)
        return wanted.isEmpty() || artists.any { it == wanted || it.contains(wanted) || wanted.contains(it) }
    }

    companion object {
        private val marks = Regex("\\p{Mn}+")
        private val nonAlnum = Regex("[^\\p{L}\\p{N}]+")
        private val extras = Regex(
            "\\s*[(\\[]\\s*(feat|ft|with|w\\.|from|\\d{4}\\s+remaster|remaster|remastered|deluxe|explicit|clean|radio edit|bonus|version|live|en vivo)(\\b|\\s)[^)\\]]*[)\\]]" +
                "|\\s+-\\s+(remaster|remastered|radio edit|live|en vivo|bonus)\\b.*$" +
                "|\\s+(feat|ft)\\.?\\s+.*$",
            RegexOption.IGNORE_CASE
        )

        fun normalize(text: String): String =
            Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(marks, "").replace(nonAlnum, "")

        /**
         * Repara etiquetas guardadas con la codificación equivocada: "FrÃ­a" → "Fría", "ï»¿Miño" sin el BOM.
         * Solo si el texto vuelve a ser UTF-8 válido, para no tocar nada escrito bien.
         */
        fun fixMojibake(text: String): String {
            val clean = text.removePrefix("\uFEFF")
            if (clean.none { it == 'Ã' || it == 'Â' || it == 'â' || it == 'ï' || it == 'Ì' || it == 'Ë' }) return clean.trim()
            val cp1252 = java.nio.charset.Charset.forName("windows-1252")
            val bytes = java.io.ByteArrayOutputStream()
            for (c in clean) {
                if (c.code <= 0xFF) bytes.write(c.code)
                else {
                    val encoded = c.toString().toByteArray(cp1252)
                    if (encoded.size != 1 || encoded[0] == '?'.code.toByte()) return clean.trim()
                    bytes.write(encoded[0].toInt())
                }
            }
            val decoded = try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString()
            } catch (e: java.nio.charset.CharacterCodingException) {
                return clean.trim()
            }
            return Normalizer.normalize(decoded.removePrefix("\uFEFF"), Normalizer.Form.NFC).trim()
        }

        fun normalizeTitle(text: String): String = normalize(text.replace(extras, ""))
    }
}
