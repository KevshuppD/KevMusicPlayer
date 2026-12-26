package com.kevshupp.kevmusicplayer

import com.kevshupp.kevmusicplayer.data.social.Blend
import com.kevshupp.kevmusicplayer.data.social.BlendFrom
import com.kevshupp.kevmusicplayer.data.social.TasteSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlendTest {
    private fun songs(prefix: String, count: Int) = (1..count).map { TasteSong("Artista $prefix$it", "Tema $prefix$it", plays = it) }

    @Test
    fun includesSharedAndBothSidesEvenly() {
        val common = songs("c", 5)
        val mix = Blend.mix(songs("a", 80) + common, songs("b", 80) + common, day = 1, size = 25)
        assertEquals(25, mix.size)
        assertEquals(5, mix.count { it.from == BlendFrom.BOTH })
        assertEquals(10, mix.count { it.from == BlendFrom.MINE })
        assertEquals(10, mix.count { it.from == BlendFrom.FRIEND })
        assertEquals(25, mix.map { it.song.key }.distinct().size)
    }

    @Test
    fun sameDaySameMixAndRotatesAcrossDays() {
        val mine = songs("a", 80)
        val theirs = songs("b", 80)
        assertEquals(Blend.mix(mine, theirs, day = 5), Blend.mix(mine, theirs, day = 5))
        assertTrue(Blend.mix(mine, theirs, day = 5) != Blend.mix(mine, theirs, day = 6))
    }

    @Test
    fun emptyMineStillGivesFriendSongs() {
        val mix = Blend.mix(emptyList(), songs("b", 10), day = 1)
        assertEquals(10, mix.size)
        assertTrue(mix.all { it.from == BlendFrom.FRIEND })
    }
}
