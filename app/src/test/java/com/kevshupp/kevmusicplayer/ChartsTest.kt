package com.kevshupp.kevmusicplayer

import com.kevshupp.kevmusicplayer.data.Charts
import org.junit.Assert.assertEquals
import org.junit.Test

class ChartsTest {
    @Test
    fun `salen los paises de lo que se escucha`() {
        val ids = Charts.select("CL", mapOf("BTS" to 80, "Fuerza Regida" to 20), mapOf("BTS" to "KR", "Fuerza Regida" to "US"))
        // Chile, mundo, Latinoamérica, Corea, EE. UU. y K-Pop
        assertEquals(listOf(1279119121L, 3155776842L, 16014323343L, 1362510315L, 1313621735L, 4096400722L), ids)
    }

    @Test
    fun `quien esta en otro pais ve el suyo y sin extras ajenos`() {
        assertEquals(listOf(1313621735L, 3155776842L), Charts.select("US", emptyMap(), emptyMap()))
    }
}
