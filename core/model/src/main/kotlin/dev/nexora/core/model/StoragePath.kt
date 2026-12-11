package dev.nexora.core.model

/**
 * Шлях усередині сховища: ідентифікатор провайдера та список сегментів.
 *
 * Інтерфейс і операції працюють із цим типом, а не з рядковими шляхами.
 * Сегмент не може бути порожнім, дорівнювати `.` чи `..`, містити `/` або символ NUL.
 * Це унеможливлює вихід за межі каталогу (Zip Slip) на рівні типу.
 */
data class StoragePath(
    val provider: ProviderId,
    val segments: List<String> = emptyList(),
) {
    init {
        segments.forEach { require(isValidSegment(it)) { "Invalid path segment: '$it'" } }
    }

    val isRoot: Boolean get() = segments.isEmpty()

    /** Ім'я останнього сегмента; для кореня порожній рядок. */
    val name: String get() = segments.lastOrNull().orEmpty()

    /** Батьківський шлях або `null` для кореня. */
    val parent: StoragePath?
        get() = if (isRoot) null else copy(segments = segments.dropLast(1))

    fun child(name: String): StoragePath = copy(segments = segments + name)

    fun resolve(vararg names: String): StoragePath = copy(segments = segments + names)

    /** `true`, якщо [other] лежить строго всередині цього шляху. */
    fun isAncestorOf(other: StoragePath): Boolean =
        provider == other.provider &&
            other.segments.size > segments.size &&
            other.segments.subList(0, segments.size) == segments

    /** Сегменти шляху відносно [ancestor] або `null`, якщо це не нащадок. */
    fun relativeTo(ancestor: StoragePath): List<String>? =
        if (provider == ancestor.provider &&
            segments.size >= ancestor.segments.size &&
            segments.subList(0, ancestor.segments.size) == ancestor.segments
        ) {
            segments.drop(ancestor.segments.size)
        } else {
            null
        }

    /** Рядкове подання виду `provider:/a/b`, придатне для збереження. */
    override fun toString(): String = "$provider:/" + segments.joinToString("/")

    companion object {
        fun isValidSegment(segment: String): Boolean =
            segment.isNotEmpty() &&
                segment != "." &&
                segment != ".." &&
                segment.none { it == '/' || it == '\u0000' }

        /** Обернена операція до [toString]. Кидає [IllegalArgumentException] за некоректного вводу. */
        fun parse(text: String): StoragePath {
            val colon = text.indexOf(':')
            require(colon > 0 && text.startsWith("/", colon + 1)) { "Not a storage path: $text" }
            val provider = ProviderId(text.substring(0, colon))
            val rest = text.substring(colon + 2)
            val segments = if (rest.isEmpty()) emptyList() else rest.split('/')
            return StoragePath(provider, segments)
        }
    }
}
