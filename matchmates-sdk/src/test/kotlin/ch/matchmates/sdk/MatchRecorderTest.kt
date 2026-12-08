package ch.matchmates.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MatchRecorderTest {
    private val match = Match(
        id = "m1", round = 1, court = 1,
        team1 = listOf(Player("a", "A"), Player("b", "B")),
        team2 = listOf(Player("c", "C"), Player("d", "D")),
        base = "rev-1",
    )

    private fun MatchRecorder.win(team: Team, count: Int): MatchRecorder {
        var recorder = this
        repeat(count) { recorder = recorder.pointWon(team) }
        return recorder
    }

    @Test
    fun gameAndServeRotation() {
        var r = MatchRecorder(match)
        assertEquals(PlayerSlot.T1P1, r.state.server)
        r = r.win(Team.One, 4)
        assertEquals(SetScore(1, 0), r.state.currentGames)
        assertEquals(PlayerSlot.T2P1, r.state.server)
        r = r.win(Team.Two, 4)
        assertEquals(PlayerSlot.T1P2, r.state.server)
        r = r.win(Team.One, 4)
        assertEquals(PlayerSlot.T2P2, r.state.server)
        assertEquals(3, r.points.count { it.endsGame })
    }

    @Test
    fun recorderIsImmutable() {
        val start = MatchRecorder(match)
        val next = start.pointWon(Team.One)
        assertTrue(start.points.isEmpty())
        assertEquals(1, next.points.size)
        assertEquals("0", start.state.pointsDisplay(Team.One))
        assertEquals("15", next.state.pointsDisplay(Team.One))
    }

    @Test
    fun onlyFinishedGamesCount() {
        var r = MatchRecorder(match)
        // 4:3 in games
        for (team in listOf(Team.One, Team.Two, Team.One, Team.Two, Team.One, Team.Two, Team.One)) r = r.win(team, 4)
        // 30:15 in the running game
        r = r.win(Team.One, 2).win(Team.Two, 1)
        assertEquals(listOf(SetScore(4, 3)), r.resultSets)
        assertEquals(7 * 4 + 3, r.makeProtocol().points.size)
    }

    @Test
    fun goldenPointDecidesAtFirstDeuce() {
        val r = MatchRecorder(match, Scoring(deuce = DeuceRule.GoldenPoint)).win(Team.One, 3).win(Team.Two, 3).pointWon(Team.Two)
        assertEquals(SetScore(0, 1), r.state.currentGames)
        // The receiving team (2) had a break point at 40:40.
        assertTrue(r.points.last().breakPoint)
        assertTrue(r.points.last().endsGame)
    }

    @Test
    fun advantageNeedsTwoPoints() {
        var r = MatchRecorder(match, Scoring(deuce = DeuceRule.Advantage)).win(Team.One, 3).win(Team.Two, 3)
        r = r.pointWon(Team.One)
        assertEquals("AD", r.state.pointsDisplay(Team.One))
        assertEquals(SetScore(0, 0), r.state.currentGames)
        r = r.pointWon(Team.One)
        assertEquals(SetScore(1, 0), r.state.currentGames)
    }

    @Test
    fun starPointDecidesAtThirdDeuce() {
        var r = MatchRecorder(match, Scoring(deuce = DeuceRule.StarPoint)).win(Team.One, 3).win(Team.Two, 3) // deuce 1
        r = r.pointWon(Team.One).pointWon(Team.Two) // deuce 2
        r = r.pointWon(Team.One).pointWon(Team.Two) // deuce 3
        assertEquals(SetScore(0, 0), r.state.currentGames)
        r = r.pointWon(Team.Two)
        assertEquals(SetScore(0, 1), r.state.currentGames)
    }

    @Test
    fun tiebreakAtSixAll() {
        var r = MatchRecorder(match, Scoring(tiebreakAt = 6, bestOf = 1))
        repeat(6) { r = r.win(Team.One, 4).win(Team.Two, 4) }
        assertTrue(r.state.isTiebreak)
        r = r.win(Team.Two, 7)
        assertTrue(r.state.isMatchOver)
        assertEquals(Team.Two, r.state.winner)
        assertEquals(listOf(SetScore(6, 7)), r.resultSets)
        assertTrue(r.points.takeLast(7).all { it.tiebreak })
    }

    @Test
    fun superTiebreakInsteadOfThirdSet() {
        var r = MatchRecorder(match, Scoring(bestOf = 3, finalSet = FinalSet.SuperTiebreak))
        repeat(6) { r = r.win(Team.One, 4) }
        repeat(6) { r = r.win(Team.Two, 4) }
        assertTrue(r.state.isSuperTiebreak)
        r = r.win(Team.One, 10)
        assertEquals(Team.One, r.state.winner)
        assertEquals(listOf(SetScore(6, 0), SetScore(0, 6), SetScore(1, 0)), r.resultSets)
    }

    @Test
    fun noTiebreakNeedsTwoGameLead() {
        var r = MatchRecorder(match, Scoring(tiebreakAt = null, bestOf = 1))
        repeat(6) { r = r.win(Team.One, 4).win(Team.Two, 4) }
        assertFalse(r.state.isTiebreak)
        r = r.win(Team.One, 4)
        assertFalse(r.state.isMatchOver)
        r = r.win(Team.One, 4)
        assertEquals(Team.One, r.state.winner)
        assertEquals(listOf(SetScore(8, 6)), r.resultSets)
    }

    @Test
    fun noZeroZeroSets() {
        var r = MatchRecorder(match, Scoring(bestOf = 3))
        repeat(6) { r = r.win(Team.One, 4) }
        assertEquals(listOf(SetScore(6, 0)), r.resultSets)
    }

    @Test
    fun noPointsAfterTheMatch() {
        var r = MatchRecorder(match, Scoring(bestOf = 1))
        repeat(6) { r = r.win(Team.One, 4) }
        assertTrue(r.state.isMatchOver)
        assertEquals(r.points.size, r.pointWon(Team.Two).points.size)
    }

    @Test
    fun undoReplays() {
        val r = MatchRecorder(match).win(Team.One, 4).undo()
        assertEquals(SetScore(0, 0), r.state.currentGames)
        assertEquals("40", r.state.pointsDisplay(Team.One))
        assertEquals(PlayerSlot.T1P1, r.state.server)
        assertEquals(3, r.points.size)
    }

    @Test
    fun protocolOnTheWireUsesSnakeCase() {
        val json = Wire.protocolJson(MatchRecorder(match).pointWon(Team.One).makeProtocol())
        assertFalse("format_version" in json) // sent next to the protocol, not inside
        assertTrue("started_at" in json)
        val text = Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json)
        assertTrue(text.contains("\"won_by\":1"))
        assertTrue(text.contains("\"serving_team\":1"))
        assertTrue(text.contains("\"t1p1\":\"a\""))
        assertTrue(text.contains("\"server\":\"t1p1\""))
        assertTrue(json["started_at"]!!.jsonPrimitive.content.endsWith("Z"))
    }
}
