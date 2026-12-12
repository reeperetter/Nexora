package dev.nexora.core.storage.testing

import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider

/**
 * Окреме середовище для одного контрактного сценарію.
 *
 * [root] має існувати як порожній каталог провайдера. [cleanup] викликається після сценарію.
 */
class ProviderFixture(
    val provider: StorageProvider,
    val root: StoragePath,
    val cleanup: () -> Unit = {},
)
