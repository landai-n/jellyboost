package dev.jellyboost.app

import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ServerProbeResult
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class ConnectionStatusTest {
    @Test
    @DisplayName("an online app has no status to show")
    fun onlineHasNoStatus() {
        ConnectionState.ONLINE.toStatus() shouldBe null
    }

    @Test
    @DisplayName("each offline reason maps to its own status")
    fun offlineReasonsMapToTheirOwnStatus() {
        ConnectionState.OFFLINE_NO_NETWORK.toStatus() shouldBe ConnectionStatus.NO_NETWORK
        ConnectionState.OFFLINE_SERVER_UNREACHABLE.toStatus() shouldBe ConnectionStatus.SERVER_UNREACHABLE
        ConnectionState.OFFLINE_SERVER_INCOMPATIBLE.toStatus() shouldBe ConnectionStatus.SERVER_INCOMPATIBLE
        ConnectionState.OFFLINE_FORCED.toStatus() shouldBe ConnectionStatus.FORCED
    }

    @Test
    @DisplayName("an incompatible server's copy names the server, its version and the one required")
    fun incompatibleCopyCarriesItsDetails() {
        ConnectionState.OFFLINE_SERVER_INCOMPATIBLE.toStatusCopy(TOO_OLD) shouldBe
            ConnectionStatusCopy(ConnectionStatus.SERVER_INCOMPATIBLE, details = TOO_OLD)
    }

    @Test
    @DisplayName("without its details yet, an incompatible server reads as unreachable rather than as a broken message")
    fun incompatibleWithoutDetailsReadsAsUnreachable() {
        ConnectionState.OFFLINE_SERVER_INCOMPATIBLE.toStatusCopy(null) shouldBe
            ConnectionStatusCopy(ConnectionStatus.SERVER_UNREACHABLE)
    }

    @Test
    @DisplayName("the other states carry no details, even while stale ones linger")
    fun otherStatesCarryNoArguments() {
        ConnectionState.ONLINE.toStatusCopy(TOO_OLD) shouldBe null
        ConnectionState.OFFLINE_SERVER_UNREACHABLE.toStatusCopy(TOO_OLD) shouldBe
            ConnectionStatusCopy(ConnectionStatus.SERVER_UNREACHABLE)
        ConnectionState.OFFLINE_FORCED.toStatusCopy(TOO_OLD) shouldBe ConnectionStatusCopy(ConnectionStatus.FORCED)
    }

    @Test
    @DisplayName("an incompatible server offers a retry: an upgrade on the server is the fix")
    fun incompatibleOffersRetry() {
        (ConnectionStatus.SERVER_INCOMPATIBLE.actionLabelRes != null) shouldBe true
    }

    @Test
    @DisplayName("every status explains itself with its own message")
    fun everyStatusHasItsOwnMessage() {
        val messages = ConnectionStatus.entries.map { it.messageRes }
        messages.distinct().size shouldBe ConnectionStatus.entries.size
        messages.all { it != 0 } shouldBe true
    }

    @Test
    @DisplayName("only the recoverable reasons offer an action")
    fun onlyRecoverableReasonsOfferAnAction() {
        // Nothing to retry while there is no network at all.
        ConnectionStatus.NO_NETWORK.actionLabelRes shouldBe null
        (ConnectionStatus.SERVER_UNREACHABLE.actionLabelRes != null) shouldBe true
        (ConnectionStatus.FORCED.actionLabelRes != null) shouldBe true
    }

    private companion object {
        val TOO_OLD =
            ServerProbeResult.Incompatible(serverName = "test-server", version = "10.11.11", requiredVersion = "12.0")
    }
}
