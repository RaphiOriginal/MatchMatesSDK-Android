package ch.matchmates.sdk

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeParseException

// Open enums
//
// v1 may add enum values without a new API version. Every enum-like value is therefore "open": a
// value class around the raw string with constants for the known values. Unknown values survive
// unchanged, e.g. `Sport("tennis")`.

@JvmInline
@Serializable
public value class SpieltagStatus(public val rawValue: String) {
    override fun toString(): String = rawValue

    public companion object {
        public val Setup: SpieltagStatus = SpieltagStatus("setup")
        public val Open: SpieltagStatus = SpieltagStatus("open")
        public val Active: SpieltagStatus = SpieltagStatus("active")
        public val Completed: SpieltagStatus = SpieltagStatus("completed")
    }
}

@JvmInline
@Serializable
public value class Sport(public val rawValue: String) {
    /** Whether this SDK can record matches of this sport. */
    public val isSupported: Boolean get() = this == Padel

    override fun toString(): String = rawValue

    public companion object {
        public val Padel: Sport = Sport("padel")
    }
}

@JvmInline
@Serializable
public value class ResultFormat(public val rawValue: String) {
    public val isSupported: Boolean get() = this == SetsGames

    override fun toString(): String = rawValue

    public companion object {
        public val SetsGames: ResultFormat = ResultFormat("sets_games")
    }
}

/** Scoring of a round. */
@JvmInline
@Serializable
public value class RoundScoring(public val rawValue: String) {
    override fun toString(): String = rawValue

    public companion object {
        /** A draw leaves the match open. */
        public val Wins: RoundScoring = RoundScoring("wins")

        /** A draw is a final result. */
        public val Points: RoundScoring = RoundScoring("points")
    }
}

/** Why a result is locked (423). */
@JvmInline
@Serializable
public value class LockReason(public val rawValue: String) {
    override fun toString(): String = rawValue

    public companion object {
        public val SpieltagCompleted: LockReason = LockReason("spieltag_completed")

        /** The preliminary round of a tournament is closed. */
        public val PrelimClosed: LockReason = LockReason("prelim_closed")
    }
}

// Meta & group

public data class Meta(
    public val apiVersion: Int = 1,
    /** `min_client.racketsports`: older apps show an update hint and do not write. */
    public val minAppVersion: String,
    /** Feature names announced in `features`, see [Feature]. */
    public val features: Set<String>,
    /** Protocol formats the server evaluates. Others are stored, not evaluated. */
    public val detailFormatVersions: List<Int> = listOf(1),
) {
    /** The app hides result recording when the server does not announce it. */
    public val supportsResults: Boolean get() = Feature.RESULT in features
    public val supportsDetails: Boolean get() = Feature.DETAILS in features

    public object Feature {
        public const val RESULT: String = "result"
        public const val DETAILS: String = "details"
    }
}

/** Result of comparing the app version with [Meta.minAppVersion]. */
public sealed interface Compatibility {
    public val meta: Meta

    public data class Supported(override val meta: Meta) : Compatibility

    public data class UpdateRequired(val minimumVersion: String, override val meta: Meta) : Compatibility
}

