package ch.matchmates.mock

import ch.matchmates.api.models.Match
import ch.matchmates.api.models.Player
import ch.matchmates.api.models.Round
import ch.matchmates.api.models.Spieltag
import ch.matchmates.api.models.SpieltagDetail
import java.time.LocalDate
import java.time.ZoneId
import ch.matchmates.api.models.Set as WireSet

internal object MockData {
    /** Deterministic UUID strings: kind 1 = player, 2 = Spieltag, 3 = match. Same ids as on iOS. */
    fun uuid(kind: Int, number: Int): String = "%08x-0000-4000-8000-%012x".format(kind, number)

    val players: List<Player> = listOf(
        "Ari" to "kp-ari", "Raphi" to "kp-raphi", "Lena" to "kp-lena", "Marco" to "kp-marco",
        "Nina" to "kp-nina", "Jonas" to "kp-jonas", "Sara" to "kp-sara", "Tim" to "kp-tim", "Eva" to null,
    ).mapIndexed { index, (name, known) -> Player(id = uuid(1, index + 1), knownPlayerId = known, name = name) }

    /** A substitute that is not part of any schedule (used for lineup changes). */
    val substitute = Player(id = uuid(1, 99), knownPlayerId = "kp-sam", name = "Sam")

    /** Player indices per round: two courts with four players, the rest sits out. */
    private val schedule = listOf(
        listOf(0, 1, 2, 3, 4, 5, 6, 7, 8),
        listOf(0, 2, 4, 8, 1, 3, 5, 6, 7),
        listOf(0, 5, 7, 8, 1, 2, 4, 6, 3),
        listOf(1, 7, 3, 8, 0, 6, 2, 5, 4),
    )

    val activeSpieltagId = uuid(2, 1)
    val tournamentSpieltagId = uuid(2, 2)
    val completedSpieltagId = uuid(2, 3)
    val secondGroupSpieltagId = uuid(2, 4)

    fun spieltage(): List<SpieltagDetail> {
        val today = isoDay(0)
        val lastWeek = isoDay(-7)
        return listOf(
            detail(1, today, "19:00", "Padelhalle Zürich", "active", List(4) { 1 to "wins" }),
            detail(2, today, "10:00", "Turnier Halle 2", "active", listOf(1 to "points", 1 to "points", 2 to "wins"), tournament = true),
            detail(3, lastWeek, "19:00", "Padelhalle Zürich", "completed", List(2) { 1 to "wins" }, withResults = true),
        )
    }

    /** The schedule of the second demo group. */
    fun secondGroupSpieltage(): List<SpieltagDetail> =
        listOf(detail(4, isoDay(0), "18:30", "Padel Arena Bern", "active", List(3) { 1 to "wins" }))

    private fun detail(
        number: Int, date: String, startTime: String?, location: String?, status: String,
        rounds: List<Pair<Int, String>>, tournament: Boolean = false, withResults: Boolean = false,
    ): SpieltagDetail {
        val roundList = rounds.mapIndexed { index, (phase, scoring) ->
            val order = schedule[index % schedule.size]
            val matches = (0 until 2).map { court ->
                val p = order.subList(court * 4, court * 4 + 4).map { players[it].id }
                val sets = if (withResults) listOf(WireSet(team1Games = 6, team2Games = 3 + court)) else emptyList()
                Match(
                    id = uuid(3, number * 100 + (index + 1) * 10 + court + 1),
                    court = court + 1, team1 = listOf(p[0], p[1]), team2 = listOf(p[2], p[3]),
                    sets = sets, base = baseKey(sets), isCompleted = withResults,
                    editable = status != "completed", hasDetails = false,
                )
            }
            Round(phase = phase, number = index + 1, scoring = scoring, sittingOut = order.drop(8).map { players[it].id }, matches = matches)
        }
        return SpieltagDetail(
            spieltag = Spieltag(
                id = uuid(2, number), date = date, startTime = startTime, location = location, status = status,
                sport = "padel", resultFormat = "sets_games", numCourts = 2, roundCount = roundList.size,
                isTournament = tournament, countsForElo = !tournament,
            ),
            players = players,
            rounds = roundList,
        )
    }

    /** `6:4|3:6`; empty = no result yet. */
    fun baseKey(sets: List<WireSet>): String = sets.joinToString("|") { "${it.team1Games}:${it.team2Games}" }

    private fun isoDay(offsetDays: Long): String = LocalDate.now(ZoneId.of("Europe/Zurich")).plusDays(offsetDays).toString()
}
