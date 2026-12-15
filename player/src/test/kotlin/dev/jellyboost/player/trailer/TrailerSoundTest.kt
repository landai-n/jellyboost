package dev.jellyboost.player.trailer

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TrailerSoundTest {
    private class FakeFocus(
        var grant: Boolean = true,
    ) : TrailerFocus {
        val calls = mutableListOf<String>()
        var held = false

        override fun request(): Boolean {
            calls += "request"
            if (grant) held = true
            return held
        }

        override fun abandon() {
            calls += "abandon"
            held = false
        }
    }

    private val focus = FakeFocus()
    private val volumes = mutableListOf<Float>()
    private val muted = mutableListOf<Boolean>()
    private val sound = TrailerSound(focus, applyVolume = { volumes += it }, onMuted = { muted += it })

    @Test
    fun `muting asks nothing of the system`() {
        sound.setMuted(true)

        focus.calls shouldContainExactly listOf("abandon")
        focus.held shouldBe false
        volumes shouldContainExactly listOf(0f)
        muted shouldContainExactly listOf(true)
    }

    @Test
    fun `sound on asks for focus first and plays at full volume once granted`() {
        sound.setMuted(false)

        focus.calls shouldContainExactly listOf("request")
        focus.held shouldBe true
        volumes shouldContainExactly listOf(1f)
        muted shouldContainExactly listOf(false)
    }

    @Test
    fun `refused focus stays muted`() {
        focus.grant = false

        sound.setMuted(false)

        focus.held shouldBe false
        volumes shouldContainExactly listOf(0f)
        muted shouldContainExactly listOf(true)
    }

    @Test
    fun `losing focus mutes again and gives it back, and release gives it back too`() {
        sound.setMuted(false)
        sound.setMuted(true)

        focus.held shouldBe false
        muted shouldContainExactly listOf(false, true)

        sound.setMuted(false)
        sound.release()

        focus.held shouldBe false
    }
}
