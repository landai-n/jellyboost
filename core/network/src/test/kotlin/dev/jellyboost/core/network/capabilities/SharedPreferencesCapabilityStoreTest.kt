package dev.jellyboost.core.network.capabilities

import android.content.SharedPreferences
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.SERVER_A
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.SERVER_B
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_ALEX
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SharedPreferencesCapabilityStoreTest {
    private val backing = mutableMapOf<String, String?>()
    private val editor =
        mockk<SharedPreferences.Editor> {
            every { putString(any(), any()) } answers {
                backing[firstArg()] = secondArg()
                self as SharedPreferences.Editor
            }
            every { apply() } returns Unit
        }
    private val preferences =
        mockk<SharedPreferences> {
            every { getString(any(), any()) } answers { backing[firstArg()] ?: secondArg() }
            every { edit() } returns editor
        }

    @Test
    fun `values are kept per server and user`() =
        runTest {
            val store = SharedPreferencesCapabilityStore(lazyOf(preferences), StandardTestDispatcher(testScheduler))

            store.write(SERVER_A, USER_ALEX, ServerKind.JELLYBOOST)
            store.write(SERVER_A, USER_SAM, ServerKind.STOCK)

            store.read(SERVER_A, USER_ALEX) shouldBe ServerKind.JELLYBOOST
            store.read(SERVER_A, USER_SAM) shouldBe ServerKind.STOCK
            store.read(SERVER_B, USER_ALEX) shouldBe null
        }

    @Test
    fun `unknown is never stored, and a name that no longer decodes reads as absent`() =
        runTest {
            val store = SharedPreferencesCapabilityStore(lazyOf(preferences), StandardTestDispatcher(testScheduler))

            store.write(SERVER_A, USER_ALEX, ServerKind.UNKNOWN)
            store.read(SERVER_A, USER_ALEX) shouldBe null

            backing["$SERVER_A/$USER_ALEX"] = "SOMETHING_RENAMED"
            store.read(SERVER_A, USER_ALEX) shouldBe null
        }
}
