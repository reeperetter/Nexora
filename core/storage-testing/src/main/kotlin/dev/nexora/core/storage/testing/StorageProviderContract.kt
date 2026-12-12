package dev.nexora.core.storage.testing

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.util.concurrent.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/**
 * Спільний набір перевірок, який проходить кожен провайдер (розділ 16.1 ТЗ).
 *
 * Використання в тестах провайдера:
 *
 * ```
 * @Test fun contract() = StorageProviderContract.runAll { ProviderFixture(provider, root) }
 * ```
 *
 * Кожен сценарій отримує власний [ProviderFixture]. Сценарії, що залежать від необов'язкових
 * можливостей, перевіряють або поведінку, або [StorageError.Unsupported], залежно від
 * [StorageProvider.capabilities]. Провайдер без [Capability.Write] контракт не проходить:
 * без запису не можна підготувати дані.
 */
object StorageProviderContract {

    /** Контекст одного сценарію з допоміжними методами. */
    class CaseContext(val provider: StorageProvider, val root: StoragePath) {
        val capabilities: Set<Capability> get() = provider.capabilities

        fun path(vararg names: String): StoragePath = root.resolve(*names)

        suspend fun writeText(path: StoragePath, text: String, mode: WriteMode = WriteMode.CreateNew) {
            provider.openWrite(path, mode).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }

        suspend fun readText(path: StoragePath, offset: Long = 0L): String =
            provider.openRead(path, offset).use { String(it.readBytes(), Charsets.UTF_8) }

        suspend fun entries(dir: StoragePath): List<FileEntry> = provider.list(dir).toList().flatten()

        suspend fun names(dir: StoragePath): List<String> = entries(dir).map { it.name }.sorted()

        fun check(condition: Boolean, message: String) {
            if (!condition) throw AssertionError(message)
        }

        fun <T> checkEquals(expected: T, actual: T, message: String) {
            if (expected != actual) throw AssertionError("$message: expected <$expected> but was <$actual>")
        }

        inline fun <reified T : StorageError> expectError(what: String, block: () -> Unit): T {
            try {
                block()
            } catch (e: Throwable) {
                if (e is T) return e
                if (e is CancellationException) throw e
                throw AssertionError("$what: expected ${T::class.simpleName} but got $e", e)
            }
            throw AssertionError("$what: expected ${T::class.simpleName} but nothing was thrown")
        }
    }

    private class Case(val name: String, val body: suspend CaseContext.() -> Unit)

