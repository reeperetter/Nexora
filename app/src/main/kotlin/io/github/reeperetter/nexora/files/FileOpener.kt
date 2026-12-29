package io.github.reeperetter.nexora.files

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.StorageError
import dev.nexora.data.local.LocalStorageProvider
import io.github.reeperetter.nexora.R
import io.github.reeperetter.nexora.storage.StorageRegistry
import javax.inject.Inject
import javax.inject.Singleton

/** Жоден застосунок на пристрої не вміє відкрити цей тип файлу. */
class NoAppToOpenException : Exception("No application can open this file")

/** Файл неможливо передати іншому застосунку (немає доступу, шлях поза дозволеними). */
class CannotOpenException(cause: Throwable? = null) : Exception("Cannot open this file", cause)

/**
 * Відкриває файл у стороннього застосунку (розділ 13.1 і 13.4 ТЗ).
 *
 * Локальні файли віддаються через [FileProvider] з тимчасовим дозволом на читання, без `file://`.
 * Файли на SD-картках і USB (SAF) віддаються за URI документа, який покриває наш постійний доступ до дерева,
 * тому копіювати їх на пристрій не потрібно. Мережеві сховища й архіви потребуватимуть тимчасової копії,
 * це буде додано з їхніми провайдерами.
 */
@Singleton
class FileOpener @Inject constructor(
    private val local: LocalStorageProvider,
    private val registry: StorageRegistry,
) {

    /**
     * Запускає перегляд файлу. [chooser] = `true` завжди показує вибір застосунку,
     * інакше система використає програму за замовчуванням або запропонує вибір сама.
     * Повертає `null` за успіху, інакше причину невдачі.
     */
    suspend fun open(context: Context, entry: FileEntry, chooser: Boolean): Throwable? {
        val uri = try {
            uriFor(context, entry)
        } catch (e: StorageError) {
            return CannotOpenException(e)
        } ?: return CannotOpenException()

        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, entry.mimeType ?: mimeType(entry.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        view.clipData = ClipData.newRawUri(entry.name, uri)

        val intent = if (chooser) Intent.createChooser(view, context.getString(R.string.open_with_title)) else view
        return try {
            context.startActivity(intent)
            null
        } catch (e: ActivityNotFoundException) {
            NoAppToOpenException()
        }
    }

    private suspend fun uriFor(context: Context, entry: FileEntry): Uri? =
        if (entry.path.provider == local.id) {
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local.nativePath(entry.path).toFile())
            } catch (e: IllegalArgumentException) {
                null
            }
        } else {
            registry.documentUri(entry.path)
        }

    private fun mimeType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
    }
}
