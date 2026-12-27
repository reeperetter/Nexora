package dev.nexora.core.browser

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchTest {
    @Test
    fun `plain query matches part of the name ignoring case`() {
        assertTrue(nameMatcher("back")("My-Backup.zip"))
        assertFalse(nameMatcher("a.b")("axb"))
    }

    @Test
    fun `mask matches the whole name`() {
        assertTrue(nameMatcher("*.log")("App.LOG"))
        assertFalse(nameMatcher("*.log")("app.log.txt"))
        assertTrue(nameMatcher("file?(1)")("file2(1)"))
    }
}