    private val cases: List<Case> = listOf(
        Case("stat of a missing path fails with NotFound") {
            expectError<StorageError.NotFound>("stat") { provider.stat(path("missing")) }
        },
        Case("createDirectory creates a directory visible through stat") {
            provider.createDirectory(path("dir"))
            val entry = provider.stat(path("dir"))
            checkEquals(FileKind.Directory, entry.kind, "kind")
            checkEquals("dir", entry.name, "name")
        },
        Case("createDirectory on an existing path fails with AlreadyExists") {
            provider.createDirectory(path("dir"))
            expectError<StorageError.AlreadyExists>("createDirectory twice") { provider.createDirectory(path("dir")) }
        },
        Case("createDirectory without a parent fails with NotFound") {
            expectError<StorageError.NotFound>("createDirectory") { provider.createDirectory(path("no", "parent")) }
        },
        Case("written content is read back unchanged and stat reports size") {
            val text = "привіт, світе"
            writeText(path("file.txt"), text)
            checkEquals(text, readText(path("file.txt")), "content")
            val entry = provider.stat(path("file.txt"))
            checkEquals(FileKind.File, entry.kind, "kind")
            checkEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), entry.sizeBytes, "size")
        },
        Case("empty file has zero size") {
            writeText(path("empty"), "")
            checkEquals(0L, provider.stat(path("empty")).sizeBytes, "size")
        },
        Case("names with spaces and non-ASCII characters are preserved") {
            val name = "файл №1 (копія).txt"
            writeText(path(name), "x")
            checkEquals(listOf(name), names(root), "names")
        },
        Case("openWrite CreateNew fails on existing file and Overwrite replaces content") {
            writeText(path("f"), "long original content")
            expectError<StorageError.AlreadyExists>("CreateNew") { provider.openWrite(path("f"), WriteMode.CreateNew) }
            writeText(path("f"), "new", WriteMode.Overwrite)
            checkEquals("new", readText(path("f")), "content after overwrite")
        },
        Case("openWrite without a parent fails with NotFound") {
            expectError<StorageError.NotFound>("openWrite") { provider.openWrite(path("no", "file")) }
        },
        Case("openRead of a missing file fails with NotFound") {
            expectError<StorageError.NotFound>("openRead") { provider.openRead(path("missing")) }
        },
        Case("list returns every entry across batches with correct kinds") {
            provider.createDirectory(path("d"))
            (1..5).forEach { writeText(path("d", "f$it"), "x".repeat(it)) }
            provider.createDirectory(path("d", "sub"))
            val entries = entries(path("d"))
            checkEquals(listOf("f1", "f2", "f3", "f4", "f5", "sub"), entries.map { it.name }.sorted(), "names")
            check(entries.all { it.path.parent == path("d") }, "entries must be children of the listed directory")
            checkEquals(FileKind.Directory, entries.single { it.name == "sub" }.kind, "kind of sub")
            checkEquals(3L, entries.single { it.name == "f3" }.sizeBytes, "size of f3")
        },
        Case("list of an empty directory yields no entries") {
            provider.createDirectory(path("empty"))
            checkEquals(emptyList<String>(), names(path("empty")), "names")
        },
        Case("list of a missing directory fails with NotFound") {
            expectError<StorageError.NotFound>("list") { entries(path("missing")) }
        },
        Case("hidden files are flagged by their leading dot") {
            writeText(path(".hidden"), "x")
            writeText(path("visible"), "x")
            val byName = entries(root).associateBy { it.name }
            check(byName.getValue(".hidden").isHidden, ".hidden must be hidden")
            check(!byName.getValue("visible").isHidden, "visible must not be hidden")
        },
        Case("rename moves the entry within its directory") {
            if (Capability.Rename !in capabilities) {
                writeText(path("a"), "x")
                expectError<StorageError.Unsupported>("rename") { provider.rename(path("a"), "b") }
                return@Case
            }
            writeText(path("a"), "x")
            val renamed = provider.rename(path("a"), "b")
            checkEquals(path("b"), renamed, "returned path")
            checkEquals("x", readText(path("b")), "content")
            expectError<StorageError.NotFound>("old name") { provider.stat(path("a")) }
        },
        Case("rename onto an existing name fails and leaves both entries intact") {
            if (Capability.Rename !in capabilities) return@Case
            writeText(path("a"), "first")
            writeText(path("b"), "second")
            expectError<StorageError.AlreadyExists>("rename") { provider.rename(path("a"), "b") }
            checkEquals("first", readText(path("a")), "source content")
            checkEquals("second", readText(path("b")), "target content")
        },
        Case("renaming a directory keeps its children") {
            if (Capability.Rename !in capabilities) return@Case
            provider.createDirectory(path("old"))
            writeText(path("old", "child.txt"), "c")
            provider.rename(path("old"), "new")
            checkEquals(listOf("child.txt"), names(path("new")), "children")
            expectError<StorageError.NotFound>("old directory") { provider.stat(path("old")) }
        },
        Case("delete removes a file and a missing path fails with NotFound") {
            writeText(path("f"), "x")
            provider.delete(path("f"))
            expectError<StorageError.NotFound>("stat after delete") { provider.stat(path("f")) }
            expectError<StorageError.NotFound>("delete missing") { provider.delete(path("f")) }
        },
        Case("non-recursive delete of a non-empty directory fails and keeps the content") {
            provider.createDirectory(path("d"))
            writeText(path("d", "f"), "x")
            expectError<StorageError.DirectoryNotEmpty>("delete") { provider.delete(path("d")) }
            checkEquals("x", readText(path("d", "f")), "content")
        },
        Case("recursive delete removes the whole tree") {
            provider.createDirectory(path("d"))
            provider.createDirectory(path("d", "sub"))
            writeText(path("d", "sub", "f"), "x")
            provider.delete(path("d"), recursive = true)
            expectError<StorageError.NotFound>("stat after delete") { provider.stat(path("d")) }
        },
        Case("openRead with an offset reads the tail or reports Unsupported") {
            writeText(path("f"), "0123456789")
            if (Capability.RandomAccessRead in capabilities) {
                checkEquals("56789", readText(path("f"), 5L), "tail")
                checkEquals("", readText(path("f"), 10L), "offset at the end")
            } else {
                expectError<StorageError.Unsupported>("offset read") { provider.openRead(path("f"), 5L) }
            }
        },
        Case("move relocates an entry or reports Unsupported") {
            writeText(path("m1"), "x")
            if (Capability.ServerSideMove in capabilities) {
                provider.move(path("m1"), path("m2"))
                expectError<StorageError.NotFound>("source after move") { provider.stat(path("m1")) }
                checkEquals("x", readText(path("m2")), "content")
                writeText(path("m3"), "y")
                expectError<StorageError.AlreadyExists>("move onto existing") { provider.move(path("m3"), path("m2")) }
                checkEquals("y", readText(path("m3")), "source stays after failed move")
                checkEquals("x", readText(path("m2")), "target stays after failed move")
            } else {
                expectError<StorageError.Unsupported>("move") { provider.move(path("m1"), path("m2")) }
            }
        },
        Case("copy duplicates a directory tree or reports Unsupported") {
            provider.createDirectory(path("src"))
            writeText(path("src", "f"), "x")
            provider.createDirectory(path("src", "sub"))
            writeText(path("src", "sub", "g"), "y")
            if (Capability.ServerSideCopy in capabilities) {
                provider.copy(path("src"), path("dst"))
                checkEquals("x", readText(path("dst", "f")), "copied file")
                checkEquals("y", readText(path("dst", "sub", "g")), "copied nested file")
                checkEquals("x", readText(path("src", "f")), "source stays")
                expectError<StorageError.AlreadyExists>("copy onto existing") { provider.copy(path("src"), path("dst")) }
            } else {
                expectError<StorageError.Unsupported>("copy") { provider.copy(path("src"), path("dst")) }
            }
        },
        Case("free space is either unknown or not negative") {
            val free = provider.freeSpaceBytes(root)
            check(free == null || free >= 0, "free space must be null or non-negative, was $free")
        },
    )

    /** Номери сценаріїв для діагностики й тестів самого контракту. */
    val caseNames: List<String> get() = cases.map { it.name }

    /**
     * Запускає всі сценарії, кожен у новому [ProviderFixture], і кидає [AssertionError]
     * з повним списком порушень, якщо вони є.
     */
    fun runAll(newFixture: () -> ProviderFixture) {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val fixture = newFixture()
            try {
                runBlocking { case.body(CaseContext(fixture.provider, fixture.root)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures += "- ${case.name}: ${e.message ?: e}"
            } finally {
                fixture.cleanup()
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("Storage provider contract violations (${failures.size}/${cases.size}):\n" + failures.joinToString("\n"))
        }
    }
}
