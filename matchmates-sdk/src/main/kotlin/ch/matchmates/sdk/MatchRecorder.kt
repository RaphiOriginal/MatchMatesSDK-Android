package ch.matchmates.sdk

import java.time.Duration
import java.time.Instant

/**
 * Counts a padel doubles match point by point and produces both the result (sets with finished games)
 * and the format-1 detail protocol.
 *
 * Immutable: [pointWon] and [undo] return a new recorder, which suits Compose state:
 * ```kotlin
 * var recorder by remember { mutableStateOf(MatchRecorder(match)) }
 * Button(onClick = { recorder = recorder.pointWon(Team.One) }) { … }
 * ```
 * The state is derived by replaying the recorded points, so [undo] is exact.
 */
public class MatchRecorder private constructor(
    public val match: Match,
    public val scoring: Scoring,
    /** Server order for regular games, e.g. `[T1P1, T2P1, T1P2, T2P2]`. */
    public val serveOrder: List<PlayerSlot>,
    public val startedAt: Instant,
    public val points: List<ProtocolPoint>,
    private val engine: ScoreEngine,
) {
    /**
     * @param firstServer who serves the first game.
     * @param firstReceivingServer who serves first for the other team (defaults to its player 1).
     */
    public constructor(
        match: Match,
        scoring: Scoring = Scoring(),
        firstServer: PlayerSlot = PlayerSlot.T1P1,
        firstReceivingServer: PlayerSlot? = null,
        startedAt: Instant = Instant.now(),
    ) : this(
        match = match,
        scoring = scoring,
        serveOrder = serveOrder(firstServer, firstReceivingServer),
        startedAt = startedAt,
        points = emptyList(),
        engine = ScoreEngine(firstServer),
    )

    /** The current score. */
    public val state: LiveScore get() = engine.snapshot()

    // Recording

    public fun pointWon(team: Team, at: Instant = Instant.now()): MatchRecorder {
        if (engine.isMatchOver) return this
        val next = engine.copy()
        val seconds = maxOf(0.0, Duration.between(startedAt, at).toMillis() / 1000.0)
        val point = next.apply(team, scoring, serveOrder, seconds)
        return MatchRecorder(match, scoring, serveOrder, startedAt, points + point, next)
    }

    public fun undo(): MatchRecorder {
        if (points.isEmpty()) return this
        val remaining = points.dropLast(1)
        val replay = ScoreEngine(serveOrder[0])
        remaining.forEach { replay.apply(it.wonBy, scoring, serveOrder, it.t) }
        return MatchRecorder(match, scoring, serveOrder, startedAt, remaining, replay)
    }

    // Output

    /** Sets with finished games only, without 0:0 sets. At 4:3 and 30:15 the current set reports 4:3. */
    public val resultSets: List<SetScore>
        get() {
            val sets = engine.completedSets.toMutableList()
            if (!engine.isSuperTiebreak) sets += engine.currentGames
            return sets.filter { it.team1 + it.team2 > 0 }.take(3)
        }

    /** The protocol including points of an unfinished game. */
    public fun makeProtocol(): DetailProtocol =
        DetailProtocol(startedAt = startedAt, scoring = scoring, players = ProtocolPlayers.of(match), points = points)

    /** Result with finished games only. */
    public fun makeResultSubmission(): ResultSubmission = ResultSubmission(match, resultSets)

    public fun makeDetailsSubmission(): DetailsSubmission = DetailsSubmission(matchId = match.id, detailProtocol = makeProtocol())

    public fun player(slot: PlayerSlot): Player? = match.player(slot)

    private companion object {
        fun serveOrder(first: PlayerSlot, receiving: PlayerSlot?): List<PlayerSlot> {
            val other = receiving?.takeIf { it.team != first.team }
                ?: if (first.team == Team.One) PlayerSlot.T2P1 else PlayerSlot.T1P1
            return listOf(first, other, first.partner, other.partner)
        }
    }
}

