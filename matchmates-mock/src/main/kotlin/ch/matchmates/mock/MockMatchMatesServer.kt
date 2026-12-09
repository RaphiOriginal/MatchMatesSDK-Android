package ch.matchmates.mock

import ch.matchmates.api.infrastructure.Serializer
import ch.matchmates.api.models.DetailsRequest
import ch.matchmates.api.models.DetailsResponse
import ch.matchmates.api.models.Group
import ch.matchmates.api.models.Match
import ch.matchmates.api.models.Meta
import ch.matchmates.api.models.MetaMinClient
import ch.matchmates.api.models.ProtocolV1
import ch.matchmates.api.models.ResultRequest
import ch.matchmates.api.models.ResultResponse
import ch.matchmates.api.models.SpieltagDetail
import ch.matchmates.api.models.SpieltagList
import ch.matchmates.sdk.MatchMatesClient
import ch.matchmates.sdk.MatchMatesServerInterceptor
import ch.matchmates.sdk.SemanticVersion
import ch.matchmates.sdk.SetScore
import ch.matchmates.sdk.SpieltagStatus
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import ch.matchmates.api.models.Error as WireError
import ch.matchmates.api.models.Set as WireSet

/**
 * In-process MatchMates server implementing the v1 contract, for development, tests and the demo app.
 * Nothing leaves the device: [httpClient] answers every request itself.
 *
 * Lets you trigger the edge cases of the contract: another result stored meanwhile (409 `conflict`),
 * lineup changes (409 `lineup_changed`), locked results (423), outdated apps (426), rate limits (429)
 * and being offline.
 */
public class MockMatchMatesServer {
    public companion object {
        /** "Padel Donnerstag": a regular Spieltag and a tournament. */
        public const val DEMO_GROUP_CODE: String = "MATCH234"

        /** "Padel Liga Bern": a second group with one Spieltag, to try switching groups. */
        public const val SECOND_DEMO_GROUP_CODE: String = "SMASH567"
        public val DEMO_GROUP_CODES: List<String> = listOf(DEMO_GROUP_CODE, SECOND_DEMO_GROUP_CODE)

        /** The regular Spieltag (4 rounds, 2 courts, one player sitting out). */
        public val ACTIVE_SPIELTAG_ID: String = MockData.activeSpieltagId

        /** A tournament (2 preliminary rounds scored by points, 1 final round). */
        public val TOURNAMENT_SPIELTAG_ID: String = MockData.tournamentSpieltagId

        private const val GROUP_CODE_HEADER = "X-Group-Code"
        private val json: Json = Serializer.kotlinxSerializationJson
        private val pretty = Json { prettyPrint = true }

        /** `RacketSports/1.4.2 (87)` → `1.4.2` */
        internal fun versionFromUserAgent(userAgent: String): String? =
            userAgent.split("/", limit = 2).getOrNull(1)?.substringBefore(' ')
    }

    public data class LogEntry(
        val id: UUID = UUID.randomUUID(),
        val date: Instant,
        val method: String,
        val path: String,
        val status: Int,
        val userAgent: String?,
        val sentGroupCode: Boolean,
    )

    /** A match of the mock schedule, for pickers in developer tools. */
    public data class MatchRef(val id: String, val label: String)

    private class State {
        /** code → group */
        val groups = mutableMapOf(
            DEMO_GROUP_CODE to Group(DEMO_GROUP_CODE, "Padel Donnerstag", "padel", "sets_games"),
            SECOND_DEMO_GROUP_CODE to Group(SECOND_DEMO_GROUP_CODE, "Padel Liga Bern", "padel", "sets_games"),
        )
        var meta = Meta(Meta.ApiVersion._1, MetaMinClient("1.0.0"), listOf("result", "details"), listOf(1))
        val spieltage: MutableList<SpieltagDetail> = (MockData.spieltage() + MockData.secondGroupSpieltage()).toMutableList()

        /** Spieltag id → code of the group it belongs to. */
        val owner: Map<String, String> = MockData.spieltage().associate { it.spieltag.id to DEMO_GROUP_CODE } +
            MockData.secondGroupSpieltage().associate { it.spieltag.id to SECOND_DEMO_GROUP_CODE }

        /** upload_id → stored match, for idempotent replays. */
        val resultUploads = mutableMapOf<String, Match>()
        val details = mutableMapOf<String, DetailsRequest>()
        val detailUploadIds = mutableSetOf<String>()
        var isOffline = false
        var latencyMillis = 250L
        var rateLimitNextRequests = 0
        val log = ArrayDeque<LogEntry>()
    }

    private val lock = Any()
    private var state = State()

