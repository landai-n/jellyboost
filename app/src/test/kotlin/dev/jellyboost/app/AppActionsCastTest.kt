package dev.jellyboost.app

import dev.jellyboost.core.network.ConnectionState
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * The 2026-12-11 device walk connected to a Chromecast from this bar while in a group: only the player's
 * cast button was guarded. The two must agree, and casting and SyncPlay never run together.
 */
class AppActionsCastTest {
    @Test
    fun `in a SyncPlay group the bar offers no cast button`() {
        showsCastButton(AppChromeState(ConnectionState.ONLINE, hasActiveSyncPlayGroup = true)) shouldBe false
    }

    @Test
    fun `out of a group the bar always offers it, offline included`() {
        showsCastButton(AppChromeState(ConnectionState.ONLINE, hasActiveSyncPlayGroup = false)) shouldBe true
        showsCastButton(AppChromeState(ConnectionState.OFFLINE_FORCED, hasActiveSyncPlayGroup = false)) shouldBe true
    }
}