/** Current score of a running match. */
public data class LiveScore(
    public val completedSets: List<SetScore>,
    public val currentGames: SetScore,
    /** Points in the current game or tie-break. */
    public val currentPoints: SetScore,
    public val isTiebreak: Boolean,
    public val isSuperTiebreak: Boolean,
    public val server: PlayerSlot,
    public val isMatchOver: Boolean,
    public val winner: Team?,
) {
    public val setNumber: Int get() = completedSets.size + 1
    public val servingTeam: Team get() = server.team

    public val setsWon: SetScore get() = setsWon(completedSets)

    /** Display value for a team's points in the running game ("0", "15", "30", "40", "AD"). */
    public fun pointsDisplay(team: Team): String {
        val own = currentPoints[team]
        val other = currentPoints[team.opponent]
        if (isTiebreak) return "$own"
        if (own >= 3 && other >= 3) return if (own > other) "AD" else "40"
        return listOf("0", "15", "30", "40")[minOf(own, 3)]
    }
}

private fun setsWon(sets: List<SetScore>) = SetScore(
    team1 = sets.count { it.team1 > it.team2 },
    team2 = sets.count { it.team2 > it.team1 },
)

/** The scoring rules; mutable, owned by one recorder at a time (copied before each change). */
internal class ScoreEngine(var server: PlayerSlot) {
    var completedSets = listOf<SetScore>()
    var currentGames = SetScore(0, 0)
    var currentPoints = SetScore(0, 0)
    var isTiebreak = false
    var isSuperTiebreak = false
    var isMatchOver = false
    var winner: Team? = null

    /** Index into the serve order for the next regular game. */
    private var gameServerIndex = 0

    /** Points played in the running tie-break. */
    private var tiebreakPointsPlayed = 0
    private var tiebreakStartIndex = 0

    private val setNumber get() = completedSets.size + 1

    fun copy(): ScoreEngine = ScoreEngine(server).also {
        it.completedSets = completedSets
        it.currentGames = currentGames
        it.currentPoints = currentPoints
        it.isTiebreak = isTiebreak
        it.isSuperTiebreak = isSuperTiebreak
        it.isMatchOver = isMatchOver
        it.winner = winner
        it.gameServerIndex = gameServerIndex
        it.tiebreakPointsPlayed = tiebreakPointsPlayed
        it.tiebreakStartIndex = tiebreakStartIndex
    }

    fun snapshot() = LiveScore(
        completedSets, currentGames, currentPoints, isTiebreak, isSuperTiebreak, server, isMatchOver, winner,
    )

    fun apply(team: Team, scoring: Scoring, serveOrder: List<PlayerSlot>, t: Double): ProtocolPoint {
        val receiving = server.team.opponent
        val breakPoint = !isTiebreak && wouldWinGame(receiving, scoring)
        val servedBy = server
        val wasTiebreak = isTiebreak
        val set = setNumber

        currentPoints = currentPoints.with(team, currentPoints[team] + 1)
        var endsGame = false

        if (isTiebreak) {
            tiebreakPointsPlayed += 1
            val target = if (isSuperTiebreak) 10 else 7
            val own = currentPoints[team]
            val other = currentPoints[team.opponent]
            if (own >= target && own - other >= 2) {
                endsGame = true
                finishTiebreak(team, scoring, serveOrder)
            } else {
                // Server changes after the first point, then every two points.
                val changes = (tiebreakPointsPlayed + 1) / 2
                server = serveOrder[(tiebreakStartIndex + changes) % serveOrder.size]
            }
        } else if (gameWon(team, scoring)) {
            endsGame = true
            finishGame(team, scoring, serveOrder)
        }

        return ProtocolPoint(
            t = t, wonBy = team, servingTeam = servedBy.team, server = servedBy,
            breakPoint = breakPoint, tiebreak = wasTiebreak, endsGame = endsGame, set = set,
        )
    }

