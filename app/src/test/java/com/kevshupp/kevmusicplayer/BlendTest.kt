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
    fun mineNeverOutnumberTheFriendsWhenBalanced() {
        val quota = Blend.quota(shared = 10, friendFound = 12, size = 50, style = BlendStyle.BALANCED)
        assertEquals(12, quota.friend)
        assertEquals(12, quota.mine)
    }

    @Test
    fun fillsTheSizeAccordingToStyle() {
        val balanced = Blend.quota(shared = 10, friendFound = 80, size = 50, style = BlendStyle.BALANCED)
        assertEquals(20 to 20, balanced.friend to balanced.mine)
        val friend = Blend.quota(shared = 10, friendFound = 80, size = 50, style = BlendStyle.FRIEND)
        assertTrue(friend.friend >= 3 * friend.mine - 3)
    }

    @Test
    fun withoutFriendSongsKeepsOnlyAFewOfMine() {
        val quota = Blend.quota(shared = 4, friendFound = 0, size = 50, style = BlendStyle.BALANCED)
        assertEquals(0 to 5, quota.friend to quota.mine)
    }
}
