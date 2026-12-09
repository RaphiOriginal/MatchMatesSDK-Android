package ch.matchmates.sdk

import ch.matchmates.mock.MockMatchMatesServer
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestLogTest {
    private val log: MutableList<MatchMatesRequestLog> = Collections.synchronizedList(mutableListOf())

    private fun client(server: MockMatchMatesServer, serverUrl: String = MatchMatesConfiguration.PRODUCTION_URL): MatchMatesClient {
        server.latencyMillis = 0
        return MatchMatesClient(
            configuration = MatchMatesConfiguration(
                serverUrl = serverUrl, appVersion = "1.4.0", appBuild = "42",
                logsRequests = true, requestLogHandler = { log += it },
            ),
            groupStore = InMemoryGroupStore(),
            identityStore = InMemoryPlayerIdentityStore(),
            httpClient = server.httpClient,
        )
    }

    @Test
    fun everyRequestIsLoggedWithoutTheGroupCode() = runTest {
        val client = client(MockMatchMatesServer())
        client.checkCompatibility()
        val group = client.connect(DEMO_CODE)
        val spieltage = client.activeSpieltage()
        client.spieltag(spieltage[0].id)

        assertEquals(listOf("GET", "GET", "GET", "GET"), log.map { it.method })
        assertEquals(listOf("/meta", "/group", "/spieltage?status=active", "/spieltage/${spieltage[0].id}"), log.map { it.path })
        assertTrue(log.all { it.outcome == MatchMatesRequestLog.Outcome.Answered(200) })
        assertTrue(log.none { group.code in it.toString() || group.id in it.toString() })
    }

    @Test
    fun uploadsCarryUploadIdAndErrorCode() = runTest {
        val client = client(MockMatchMatesServer())
        client.connect(DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]

        val first = ResultSubmission(match, listOf(SetScore(6, 4)))
        client.upload(first)
        val stale = ResultSubmission(match, listOf(SetScore(3, 6)))
        errorOf { client.upload(stale) }

        val uploads = log.filter { it.method == "PUT" }
        assertEquals(2, uploads.size)
        assertEquals("/matches/${match.id}/result", uploads[0].path)
        assertEquals(first.uploadId.toString(), uploads[0].uploadId)
        assertTrue((uploads[0].requestBytes ?: 0) > 0)
        assertEquals(MatchMatesRequestLog.Outcome.Answered(409, "conflict"), uploads[1].outcome)
        assertTrue(uploads[1].isFailure)
        assertTrue("409 conflict" in uploads[1].toString())
        assertFalse("Ari" in uploads[1].toString(), "no player names")
    }

    @Test
    fun failuresAreLogged() = runTest {
        val server = MockMatchMatesServer()
        val client = client(server)
        val group = client.connect(DEMO_CODE)
        server.isOffline = true
        errorOf { client.activeSpieltage() }
        assertEquals(MatchMatesRequestLog.Outcome.Failed("offline (UnknownHostException)"), log.last().outcome)

        val evil = client(server, serverUrl = "https://evil.example/api/v1")
        assertError(MatchMatesError.UntrustedHost("evil.example")) { evil.group(group) }
        assertEquals(MatchMatesRequestLog.Outcome.Failed("untrusted host"), log.last().outcome)
    }

    @Test
    fun appInterceptorsNeverSeeTheGroupCode() = runTest {
        val seen = Collections.synchronizedList(mutableListOf<String?>())
        val server = MockMatchMatesServer().apply { latencyMillis = 0 }
        val http = server.httpClient.newBuilder().apply {
            // An app's own logging interceptor, added like HttpLoggingInterceptor.
            interceptors().add(0, Interceptor { chain -> seen += chain.request().header("X-Group-Code"); chain.proceed(chain.request()) })
        }.build()
        val client = MatchMatesClient(
            MatchMatesConfiguration(appVersion = "1.4.0", appBuild = "42", logsRequests = false),
            InMemoryGroupStore(), InMemoryPlayerIdentityStore(), http,
        )
        client.connect(DEMO_CODE)
        assertEquals(listOf<String?>(null), seen)
        assertTrue(server.requestLog.single().sentGroupCode, "the mock still receives the code")
    }

    @Test
    fun uploadAnswersAndRateLimitsAreLogged() = runTest {
        val server = MockMatchMatesServer()
        val client = client(server)
        client.connect(DEMO_CODE)
        val match = client.spieltag(ACTIVE_ID).rounds[0].matches[0]

        val result = ResultSubmission(match, listOf(SetScore(6, 4)))
        client.upload(result)
        client.upload(result)
        val puts = log.filter { it.method == "PUT" }
        assertEquals(listOf<Boolean?>(false, true), puts.map { it.replayed })
        assertTrue("replayed" in puts[1].toString())
        assertFalse("replayed" in puts[0].toString())

        server.rateLimitNext()
        assertError(MatchMatesError.RateLimited(5)) { client.group() }
        val limited = log.last()
        assertEquals(MatchMatesRequestLog.Outcome.Answered(429, "rate_limited"), limited.outcome)
        assertEquals(5, limited.retryAfterSeconds)
        assertTrue(limited.toString().endsWith("retry after 5 s)"))
    }

    @Test
    fun unevaluatedDetailsAreMarked() {
        val entry = MatchMatesRequestLog(
            method = "PUT", path = "/matches/m1/details", outcome = MatchMatesRequestLog.Outcome.Answered(200),
            durationMillis = 12, uploadId = "u1", requestBytes = 900, replayed = false, evaluated = false,
        )
        assertEquals("PUT /matches/m1/details → 200 (12 ms, upload_id u1, 900 B, not evaluated)", entry.toString())
    }
}
