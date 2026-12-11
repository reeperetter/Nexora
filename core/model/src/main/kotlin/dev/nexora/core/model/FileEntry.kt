package dev.nexora.core.model

enum class FileKind { File, Directory, Symlink, Other }

/** Запис каталогу. Необов'язкові поля `null`, якщо провайдер їх не надає. */
data class FileEntry(
    val path: StoragePath,
    val kind: FileKind,
    val sizeBytes: Long? = null,
    val modifiedAtMillis: Long? = null,
    val mimeType: String? = null,
    val isHidden: Boolean = path.name.startsWith("."),
    val symlinkTarget: String? = null,
) {
    init {
        require(sizeBytes == null || sizeBytes >= 0) { "sizeBytes must not be negative" }
    }

    val name: String get() = path.name
    val isDirectory: Boolean get() = kind == FileKind.Directory
}
