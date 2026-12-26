package com.kevshupp.kevmusicplayer.data.cloud

import com.kevshupp.kevmusicplayer.data.AudioFile
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistKeysTest {
    private fun song(id: Long, album: String, durationMs: Long) =
        AudioFile(id = id, title = "La Danza de las Libélulas", artist = "Manuel García", album = album, duration = durationMs, uriString = "")

    private val panico = song(1, "Pánico", 228_049)
    private val duo = song(-2, "La Danza de las Libélulas", 220_000)
    private val both = listOf(panico, duo)
    private val base = RealtimePlaylistSync.songKey(panico)
    private val duoKey = RealtimePlaylistSync.listKey(duo, both)

    private fun resolve(keys: List<String>, previous: Set<Long> = emptySet()) =
        RealtimePlaylistSync.resolveList(keys, previous) { key ->
            both.filter { key == base || key == RealtimePlaylistSync.listKey(it, both) }.ifEmpty { null }
        }

    @Test fun unaSolaVersionUsaLaClaveCorta() = assertEquals(base, RealtimePlaylistSync.listKey(panico, listOf(panico)))
    @Test fun dosVersionesLlevanAlbum() = assertEquals("$base|ladanzadelaslibelulas", duoKey)
    @Test fun meGustaAlDuoNoSaltaAPanico() = assertEquals(listOf(-2L), resolve(listOf(duoKey), setOf(-2L)))
    @Test fun lasDosGustan() = assertEquals(listOf(1L, -2L), resolve(listOf(base, duoKey), setOf(1L, -2L)))

    @Test fun quitarElDuoConservaLaClaveDePanico() =
        assertEquals(listOf(duoKey), RealtimePlaylistSync.keysToRemove(duo, listOf(panico), listOf(base, duoKey)))

    @Test fun quitarPanicoConElDuoEnLaLista() =
        assertEquals(listOf("$base|panico", base), RealtimePlaylistSync.keysToRemove(panico, listOf(duo), listOf(base, duoKey)))
}
