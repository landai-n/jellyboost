package dev.jellyboost.core.network.languages

import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.network.ApiClientProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.extensions.localizationApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.model.api.CultureDto
import org.jellyfin.sdk.model.api.UserConfiguration
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** The stock Jellyfin calls the languages settings make, behind an interface so they can be faked. */
internal interface LanguagesStockApi {
    /** `GET /Localization/Cultures`. */
    suspend fun getCultures(): List<CultureDto>

    /** `GET /Users/Me`'s configuration; `null` when the server sent none. */
    suspend fun getCurrentUserConfiguration(): UserConfiguration?

    /** `POST /Users/Configuration?userId=`: replaces the whole configuration. */
    suspend fun updateUserConfiguration(
        userId: UUID,
        configuration: UserConfiguration,
    )
}

@Singleton
internal class SdkLanguagesStockApi
    @Inject
    constructor(
        private val apiClientProvider: ApiClientProvider,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : LanguagesStockApi {
        override suspend fun getCultures(): List<CultureDto> =
            withContext(ioDispatcher) {
                apiClientProvider.apiClient.localizationApi
                    .getCultures()
                    .content
            }

        override suspend fun getCurrentUserConfiguration(): UserConfiguration? =
            withContext(ioDispatcher) {
                apiClientProvider.apiClient.userApi
                    .getCurrentUser()
                    .content.configuration
            }

        override suspend fun updateUserConfiguration(
            userId: UUID,
            configuration: UserConfiguration,
        ) {
            withContext(ioDispatcher) {
                apiClientProvider.apiClient.userApi.updateUserConfiguration(userId, configuration)
            }
        }
    }
