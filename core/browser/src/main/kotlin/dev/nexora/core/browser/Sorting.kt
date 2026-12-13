package dev.nexora.core.browser

import dev.nexora.core.model.FileEntry

enum class SortKey { Name, Size, Modified, Type }

/** Правила сортування (розділ 5.2 ТЗ). Папки можна тримати першими незалежно від напрямку. */
data class SortSpec(
    val key: SortKey = SortKey.Name,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
)

/**
 * Природне порівняння назв: `файл2` стоїть перед `файл10`, регістр не важливий,
 * числа з ведучими нулями порівнюються за значенням.
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = i
                while (i < a.length && a[i].isDigit()) i++
                val startB = j
                while (j < b.length && b[j].isDigit()) j++
                val numberA = a.substring(startA, i).trimStart('0')
                val numberB = b.substring(startB, j).trimStart('0')
                if (numberA.length != numberB.length) return numberA.length.compareTo(numberB.length)
                val byValue = numberA.compareTo(numberB)
                if (byValue != 0) return byValue
                val byZeros = (i - startA).compareTo(j - startB)
                if (byZeros != 0) return byZeros
            } else {
                val byChar = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (byChar != 0) return byChar
                i++
                j++
            }
        }
        val byRest = (a.length - i).compareTo(b.length - j)
        if (byRest != 0) return byRest
        return a.compareTo(b) // детермінований вибір між «a» і «A»
    }
}

/** Розширення назви у нижньому регістрі; порожнє для каталогів і назв без розширення. */
fun FileEntry.extension(): String {
    if (isDirectory) return ""
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase() else ""
}

fun SortSpec.comparator(): Comparator<FileEntry> {
    val byName: Comparator<FileEntry> = compareBy(NaturalOrder) { it.name }
    val base: Comparator<FileEntry> = when (key) {
        SortKey.Name -> byName
        SortKey.Size -> compareBy<FileEntry> { it.sizeBytes ?: -1L }.then(byName)
        SortKey.Modified -> compareBy<FileEntry> { it.modifiedAtMillis ?: Long.MIN_VALUE }.then(byName)
        SortKey.Type -> compareBy<FileEntry> { it.extension() }.then(byName)
    }
    val directed = if (ascending) base else base.reversed()
    return if (foldersFirst) compareByDescending<FileEntry> { it.isDirectory }.then(directed) else directed
}

/** Приховує файли з крапкою на початку, якщо [showHidden] вимкнено, і сортує за [sort]. */
fun List<FileEntry>.arranged(showHidden: Boolean, sort: SortSpec): List<FileEntry> =
    filter { showHidden || !it.isHidden }.sortedWith(sort.comparator())

/** Розмір у зручному вигляді: `0 B`, `1.5 KB`, `12 MB`. Одиниці двійкові (1 KB = 1024 B). */
fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val text = if (value >= 100 || value == value.toLong().toDouble()) value.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, value)
    return "$text ${units[unit]}"
}
