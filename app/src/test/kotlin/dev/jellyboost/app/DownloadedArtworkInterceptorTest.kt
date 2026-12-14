package dev.jellyboost.app

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.File

class DownloadedArtworkInterceptorTest {
    private val stored = File("/downloads/Artist A - Album - 01 - Track/primary.webp")
    private val request = mockk<ImageRequest> { every { data } returns URL }
    private val fileRequest = mockk<ImageRequest>()
    private val chain = mockk<Interceptor.Chain>()
    private val fileChain = mockk<Interceptor.Chain>()
    private val fromNetwork = mockk<SuccessResult>()
    private val failed = mockk<ErrorResult>()
    private val fromFile = mockk<SuccessResult>()

    init {
        every { chain.request } returns request
        val builder = mockk<ImageRequest.Builder>()
        every { request.newBuilder() } returns builder
        every { builder.data(stored) } returns builder
        every { builder.build() } returns fileRequest
        every { chain.withRequest(fileRequest) } returns fileChain
        coEvery { fileChain.proceed() } returns fromFile
    }

    @Test
    fun `a url that loads is drawn from the url, without a lookup`() =
        runTest {
            coEvery { chain.proceed() } returns fromNetwork
            var looked = false
            val interceptor =
                DownloadedArtworkInterceptor {
                    looked = true
                    stored
                }

            interceptor.intercept(chain) shouldBe fromNetwork

            looked shouldBe false
        }

    @Test
    fun `a url that fails is drawn from the stored file when there is one`() =
        runTest {
            coEvery { chain.proceed() } returns failed

            DownloadedArtworkInterceptor { url -> stored.takeIf { url == URL } }.intercept(chain) shouldBe fromFile
        }

    @Test
    fun `a url that fails with nothing stored keeps its error`() =
        runTest {
            coEvery { chain.proceed() } returns failed

            DownloadedArtworkInterceptor { null }.intercept(chain) shouldBe failed
            coVerify(exactly = 0) { fileChain.proceed() }
        }

    @Test
    fun `a stored reference is drawn from its file without being loaded as a url`() =
        runTest {
            every { request.data } returns REFERENCE

            DownloadedArtworkInterceptor(isStoredReference = { it == REFERENCE }) { url ->
                stored.takeIf { url == REFERENCE }
            }.intercept(chain) shouldBe fromFile

            coVerify(exactly = 0) { chain.proceed() }
        }

    @Test
    fun `a stored reference whose file is gone keeps its own failure`() =
        runTest {
            every { request.data } returns REFERENCE
            coEvery { chain.proceed() } returns failed
            var lookups = 0

            DownloadedArtworkInterceptor(isStoredReference = { it == REFERENCE }) {
                lookups++
                null
            }.intercept(chain) shouldBe failed

            lookups shouldBe 1
            coVerify(exactly = 0) { fileChain.proceed() }
        }

    private companion object {
        const val URL = "https://test-server/Items/00000000-0000-0000-0000-000000000030/Images/Primary?tag=t"
        const val REFERENCE =
            "jellyboost-artwork://00000000-0000-0000-0000-00000000000b/00000000-0000-0000-0000-000000000030/Primary"
    }
}
