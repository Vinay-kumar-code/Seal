package com.junkfood.seal.util

import com.junkfood.seal.util.UpdateUtil.toVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextUtilAndVersionTest {

    @Test
    fun `findURLsFromString extracts multiple urls accurately`() {
        val input =
            "Check out https://www.youtube.com/watch?v=abc and also https://youtu.be/def?t=12 !"
        val urls = findURLsFromString(input)
        assertEquals(
            listOf("https://www.youtube.com/watch?v=abc", "https://youtu.be/def?t=12"),
            urls,
        )
        assertEquals(listOf("https://www.youtube.com/watch?v=abc"), findURLsFromString(input, true))
    }

    @Test
    fun `toHttpsUrl upgrades http and handles null`() {
        assertEquals("https://example.com/a.jpg", "http://example.com/a.jpg".toHttpsUrl())
        assertEquals("https://example.com/a.jpg", "https://example.com/a.jpg".toHttpsUrl())
        assertEquals("", (null as String?).toHttpsUrl())
    }

    @Test
    fun `version comparison handles alpha rc and stable ordering`() {
        val alpha = "v2.0.0-alpha.5".toVersion()
        val rc = "v2.0.0-rc.1".toVersion()
        val stable = "v2.0.0".toVersion()
        val newer = "v2.0.1".toVersion()

        assertTrue(alpha < rc)
        assertTrue(rc < stable)
        assertTrue(stable < newer)
    }

    @Test
    fun `duration formatting renders mm_ss and h_mm_ss`() {
        assertEquals("00:45", 45.toDurationText())
        assertEquals("05:09", 309.toDurationText())
        assertEquals("1:02:03", 3723.toDurationText())
    }
}
