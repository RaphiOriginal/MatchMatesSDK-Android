package ch.matchmates.sdk

import ch.matchmates.api.models.ProtocolV1
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Tests against the shared contract fixtures (`externalValue` in openapi.yaml). MatchMates tests
// against the same files, so a field change turns a test red on both sides. Refresh them with
// `scripts/fetch-fixtures.sh`.

private fun fixture(name: String): String =
    assertNotNull(FixtureTest::class.java.getResource("/fixtures/$name.json"), "missing fixture $name.json – run scripts/fetch-fixtures.sh")
        .readText()

private fun fixtureJson(name: String): JsonObject = Json.parseToJsonElement(fixture(name)).jsonObject

/** Numbers compared by value (`1` == `1.0`), everything else structurally. */
private fun normalized(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.mapValues { normalized(it.value) })
    is JsonArray -> JsonArray(element.map(::normalized))
    is JsonPrimitive -> if (!element.isString && element.booleanOrNull == null) {
        element.doubleOrNull?.let { JsonPrimitive(it) } ?: element
    } else {
        element
    }
}

private val fixtureGroup = Group("K7M3QX9P", "Padel Donnerstag", Sport.Padel, ResultFormat.SetsGames)

private fun client(response: FixedResponse, store: GroupStore = InMemoryGroupStore(listOf(fixtureGroup))) =
    fixtureClient(response, store)

private fun respond(name: String, status: Int = 200) = FixedResponse(fixture(name), status)

/** The match of `result-request.json` / `result-response.json`. */
private val fixtureMatch = Match(
    id = "1ae44db2-4c72-5de7-b11d-d7c580beb308", court = 2,
    team1 = listOf(Player("85452bb2-6ffe-5908-9872-535ffdd33508", "A"), Player("b8ad2e01-0162-562a-9c04-8c84f2869bb7", "B")),
    team2 = listOf(Player("c1de7e27-c082-5164-9917-222e04aab82d", "C"), Player("7648e514-b167-5c69-97f4-129bee688380", "D")),
)

class FixtureTest {
    // Responses

    @Test
    fun meta() = runTest {
        val meta = client(respond("meta")).meta()
        assertEquals(1, meta.apiVersion)
        assertEquals("1.0.0", meta.minAppVersion)
        assertTrue(meta.supportsResults && meta.supportsDetails)
        assertEquals(listOf(1), meta.detailFormatVersions)
    }

    @Test
    fun group() = runTest {
        val group = client(respond("group")).group()
        assertEquals(fixtureGroup, group)
        assertTrue(group.canRecord)
    }

    @Test
    fun spieltageList() = runTest {
        val list = client(respond("spieltage-list")).activeSpieltage()
        assertEquals(2, list.size)
        assertEquals(listOf(true, false), list.map { it.isTournament })
        assertNull(list[0].location)
        assertEquals("Padel Arena Zürich", list[1].location)
        assertTrue(list.all { it.status == SpieltagStatus.Active && it.sport == Sport.Padel && it.resultFormat == ResultFormat.SetsGames })
    }

    @Test
    fun emptyAndFutureFields() = runTest {
        assertTrue(client(respond("spieltage-list-empty")).activeSpieltage().isEmpty())
        val future = client(respond("spieltage-list-future-fields")).activeSpieltage()
        assertEquals(listOf("b68d1ba1-fea0-521c-80c3-72a6bd1cf1d1"), future.map { it.id })
    }

    @Test
    fun spieltagDetail() = runTest {
        val detail = client(respond("spieltag-detail")).spieltag("b68d1ba1-fea0-521c-80c3-72a6bd1cf1d1")
        assertEquals(9, detail.players.size)
        assertEquals(listOf(1, 2, 3), detail.rounds.map { it.number })
        assertTrue(detail.rounds.all { it.sittingOut.size == 1 && it.matches.size == 2 })
        // Every referenced player id resolves to a player of the Spieltag.
        val all = detail.matches.flatMap { it.team1 + it.team2 } + detail.rounds.flatMap { it.sittingOut }
        assertTrue(all.none { it.name == "Unknown player" })
        val first = detail.rounds[0].matches[0]
        assertEquals("Lena", first.team1.first().name)
        assertEquals(listOf(SetScore(6, 4), SetScore(3, 6), SetScore(7, 5)), first.sets)
        assertEquals("6:4|3:6|7:5", first.base)
        assertTrue(first.isCompleted && first.hasDetails)
        assertEquals("740f1e9e-60fd-5e16-84e5-b62f49eebe9d", detail.player("ea1640a5-8d70-5432-bab1-3807bce4b279")?.knownPlayerId)
    }

