package io.github.reeperetter.nexora.di

import android.os.Environment
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.nexora.core.operations.OperationEngine
import dev.nexora.core.operations.OperationQueue
import dev.nexora.data.local.LocalStorageProvider
import io.github.reeperetter.nexora.storage.StorageRegistry
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Область, що живе стільки ж, скільки процес застосунку. */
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

    /** Сховища додаються під час роботи (SD-карти, USB), тому провайдери шукаються в реєстрі, а не в наборі. */
    @Provides
    @Singleton
    fun operationEngine(registry: StorageRegistry): OperationEngine =
        OperationEngine(providers = { id -> registry.find(id) })

    @Provides
    @Singleton
    fun operationQueue(engine: OperationEngine, @ApplicationScope scope: CoroutineScope): OperationQueue =
        OperationQueue(engine, scope)
}
