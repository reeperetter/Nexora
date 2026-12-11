package dev.nexora.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoragePathTest {
    private val local = ProviderId("local")

    @Test
    fun rootHasNoParentAndEmptyName() {
        val root = StoragePath(local)
        assertTrue(root.isRoot)
        assertNull(root.parent)
        assertEquals("", root.name)
    }

    @Test
    fun childAndParentRoundTrip() {
        val path = StoragePath(local).child("a").child("b")
        assertEquals("b", path.name)
        assertEquals(StoragePath(local, listOf("a")), path.parent)
    }

    @Test
    fun rejectsTraversalAndInvalidSegments() {
        listOf("", ".", "..", "a/b", "a\u0000b").forEach { bad ->
            assertFailsWith<IllegalArgumentException>("segment '$bad'") { StoragePath(local).child(bad) }
        }
    }

    @Test
    fun allowsOrdinarySpecialCharactersInSegments() {
        val path = StoragePath(local).child("файл: №1 (копія).txt")
        assertEquals("файл: №1 (копія).txt", path.name)
    }

    @Test
    fun toStringAndParseRoundTrip() {
        val path = StoragePath(ProviderId("smb-nas"), listOf("share", "doc: 1.txt"))
        assertEquals("smb-nas:/share/doc: 1.txt", path.toString())
        assertEquals(path, StoragePath.parse(path.toString()))
        val root = StoragePath(local)
        assertEquals(root, StoragePath.parse(root.toString()))
    }

    @Test
    fun parseRejectsMalformedText() {
        listOf("", "local", "local:a", ":/a", "local:/a//b", "local:/../x").forEach { bad ->
            assertFailsWith<IllegalArgumentException>("text '$bad'") { StoragePath.parse(bad) }
        }
    }

    @Test
    fun ancestorAndRelativePath() {
        val dir = StoragePath(local, listOf("a"))
        val file = dir.resolve("b", "c.txt")
        assertTrue(dir.isAncestorOf(file))
        assertFalse(file.isAncestorOf(dir))
        assertFalse(dir.isAncestorOf(dir))
        assertEquals(listOf("b", "c.txt"), file.relativeTo(dir))
        assertNull(dir.relativeTo(file))
        assertNull(file.relativeTo(StoragePath(ProviderId("other"), listOf("a"))))
    }

    @Test
    fun providerIdRejectsSeparators() {
        assertFailsWith<IllegalArgumentException> { ProviderId("a:b") }
        assertFailsWith<IllegalArgumentException> { ProviderId("a/b") }
        assertFailsWith<IllegalArgumentException> { ProviderId(" ") }
    }

    @Test
    fun fileEntryHiddenDefaultsFromName() {
        val hidden = FileEntry(StoragePath(local).child(".cache"), FileKind.Directory)
        val normal = FileEntry(StoragePath(local).child("photos"), FileKind.Directory)
        assertTrue(hidden.isHidden)
        assertFalse(normal.isHidden)
        assertFailsWith<IllegalArgumentException> {
            FileEntry(StoragePath(local).child("x"), FileKind.File, sizeBytes = -1)
        }
    }
}