    @Test
    fun tournament() = runTest {
        val detail = client(respond("spieltag-detail-tournament")).spieltag("96058ffd-8f5c-5382-b2ab-44e8ef43599b")
        assertTrue(detail.spieltag.isTournament && !detail.spieltag.countsForElo)
        assertEquals(listOf(1, 1, 2), detail.rounds.map { it.phase })
        assertEquals(listOf(RoundScoring.Wins, RoundScoring.Wins, RoundScoring.Points), detail.rounds.map { it.scoring })
        assertTrue(detail.rounds[0].matches.none { it.editable }, "preliminary round is closed")
        assertEquals(listOf("5:5", ""), detail.rounds[2].matches.map { it.base })
        assertTrue(detail.rounds[2].isFinalRound)
    }

    // Uploads

    @Test
    fun resultRequestMatchesFixture() = runTest {
        val response = respond("result-response")
        val submission = ResultSubmission(
            fixtureMatch,
            listOf(SetScore(6, 4), SetScore(6, 7), SetScore(10, 8)),
            uploadId = UUID.fromString("6b404298-4f52-5299-9a97-67689c4e1e59"),
        )
        val receipt = client(response).upload(submission)
        assertEquals(normalized(fixtureJson("result-request")), normalized(Json.parseToJsonElement(response.sent!!)))
        assertEquals("6:4|6:7|10:8", receipt.match.base)
        assertEquals(listOf("A", "B"), receipt.match.team1.map { it.name })
        assertFalse(receipt.replayed)
    }

    @Test
    fun replayedResult() = runTest {
        val submission = ResultSubmission(fixtureMatch, listOf(SetScore(6, 4)))
        assertTrue(client(respond("result-response-replayed")).upload(submission).replayed)
    }

    @Test
    fun detailsRequestMatchesFixture() = runTest {
        val request = fixtureJson("details-request")
        val wire = Json { ignoreUnknownKeys = true }.decodeFromJsonElement(ProtocolV1.serializer(), request["protocol"]!!)
        val protocol = DetailProtocol(
            startedAt = OffsetDateTime.parse(wire.startedAt!!).toInstant(),
            scoring = Scoring(DeuceRule(wire.scoring.deuce), wire.scoring.tiebreakAt, wire.scoring.bestOf, wire.scoring.finalSet?.let(::FinalSet)),
            players = wire.players.let { ProtocolPlayers(it.t1p1, it.t1p2, it.t2p1, it.t2p2) },
            points = wire.points.map {
                ProtocolPoint(
                    t = it.t, wonBy = if (it.wonBy.value == 1) Team.One else Team.Two,
                    servingTeam = if (it.servingTeam.value == 1) Team.One else Team.Two,
                    server = PlayerSlot.entries.first { slot -> slot.wireName == it.server.value },
                    breakPoint = it.breakPoint, tiebreak = it.tiebreak, endsGame = it.endsGame, set = it.set,
                )
            },
        )

        val response = respond("details-response")
        val details = DetailsSubmission(
            uploadId = UUID.fromString("855c4c45-8e4e-59ca-b78c-a2242568974d"),
            matchId = fixtureMatch.id,
            detailProtocol = protocol,
        )
        val receipt = client(response).upload(details)
        assertTrue(receipt.evaluated && !receipt.replayed)

        // `started_at` is the same instant; the SDK writes it in UTC.
        val sent = Json.parseToJsonElement(response.sent!!).jsonObject
        val sentProtocol = sent["protocol"]!!.jsonObject
        val expectedProtocol = request["protocol"]!!.jsonObject
        assertEquals(
            OffsetDateTime.parse(expectedProtocol["started_at"]!!.jsonPrimitive.content).toInstant(),
            OffsetDateTime.parse(sentProtocol["started_at"]!!.jsonPrimitive.content).toInstant(),
        )
        fun withoutStart(o: JsonObject, p: JsonObject) = JsonObject(o + ("protocol" to JsonObject(p - "started_at")))
        assertEquals(normalized(withoutStart(request, expectedProtocol)), normalized(withoutStart(sent, sentProtocol)))
    }