    /** Pass to `MatchMatesClient(…, httpClient = server.httpClient)`. */
    public val httpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(object : MatchMatesServerInterceptor {
            override fun intercept(chain: Interceptor.Chain) = handle(chain.request())
        })
        .build()

    // Scenario controls

    public var isOffline: Boolean
        get() = synchronized(lock) { state.isOffline }
        set(value) = synchronized(lock) { state.isOffline = value }

    public var latencyMillis: Long
        get() = synchronized(lock) { state.latencyMillis }
        set(value) = synchronized(lock) { state.latencyMillis = value }

    /** `min_client.racketsports` */
    public var minAppVersion: String
        get() = synchronized(lock) { state.meta.minClient.racketsports }
        set(value) = synchronized(lock) { state.meta = state.meta.copy(minClient = MetaMinClient(value)) }

    /** Newest first, at most 100. */
    public val requestLog: List<LogEntry> get() = synchronized(lock) { state.log.toList() }

    /** The next [count] requests answer 429 with `Retry-After: 5`. */
    public fun rateLimitNext(count: Int = 1): Unit = synchronized(lock) { state.rateLimitNextRequests = count }

    /** Somebody stores another result for the match on the web (changes `base`). */
    public fun simulateWebResult(matchId: String, sets: List<SetScore> = listOf(SetScore(6, 2))): Unit = synchronized(lock) {
        val wire = sets.map { WireSet(team1Games = it.team1, team2Games = it.team2) }
        updateMatch(matchId) { it.copy(sets = wire, base = MockData.baseKey(wire), isCompleted = true) }
    }

    /** The schedule is recalculated: one player of team 2 is replaced, sets cleared. */
    public fun simulateLineupChange(matchId: String): Unit = synchronized(lock) {
        val (si, _, _) = locate(matchId) ?: return
        val detail = state.spieltage[si]
        if (detail.players.none { it.id == MockData.substitute.id }) {
            state.spieltage[si] = detail.copy(players = detail.players + MockData.substitute)
        }
        updateMatch(matchId) {
            it.copy(team2 = listOf(it.team2[0], MockData.substitute.id), sets = emptyList(), base = "", isCompleted = false)
        }
    }

    /** Completing a Spieltag locks all its results (423 `spieltag_completed`). Completed Spieltage are no longer listed. */
    public fun setStatus(status: SpieltagStatus, spieltagId: String): Unit = synchronized(lock) {
        val index = state.spieltage.indexOfFirst { it.spieltag.id == spieltagId }.takeIf { it >= 0 } ?: return
        val detail = state.spieltage[index]
        val editable = status != SpieltagStatus.Completed
        state.spieltage[index] = detail.copy(
            spieltag = detail.spieltag.copy(status = status.rawValue),
            rounds = detail.rounds.map { round -> round.copy(matches = round.matches.map { it.copy(editable = editable) }) },
        )
    }

    /** Locks the results of the preliminary round of a tournament (423 `prelim_closed`). */
    public fun closePreliminaryRound(spieltagId: String): Unit = synchronized(lock) {
        val index = state.spieltage.indexOfFirst { it.spieltag.id == spieltagId }.takeIf { it >= 0 } ?: return
        val detail = state.spieltage[index]
        state.spieltage[index] = detail.copy(
            rounds = detail.rounds.map { round ->
                if (round.phase == 1) round.copy(matches = round.matches.map { it.copy(editable = false) }) else round
            },
        )
    }

    /** All matches of the listed (active) Spieltage. */
    public fun matchRefs(): List<MatchRef> = synchronized(lock) {
        state.spieltage.filter { it.spieltag.status == "active" }.flatMap { detail ->
            val names = detail.players.associate { it.id to it.name }
            val groupName = state.groups[state.owner[detail.spieltag.id]]?.name ?: "?"
            detail.rounds.flatMap { round ->
                round.matches.map { match ->
                    val teams = listOf(match.team1, match.team2).joinToString(" vs ") { team -> team.joinToString("/") { names[it] ?: "?" } }
                    MatchRef(match.id, "$groupName · ${detail.spieltag.location ?: detail.spieltag.date} R${round.number} C${match.court}: $teams")
                }
            }
        }
    }

    /** The stored point protocol of a match, as pretty-printed JSON. */
    public fun storedDetailsJson(matchId: String): String? = synchronized(lock) {
        state.details[matchId]?.let { pretty.encodeToString(DetailsRequest.serializer(), it) }
    }

    /** The group is deleted on the web: its code now answers 404 `group_not_found`. */
    public fun deleteGroup(code: String): Unit = synchronized(lock) { state.groups.remove(MatchMatesClient.normalize(code)) }

