package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.TOKEN
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import dev.jellyboost.core.network.toAppError
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.ConnectException
import java.net.UnknownHostException

class JellyboostApiTest {
    private val session = TestSession()
    private val server = JellyboostServerFake()
    private val api = session.api(server)

    @Test
    fun `the languages call asks for camelCase JSON with the token in a header and decodes the fork's body`() =
        runTest {
            val identity = session.signIn()

            val result = api.userLanguages(identity)

            result.shouldBeInstanceOf<AppResult.Success<JellyboostUserLanguagesDto>>().value shouldBe
                JellyboostUserLanguagesDto(
                    metadataLanguage = "fr",
                    understoodLanguages = listOf("fr", "en"),
                    libraryLanguages = listOf("en"),
                )
            val sent = server.requests.single()
            sent.url.toString() shouldBe "${TestSession.SERVER_URL}/Jellyboost/Languages/Users/${identity.userId}"
            sent.header("Accept") shouldBe "application/json; profile=\"CamelCase\""
            sent.header("Authorization").shouldNotBeNull() shouldContain TOKEN
            sent.url.querySize shouldBe 0
        }

    @Test
    fun `a library-default metadata language arrives as null, and a field from a later server is ignored`() =
        runTest {
            val identity = session.signIn()
            server.languagesBody =
                """{"metadataLanguage":null,"understoodLanguages":[],"libraryLanguages":["en"],"newField":1}"""

            api
                .userLanguages(identity)
                .shouldBeInstanceOf<AppResult.Success<JellyboostUserLanguagesDto>>()
                .value shouldBe
                JellyboostUserLanguagesDto(understoodLanguages = emptyList(), libraryLanguages = listOf("en"))
        }

    @ParameterizedTest
    @ValueSource(strings = ["{}", """{"status":"ok"}""", """{"metadataLanguage":"fr","understoodLanguages":[]}"""])
    fun `a JSON object without both of the fork's language lists is not the fork's answer`(body: String) =
        runTest {
            val identity = session.signIn()
            server.languagesBody = body

            api.userLanguages(identity).shouldBeInstanceOf<AppResult.Failure>()
        }

    @Test
    fun `the fork's reason and message body reaches the AppError`() =
        runTest {
            val identity = session.signIn()
            server.enqueue(409, """{"reason":"already-best","message":"This is already the best version."}""")

            val error = api.userLanguages(identity).shouldBeInstanceOf<AppResult.Failure>().error

            error.shouldBeInstanceOf<AppError.Server>().statusCode shouldBe 409
            error.reason shouldBe "already-best"
            error.cause.shouldBeInstanceOf<JellyboostHttpException>().serverMessage shouldBe
                "This is already the best version."
        }

    @Test
    fun `statuses map like the SDK's, carrying the fork's reason`() {
        parseJellyboostError(403, """{"reason":"unauthorized","message":"no"}""").toAppError().also {
            it.shouldBeInstanceOf<AppError.Unauthorized>().reason shouldBe "unauthorized"
        }
        parseJellyboostError(404, FakeServer.PROBLEM_NOT_FOUND).toAppError().also {
            it.shouldBeInstanceOf<AppError.NotFound>().reason shouldBe null
        }
        parseJellyboostError(503, """{"Reason":"not-configured","Message":"down"}""").toAppError().also {
            it.shouldBeInstanceOf<AppError.Server>().statusCode shouldBe 503
            it.reason shouldBe "not-configured"
        }
    }

    @Test
    fun `bodies that are not the fork's shape still yield a message and no reason`() {
        parseJellyboostError(404, FakeServer.PROBLEM_NOT_FOUND).serverMessage shouldBe "Not Found"
        parseJellyboostError(400, "\"Unknown language: xx\"").serverMessage shouldBe "Unknown language: xx"
        parseJellyboostError(502, "<html>Bad gateway</html>").also {
            it.reason shouldBe null
            it.serverMessage shouldBe null
        }
        parseJellyboostError(500, "").reason shouldBe null
    }

    @Test
    fun `an answer that arrives after a switch is dropped, not handed to the new session`() =
        runTest {
            val alex = session.signIn()
            server.beforeAnswer = { session.signIn(userId = USER_SAM, accessToken = "another-token") }

            val error = api.userLanguages(alex).shouldBeInstanceOf<AppResult.Failure>().error

            error.shouldBeInstanceOf<AppError.Network>().cause.shouldBeInstanceOf<SessionChangedException>()
        }

    @Test
    fun `a call for a session the client no longer carries never reaches the server`() =
        runTest {
            val alex = session.signIn()
            session.signIn(userId = USER_SAM, accessToken = "another-token")

            api
                .userLanguages(alex)
                .shouldBeInstanceOf<AppResult.Failure>()
                .error
                .shouldBeInstanceOf<AppError.Network>()
            server.requests.shouldBeEmpty()
        }

    @Test
    fun `a call after sign-out is refused without a request`() =
        runTest {
            val alex = session.signIn()
            session.signOut()

            api.userLanguages(alex).shouldBeInstanceOf<AppResult.Failure>()
            server.requests.shouldBeEmpty()
        }

    @Test
    fun `a failure's text names neither the token nor the server`() =
        runTest {
            val identity = session.signIn()
            server.enqueue(500, """{"reason":"unreachable","message":"down"}""")
            server.enqueueFailure(ConnectException("Failed to connect to /192.168.1.10:8096 with $TOKEN"))
            server.enqueueFailure(UnknownHostException("192.168.1.10: no address"))

            val failures =
                List(3) { api.userLanguages(identity) }
                    .map { it.shouldBeInstanceOf<AppResult.Failure>().error }
            failures shouldHaveSize 3
            failures[1].shouldBeInstanceOf<AppError.Network>()

            failures.forEach { error ->
                val cause =
                    when (error) {
                        is AppError.Server -> error.cause
                        is AppError.Network -> error.cause
                        else -> null
                    }
                val text = error.toString() + cause?.message + cause?.cause?.toString()
                text shouldNotContain TOKEN
                text shouldNotContain "192.168.1.10"
            }
        }
}