@Serializable
public data class Group(
    /** Normalised group code, as returned by the server. The only secret of the integration. */
    public val code: String,
    public val name: String,
    public val sport: Sport,
    public val resultFormat: ResultFormat,
) {
    /**
     * Derived from a SHA-256 hash of the normalised code, so it can be persisted outside the encrypted
     * store (preferences, the upload queue) without leaking the code. Same value as on iOS.
     */
    public val id: String get() = idForCode(code)

    /** The app only offers recording for a sport and result format it can count. */
    public val canRecord: Boolean get() = sport.isSupported && resultFormat.isSupported

    /** Never prints the code. */
    override fun toString(): String = "Group(id=$id, name=$name, sport=$sport, resultFormat=$resultFormat)"

    public companion object {
        public fun idForCode(code: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(MatchMatesClient.normalize(code).toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}

// Spieltage

/** A running Spieltag, as listed by `GET /spieltage`. */
@Serializable
public data class Spieltag(
    public val id: String,
    /** ISO date (`yyyy-MM-dd`), local time of the venue (Europe/Zurich). */
    public val date: String,
    /** `HH:MM` */
    public val startTime: String? = null,
    public val location: String? = null,
    public val status: SpieltagStatus = SpieltagStatus.Active,
    public val sport: Sport = Sport.Padel,
    public val resultFormat: ResultFormat = ResultFormat.SetsGames,
    public val numCourts: Int,
    /** Number of rounds over all phases. */
    public val roundCount: Int,
    /** Tournament with preliminary and final round. */
    public val isTournament: Boolean = false,
    /** For display only. */
    public val countsForElo: Boolean = true,
) {
    /** [date] as a calendar day, `null` if it cannot be parsed. */
    public val day: LocalDate?
        get() = try {
            LocalDate.parse(date)
        } catch (_: DateTimeParseException) {
            null
        }
}

/** The schedule of a Spieltag (`GET /spieltage/{id}`). */
@Serializable
public data class SpieltagDetail(
    public val spieltag: Spieltag,
    public val players: List<Player>,
    public val rounds: List<Round>,
) {
    public val id: String get() = spieltag.id

    /** All matches in schedule order. */
    public val matches: List<Match> get() = rounds.flatMap { it.matches }

    public fun match(id: String): Match? = matches.firstOrNull { it.id == id }

    public fun player(id: String): Player? = players.firstOrNull { it.id == id }

    /** Finds the player matching a stored "who am I" id. */
    public fun playerByKnownId(knownPlayerId: String): Player? = players.firstOrNull { it.knownPlayerId == knownPlayerId }
}

@Serializable
public data class Round(
    /** `1` = preliminary round or a normal Spieltag, `2` = final round. */
    public val phase: Int = 1,
    /** Ascending; the final round continues the numbering. */
    public val number: Int,
    public val scoring: RoundScoring = RoundScoring.Wins,
    public val sittingOut: List<Player> = emptyList(),
    /** Only fully staffed matches. */
    public val matches: List<Match>,
) {
    public val isFinalRound: Boolean get() = phase == 2
}

// Match

@Serializable
public enum class Team(public val number: Int) {
    One(1),
    Two(2),
    ;

    public val opponent: Team get() = if (this == One) Two else One
}

/** Position of a player in a match: team 1 / 2, player 1 / 2. */
@Serializable
public enum class PlayerSlot(public val wireName: String) {
    T1P1("t1p1"),
    T1P2("t1p2"),
    T2P1("t2p1"),
    T2P2("t2p2"),
    ;

    public val team: Team get() = if (this == T1P1 || this == T1P2) Team.One else Team.Two

    public val partner: PlayerSlot
        get() = when (this) {
            T1P1 -> T1P2
            T1P2 -> T1P1
            T2P1 -> T2P2
            T2P2 -> T2P1
        }
}

@Serializable
public data class Player(
    /** Spieltag player id; used in results and the detail protocol. */
    public val id: String,
    public val name: String,
    /** Stable id across Spieltage; the anchor for "who am I". */
    public val knownPlayerId: String? = null,
)

@Serializable
public data class SetScore(public val team1: Int, public val team2: Int) {
    public operator fun get(team: Team): Int = if (team == Team.One) team1 else team2

    /** A copy with the games of [team] set to [games]. */
    public fun with(team: Team, games: Int): SetScore = if (team == Team.One) copy(team1 = games) else copy(team2 = games)

    override fun toString(): String = "$team1:$team2"

    public companion object {
        /** Games range accepted by MatchMates. */
        public val GAMES_RANGE: IntRange = 0..15
    }
}

@Serializable
public data class Match(
    public val id: String,
    /** Number of the round the match belongs to. */
    public val round: Int = 1,
    public val court: Int,
    /** The players of team 1. The API sends ids; the SDK resolves them via the Spieltag's players. */
    public val team1: List<Player>,
    public val team2: List<Player>,
    /** In set order, without 0:0 sets. */
    public val sets: List<SetScore> = emptyList(),
    /** Score key such as `6:4|3:6`; empty = no result yet. Sent back unchanged with the result. */
    public val base: String = "",
    /** Computed by the server from the sets and the round's scoring. Never compute it yourself. */
    public val isCompleted: Boolean = false,
    /** `false` = the result is locked; do not offer recording. */
    public val editable: Boolean = true,
    /** A detail protocol already exists; warn before recording again. */
    public val hasDetails: Boolean = false,
) {
    public val players: List<Player> get() = team1 + team2
    public val hasResult: Boolean get() = sets.isNotEmpty()

    public fun player(slot: PlayerSlot): Player? {
        val team = if (slot.team == Team.One) team1 else team2
        val index = if (slot == PlayerSlot.T1P1 || slot == PlayerSlot.T2P1) 0 else 1
        return team.getOrNull(index)
    }

    public fun slotOf(playerId: String): PlayerSlot? = PlayerSlot.entries.firstOrNull { player(it)?.id == playerId }

    public fun players(team: Team): List<Player> = if (team == Team.One) team1 else team2

    /** Finds the player matching a stored "who am I" id. */
    public fun playerByKnownId(knownPlayerId: String): Player? = players.firstOrNull { it.knownPlayerId == knownPlayerId }
}

/** `6:4 3:6`, or `–` without sets. */
public fun List<SetScore>.formatted(): String = if (isEmpty()) "–" else joinToString(" ")
