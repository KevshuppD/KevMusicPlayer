package com.kevshupp.kevmusicplayer.playback

import com.mpatric.mp3agic.ID3v23Tag
import com.mpatric.mp3agic.ID3v2TagFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class Id3GenreTest {
    @Test
    fun generoFueraDeLaListaSeGuardaEnId3v23() {
        for (genre in listOf("Música asiática", "K-Pop", "국악")) {
            // Etiqueta leída de un archivo: trae el tamaño ya calculado
            val original = ID3v23Tag().apply { title = "134340"; setId3Genre(this, "K-POP") }
            val tag = ID3v2TagFactory.createTag(original.toBytes())
            setId3Genre(tag, genre)
            val saved = ID3v2TagFactory.createTag(tag.toBytes())
            assertEquals(genre, saved.genreDescription)
            assertEquals("134340", saved.title)
        }
    }

    @Test
    fun anioEnId3v24VaEnTdrcSinTyer() {
        val original = com.mpatric.mp3agic.ID3v24Tag().apply { title = "Bésame"; year = "2018" }
        val tag = ID3v2TagFactory.createTag(original.toBytes())
        setId3Year(tag, "1984")
        val saved = ID3v2TagFactory.createTag(tag.toBytes())
        assertEquals(null, saved.frameSets["TYER"])
        assertEquals("1984", String(saved.frameSets.getValue("TDRC").frames.single().data, 1, 4))
    }
}
