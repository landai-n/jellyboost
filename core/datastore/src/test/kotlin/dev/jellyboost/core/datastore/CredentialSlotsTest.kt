package dev.jellyboost.core.datastore

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

class CredentialSlotsTest {
    private val prefs = InMemorySharedPreferences()
    private val slots = CredentialSlots(prefs)

    private val serverA = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val serverB = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val sam = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val mika = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val samOnA = StoredSession(serverId = serverA, userId = sam, accessToken = "token-sam-a")
    private val mikaOnA = StoredSession(serverId = serverA, userId = mika, accessToken = "token-mika-a")
    private val samOnB = StoredSession(serverId = serverB, userId = sam, accessToken = "token-sam-b")

    @Test
    @DisplayName("each account keeps its own token and the last saved one is active")
    fun slotsAreIndependent() {
        slots.saveActive(samOnA)
        slots.saveActive(mikaOnA)

        slots.active() shouldBe mikaOnA
        slots.account(serverA, sam) shouldBe samOnA
        slots.account(serverA, mika) shouldBe mikaOnA
    }

    @Test
    @DisplayName("the same user id on two servers holds two tokens")
    fun sameUserTwoServers() {
        slots.saveActive(samOnA)
        slots.saveActive(samOnB)

        slots.account(serverA, sam)?.accessToken shouldBe "token-sam-a"
        slots.account(serverB, sam)?.accessToken shouldBe "token-sam-b"
    }

    @Test
    @DisplayName("held lists ids only, for every slot")
    fun heldIsIdsOnly() {
        slots.saveActive(samOnA)
        slots.saveActive(samOnB)

        slots.held() shouldContainExactlyInAnyOrder
            setOf(SavedAccountKey(serverA, sam), SavedAccountKey(serverB, sam))
    }

    @Test
    @DisplayName("sign-out drops the active token only and leaves nobody active")
    fun clearActiveKeepsOtherSlots() {
        slots.saveActive(samOnA)
        slots.saveActive(mikaOnA)

        slots.clearActive()

        slots.active().shouldBeNull()
        slots.account(serverA, mika).shouldBeNull()
        slots.account(serverA, sam) shouldBe samOnA
    }

    @Test
    @DisplayName("forgetting the active account also clears the pointer")
    fun forgetActive() {
        slots.saveActive(samOnA)

        slots.forget(serverA, sam)

        slots.active().shouldBeNull()
        slots.held().shouldBeEmpty()
    }

    @Test
    @DisplayName("forgetting another account leaves the active session alone")
    fun forgetOther() {
        slots.saveActive(samOnA)
        slots.saveActive(mikaOnA)

        slots.forget(serverA, sam)

        slots.active() shouldBe mikaOnA
    }

    @Test
    @DisplayName("forgetting a server drops all of its tokens and none of another server's")
    fun forgetServer() {
        slots.saveActive(samOnA)
        slots.saveActive(mikaOnA)
        slots.saveActive(samOnB)

        slots.forgetServer(serverA)

        slots.held() shouldContainExactlyInAnyOrder setOf(SavedAccountKey(serverB, sam))
        slots.active() shouldBe samOnB
    }

    @Test
    @DisplayName("a single-slot store from before multi-slot restores and moves into its slot")
    fun migratesSingleSlot() {
        prefs.values[CredentialSlots.KEY_SERVER_ID] = serverA.toString()
        prefs.values[CredentialSlots.KEY_USER_ID] = sam.toString()
        prefs.values[CredentialSlots.KEY_ACCESS_TOKEN] = "token-sam-a"

        slots.active() shouldBe samOnA
        prefs.values.containsKey(CredentialSlots.KEY_ACCESS_TOKEN) shouldBe false
        slots.held() shouldContainExactlyInAnyOrder setOf(SavedAccountKey(serverA, sam))
    }

    @Test
    @DisplayName("a pointer that is not a pair of UUIDs throws, so the store can count it as lost")
    fun unparseablePointer() {
        prefs.values[CredentialSlots.KEY_SERVER_ID] = "not-a-uuid"
        prefs.values[CredentialSlots.KEY_USER_ID] = sam.toString()

        shouldThrow<IllegalArgumentException> { slots.active() }
    }

    @Test
    @DisplayName("toString never prints a token")
    fun toStringRedacts() {
        slots.saveActive(samOnA)

        slots.toString() shouldNotContain "token-sam-a"
        slots.toString() shouldNotContain serverA.toString()
    }
}
