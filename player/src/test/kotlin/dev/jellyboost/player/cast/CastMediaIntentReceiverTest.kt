package dev.jellyboost.player.cast

import android.view.KeyEvent
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * The framework's cast media session toggles playback on a media key and swallows every other one, so
 * a system surface that maps the notification's ✕ to a stop key would do nothing. Found on the
 * 2026-12-11 device walk, where the ✕ did nothing on the test tablet's OEM ROM.
 */
class CastMediaIntentReceiverTest {
    @Test
    fun `a stop key stops casting`() {
        isStopCastingKey(KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.ACTION_DOWN) shouldBe true
    }

    @Test
    fun `a close key stops casting`() {
        isStopCastingKey(KeyEvent.KEYCODE_MEDIA_CLOSE, KeyEvent.ACTION_DOWN) shouldBe true
    }

    @Test
    fun `the key-up of the same press does nothing more`() {
        isStopCastingKey(KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.ACTION_UP) shouldBe false
    }

    @Test
    fun `play and pause stay the framework's`() {
        isStopCastingKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN) shouldBe false
        isStopCastingKey(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.ACTION_DOWN) shouldBe false
    }
}
