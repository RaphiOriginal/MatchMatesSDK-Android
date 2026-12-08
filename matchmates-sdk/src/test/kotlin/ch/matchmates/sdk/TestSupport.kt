package ch.matchmates.sdk

import ch.matchmates.mock.MockMatchMatesServer
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.assertEquals
import kotlin.test.fail

internal const val DEMO_CODE = MockMatchMatesServer.DEMO_GROUP_CODE
internal const val SECOND_CODE = MockMatchMatesServer.SECOND_DEMO_GROUP_CODE
internal val ACTIVE_ID = MockMatchMatesServer.ACTIVE_SPIELTAG_ID

/** A saved group as the store would hold it. */
internal fun saved(code: String, name: String = "Saved") = Group(code, name, Sport.Padel, ResultFormat.SetsGames)

internal fun makeClient(
    server: MockMatchMatesServer,
    version: String = "1.4.0",
    code: String? = null,
    identityStore: PlayerIdentityStore = InMemoryPlayerIdentityStore(),
): MatchMatesClient {
    server.latencyMillis = 0
    return MatchMatesClient(
        configuration = MatchMatesConfiguration(appVersion = version, appBuild = "42"),
        groupStore = InMemoryGroupStore(listOfNotNull(code?.let { saved(it) })),
        identityStore = identityStore,
        httpClient = server.httpClient,
    )
}

/** Runs [block] and returns the [MatchMatesError] it threw. */
internal suspend fun errorOf(block: suspend () -> Unit): MatchMatesError {
    try {
        block()
    } catch (e: MatchMatesException) {
        return e.error
    }
    fail("expected a MatchMatesException")
}

internal suspend fun assertError(expected: MatchMatesError, block: suspend () -> Unit) =
    assertEquals(expected, errorOf(block))

/** Answers every request with one body and records the request body. */
internal class FixedResponse(private val body: String, private val status: Int = 200) {
    @Volatile
    var sent: String? = null
        private set

    val httpClient: OkHttpClient = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val request = chain.request()
            sent = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
            Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1).code(status).message("")
                .header("Content-Type", "application/json")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        },
    ).build()
}

internal fun fixtureClient(response: FixedResponse, store: GroupStore = InMemoryGroupStore(listOf(saved("ABCD2345")))) =
    MatchMatesClient(
        configuration = MatchMatesConfiguration(appVersion = "1.4.0", appBuild = "212"),
        groupStore = store,
        identityStore = InMemoryPlayerIdentityStore(),
        httpClient = response.httpClient,
    )