    @Test
    fun detailsInUnknownFormatAreStillStored() = runTest {
        val details = DetailsSubmission(
            matchId = fixtureMatch.id,
            detailProtocol = DetailProtocol(scoring = Scoring(deuce = DeuceRule.Advantage), players = ProtocolPlayers.of(fixtureMatch), points = emptyList()),
        )
        assertFalse(client(respond("details-response-unknown-format")).upload(details).evaluated)
    }

    @Test
    fun protocolWithoutTiebreakSendsNull() {
        val json = Wire.protocolJson(DetailProtocol(scoring = Scoring(tiebreakAt = null), players = ProtocolPlayers.of(fixtureMatch), points = emptyList()))
        val scoring = json["scoring"]!!.jsonObject
        assertEquals(JsonNull, scoring["tiebreak_at"])
        assertFalse("best_of" in scoring, "unset optional fields are left out")
        assertFalse("started_at" in json)
        assertFalse("tiebreak_at" in json)
    }

    // Errors

    private suspend fun uploadError(name: String, status: Int): MatchMatesError {
        val client = client(respond(name, status))
        return errorOf { client.upload(ResultSubmission(fixtureMatch, listOf(SetScore(6, 4)))) }
    }

    @Test
    fun conflict() = runTest {
        val error = assertIs<MatchMatesError.Conflict>(uploadError("error-409-conflict", 409))
        assertEquals(listOf(SetScore(6, 2), SetScore(6, 3)), error.current?.sets)
        assertEquals("6:2|6:3", error.current?.base)
        assertEquals(listOf("A", "B"), error.current?.team1?.map { it.name }, "players resolved from the submission")
        assertTrue(error.message.isNotEmpty())
    }

    @Test
    fun lineupChanged() = runTest {
        val error = assertIs<MatchMatesError.LineupChanged>(uploadError("error-409-lineup-changed", 409))
        assertEquals("dba05813-951c-55a3-b4be-f2e80f059a5a", error.current?.team2?.last()?.id)
        assertEquals("", error.current?.base)
    }

    @Test
    fun locked() = runTest {
        assertEquals(
            MatchMatesError.Locked(LockReason.SpieltagCompleted, "Dieser Spieltag ist abgeschlossen und kann nicht mehr geändert werden."),
            uploadError("error-423-locked", 423),
        )
    }

    @Test
    fun validation() = runTest {
        assertEquals(
            MatchMatesError.ValidationFailed("sets[1].team2_games", "Ungültiger Satz: Games müssen zwischen 0 und 15 liegen."),
            uploadError("error-422-validation", 422),
        )
    }

    @Test
    fun tooLarge() = runTest {
        assertEquals(MatchMatesError.PayloadTooLarge, uploadError("error-413-too-large", 413))
    }

    @Test
    fun matchNotFound() = runTest {
        assertEquals(MatchMatesError.NotFound("Partie nicht gefunden."), uploadError("error-404-match", 404))
    }

    @Test
    fun outdated() = runTest {
        assertEquals(
            MatchMatesError.UpgradeRequired("1.0.0", "Bitte Racket Sports aktualisieren."),
            uploadError("error-426-outdated", 426),
        )
    }

    @Test
    fun rateLimitedReadsRetryAfterFromBody() = runTest {
        assertEquals(MatchMatesError.RateLimited(120), uploadError("error-429-rate-limited", 429))
    }

    @Test
    fun groupNotFoundRemovesTheGroup() = runTest {
        val store = InMemoryGroupStore(listOf(fixtureGroup))
        val client = client(respond("error-404-group", 404), store)
        assertEquals(MatchMatesError.GroupNotFound("Diese Gruppe gibt es nicht. Bitte den Code prüfen."), errorOf { client.activeSpieltage() })
        assertTrue(client.savedGroups.isEmpty())
    }
}