    private fun wouldWinGame(team: Team, scoring: Scoring): Boolean =
        isGameWon(currentPoints.with(team, currentPoints[team] + 1), team, currentPoints, scoring)

    private fun gameWon(team: Team, scoring: Scoring): Boolean =
        isGameWon(currentPoints, team, currentPoints.with(team, currentPoints[team] - 1), scoring)

    private fun isGameWon(points: SetScore, team: Team, before: SetScore, scoring: Scoring): Boolean {
        val own = points[team]
        val other = points[team.opponent]
        if (own < 4) return false
        if (own - other >= 2) return true
        // Was the score level at 40:40 or later before this point?
        if (before.team1 != before.team2 || before.team1 < 3) return false
        val deuceNumber = before.team1 - 2 // 3:3 = first deuce
        return when (scoring.deuce) {
            DeuceRule.GoldenPoint -> true
            DeuceRule.StarPoint -> deuceNumber >= 3
            else -> false // advantage and unknown rules
        }
    }

    private fun finishGame(team: Team, scoring: Scoring, serveOrder: List<PlayerSlot>) {
        currentGames = currentGames.with(team, currentGames[team] + 1)
        currentPoints = SetScore(0, 0)
        gameServerIndex = (gameServerIndex + 1) % serveOrder.size

        val own = currentGames[team]
        val other = currentGames[team.opponent]
        val tiebreakAt = scoring.tiebreakAt
        if (tiebreakAt != null) {
            if (own >= tiebreakAt && own - other >= 2 || own > tiebreakAt) {
                finishSet(team, scoring)
            } else if (own == tiebreakAt && other == tiebreakAt) {
                startTiebreak(superTiebreak = false)
            }
        } else if (own >= 6 && own - other >= 2 || own >= SetScore.GAMES_RANGE.last) {
            // No tie-break: the set needs a two-game lead (capped at MatchMates' 15 games).
            finishSet(team, scoring)
        }
        server = if (isTiebreak) serveOrder[tiebreakStartIndex] else serveOrder[gameServerIndex]
    }

    private fun finishTiebreak(team: Team, scoring: Scoring, serveOrder: List<PlayerSlot>) {
        currentPoints = SetScore(0, 0)
        isTiebreak = false
        // The tie-break counts as one game in the serve rotation.
        gameServerIndex = (tiebreakStartIndex + 1) % serveOrder.size
        if (isSuperTiebreak) {
            currentGames = if (team == Team.One) SetScore(1, 0) else SetScore(0, 1)
            isSuperTiebreak = false
        } else {
            currentGames = currentGames.with(team, currentGames[team] + 1)
        }
        finishSet(team, scoring)
        server = serveOrder[gameServerIndex]
    }

    private fun finishSet(team: Team, scoring: Scoring) {
        completedSets = completedSets + currentGames
        currentGames = SetScore(0, 0)

        val won = setsWon(completedSets)
        val bestOf = scoring.bestOf
        if (bestOf != null) {
            val needed = bestOf / 2 + 1
            if (won[team] >= needed) {
                isMatchOver = true
                winner = team
                return
            }
            val isDecidingSet = won.team1 == needed - 1 && won.team2 == needed - 1
            if (isDecidingSet && scoring.finalSet == FinalSet.SuperTiebreak) startTiebreak(superTiebreak = true)
        }
        if (completedSets.size >= 3) { // MatchMates stores at most 3 sets.
            isMatchOver = true
            winner = when {
                won.team1 == won.team2 -> null
                won.team1 > won.team2 -> Team.One
                else -> Team.Two
            }
        }
    }

    private fun startTiebreak(superTiebreak: Boolean) {
        isTiebreak = true
        isSuperTiebreak = superTiebreak
        tiebreakPointsPlayed = 0
        tiebreakStartIndex = gameServerIndex
    }
}
