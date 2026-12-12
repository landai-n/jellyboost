package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import io.mockk.every
import io.mockk.mockk
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import java.util.UUID
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/**
 * The real [ApiClientProvider] and [SessionStateHolder] over a stubbed SDK client whose base URL and token
 * follow `update` like the real one, so sign-in, switch and sign-out move them exactly as the app does.
 */
internal class TestSession {
    @Volatile private var baseUrl: String? = null

    @Volatile private var token: String? = null

    /** Runs whenever the client's token is read, e.g. to switch the session between two identity reads. */
    @Volatile
    var onTokenRead: () -> Unit = {}

    val apiClient: ApiClient =
        mockk {
            every { baseUrl } answers { this@TestSession.baseUrl }
            every { accessToken } answers {
                onTokenRead()
                token
            }
            every { clientInfo } returns ClientInfo(name = "Jellyboost", version = "1.0")
            every { deviceInfo } returns DeviceInfo(id = "device-id", name = "test tablet")
            every { update(any(), any(), any(), any()) } answers {
                this@TestSession.baseUrl = firstArg()
                token = secondArg()
            }
            every { createUrl(any(), any(), any(), any()) } answers {
                checkNotNull(this@TestSession.baseUrl) { "no base URL" } + firstArg<String>()
            }
        }

    val provider = ApiClientProvider(mockk(), mockk()) { apiClient }
    val holder = SessionStateHolder()

    fun signIn(
        serverId: UUID = SERVER_A,
        userId: UUID = USER_ALEX,
        serverUrl: String = SERVER_URL,
        accessToken: String = TOKEN,
    ): SessionIdentity {
        val identity = SessionIdentity(serverId, userId, holder.nextGeneration())
        provider.useSession(serverUrl, accessToken, identity)
        holder.update(
            SessionState.LoggedIn(
                serverId = serverId,
                userId = userId,
                userName = "alex",
                serverName = "test-server",
                serverVersion = "10.11.11",
                generation = identity.generation,
            ),
        )
        return identity
    }

    fun signOut() {
        provider.clearSession()
        holder.update(SessionState.LoggedOut)
    }

    /** Runs after a seam request is built and before the auth interceptor sees it, e.g. to move the address. */
    @Volatile
    var beforeAuth: (Request) -> Unit = {}

    /** A seam client whose calls complete on the calling thread, answered by [server]. */
    fun client(server: FakeServer): OkHttpClient =
        OkHttpClient
            .Builder()
            .dispatcher(Dispatcher(DirectExecutor()))
            .addInterceptor { chain -> chain.proceed(chain.request().also { beforeAuth(it) }) }
            .addInterceptor(JellyboostAuthInterceptor(provider))
            .addInterceptor(server)
            .build()

    fun api(server: FakeServer): JellyboostApi = JellyboostApi(client(server), provider)

    companion object {
        const val SERVER_URL = "http://192.168.1.10:8096"
        const val OTHER_ADDRESS = "https://test-server:8920"
        const val TOKEN = "seam-test-access-token"
        val SERVER_A: UUID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001")
        val SERVER_B: UUID = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002")
        val USER_ALEX: UUID = UUID.fromString("11111111-0000-0000-0000-00000000000a")
        val USER_SAM: UUID = UUID.fromString("22222222-0000-0000-0000-00000000000b")
    }
}

private class DirectExecutor : AbstractExecutorService() {
    @Volatile private var shutdown = false

    override fun execute(command: Runnable) = command.run()

    override fun shutdown() {
        shutdown = true
    }

    override fun shutdownNow(): MutableList<Runnable> {
        shutdown = true
        return mutableListOf()
    }

    override fun isShutdown() = shutdown

    override fun isTerminated() = shutdown

    override fun awaitTermination(
        timeout: Long,
        unit: TimeUnit,
    ) = true
}
