package ch.matchmates.sdk

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/** A result ready for `PUT /matches/{id}/result`. */
@Serializable
public data class ResultSubmission(
    /** Idempotency key (UUID v4) generated once per upload, the same on every retry. */
    @Serializable(with = UuidSerializer::class)
    public val uploadId: UUID,
    public val matchId: String,
    /** [Match.base] as loaded. */
    public val base: String,
    /** The players as loaded; their ids are sent as `team1`/`team2` (→ 409 `lineup_changed`). */
    public val team1: List<Player>,
    public val team2: List<Player>,
    public val sets: List<SetScore>,
    @Serializable(with = InstantSerializer::class)
    public val createdAt: Instant,
) {
    public constructor(
        match: Match,
        sets: List<SetScore>,
        uploadId: UUID = UUID.randomUUID(),
        createdAt: Instant = Instant.now(),
    ) : this(uploadId, match.id, match.base, match.team1, match.team2, sets, createdAt)

    /** Sets sent to the server: 0:0 sets are dropped. */
    public val uploadedSets: List<SetScore> get() = sets.filter { it.team1 + it.team2 > 0 }

    /** Keeps the recorded sets but targets the current state ("keep mine" after a 409 `conflict`). */
    public fun rebasedOn(current: Match): ResultSubmission = copy(uploadId = UUID.randomUUID(), base = current.base)

    /** Local check mirroring the server's 422 rules. */
    @Throws(MatchMatesException::class)
    public fun validate() {
        if (uploadedSets.size !in 1..3) {
            throw MatchMatesError.ValidationFailed("sets", "A result has 1 to 3 sets with at least one game.").toException()
        }
        if (!sets.all { it.team1 in SetScore.GAMES_RANGE && it.team2 in SetScore.GAMES_RANGE }) {
            throw MatchMatesError.ValidationFailed("sets", "Games must be between 0 and 15.").toException()
        }
        if (team1.size != 2 || team2.size != 2) {
            throw MatchMatesError.ValidationFailed("team1", "Each team has two players.").toException()
        }
    }

    /** Players known to the submission, used to resolve ids in responses. */
    internal val roster: Map<String, Player> get() = (team1 + team2).associateBy { it.id }
}

/** A point protocol ready for `PUT /matches/{id}/details`. */
@Serializable
public data class DetailsSubmission(
    @Serializable(with = UuidSerializer::class)
    public val uploadId: UUID = UUID.randomUUID(),
    public val matchId: String,
    public val detailProtocol: DetailProtocol,
    @Serializable(with = InstantSerializer::class)
    public val createdAt: Instant = Instant.now(),
) {
    /** Checks the 2000-point and 256 KB limits. */
    @Throws(MatchMatesException::class)
    public fun validate() {
        if (detailProtocol.points.size > DetailProtocol.MAXIMUM_POINTS) {
            throw MatchMatesError.ValidationFailed(
                "protocol.points",
                "At most ${DetailProtocol.MAXIMUM_POINTS} points.",
            ).toException()
        }
        if (Wire.protocolJson(detailProtocol).toString().toByteArray().size > DetailProtocol.MAXIMUM_UPLOAD_BYTES) {
            throw MatchMatesError.PayloadTooLarge.toException()
        }
    }
}

/** Answer to a result upload. */
public data class ResultReceipt(
    /** The match as now stored. */
    public val match: Match,
    /** `true` = this `upload_id` had already been processed. Still a success. */
    public val replayed: Boolean,
)

/** Answer to a details upload. */
public data class DetailsReceipt(
    public val matchId: String,
    public val uploadId: UUID,
    /** `false` = stored, but the server does not evaluate this format yet. Still a success. */
    public val evaluated: Boolean,
    public val replayed: Boolean,
)
