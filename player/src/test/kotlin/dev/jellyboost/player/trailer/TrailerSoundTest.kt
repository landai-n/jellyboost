package dev.jellyboost.player.trailer

import android.media.AudioManager
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TrailerSoundTest {
    /** The system's focus stack as far as this request goes: on it from a grant until abandoned. */
    private class FakePort(
        var grant: Boolean = true,
    ) : AudioFocusPort {
        val calls = mutableListOf<String>()
        var onStack = false

        override fun request(): Boolean {
            calls += "request"
            if (grant) onStack = true
            return grant
        }

        override fun abandon() {
            calls += "abandon"
            onStack = false
        }
    }

    private val port = FakePort()
    private val volumes = mutableListOf<Float>()
    private val muted = mutableListOf<Boolean>()
    private val sound = TrailerSound(port, applyVolume = { volumes += it }, onMuted = { muted += it })

    @Test
    fun `muting asks nothing of the system`() {
        sound.setMuted(true)

        port.calls shouldBe emptyList()
        volumes shouldContainExactly listOf(0f)
        muted shouldContainExactly listOf(true)
    }

    @Test
    fun `sound on asks for focus first and plays at full volume once granted`() {
        sound.setMuted(false)

        port.calls shouldContainExactly listOf("request")
        port.onStack shouldBe true
        volumes shouldContainExactly listOf(1f)
        muted shouldContainExactly listOf(false)
    }

    @Test
    fun `refused focus stays muted`() {
        port.grant = false

        sound.setMuted(false)

        port.onStack shouldBe false
        volumes shouldContainExactly listOf(0f)
        muted shouldContainExactly listOf(true)
    }

    @Test
    fun `muting gives focus back`() {
        sound.setMuted(false)
        sound.setMuted(true)

        port.onStack shouldBe false
        port.calls shouldContainExactly listOf("request", "abandon")
    }

    @Test
    fun `losing focus mutes and gives focus back, transient and ducking losses included`() {
        for (loss in listOf(
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
        )) {
            sound.setMuted(false)
            port.onStack shouldBe true

            sound.onFocusChange(loss)

            port.onStack shouldBe false
            muted.last() shouldBe true
            volumes.last() shouldBe 0f
        }
    }

    @Test
    fun `release gives focus back after a transient loss, and while held`() {
        sound.setMuted(false)
        sound.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        sound.release()

        port.onStack shouldBe false
        port.calls shouldContainExactly listOf("request", "abandon")

        sound.setMuted(false)
        sound.release()

        port.onStack shouldBe false
    }

    @Test
    fun `a gain does not mute`() {
        sound.setMuted(false)
        sound.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)

        port.onStack shouldBe true
        muted shouldContainExactly listOf(false)
    }

    @Test
    fun `pausing with sound on gives focus back and keeps the sound-on choice`() {
        sound.setMuted(false)

        sound.pause()

        port.onStack shouldBe false
        port.calls shouldContainExactly listOf("request", "abandon")
        muted shouldContainExactly listOf(false)
    }

    @Test
    fun `resuming with sound on asks for focus again`() {
        sound.setMuted(false)
        sound.pause()

        sound.resume()

        port.onStack shouldBe true
        port.calls shouldContainExactly listOf("request", "abandon", "request")
        muted.last() shouldBe false
        volumes.last() shouldBe 1f
    }

    @Test
    fun `resuming with sound on when focus is refused resumes muted`() {
        sound.setMuted(false)
        sound.pause()
        port.grant = false

        sound.resume()

        port.onStack shouldBe false
        muted.last() shouldBe true
        volumes.last() shouldBe 0f
    }

    @Test
    fun `pausing and resuming muted asks nothing of the system`() {
        sound.setMuted(true)
        sound.pause()
        sound.resume()

        port.calls shouldBe emptyList()
    }

    @Test
    fun `a sound-on trailer muted by a loss stays muted on resume`() {
        sound.setMuted(false)
        sound.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        sound.pause()
        sound.resume()

        port.calls shouldContainExactly listOf("request", "abandon")
        muted.last() shouldBe true
    }
}
