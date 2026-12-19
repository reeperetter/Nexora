package dev.nexora.core.archive

import dev.nexora.core.model.StoragePath

/** Розібране ім'я запису ZIP. Небезпечні імена відхиляються ще до запису на диск. */
sealed interface ZipEntryName {
    data class Valid(val segments: List<String>, val isDirectory: Boolean) : ZipEntryName
    data class Rejected(val reason: String) : ZipEntryName
}

/**
 * Перетворює ім'я запису ZIP на безпечні сегменти шляху (захист від Zip Slip, розділ 9.5 ТЗ).
 *
 * Відхиляються: порожні імена, символ NUL, абсолютні шляхи (`/x`, `\x`, `C:\x`) та сегмент `..`.
 * Зворотні скісні риски вважаються роздільниками (так пишуть деякі програми для Windows).
 * Порожні сегменти й `.` безпечно відкидаються.
 */
fun parseZipEntryName(raw: String): ZipEntryName {
    if (raw.isEmpty()) return ZipEntryName.Rejected("empty name")
    if ('\u0000' in raw) return ZipEntryName.Rejected("NUL in name")
    val normalized = raw.replace('\\', '/')
    if (normalized.startsWith("/")) return ZipEntryName.Rejected("absolute path")
    if (normalized.length >= 2 && normalized[1] == ':' && normalized[0].isLetter()) {
        return ZipEntryName.Rejected("drive letter")
    }
    val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
    if (segments.isEmpty()) return ZipEntryName.Rejected("empty name")
    segments.firstOrNull { !StoragePath.isValidSegment(it) }?.let {
        return ZipEntryName.Rejected("invalid segment '$it'")
    }
    return ZipEntryName.Valid(segments, isDirectory = normalized.endsWith("/"))
}

/** Запис архіву має небезпечне ім'я й не був розпакований. */
class UnsafeEntryException(val entryName: String, val reason: String) :
    Exception("Unsafe archive entry '$entryName': $reason")

/** Архів перевищив ліміти розпакування (схоже на Zip Bomb). */
class ArchiveLimitException(message: String) : Exception(message)

/** Архів пошкоджений або обірваний. */
class CorruptArchiveException(cause: Throwable? = null) : Exception("The archive is damaged or truncated", cause)

/** Формат або варіант архіву не підтримується (наприклад, зашифрований ZIP). */
class UnsupportedArchiveException(message: String) : Exception(message)
