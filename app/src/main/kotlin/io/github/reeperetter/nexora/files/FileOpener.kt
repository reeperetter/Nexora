package io.github.reeperetter.nexora.files

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.nexora.core.model.FileEntry
import dev.nexora.data.local.LocalStorageProvider
import io.github.reeperetter.nexora.R
import javax.inject.Inject
import javax.inject.Singleton

/** Жоден застосунок на пристрої не вміє відкрити цей тип файлу. */
class NoAppToOpenException : Exception("No application can open this file")

/** Файл неможливо передати іншому застосунку (інше сховище або шлях поза дозволеними). */
class CannotOpenException(cause: Throwable? = null) : Exception("Cannot open this file", cause)

/**
 * Відкриває файл у стороннього застосунку (розділ 13.1 і 13.4 ТЗ).
 *
 * Локальні файли віддаються через [FileProvider] з тимчасовим дозволом на читання, без `file://`.
 * Файли з інших сховищ (SAF, мережа, архіви) потребуватимуть тимчасової копії, це буде додано з їхніми провайдерами.
 */
@Singleton
class FileOpener @Inject constructor(private val local: LocalStorageProvider) {

    /**
     * Запускає перегляд файлу. [chooser] = `true` завжди показує вибір застосунку,
     * інакше система використає програму за замовчуванням або запропонує вибір сама.
     * Повертає `null` за успіху, інакше причину невдачі.
     */
    fun open(context: Context, entry: FileEntry, chooser: Boolean): Throwable? {
        if (entry.path.provider != local.id) return CannotOpenException()
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local.nativePath(entry.path).toFile())
        } catch (e: IllegalArgumentException) {
            return CannotOpenException(e)
        }

        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType(entry.name))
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

    private fun mimeType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
    }
}
