package dev.jellyboost.core.network.capabilities

import android.content.Context
import android.content.SharedPreferences
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The last confirmed [ServerKind] per server **and** user: two accounts on one server are kept apart, and
 * the offline app still knows which surfaces the account had. Only a definite answer is stored, never
 * [ServerKind.UNKNOWN].
 */
internal interface CapabilityStore {
    suspend fun read(
        serverId: UUID,
        userId: UUID,
    ): ServerKind?

    suspend fun write(
        serverId: UUID,
        userId: UUID,
        kind: ServerKind,
    )
}

/**
 * A file of its own: a disposable server-derived cache that one probe rebuilds. A stored name that no longer
 * decodes reads as absent.
 */
@Singleton
internal class SharedPreferencesCapabilityStore(
    private val preferences: Lazy<SharedPreferences>,
    private val ioDispatcher: CoroutineDispatcher,
) : CapabilityStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(lazy { context.getSharedPreferences(STORE_NAME, Context.MODE_PRIVATE) }, ioDispatcher)

    override suspend fun read(
        serverId: UUID,
        userId: UUID,
    ): ServerKind? =
        withContext(ioDispatcher) {
            val name = preferences.value.getString(key(serverId, userId), null)
            ServerKind.entries.firstOrNull { it.name == name && it != ServerKind.UNKNOWN }
        }

    override suspend fun write(
        serverId: UUID,
        userId: UUID,
        kind: ServerKind,
    ) {
        if (kind == ServerKind.UNKNOWN) return
        withContext(ioDispatcher) {
            preferences.value
                .edit()
                .putString(key(serverId, userId), kind.name)
                .apply()
        }
    }

    private fun key(
        serverId: UUID,
        userId: UUID,
    ) = "$serverId/$userId"

    private companion object {
        const val STORE_NAME = "server_capabilities"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface CapabilitiesModule {
    @Binds
    @Singleton
    fun bindCapabilityStore(impl: SharedPreferencesCapabilityStore): CapabilityStore
}
