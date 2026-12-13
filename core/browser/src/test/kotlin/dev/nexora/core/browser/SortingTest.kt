package dev.nexora.core.browser

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StoragePath
import kotlin.test.Test
import kotlin.test.assertEquals

class SortingTest {
    private val root = StoragePath(ProviderId("p"))

    private fun file(name: String, size: Long = 0, modified: Long = 0) =
        FileEntry(root.child(name), FileKind.File, sizeBytes = size, modifiedAtMillis = modified)

    private fun dir(name: String, modified: Long = 0) =
        FileEntry(root.child(name), FileKind.Directory, modifiedAtMillis = modified)

    private fun List<FileEntry>.names(spec: SortSpec, showHidden: Boolean = true) = arranged(showHidden, spec).map { it.name }

    @Test
    fun naturalOrderComparesNumbersByValueAndIgnoresCase() {
        val sorted = listOf("file10", "file2", "File1", "file02", "file1a", "b").sortedWith(NaturalOrder)
        assertEquals(listOf("b", "File1", "file1a", "file2", "file02", "file10"), sorted)
    }

    @Test
    fun naturalOrderIsDeterministicForNamesDifferingOnlyInCase() {
        assertEquals(listOf("A", "a"), listOf("a", "A").sortedWith(NaturalOrder))
    }

    @Test
    fun naturalOrderHandlesCyrillicAndLongNumbers() {
        val sorted = listOf("фото 100", "Фото 9", "фото 20").sortedWith(NaturalOrder)
        assertEquals(listOf("Фото 9", "фото 20", "фото 100"), sorted)
        assertEquals(-1, NaturalOrder.compare("a99999999999999999999", "a100000000000000000000"))
    }

    @Test
    fun foldersGoFirstEvenWhenSortingDescending() {
        val items = listOf(file("a.txt"), dir("zeta"), file("b.txt"), dir("alpha"))
        assertEquals(listOf("alpha", "zeta", "a.txt", "b.txt"), items.names(SortSpec()))
        assertEquals(listOf("zeta", "alpha", "b.txt", "a.txt"), items.names(SortSpec(ascending = false)))
        assertEquals(listOf("a.txt", "alpha", "b.txt", "zeta"), items.names(SortSpec(foldersFirst = false)))
    }

    @Test
    fun sortsBySizeWithNameAsTieBreaker() {
        val items = listOf(file("big", size = 500), file("small", size = 5), file("b", size = 50), file("a", size = 50))
        assertEquals(listOf("small", "a", "b", "big"), items.names(SortSpec(SortKey.Size)))
        assertEquals(listOf("big", "b", "a", "small"), items.names(SortSpec(SortKey.Size, ascending = false)))
    }

    @Test
    fun sortsByModificationTime() {
        val items = listOf(file("new", modified = 300), file("old", modified = 100), file("mid", modified = 200))
        assertEquals(listOf("old", "mid", "new"), items.names(SortSpec(SortKey.Modified)))
        assertEquals(listOf("new", "mid", "old"), items.names(SortSpec(SortKey.Modified, ascending = false)))
    }

    @Test
    fun sortsByExtensionThenName() {
        val items = listOf(file("b.txt"), file("a.zip"), file("c.TXT"), file("noext"), file("a.txt"))
        assertEquals(listOf("noext", "a.txt", "b.txt", "c.TXT", "a.zip"), items.names(SortSpec(SortKey.Type)))
    }

    @Test
    fun hidesDotFilesUnlessAsked() {
        val items = listOf(file(".hidden"), file("visible"), dir(".config"))
        assertEquals(listOf("visible"), items.names(SortSpec(), showHidden = false))
        assertEquals(listOf(".config", ".hidden", "visible"), items.names(SortSpec(), showHidden = true))
    }

    @Test
    fun extensionIgnoresLeadingAndTrailingDotsAndDirectories() {
        assertEquals("", file(".bashrc").extension())
        assertEquals("", file("name.").extension())
        assertEquals("gz", file("a.tar.gz").extension())
        assertEquals("", dir("folder.d").extension())
    }

    @Test
    fun formatsSizesWithBinaryUnits() {
        assertEquals("0 B", formatSize(0))
        assertEquals("1023 B", formatSize(1023))
        assertEquals("1 KB", formatSize(1024))
        assertEquals("1.5 KB", formatSize(1536))
        assertEquals("150 KB", formatSize(150 * 1024))
        assertEquals("10 MB", formatSize(10L * 1024 * 1024))
        assertEquals("2.5 GB", formatSize((2.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun buildsBreadcrumbsFromTheRoot() {
        val crumbs = StoragePath(ProviderId("p"), listOf("a", "b")).breadcrumbs("Device")
        assertEquals(listOf("Device", "a", "b"), crumbs.map { it.label })
        assertEquals(StoragePath(ProviderId("p")), crumbs[0].path)
        assertEquals(StoragePath(ProviderId("p"), listOf("a")), crumbs[1].path)
        assertEquals(StoragePath(ProviderId("p"), listOf("a", "b")), crumbs[2].path)
        assertEquals(listOf("Device"), StoragePath(ProviderId("p")).breadcrumbs("Device").map { it.label })
    }
}