    public fun reset(): Unit = synchronized(lock) { state = State() }

    // Request handling

    private class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private fun handle(request: Request): Response {
        val (offline, latency) = synchronized(lock) { state.isOffline to state.latencyMillis }
        if (latency > 0) Thread.sleep(latency)
        if (offline) throw UnknownHostException("The Internet connection appears to be offline (mock server).")

        val body = request.body?.let { requestBody -> Buffer().also { requestBody.writeTo(it) }.readUtf8() }
        val reply = synchronized(lock) {
            val reply = route(request, body)
            state.log.addFirst(
                LogEntry(
                    date = Instant.now(), method = request.method,
                    path = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: ""),
                    status = reply.status, userAgent = request.header("User-Agent"),
                    sentGroupCode = request.header(GROUP_CODE_HEADER) != null,
                ),
            )
            while (state.log.size > 100) state.log.removeLast()
            reply
        }

        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(reply.status)
            .message("")
            .header("Content-Type", "application/json")
            .header("Cache-Control", "no-store")
            .apply { reply.headers.forEach { (name, value) -> header(name, value) } }
            .body(reply.body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    // Must be called with the lock held.
    private fun route(request: Request, body: String?): Reply {
        if (state.rateLimitNextRequests > 0) {
            state.rateLimitNextRequests -= 1
            return error(429, "rate_limited", "Zu viele Anfragen.", headers = mapOf("Retry-After" to "5"), retryAfter = 5)
        }
        val segments = request.url.pathSegments.filter { it.isNotEmpty() }
        val last = segments.lastOrNull()
        if (request.method == "GET" && last == "meta") return ok(Meta.serializer(), state.meta)

        val code = request.header(GROUP_CODE_HEADER)?.let(MatchMatesClient::normalize)
        val group = code?.let { state.groups[it] } ?: return error(404, "group_not_found", "Gruppe nicht gefunden.")
        val version = request.header("User-Agent")?.let(::versionFromUserAgent)
        if (version != null && SemanticVersion(version) < SemanticVersion(state.meta.minClient.racketsports)) {
            return error(426, "client_outdated", "Bitte aktualisiere die App.", minVersion = state.meta.minClient.racketsports)
        }

        val parent = segments.getOrNull(segments.size - 2)
        return when {
            request.method == "GET" && last == "group" -> ok(Group.serializer(), group)
            request.method == "GET" && last == "spieltage" -> {
                val status = request.url.queryParameter("status").orEmpty()
                val list = state.spieltage.map { it.spieltag }
                    .filter { it.status == status && state.owner[it.id] == code }
                    .sortedByDescending { it.date }
                ok(SpieltagList.serializer(), SpieltagList(list))
            }
            request.method == "GET" && parent == "spieltage" -> {
                val detail = state.spieltage.firstOrNull { it.spieltag.id == last && state.owner[last] == code }
                    ?: return error(404, "not_found", "Spieltag nicht gefunden.")
                ok(SpieltagDetail.serializer(), detail)
            }
            request.method == "PUT" && last == "result" && parent != null -> putResult(parent, code, body)
            request.method == "PUT" && last == "details" && parent != null -> putDetails(parent, code, body)
            else -> error(405, "method_not_allowed", "Unbekannter Endpunkt.")
        }
    }

    private fun putResult(matchId: String, code: String, body: String?): Reply {
        if (body == null) return error(422, "invalid_request", "Body fehlt.")
        if (body.toByteArray().size > 256 * 1024) return error(413, "payload_too_large", "Höchstens 256 KB.")
        val upload = runCatching { json.decodeFromString(ResultRequest.serializer(), body) }.getOrNull()
            ?: return error(422, "invalid_request", "Ungültiger Body.")
        state.resultUploads[upload.uploadId]?.let { return ok(ResultResponse.serializer(), ResultResponse(it, replayed = true)) }
        val (si, ri, mi) = locate(matchId, code) ?: return error(404, "not_found", "Partie nicht gefunden.")
        val spieltag = state.spieltage[si]
        val round = spieltag.rounds[ri]
        val match = round.matches[mi]

        val sets = upload.sets.filter { it.team1Games + it.team2Games > 0 }
        if (sets.size !in 1..3 || !sets.all { it.team1Games in 0..15 && it.team2Games in 0..15 }) {
            return error(422, "invalid_request", "1 bis 3 Sätze mit 0 bis 15 Games.", field = "sets")
        }
        if (!match.editable) {
            val reason = if (spieltag.spieltag.status == "completed") "spieltag_completed" else "prelim_closed"
            return error(423, "locked", "Das Resultat ist gesperrt.", reason = reason)
        }
        if (upload.team1 != match.team1 || upload.team2 != match.team2) {
            return error(409, "lineup_changed", "Die Besetzung der Partie hat sich geändert.", current = match)
        }
        if (upload.base != match.base) {
            return error(409, "conflict", "Inzwischen wurde ein anderes Resultat gespeichert.", current = match)
        }
        val updated = match.copy(sets = sets, base = MockData.baseKey(sets), isCompleted = isCompleted(sets, round.scoring))
        replaceMatch(si, ri, mi, updated)
        state.resultUploads[upload.uploadId] = updated
        return ok(ResultResponse.serializer(), ResultResponse(updated, replayed = false))
    }

    private fun putDetails(matchId: String, code: String, body: String?): Reply {
        if (body == null) return error(422, "invalid_request", "Body fehlt.")
        if (body.toByteArray().size > 256 * 1024) return error(413, "payload_too_large", "Höchstens 256 KB.")
        val upload = runCatching { json.decodeFromString(DetailsRequest.serializer(), body) }.getOrNull()
            ?: return error(422, "invalid_request", "Ungültiges Protokoll.")
        val (si, ri, mi) = locate(matchId, code) ?: return error(404, "not_found", "Partie nicht gefunden.")
        val evaluated = upload.formatVersion in state.meta.detailFormatVersions
        if (upload.uploadId in state.detailUploadIds) {
            return ok(DetailsResponse.serializer(), DetailsResponse(DetailsResponse.Stored.`true`, evaluated, replayed = true))
        }
        if (upload.formatVersion == 1) {
            val match = state.spieltage[si].rounds[ri].matches[mi]
            val v1 = runCatching { json.decodeFromJsonElement(ProtocolV1.serializer(), upload.protocol) }.getOrNull()
                ?: return error(422, "invalid_request", "Protokoll im Format 1 ungültig.", field = "protocol")
            val allowed = (match.team1 + match.team2).toSet()
            val sent = listOf(v1.players.t1p1, v1.players.t1p2, v1.players.t2p1, v1.players.t2p2)
            if (!sent.all { it in allowed }) {
                return error(422, "invalid_request", "Spieler gehören nicht zur Partie.", field = "protocol.players")
            }
            if (v1.points.size > 2000) return error(422, "invalid_request", "Höchstens 2000 Punkte.", field = "protocol.points")
        }
        // One protocol per match; a later upload replaces the earlier one. Accepted even when locked.
        state.details[matchId] = upload
        state.detailUploadIds += upload.uploadId
        val match = state.spieltage[si].rounds[ri].matches[mi]
        replaceMatch(si, ri, mi, match.copy(hasDetails = true))
        return ok(DetailsResponse.serializer(), DetailsResponse(DetailsResponse.Stored.`true`, evaluated, replayed = false))
    }

    // Helpers (lock held)

    private fun isCompleted(sets: List<WireSet>, scoring: String): Boolean {
        if (scoring == "points") return true
        return sets.count { it.team1Games > it.team2Games } != sets.count { it.team2Games > it.team1Games }
    }

    /** With [code], only matches of that group are found. */
    private fun locate(matchId: String, code: String? = null): Triple<Int, Int, Int>? {
        state.spieltage.forEachIndexed { si, s ->
            if (code != null && state.owner[s.spieltag.id] != code) return@forEachIndexed
            s.rounds.forEachIndexed { ri, r ->
                val mi = r.matches.indexOfFirst { it.id == matchId }
                if (mi >= 0) return Triple(si, ri, mi)
            }
        }
        return null
    }

    private fun replaceMatch(si: Int, ri: Int, mi: Int, match: Match) {
        val detail = state.spieltage[si]
        state.spieltage[si] = detail.copy(
            rounds = detail.rounds.mapIndexed { index, round ->
                if (index != ri) round else round.copy(matches = round.matches.mapIndexed { i, m -> if (i == mi) match else m })
            },
        )
    }

    private fun updateMatch(matchId: String, change: (Match) -> Match) {
        val (si, ri, mi) = locate(matchId) ?: return
        replaceMatch(si, ri, mi, change(state.spieltage[si].rounds[ri].matches[mi]))
    }

    private fun <T> ok(serializer: KSerializer<T>, value: T) = Reply(200, json.encodeToString(serializer, value))

    private fun error(
        status: Int, code: String, message: String, headers: Map<String, String> = emptyMap(),
        field: String? = null, current: Match? = null, reason: String? = null,
        minVersion: String? = null, retryAfter: Int? = null,
    ): Reply {
        val body = WireError(message, code, field, current, reason, minVersion, retryAfter)
        return Reply(status, json.encodeToString(WireError.serializer(), body), headers)
    }
}
