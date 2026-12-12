package dev.jellyboost.core.network.capabilities

import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class InMemoryCapabilityStore : CapabilityStore {
    val values = ConcurrentHashMap<Pair<UUID, UUID>, ServerKind>()

    override suspend fun read(
        serverId: UUID,
        userId: UUID,
    ): ServerKind? = values[serverId to userId]

    override suspend fun write(
        serverId: UUID,
        userId: UUID,
        kind: ServerKind,
    ) {
        values[serverId to userId] = kind
    }
}

/** A repository over [server] whose coroutines run on the test's virtual clock. */
internal fun TestScope.capabilitiesOver(
    server: FakeServer,
    session: TestSession = TestSession(),
    store: CapabilityStore = InMemoryCapabilityStore(),
    scope: CoroutineScope = backgroundScope,
): ServerCapabilitiesRepository =
    ServerCapabilitiesRepository(
        sessionStateHolder = session.holder,
        api = session.api(server),
        store = store,
        scope = scope,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

/** Keeps [ServerCapabilitiesRepository.capabilities] subscribed for the rest of the test, as a screen would. */
internal fun TestScope.observe(repository: ServerCapabilitiesRepository) =
    backgroundScope.launch { repository.capabilities.collect {} }
