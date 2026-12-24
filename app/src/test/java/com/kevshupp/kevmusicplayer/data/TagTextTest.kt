package com.kevshupp.kevmusicplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TagTextTest {
    @Test
    fun repairsMisreadTitles() {
        assertEquals("You’re Under Arrest", TagText.repair("ï»¿Youâ€™re Under Arrest"))
        assertEquals("Canción", TagText.repair("ï»¿CanciÃ³n"))
        assertEquals("Title", TagText.repair("\uFEFFTitle"))
    }

    @Test
    fun leavesGoodTitlesAlone() {
        listOf("You’re Under Arrest", "São Paulo", "ÃO", "Niño", "사람 Pt.2", "â€ sin arreglo 사").forEach {
            assertEquals(it, TagText.repair(it))
        }
    }
}
