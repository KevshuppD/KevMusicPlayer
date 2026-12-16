package com.kevshupp.kevmusicplayer

import com.kevshupp.kevmusicplayer.data.alarm.MusicAlarm
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class MusicAlarmTest {
    /** 16/12/2026 es miércoles. */
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, day, hour, minute) }.timeInMillis

    @Test
    fun `una sola vez suena hoy o manana`() {
        val config = MusicAlarm.Config(hour = 7)
        assertEquals(at(16, 7), MusicAlarm.nextTrigger(config, at(16, 6)))
        assertEquals(at(17, 7), MusicAlarm.nextTrigger(config, at(16, 7)))
    }

    @Test
    fun `con dias salta al siguiente elegido`() {
        val config = MusicAlarm.Config(hour = 7, days = setOf(Calendar.MONDAY))
        assertEquals(at(21, 7), MusicAlarm.nextTrigger(config, at(16, 6)))
    }
}
