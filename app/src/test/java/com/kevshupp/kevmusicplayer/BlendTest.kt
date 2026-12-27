package com.kevshupp.kevmusicplayer

import com.kevshupp.kevmusicplayer.data.social.Blend
import com.kevshupp.kevmusicplayer.data.social.BlendStyle
import com.kevshupp.kevmusicplayer.data.social.TasteSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlendTest {
    private fun songs(prefix: String, count: Int) = (1..count).map { TasteSong("Artista $prefix$it", "Tema $prefix$it", plays = it) }

    @Test
    fun separatesSharedFromEachSide() {
        val common = songs("c", 5)
        val c = Blend.candidates(songs("a", 40) + common, songs("b", 30) + common, day = 1)
        assertEquals(common.map { it.key }.toSet(), c.shared.map { it.key }.toSet())
        assertEquals(30, c.friend.size)
        assertEquals(40, c.mine.size)
    }

    @Test
    fun sameDaySameOrderAndRotatesAcrossDays() {
        val mine = songs("a", 80)
        val theirs = songs("b", 80)
        assertEquals(Blend.candidates(mine, theirs, day = 5), Blend.candidates(mine, theirs, day = 5))
        assertTrue(Blend.candidates(mine, theirs, day = 5) != Blend.candidates(mine, theirs, day = 6))
    }

    @Test
    fun mineFillUpToTheRequestedSize() {
        assertEquals(57, Blend.mineTarget(shared = 10, friendFound = 13, size = 80))
        assertEquals(0, Blend.mineTarget(shared = 24, friendFound = 60, size = 80))
    }
}
