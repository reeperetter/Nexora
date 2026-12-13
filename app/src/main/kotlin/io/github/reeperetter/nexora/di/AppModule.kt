package io.github.reeperetter.nexora.di

import android.os.Environment
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dev.nexora.core.operations.OperationEngine
import dev.nexora.core.operations.OperationQueue
import dev.nexora.core.storage.StorageProvider
import dev.nexora.data.local.LocalStorageProvider
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Область, що живе стільки, скільки процес застосунку. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Внутрішня пам'ять пристрою. Доступ до всіх файлів буде додано з екраном дозволів. */
    @Suppress("DEPRECATION")
    @Provides
    @Singleton
    fun localStorageProvider(): LocalStorageProvider =
        LocalStorageProvider(Environment.getExternalStorageDirectory().toPath())

    @Provides
    @Singleton
    @IntoSet
    fun localAsProvider(local: LocalStorageProvider): StorageProvider = local

    @Provides
    @Singleton
    fun operationEngine(providers: Set<@JvmSuppressWildcards StorageProvider>): OperationEngine =
        OperationEngine(providers = { id -> providers.firstOrNull { it.id == id } })

    @Provides
    @Singleton
    fun operationQueue(engine: OperationEngine, @ApplicationScope scope: CoroutineScope): OperationQueue =
        OperationQueue(engine, scope)
}
