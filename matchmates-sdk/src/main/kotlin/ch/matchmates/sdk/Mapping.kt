package ch.matchmates.sdk

import ch.matchmates.api.infrastructure.Serializer
import ch.matchmates.api.models.DetailsRequest
import ch.matchmates.api.models.PointV1
import ch.matchmates.api.models.ProtocolV1
import ch.matchmates.api.models.ProtocolV1Players
import ch.matchmates.api.models.ProtocolV1Scoring
import ch.matchmates.api.models.ResultRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.temporal.ChronoUnit
import ch.matchmates.api.models.Error as WireError
import ch.matchmates.api.models.Group as WireGroup
import ch.matchmates.api.models.Match as WireMatch
import ch.matchmates.api.models.Meta as WireMeta
import ch.matchmates.api.models.Player as WirePlayer
import ch.matchmates.api.models.Set as WireSet
import ch.matchmates.api.models.Spieltag as WireSpieltag
import ch.matchmates.api.models.SpieltagDetail as WireSpieltagDetail

// Generated (wire) types → public SDK types and back.

/** Resolves player ids of the wire format to players. */
internal typealias Roster = Map<String, Player>

/** Unknown ids (e.g. after a lineup change) become a placeholder player. */
internal fun Roster.player(id: String): Player = this[id] ?: Player(id = id, name = "Unknown player")

internal object Wire {
    /** For the free-form `protocol`: optional fields that are not set are left out, not sent as `null`. */
    private val protocolEncoder = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    /** The format-1 protocol as the JSON object sent as `protocol`. */
    fun protocolJson(protocol: DetailProtocol): JsonObject {
        val v1 = ProtocolV1(
            scoring = ProtocolV1Scoring(
                deuce = protocol.scoring.deuce.rawValue,
                tiebreakAt = protocol.scoring.tiebreakAt,
                bestOf = protocol.scoring.bestOf,
                finalSet = protocol.scoring.finalSet?.rawValue,
            ),
            players = protocol.players.let { ProtocolV1Players(it.t1p1, it.t1p2, it.t2p1, it.t2p2) },
            points = protocol.points.map { point ->
                PointV1(
                    t = point.t,
                    wonBy = if (point.wonBy == Team.One) PointV1.WonBy._1 else PointV1.WonBy._2,
                    set = point.set,
                    servingTeam = if (point.servingTeam == Team.One) PointV1.ServingTeam._1 else PointV1.ServingTeam._2,
                    server = PointV1.Server.valueOf(point.server.wireName),
                    breakPoint = point.breakPoint,
                    tiebreak = point.tiebreak,
                    endsGame = point.endsGame,
                )
            },
            // ISO 8601 in UTC, whole seconds.
            startedAt = protocol.startedAt?.truncatedTo(ChronoUnit.SECONDS)?.toString(),
        )
        val json = protocolEncoder.encodeToJsonElement(ProtocolV1.serializer(), v1).jsonObject
        // `scoring.tiebreak_at` is required and nullable: `null` means "no tie-break".
        val scoring = json.getValue("scoring").jsonObject
        if ("tiebreak_at" in scoring) return json
        return JsonObject(json + ("scoring" to JsonObject(scoring + ("tiebreak_at" to JsonNull))))
    }

    fun decodeError(body: String?): WireError? = body?.let {
        try {
            Serializer.kotlinxSerializationJson.decodeFromString(WireError.serializer(), it)
        } catch (_: Exception) {
            null
        }
    }
}

internal fun WireMeta.toSdk() = Meta(
    apiVersion = apiVersion.value,
    minAppVersion = minClient.racketsports,
    features = features.toSet(),
    detailFormatVersions = detailFormatVersions,
)

internal fun WireGroup.toSdk() = Group(code, name, Sport(sport), ResultFormat(resultFormat))

internal fun WireSpieltag.toSdk() = Spieltag(
    id = id, date = date, startTime = startTime, location = location,
    status = SpieltagStatus(status), sport = Sport(sport), resultFormat = ResultFormat(resultFormat),
    numCourts = numCourts, roundCount = roundCount, isTournament = isTournament, countsForElo = countsForElo,
)

internal fun WirePlayer.toSdk() = Player(id = id, name = name, knownPlayerId = knownPlayerId)

internal fun WireSpieltagDetail.toSdk(): SpieltagDetail {
    val players = players.map { it.toSdk() }
    val roster: Roster = players.reversed().associateBy { it.id } // the first player wins on duplicates
    return SpieltagDetail(
        spieltag = spieltag.toSdk(),
        players = players,
        rounds = rounds.map { round ->
            Round(
                phase = round.phase,
                number = round.number,
                scoring = RoundScoring(round.scoring),
                sittingOut = round.sittingOut.map { roster.player(it) },
                matches = round.matches.map { it.toSdk(round.number, roster) },
            )
        },
    )
}

internal fun WireMatch.toSdk(round: Int, roster: Roster) = Match(
    id = id, round = round, court = court,
    team1 = team1.map { roster.player(it) }, team2 = team2.map { roster.player(it) },
    sets = sets.map { it.toSdk() }, base = base, isCompleted = isCompleted,
    editable = editable, hasDetails = hasDetails,
)

internal fun WireSet.toSdk() = SetScore(team1Games, team2Games)

internal fun SetScore.toWire() = WireSet(team1Games = team1, team2Games = team2)

internal fun ResultSubmission.toWire() = ResultRequest(
    uploadId = uploadId.toString().lowercase(),
    base = base,
    team1 = team1.map { it.id },
    team2 = team2.map { it.id },
    sets = uploadedSets.map { it.toWire() },
)

internal fun DetailsSubmission.toWire(sourceVersion: String) = DetailsRequest(
    uploadId = uploadId.toString().lowercase(),
    formatVersion = detailProtocol.formatVersion,
    protocol = Wire.protocolJson(detailProtocol),
    sourceVersion = sourceVersion.take(32),
)

// Errors

internal fun WireError.toSdk(status: Int, roster: Roster = emptyMap()): MatchMatesError {
    val current = current?.toSdk(0, roster)
    return when (code) {
        "group_not_found" -> MatchMatesError.GroupNotFound(error)
        "not_found" -> MatchMatesError.NotFound(error)
        "conflict" -> MatchMatesError.Conflict(current, error)
        "lineup_changed" -> MatchMatesError.LineupChanged(current, error)
        "payload_too_large" -> MatchMatesError.PayloadTooLarge
        "invalid_request" -> MatchMatesError.ValidationFailed(field, error)
        "locked" -> MatchMatesError.Locked(LockReason(reason.orEmpty()), error)
        "client_outdated" -> MatchMatesError.UpgradeRequired(minVersion, error)
        "rate_limited" -> MatchMatesError.RateLimited(retryAfter)
        else -> errorForStatus(status, error, current)
    }
}

/** The generic error for a status code (unknown `code` or no body). */
internal fun errorForStatus(status: Int, message: String = "", current: Match? = null): MatchMatesError = when {
    status >= 500 -> MatchMatesError.Server(status)
    status == 404 -> MatchMatesError.NotFound(message)
    status == 409 -> MatchMatesError.Conflict(current, message)
    status == 413 -> MatchMatesError.PayloadTooLarge
    status == 422 -> MatchMatesError.ValidationFailed(null, message)
    status == 423 -> MatchMatesError.Locked(LockReason(""), message)
    status == 426 -> MatchMatesError.UpgradeRequired(null, message)
    status == 429 -> MatchMatesError.RateLimited(null)
    else -> MatchMatesError.UnexpectedStatus(status)
}
