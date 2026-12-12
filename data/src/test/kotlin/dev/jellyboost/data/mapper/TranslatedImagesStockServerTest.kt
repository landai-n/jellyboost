package dev.jellyboost.data.mapper

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.operations.ImageApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * The real [SdkImageUrlFactory] against a stock server: the per-user-language artwork a Jellyboost
 * server signals through the tag must ride the same stock `/Items/{id}/Images/{type}?tag=` URL, and
 * nothing about it may reach for a fork-only route.
 */
class TranslatedImagesStockServerTest {
    private val apiClient =
        mockk<ApiClient> {
            every { baseUrl } returns BASE_URL
            every { createUrl(any(), any(), any(), any()) } answers { callOriginal() }
            every { getOrCreateApi(ImageApi::class, any()) } answers {
                secondArg<(ApiClient) -> ImageApi>().invoke(self as ApiClient)
            }
        }
    private val mapper = ItemMapper(SdkImageUrlFactory(apiClient))

    @Test
    fun `every artwork url is the stock image route carrying the dto's own tag`() {
        val item =
            mapper.toDomain(
                BaseItemDto(
                    id = ITEM,
                    type = BaseItemKind.EPISODE,
                    seriesId = SERIES,
                    seriesPrimaryImageTag = "series-tag",
                    backdropImageTags = listOf("backdrop-tag"),
                    imageTags = mapOf(ImageType.THUMB to "thumb-tag", ImageType.LOGO to "logo-tag"),
                ),
            )

        listOf(
            item.primaryImageUrl to "series-tag",
            item.backdropImageUrl to "backdrop-tag",
            item.thumbImageUrl to "thumb-tag",
            item.logoImageUrl to "logo-tag",
        ).forEach { (url, tag) ->
            url!! shouldContain "$BASE_URL/Items/"
            url shouldContain "tag=$tag"
            url shouldNotContain "Jellyboost"
        }
    }

    @Test
    fun `two accounts' tags for one image are two urls`() {
        fun primaryFor(tag: String) =
            mapper
                .toDomain(
                    BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, imageTags = mapOf(ImageType.PRIMARY to tag)),
                ).primaryImageUrl

        (primaryFor("tag-en") == primaryFor("tag-fr")) shouldBe false
    }

    @Test
    fun `an image the dto has no tag for has no url`() {
        mapper.toDomain(BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE)).primaryImageUrl.shouldBeNull()
    }

    private companion object {
        const val BASE_URL = "https://test-server"
        val ITEM: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val SERIES: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    }
}
