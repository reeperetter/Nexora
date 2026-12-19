package dev.nexora.core.archive

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ZipNamesTest {
    private fun valid(raw: String) = parseZipEntryName(raw) as ZipEntryName.Valid

    private fun assertRejected(raw: String) {
        val parsed = parseZipEntryName(raw)
        assertTrue(parsed is ZipEntryName.Rejected, "expected '$raw' to be rejected but was $parsed")
    }

    @Test
    fun parsesFilesAndDirectories() {
        assertEquals(ZipEntryName.Valid(listOf("a", "b.txt"), isDirectory = false), parseZipEntryName("a/b.txt"))
        assertEquals(ZipEntryName.Valid(listOf("a", "b"), isDirectory = true), parseZipEntryName("a/b/"))
        assertEquals(listOf("файл №1.txt"), valid("файл №1.txt").segments)
    }

    @Test
    fun treatsBackslashesAsSeparators() {
        assertEquals(listOf("dir", "file.txt"), valid("dir\\file.txt").segments)
    }

    @Test
    fun dropsHarmlessDotAndEmptySegments() {
        assertEquals(listOf("a", "b"), valid("./a//b").segments)
    }

    @Test
    fun rejectsPathTraversal() {
        listOf("../evil.txt", "a/../../evil.txt", "a/..", "..\\evil.txt", "a\\..\\..\\x").forEach { assertRejected(it) }
    }

    @Test
    fun rejectsAbsolutePaths() {
        listOf("/etc/passwd", "\\windows\\x", "C:\\x", "c:/x").forEach { assertRejected(it) }
    }

    @Test
    fun rejectsEmptyAndNulNames() {
        listOf("", "/", "./", "a\u0000b").forEach { assertRejected(it) }
    }
}
