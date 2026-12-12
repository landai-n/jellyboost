package dev.jellyboost.core.network.languages

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.SERVER_A
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.SERVER_B
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LanguagesRepositoryTest {
    private val server = JellyboostServerFake()
    private val rig = LanguagesRig(server)

    private val french =
        UserLanguageSettings(
            metadataLanguage = "fr",
            understoodLanguages = listOf("fr", "en"),
            libraryLanguages = listOf("en"),
        )

    private fun languagePaths() = server.requests.map { "${it.method} ${it.url.encodedPath}" }

    // ---- reading -------------------------------------------------------------------------------------

    @Test
    fun `a Jellyboost server's languages are read once the gate confirms it`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()

            observe(repository)
            runCurrent()

            repository.state.value shouldBe LanguagesState.Available(french, online = true)
            languagePaths() shouldContainExactly
                List(2) { "GET /Jellyboost/Languages/Users/${identity.userId}" }
        }

    @Test
    fun `a null or blank metadata language reads as the library default`() =
        runTest {
            server.languagesBody = """{"metadataLanguage":"","understoodLanguages":[],"libraryLanguages":["fr"]}"""
            val repository = with(rig) { repository() }
            rig.session.signIn()

            observe(repository)
            runCurrent()

            repository.state.value shouldBe
                LanguagesState.Available(UserLanguageSettings(null, emptyList(), listOf("fr")), online = true)
        }

    @Test
    fun `a failed read is retried with backoff when transient and given up when refused`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            server.enqueue(200, server.languagesBody) // the probe
            server.enqueue(503)
            server.enqueueNetworkDown()

            observe(repository)
            runCurrent()
            repository.state.value shouldBe LanguagesState.Available(null, online = true)

            advanceTimeBy(2.seconds)
            runCurrent()
            repository.state.value shouldBe LanguagesState.Available(null, online = true)

            advanceTimeBy(4.seconds)
            runCurrent()
            repository.state.value shouldBe LanguagesState.Available(french, online = true)
        }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403])
    fun `a refused read marks the load failed for the session without retrying`(status: Int) =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            server.enqueue(200, server.languagesBody)
            server.enqueue(status)

            observe(repository)
            runCurrent()
            advanceTimeBy(60.seconds)
            runCurrent()

            repository.state.value shouldBe LanguagesState.Available(null, online = true, loadFailed = true)
            server.requests shouldHaveSize 2
        }

    @Test
    fun `a 404 on the read means the routes are gone - absent, no error`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            server.enqueue(200, server.languagesBody)
            server.enqueue(404)

            observe(repository)
            runCurrent()

            repository.state.value shouldBe LanguagesState.Absent
        }

    @Test
    fun `offline the saved values stay known and nothing is sent`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()
            val before = server.requests.size

            rig.connection.value = ConnectionState.OFFLINE_NO_NETWORK
            runCurrent()

            repository.state.value shouldBe LanguagesState.Available(french, online = false)
            server.requests shouldHaveSize before
        }

    @Test
    fun `refresh reads the server's value again`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            server.languagesBody =
                """{"metadataLanguage":"de","understoodLanguages":["de"],"libraryLanguages":["en"]}"""
            repository.refresh()
            runCurrent()

            repository.state.value shouldBe
                LanguagesState.Available(UserLanguageSettings("de", listOf("de"), listOf("en")), online = true)
        }

    // ---- saving --------------------------------------------------------------------------------------

    @Test
    fun `a save posts both fields in PascalCase, the order kept, and answers the saved languages`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()
            observe(repository)
            runCurrent()

            val saved = repository.save(metadataLanguage = null, understoodLanguages = listOf("en", "de", "fr"))
            runCurrent()

            saved shouldBe AppResult.Success(UserLanguageSettings(null, listOf("en", "de", "fr"), listOf("en")))
            val body = server.postedBodies.single()
            body["MetadataLanguage"] shouldBe JsonNull
            body["UnderstoodLanguages"] shouldBe JsonArray(listOf("en", "de", "fr").map(::JsonPrimitive))
            server.requests
                .last()
                .url.encodedPath shouldBe "/Jellyboost/Languages/Users/${identity.userId}"
            repository.state.value shouldBe
                LanguagesState.Available(
                    UserLanguageSettings(null, listOf("en", "de", "fr"), listOf("en")),
                    online = true,
                )
        }

    @Test
    fun `a save that changes something drops this server's browse cache and tells the screens`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            repository.browseDataChanged.test {
                repository.save("de", listOf("fr", "en"))
                awaitItem()
            }

            coVerify(exactly = 1) { rig.itemDao.deleteBrowseCache(SERVER_A, ItemSource.BROWSE_CACHE) }
        }

    @Test
    fun `a save that changes nothing invalidates nothing`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            repository.browseDataChanged.test {
                repository.save("fr", listOf("fr", "en"))
                expectNoEvents()
            }

            coVerify(exactly = 0) { rig.itemDao.deleteBrowseCache(any(), any()) }
        }

    @Test
    fun `a 404 on save means the routes are gone - the surface disappears`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()
            server.enqueue(404)

            repository
                .save("de", emptyList())
                .shouldBeInstanceOf<AppResult.Failure>()
                .error
                .shouldBeInstanceOf<AppError.NotFound>()
            runCurrent()

            repository.state.value shouldBe LanguagesState.Absent
        }

    @Test
    fun `an unknown language is a 400 carrying the server's message, and the held value is kept`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()
            server.enqueue(400, "\"Unknown language: xx\"")

            val error = repository.save("xx", emptyList()).shouldBeInstanceOf<AppResult.Failure>().error
            runCurrent()

            error.shouldBeInstanceOf<AppError.Server>().statusCode shouldBe 400
            repository.state.value shouldBe LanguagesState.Available(french, online = true)
            coVerify(exactly = 0) { rig.itemDao.deleteBrowseCache(any(), any()) }
        }

    @Test
    fun `a save that never got an answer is a network failure and changes nothing`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()
            server.enqueueNetworkDown()

            repository
                .save("de", emptyList())
                .shouldBeInstanceOf<AppResult.Failure>()
                .error
                .shouldBeInstanceOf<AppError.Network>()
            runCurrent()

            repository.state.value shouldBe LanguagesState.Available(french, online = true)
        }

    @Test
    fun `an answer arriving after a switch is attributed to nobody`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()
            server.beforeAnswer = { if (it.method == "POST") rig.session.signIn(userId = USER_SAM) }

            repository.save("de", emptyList()).shouldBeInstanceOf<AppResult.Failure>()
            runCurrent()

            coVerify(exactly = 0) { rig.itemDao.deleteBrowseCache(any(), any()) }
        }

    // ---- stock calls ---------------------------------------------------------------------------------

    @Test
    fun `cultures without a two-letter code are dropped and the list is remembered per server`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            rig.stockApi.cultures = rig.stockApi.cultures + culture("iv", "Invariant", "", null)

            val first = repository.cultures().shouldBeInstanceOf<AppResult.Success<List<LanguageCulture>>>().value
            repository.cultures()

            first shouldContainExactly
                listOf(LanguageCulture("fr", "fre", "French"), LanguageCulture("en", "eng", "English"))
            rig.stockApi.cultureCalls shouldBe 1
        }

    @Test
    fun `the track language preferences are read from the stock user configuration`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            rig.stockApi.configuration = userConfiguration(audio = "eng", subtitles = null)

            repository.trackLanguagePreferences() shouldBe AppResult.Success(TrackLanguagePreferences("eng", null))
        }

    @Test
    fun `filling the track languages sets only the empty ones and keeps every other preference`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()
            rig.stockApi.configuration = userConfiguration(audio = "eng", subtitles = "")

            repository.fillEmptyTrackLanguages("fre", audio = true, subtitles = true) shouldBe AppResult.Success(Unit)

            val (userId, written) = rig.stockApi.updates.single()
            userId shouldBe identity.userId
            written shouldBe userConfiguration(audio = "eng", subtitles = "fre")
        }

    @Test
    fun `filling only what the offer covers leaves the other empty preference empty`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()

            repository.fillEmptyTrackLanguages("fre", audio = true, subtitles = false)

            rig.stockApi.updates
                .single()
                .second shouldBe userConfiguration(audio = "fre", subtitles = null)
        }

    @Test
    fun `a preference set on another device since the offer is never replaced, and nothing is written`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            rig.stockApi.configuration = userConfiguration(audio = "ger", subtitles = "ger")

            repository.fillEmptyTrackLanguages("fre", audio = true, subtitles = true) shouldBe AppResult.Success(Unit)

            rig.stockApi.updates.shouldBeEmpty()
        }

    @Test
    fun `a switch between the read and the write writes nothing`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            rig.stockApi.beforeConfiguration = { rig.session.signIn(userId = USER_SAM) }

            repository
                .fillEmptyTrackLanguages(
                    "fre",
                    audio = true,
                    subtitles = true,
                ).shouldBeInstanceOf<AppResult.Failure>()
                .error
                .shouldBeInstanceOf<AppError.Network>()

            rig.stockApi.updates.shouldBeEmpty()
        }

    // ---- review fixes ---------------------------------------------------------------------------------

    @Test
    fun `a save whose caller is gone mid-request is still recorded and refreshes the browse screens`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            repository.browseDataChanged.test {
                val caller = launch { repository.save("de", listOf("fr", "en", "de")) }
                server.beforeAnswer = { if (it.method == "POST") caller.cancel() }
                runCurrent()

                awaitItem()
            }

            server.postedBodies.single()["MetadataLanguage"] shouldBe JsonPrimitive("de")
            repository.state.value shouldBe
                LanguagesState.Available(
                    UserLanguageSettings("de", listOf("fr", "en", "de"), listOf("en")),
                    online = true,
                )
            coVerify(exactly = 1) { rig.itemDao.deleteBrowseCache(SERVER_A, ItemSource.BROWSE_CACHE) }
        }

    @Test
    fun `saves run one at a time in the order asked, so the last one asked is what the server keeps`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            val first = repository.saveAsync("fr", listOf("fr", "en", "de"))
            val second = repository.saveAsync("fr", listOf("fr", "en", "de", "ja"))
            runCurrent()

            first.await().shouldBeInstanceOf<AppResult.Success<UserLanguageSettings>>()
            second.await().shouldBeInstanceOf<AppResult.Success<UserLanguageSettings>>()
            server.postedBodies.map { it["UnderstoodLanguages"] } shouldContainExactly
                listOf(
                    JsonArray(listOf("fr", "en", "de").map(::JsonPrimitive)),
                    JsonArray(listOf("fr", "en", "de", "ja").map(::JsonPrimitive)),
                )
            (repository.state.value as LanguagesState.Available).settings?.understoodLanguages shouldBe
                listOf("fr", "en", "de", "ja")
        }

    @Test
    fun `a save asked for one account is not sent once another is signed in`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            val save = repository.saveAsync("de", emptyList())
            rig.session.signIn(userId = USER_SAM)
            runCurrent()

            save
                .await()
                .shouldBeInstanceOf<AppResult.Failure>()
                .error
                .shouldBeInstanceOf<AppError.Network>()
            server.postedBodies.shouldBeEmpty()
            coVerify(exactly = 0) { rig.itemDao.deleteBrowseCache(any(), any()) }
        }

    @Test
    fun `a new subscriber after the gate let go starts from unknown, never from the last answer or an absence`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            val first = observe(repository)
            runCurrent()
            repository.state.value shouldBe LanguagesState.Available(french, online = true)

            first.cancel()
            advanceTimeBy(30.seconds)
            runCurrent()

            repository.state.test {
                awaitItem() shouldBe LanguagesState.Unknown
                runCurrent()
                expectMostRecentItem() shouldBe LanguagesState.Available(french, online = true)
            }
        }

    @Test
    fun `the read backoff doubles up to five minutes and stays there`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            server.enqueue(200, server.languagesBody) // the probe
            repeat(TRANSIENT_FAILURES) { server.enqueue(503) }

            fun reads() = server.requests.size - 1

            observe(repository)
            runCurrent()
            reads() shouldBe 1

            // 2 + 4 + … + 256 s: eight retries.
            advanceTimeBy(510.seconds)
            runCurrent()
            reads() shouldBe 9

            advanceTimeBy(299.seconds)
            runCurrent()
            reads() shouldBe 9
            advanceTimeBy(1.seconds)
            runCurrent()
            reads() shouldBe 10

            advanceTimeBy(300.seconds)
            runCurrent()
            reads() shouldBe 11
        }

    @Test
    fun `the language list is fetched again for another server`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            repository.cultures()

            rig.session.signIn(serverId = SERVER_B)
            repository.cultures()

            rig.stockApi.cultureCalls shouldBe 2
        }

    @Test
    fun `a save that changes only the understood languages refreshes the browse screens too`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            observe(repository)
            runCurrent()

            repository.browseDataChanged.test {
                repository.save("fr", listOf("fr"))
                awaitItem()
            }

            coVerify(exactly = 1) { rig.itemDao.deleteBrowseCache(SERVER_A, ItemSource.BROWSE_CACHE) }
        }

    private companion object {
        const val TRANSIENT_FAILURES = 20
    }
}
