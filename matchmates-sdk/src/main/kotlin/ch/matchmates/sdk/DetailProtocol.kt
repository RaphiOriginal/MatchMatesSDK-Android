package ch.matchmates.sdk

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.util.UUID

/** How deuce is resolved in a game. */
@JvmInline
@Serializable
public value class DeuceRule(public val rawValue: String) {
    override fun toString(): String = rawValue

    public companion object {
        /** Classic advantage until one team leads by two. */
        public val Advantage: DeuceRule = DeuceRule("advantage")

        /** At the first deuce the next point wins the game. */
        public val GoldenPoint: DeuceRule = DeuceRule("golden_point")

        /** Two advantages are played; at the third deuce the next point wins. */
        public val StarPoint: DeuceRule = DeuceRule("star_point")
    }
}

/** How the deciding set of a best-of-3 match is played. */
@JvmInline
@Serializable
public value class FinalSet(public val rawValue: String) {
    override fun toString(): String = rawValue

    public companion object {
        /** A regular third set. */
        public val Full: FinalSet = FinalSet("full")

        /** Match tie-break to 10 instead of a third set. */
        public val SuperTiebreak: FinalSet = FinalSet("super_tiebreak")
    }
}

/** Scoring set by the players in the app; MatchMates does not prescribe it. */
@Serializable
public data class Scoring(
    public val deuce: DeuceRule = DeuceRule.GoldenPoint,
    /** Games each at which a tie-break is played (usually 6). `null` = no tie-break. */
    public val tiebreakAt: Int? = 6,
    /** 1 or 3; `null` = open-ended (e.g. a timed match ended by hand). */
    public val bestOf: Int? = null,
    public val finalSet: FinalSet? = null,
)

/** Spieltag player ids per slot. */
@Serializable
public data class ProtocolPlayers(
    public val t1p1: String,
    public val t1p2: String,
    public val t2p1: String,
    public val t2p2: String,
) {
    public companion object {
        public fun of(match: Match): ProtocolPlayers = ProtocolPlayers(
            t1p1 = match.player(PlayerSlot.T1P1)?.id.orEmpty(),
            t1p2 = match.player(PlayerSlot.T1P2)?.id.orEmpty(),
            t2p1 = match.player(PlayerSlot.T2P1)?.id.orEmpty(),
            t2p2 = match.player(PlayerSlot.T2P2)?.id.orEmpty(),
        )
    }
}

/** One point of the protocol (format version 1). */
@Serializable
public data class ProtocolPoint(
    /** Seconds since match start. */
    public val t: Double,
    public val wonBy: Team,
    public val servingTeam: Team,
    public val server: PlayerSlot,
    public val breakPoint: Boolean,
    public val tiebreak: Boolean,
    public val endsGame: Boolean,
    /** 1-based set number. */
    public val set: Int,
)

/**
 * The raw point protocol uploaded to `PUT /matches/{id}/details`.
 *
 * MatchMates stores the raw protocol, not computed figures, so new statistics can be derived later for
 * old matches too.
 */
@Serializable
public data class DetailProtocol(
    /** Sent next to the protocol as `format_version`, not inside it. */
    public val formatVersion: Int = CURRENT_FORMAT_VERSION,
    @Serializable(with = InstantSerializer::class)
    public val startedAt: Instant? = null,
    public val scoring: Scoring,
    public val players: ProtocolPlayers,
    public val points: List<ProtocolPoint>,
) {
    public companion object {
        public const val CURRENT_FORMAT_VERSION: Int = 1

        /** Maximum upload size accepted by the server. */
        public const val MAXIMUM_UPLOAD_BYTES: Int = 256 * 1024

        /** Maximum number of points in a format-1 protocol. */
        public const val MAXIMUM_POINTS: Int = 2000
    }
}

/** ISO 8601, e.g. `2026-11-26T18:02:11Z`. */
internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("ch.matchmates.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

internal object UuidSerializer : KSerializer<UUID> {
    override val descriptor = PrimitiveSerialDescriptor("ch.matchmates.UUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}
