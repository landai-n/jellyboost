package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.network.discover.DiscoverMapper
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.TOKEN
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import dev.jellyboost.core.network.model.SessionIdentity
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The header is the session's whole credential; what matters most is every request it is **not** put on.
 */
class JellyboostAuthInterceptorTest {
    private val session = TestSession()
    private val server =
        object : FakeServer() {
            override fun answer(request: Request) = 200 to "{}"
        }
    private val client = session.client(server)
    private lateinit var identity: SessionIdentity

    @BeforeEach
    fun signIn() {
        identity = session.signIn()
    }

    private fun send(
        url: String,
        boundTo: SessionIdentity? = identity,
        presetAuthorization: String? = null,
    ): Request {
        val request =
            Request
                .Builder()
                .url(url)
                .apply { presetAuthorization?.let { header("Authorization", it) } }
                .apply { boundTo?.let { tag(SeamCall::class.java, SeamCall(it, SERVER_ORIGIN)) } }
                .build()
        client.newCall(request).execute().close()
        return server.requests.last()
    }

    @Test
    fun `a bound request to the server carries the token in the Authorization header, not the URL`() {
        val sent = send("${TestSession.SERVER_URL}/Jellyboost/Languages/Users/${identity.userId}")

        sent.header("Authorization").shouldNotBeNull() shouldContain TOKEN
        sent.url.querySize shouldBe 0
        sent.url.toString().contains(TOKEN) shouldBe false
    }

    @Test
    fun `a request to image_tmdb_org never carries the token, even one a caller set itself`() {
        val sent =
            send(
                "https://image.tmdb.org/t/p/w500/poster.jpg",
                presetAuthorization = "MediaBrowser Token=\"$TOKEN\"",
            )

        sent.header("Authorization").shouldBeNull()
        sent.headers.toString().contains(TOKEN) shouldBe false
    }

    @Test
    fun `every Discover TMDB image (poster, backdrop, service logo) leaves without the token`() {
        listOf(DiscoverMapper.POSTER_SIZE, DiscoverMapper.BACKDROP_SIZE, DiscoverMapper.LOGO_SIZE).forEach { size ->
            val url = DiscoverMapper.tmdbImage("/poster.jpg", size).shouldNotBeNull().url
            val sent = send(url, presetAuthorization = "MediaBrowser Token=\"$TOKEN\"")

            sent.url.host shouldBe "image.tmdb.org"
            sent.header("Authorization").shouldBeNull()
            sent.headers.toString().contains(TOKEN) shouldBe false
            sent.url.toString().contains(TOKEN) shouldBe false
        }
    }

    @Test
    fun `the server's host on another port or scheme is another origin and gets no header`() {
        send("http://192.168.1.10:8920/Jellyboost/Languages/Users/x").header("Authorization").shouldBeNull()
        send("https://192.168.1.10:8096/Jellyboost/Languages/Users/x").header("Authorization").shouldBeNull()
    }

    @Test
    fun `a request not bound to a session gets no header, even to the server`() {
        send("${TestSession.SERVER_URL}/Jellyboost/Languages/Users/x", boundTo = null)
            .header("Authorization")
            .shouldBeNull()
    }

    @Test
    fun `a request bound to a session the client no longer carries is refused before it is sent`() {
        session.signIn(userId = USER_SAM, accessToken = "another-token")
        server.requests.clear()

        assertThrows<SessionChangedException> {
            send("${TestSession.SERVER_URL}/Jellyboost/Languages/Users/${identity.userId}")
        }
        server.requests.shouldBeEmpty()
    }

    @Test
    fun `a request built for an address the client has since left is refused, not sent without auth`() {
        session.provider.useAddress(TestSession.OTHER_ADDRESS, identity) shouldBe true

        assertThrows<AddressChangedException> {
            send("${TestSession.SERVER_URL}/Jellyboost/Languages/Users/${identity.userId}")
        }
        server.requests.shouldBeEmpty()
    }

    @Test
    fun `a switch between reading the identity and reading the token is refused, not sent with the new token`() {
        session.onTokenRead = {
            session.onTokenRead = {}
            session.signIn(userId = USER_SAM, accessToken = "another-token")
        }

        assertThrows<SessionChangedException> {
            send("${TestSession.SERVER_URL}/Jellyboost/Languages/Users/${identity.userId}")
        }
        server.requests.shouldBeEmpty()
    }

    @Test
    fun `a call's description does not name the server`() {
        SeamCall(identity, SERVER_ORIGIN).toString().contains("192.168.1.10") shouldBe false
    }

    private companion object {
        val SERVER_ORIGIN = TestSession.SERVER_URL.toHttpUrl()
    }
}
