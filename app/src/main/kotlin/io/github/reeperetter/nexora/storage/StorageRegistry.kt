package io.github.reeperetter.nexora.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.data.local.LocalStorageProvider
import dev.nexora.data.saf.SafStorageProvider
import io.github.reeperetter.nexora.R
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Опис сховища для інтерфейсу. [canRemoveAccess] істинне для сховищ, доступ до яких надавав користувач. */
data class StorageInfo(val id: ProviderId, val label: String, val canRemoveAccess: Boolean)

/**
 * Усі доступні сховища: внутрішня пам'ять і дерева SAF, до яких користувач дав постійний доступ
 * (розділ 4.2 ТЗ). Перелік SAF береться з системних постійних дозволів, тому окремо нічого не зберігається.
 */
@Singleton
class StorageRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val local: LocalStorageProvider,
) {
    private class Entry(val info: StorageInfo, val provider: StorageProvider, val treeUri: Uri?)

    private val resolver: ContentResolver get() = context.contentResolver
    private val entries = MutableStateFlow(build())

    /** Поточний перелік для вибору в інтерфейсі. */
    private val infoState = MutableStateFlow(entries.value.map { it.info })
    val storages: StateFlow<List<StorageInfo>> = infoState.asStateFlow()

    fun find(id: ProviderId): StorageProvider? = entries.value.firstOrNull { it.info.id == id }?.provider

    /**
     * URI документа на сховищі SAF для передачі іншому застосунку; `null`, якщо [path] не належить SAF-сховищу.
     * Дозвіл на читання видається разом з наміром, а покриває його наш постійний доступ до дерева.
     */
    suspend fun documentUri(path: StoragePath): Uri? {
        val entry = entries.value.firstOrNull { it.info.id == path.provider } ?: return null
        val tree = entry.treeUri ?: return null
        val provider = entry.provider as? SafStorageProvider ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(tree, provider.documentId(path))
    }

    /** Запам'ятовує доступ до обраного дерева й повертає ідентифікатор нового сховища. */
    fun addTree(uri: Uri): Result<ProviderId> = runCatching {
        require(DocumentsContract.isTreeUri(uri)) { "Not a document tree: $uri" }
        resolver.takePersistableUriPermission(uri, PERMISSION_FLAGS)
        refresh()
        providerIdFor(uri)
    }

    /** Забирає постійний доступ до сховища; файли на ньому не змінюються. */
    fun remove(id: ProviderId) {
        val entry = entries.value.firstOrNull { it.info.id == id && it.treeUri != null } ?: return
        runCatching { resolver.releasePersistableUriPermission(entry.treeUri!!, PERMISSION_FLAGS) }
        refresh()
    }

    fun refresh() {
        val next = build()
        entries.value = next
        infoState.value = next.map { it.info }
    }

    private fun build(): List<Entry> {
        val internal = Entry(
            info = StorageInfo(local.id, context.getString(R.string.files_root), canRemoveAccess = false),
            provider = local,
            treeUri = null,
        )
        val trees = resolver.persistedUriPermissions
            .filter { it.isReadPermission && it.isWritePermission && DocumentsContract.isTreeUri(it.uri) }
            .map { it.uri }
            .distinct()
            .map { uri ->
                val id = providerIdFor(uri)
                Entry(
                    info = StorageInfo(id, labelFor(DocumentsContract.getTreeDocumentId(uri)), canRemoveAccess = true),
                    provider = SafStorageProvider(id, ContentResolverSafBackend(resolver, uri), ::mimeTypeFor),
                    treeUri = uri,
                )
            }
        return listOf(internal) + trees
    }

    private fun providerIdFor(treeUri: Uri): ProviderId {
        val safe = DocumentsContract.getTreeDocumentId(treeUri)
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .trim('-')
        return ProviderId("saf-$safe")
    }

    /** Назва тому з системи (наприклад, «SD-карта»), для вкладеної папки додається її назва. */
    private fun labelFor(treeDocumentId: String): String {
        val volumeId = treeDocumentId.substringBefore(':')
        val path = treeDocumentId.substringAfter(':', "")
        val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
        val volume = volumes.firstOrNull { (if (it.isPrimary) "primary" else it.uuid) == volumeId }
        val volumeLabel = volume?.getDescription(context) ?: volumeId
        return if (path.isEmpty()) volumeLabel else "$volumeLabel · ${path.substringAfterLast('/')}"
    }

    private fun mimeTypeFor(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private companion object {
        const val PERMISSION_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
