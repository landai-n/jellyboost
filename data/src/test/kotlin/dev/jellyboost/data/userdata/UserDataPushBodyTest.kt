package dev.jellyboost.data.userdata

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.jellyfin.sdk.api.client.util.ApiSerializer
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.junit.jupiter.api.Test

/**
 * The position-only push relies on the server applying only the fields a body carries; that only holds if the
 * SDK leaves unset fields out of the body instead of sending them as `null`.
 */
internal class UserDataPushBodyTest {
    @Test
    fun `a position-only body carries no played state and no favourite`() {
        val body = ApiSerializer.encodeRequestBody(UpdateUserItemDataDto(playbackPositionTicks = 5L))

        body shouldContain "\"PlaybackPositionTicks\""
        body shouldNotContain "\"Played\""
        body shouldNotContain "\"IsFavorite\""
    }
}
