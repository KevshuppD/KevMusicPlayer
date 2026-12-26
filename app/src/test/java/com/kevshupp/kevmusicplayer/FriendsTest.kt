package com.kevshupp.kevmusicplayer

import com.kevshupp.kevmusicplayer.data.social.Friends
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FriendsTest {
    @Test
    fun codeIsStableAndReadableBack() {
        val code = Friends.codeFor("uid-uno")
        assertEquals(code, Friends.codeFor("uid-uno"))
        assertNotEquals(code, Friends.codeFor("uid-dos"))
        assertEquals(code, Friends.parseCode(code))
        assertEquals(code, Friends.parseCode(" " + Friends.format(code).lowercase() + " "))
        assertEquals(code, Friends.parseCode(Friends.link(code)))
    }

    @Test
    fun rejectsAnythingElse() {
        assertNull(Friends.parseCode(""))
        assertNull(Friends.parseCode("ABC"))
        assertNull(Friends.parseCode("https://example.com/abcd"))
        assertNull(Friends.parseCode("ABCDEFG0"))
    }

    @Test
    fun pairIdDoesNotDependOnOrder() {
        assertEquals(Friends.pairId("b", "a"), Friends.pairId("a", "b"))
    }
}
