package dev.jellyboost.app

import android.content.Context
import coil3.intercept.Interceptor
import coil3.request.ImageRequest
import coil3.request.ImageResult
import dev.jellyboost.app.AccountScopedImageCacheInterceptor.Companion.ACCOUNT_EXTRA
import dev.jellyboost.core.network.model.SessionIdentity
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.File
import java.util.UUID

/**
 * The image loader's cache keys are per account: one URL loaded by two accounts is two entries (a
 * Jellyboost server can translate the art per user), while one account's keys stay identical across
 * sessions and restarts so its hit rate does not move.
 */
class AccountScopedImageCacheInterceptorTest {
    private val context = mockk<Context>(relaxed = true)
    private val result = mockk<ImageResult>()

    private fun request(
        data: Any,
        diskKey: String? = null,
    ): ImageRequest =
        ImageRequest
            .Builder(context)
            .data(data)
            .apply { if (diskKey != null) diskCacheKey(diskKey) }
            .build()

    /** What the chain was asked to load, after [account]'s interceptor saw [request]. */
    private suspend fun intercepted(
        request: ImageRequest,
        account: SessionIdentity?,
    ): ImageRequest {
        val seen = slot<ImageRequest>()
        val forwarded = mockk<Interceptor.Chain> { coEvery { proceed() } returns result }
        val chain =
            mockk<Interceptor.Chain> {
                every { this@mockk.request } returns request
                every { withRequest(capture(seen)) } returns forwarded
                coEvery { proceed() } answers {
                    seen.captured = request
                    result
                }
            }
        AccountScopedImageCacheInterceptor { account }.intercept(chain) shouldBe result
        return seen.captured
    }

    @Test
    fun `two accounts on one server never share a cache entry for the same url`() =
        runTest {
            val first = intercepted(request(URL), ALICE)
            val second = intercepted(request(URL), BOB)

            first.memoryCacheKeyExtras[ACCOUNT_EXTRA] shouldNotBe second.memoryCacheKeyExtras[ACCOUNT_EXTRA]
            first.diskCacheKey shouldNotBe second.diskCacheKey
        }

    @Test
    fun `the same user on another server is another scope`() =
        runTest {
            val elsewhere = ALICE.copy(serverId = UUID(0xB, 0xB))

            intercepted(request(URL), ALICE).diskCacheKey shouldNotBe intercepted(request(URL), elsewhere).diskCacheKey
        }

    @Test
    fun `one account's keys are stable across sessions, so a restart keeps its hits`() =
        runTest {
            val today = intercepted(request(URL), ALICE)
            val afterRestart = intercepted(request(URL), ALICE.copy(generation = 7))

            today.diskCacheKey shouldBe afterRestart.diskCacheKey
            today.memoryCacheKeyExtras shouldBe afterRestart.memoryCacheKeyExtras
        }

    @Test
    fun `on a stock server the url fetched is the url asked for`() =
        runTest {
            val scoped = intercepted(request(URL), ALICE)

            scoped.data shouldBe URL
            scoped.diskCacheKey!! shouldEndWith URL
        }

    @Test
    fun `an explicit disk key is scoped, never swapped for the url`() =
        runTest {
            val scoped = intercepted(request("$URL&ApiKey=secret", diskKey = URL), ALICE)

            scoped.diskCacheKey!! shouldEndWith "|$URL"
        }

    @Test
    fun `with no session the request is left alone`() =
        runTest {
            val untouched = intercepted(request(URL), account = null)

            untouched.diskCacheKey.shouldBeNull()
            untouched.memoryCacheKeyExtras[ACCOUNT_EXTRA].shouldBeNull()
        }

    @Test
    fun `a stored file is not a network image and is left alone`() =
        runTest {
            val file = File("/downloads/Arrival (2016)/primary.webp")

            intercepted(request(file), ALICE).memoryCacheKeyExtras[ACCOUNT_EXTRA].shouldBeNull()
        }

    private companion object {
        const val URL = "https://test-server/Items/00000000-0000-0000-0000-000000000030/Images/Primary?tag=t"
        val SERVER: UUID = UUID(0xA, 0xA)
        val ALICE = SessionIdentity(serverId = SERVER, userId = UUID(1, 1))
        val BOB = SessionIdentity(serverId = SERVER, userId = UUID(2, 2))
    }
}
