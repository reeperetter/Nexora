package dev.nexora.core.storage.testing

import dev.nexora.core.model.Capability
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StoragePath
import kotlin.test.Test
import kotlin.test.assertTrue

class InMemoryStorageProviderTest {
    private val id = ProviderId("memory")

    @Test
    fun passesTheStorageProviderContract() {
        StorageProviderContract.runAll { ProviderFixture(InMemoryStorageProvider(id), StoragePath(id)) }
    }

    @Test
    fun passesTheContractWithoutOptionalCapabilities() {
        val minimal = setOf(Capability.Write)
        StorageProviderContract.runAll {
            ProviderFixture(InMemoryStorageProvider(id, capabilities = minimal), StoragePath(id))
        }
    }

    @Test
    fun contractIsNotEmpty() {
        assertTrue(StorageProviderContract.caseNames.size >= 20)
    }
}
