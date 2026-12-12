package dev.jellyboost.core.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.jellyboost.core.datastore.DeviceIdProvider
import dev.jellyboost.core.network.model.SessionIdentity
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.android.androidDevice
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the process-wide Jellyfin SDK objects. There is exactly one *session* [ApiClient] for the whole app
 * rather than one per server — it is designed to be re-pointed via [ApiClient.update], and one instance keeps
 * the OkHttp pool, base URL and token in one place. Repositories must never construct their own client. The
 * one other client, [authClient], carries no token and serves only the sign-in flow.
 *
 * The device *id* is deliberately NOT the SDK's default — see [deviceId].
 *
 * Both SDK objects are built on first *use*: construction costs a blocking `SharedPreferences` read (plus a
 * `commit()` fsync on first run), a `Settings.Global` binder read and Ktor/OkHttp setup, which anything
 * injecting this class would otherwise pay on the cold-start path. `by lazy`'s default mode makes it thread-safe.
 */
@Singleton
class ApiClientProvider
    internal constructor(
        private val applicationContext: Context,
        private val deviceIdProvider: DeviceIdProvider,
        /** How each of the two clients is built; a JVM test passes doubles, since the real ones need a device. */
        newClient: (ApiClientProvider) -> ApiClient,
    ) {
        @Inject
        constructor(
            @ApplicationContext applicationContext: Context,
            deviceIdProvider: DeviceIdProvider,
        ) : this(applicationContext, deviceIdProvider, { it.jellyfin.createApi() })

        /** Exposed for `jellyfin.discovery`; not for issuing API calls. */
        val jellyfin: Jellyfin by lazy {
            createJellyfin {
                context = applicationContext
                clientInfo = ClientInfo(name = CLIENT_NAME, version = CLIENT_VERSION)
                deviceInfo =
                    DeviceInfo(
                        id = deviceIdProvider.deviceId,
                        name = androidDevice(applicationContext).name,
                    )
            }
        }

        val apiClient: ApiClient by lazy { newClient(this) }

        /**
         * A random UUID persisted on first run, not the SDK's `ANDROID_ID` default: the SSAID is scoped per
         * signing key rather than per package, and a Jellyfin server keeps one token per (user, device id), so
         * debug and locally-signed release installs kept revoking each other's session.
         *
         * This is the id the server shows under Dashboard → Devices, and what playback reporting and Quick
         * Connect sessions are attributed to.
         */
        val deviceId: String? get() = jellyfin.deviceInfo?.id

        /**
         * Whose credentials the client is carrying right now, written by the same call that points it. The
         * session state says who the app *believes* it is; this says who a request would actually go out
         * as, and `SessionGate` refuses work while the two disagree.
         */
        @Volatile
        var sessionIdentity: SessionIdentity? = null
            private set

        /**
         * The client a sign-in talks through *before* it has a token: public users, branding, Quick Connect,
         * the credential exchange itself. Separate from [apiClient] so signing in as another account — or on
         * another server — while a session is active leaves that session's client alone until the new one
         * succeeds; it never carries a token.
         */
        val authClient: ApiClient by lazy { newClient(this) }

        /** Points [authClient] at a server for the pre-authentication calls; the session client is untouched. */
        fun useServer(baseUrl: String) {
            Timber.d("Pointing the sign-in client at %s (no credentials)", hostForLog(baseUrl))
            authClient.update(baseUrl = baseUrl, accessToken = null)
        }

        /** Serialises every change to [apiClient]'s base URL and token with the identity it is checked against. */
        private val pointing = Any()

        /** The token is never logged here or anywhere else. */
        fun useSession(
            baseUrl: String,
            accessToken: String,
            identity: SessionIdentity,
        ) = synchronized(pointing) {
            Timber.d("Pointing API client at %s with stored credentials", hostForLog(baseUrl))
            // Cleared first and set last: a reader in between sees no identity, never the wrong one.
            sessionIdentity = null
            apiClient.update(baseUrl = baseUrl, accessToken = accessToken)
            sessionIdentity = identity
        }

        /**
         * Keeps the current credentials — used when the server answered on another of its known addresses
         * (LAN ↔ remote). Distinct from [useServer], which drops the token because it changes *server*.
         *
         * Applied only while [expected] is still the session the client carries: a probe that started before a
         * switch must not point the new account's token at the old server. Returns whether it was applied.
         */
        fun useAddress(
            baseUrl: String,
            expected: SessionIdentity,
        ): Boolean =
            synchronized(pointing) {
                if (sessionIdentity != expected) {
                    Timber.d("Not re-pointing at %s: the session changed since the probe began", hostForLog(baseUrl))
                    return@synchronized false
                }
                Timber.d("Re-pointing API client at %s, keeping the session", hostForLog(baseUrl))
                apiClient.update(baseUrl = baseUrl)
                true
            }

        fun clearSession() =
            synchronized(pointing) {
                sessionIdentity = null
                apiClient.update(accessToken = null)
            }

        private companion object {
            /** Reported to the server; shown in Dashboard → Devices. */
            const val CLIENT_NAME = "Jellyboost"

            /** TODO: wire to the app's `versionName` once `:app` publishes one. */
            const val CLIENT_VERSION = "0.1.0"
        }
    }
