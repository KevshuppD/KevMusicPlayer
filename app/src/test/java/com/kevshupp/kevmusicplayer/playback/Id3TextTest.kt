package com.kevshupp.kevmusicplayer.playback

import com.mpatric.mp3agic.ID3v23Tag
import com.mpatric.mp3agic.ID3v24Tag
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Id3TextTest {
    @Test
    fun unicodeIsUtf16LittleEndianWithItsBom() {
        for (tag in listOf(ID3v23Tag(), ID3v24Tag())) {
            setId3Names(tag, "You’re", "아이유", "Canción")
            assertArrayEquals(byteArrayOf(1, -1, -2) + "You’re".toByteArray(Charsets.UTF_16LE), tag.frameSets["TIT2"]!!.frames[0].data)
            assertEquals("You’re", tag.title)
            assertEquals("아이유", tag.artist)
            assertEquals("Canción", tag.album)
        }
    }
}
