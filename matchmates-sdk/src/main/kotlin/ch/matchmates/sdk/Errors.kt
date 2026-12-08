package ch.matchmates.sdk

/**
 * What went wrong in a [MatchMatesClient] call. Decisions follow the machine-readable `code` of the v1
 * error body; unknown codes fall back to the HTTP status.
 *
 * The client throws it wrapped in a [MatchMatesException]:
 * ```kotlin
 * try { client.upload(result) } catch (e: MatchMatesException) {
 *     when (val error = e.error) {
 *         is MatchMatesError.Conflict -> askUser(error.current)
 *         else -> show(error.description)
 *     }
 * }
 * ```
 */
public sealed interface MatchMatesError {
    /** English text for logs and simple UIs. */
    public val description: String

    /** Whether repeating the same request later can succeed. */
    public val isRetryable: Boolean get() = this is Network || this is Server || this is RateLimited

    /** No group saved yet (or none active). */
    public data object MissingGroupCode : MatchMatesError {
        override val description: String get() = "No group code has been entered."
    }

    /** The group is not saved on this device (it was removed). */
    public data object UnknownGroup : MatchMatesError {
        override val description: String get() = "This group is no longer saved on this device."
    }

    /** The code is not 8 characters from `23456789ABCDEFGHJKMNPQRSTUVWXYZ`. */
    public data object InvalidGroupCode : MatchMatesError {
        override val description: String get() = "A group code has 8 characters (letters and digits, without 0, O, 1, I, L)."
    }

    /** The server host is not trusted to receive the group code. */
    public data class UntrustedHost(val host: String) : MatchMatesError {
        override val description: String get() = "Refusing to send the group code to $host."
    }

    /** 404 `group_not_found`: the code is wrong or the group was deleted. The client has already removed the saved group. */
    public data class GroupNotFound(val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "Unknown group code." }
    }

    /** 404 `not_found`: the Spieltag or match no longer exists in this group. */
    public data class NotFound(val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "Not found." }
    }

    /** 409 `conflict`: another result was stored in the meantime. */
    public data class Conflict(val current: Match?, val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "A result was entered in the meantime." }
    }

    /** 409 `lineup_changed`: the lineup of the match changed. */
    public data class LineupChanged(val current: Match?, val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "The lineup of this match changed." }
    }

    /** 422 `invalid_request`: do not repeat. [field] names the invalid field, if known. */
    public data class ValidationFailed(val field: String?, val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "The data was rejected." }
    }

    /** 423 `locked`: the result is locked (details are still accepted). */
    public data class Locked(val reason: LockReason, val message: String) : MatchMatesError {
        override val description: String get() = message.ifEmpty { "The result is locked." }
    }

    /** 426 `client_outdated`: show an update hint, do not repeat. */
    public data class UpgradeRequired(val minimumVersion: String?, val message: String) : MatchMatesError {
        override val description: String
            get() = "Please update the app" + (minimumVersion?.let { " to version $it or later" } ?: "") + "."
    }

    /** 429 `rate_limited`: retry after [retryAfter] seconds at the earliest. */
    public data class RateLimited(val retryAfter: Int?) : MatchMatesError {
        override val description: String
            get() = "Too many requests" + (retryAfter?.let { ", retry in $it s" } ?: "") + "."
    }

    /** 413 `payload_too_large` or the local check: the body exceeds 256 KB. */
    public data object PayloadTooLarge : MatchMatesError {
        override val description: String get() = "The data is larger than 256 KB."
    }

    /** 5xx response. */
    public data class Server(val statusCode: Int) : MatchMatesError {
        override val description: String get() = "MatchMates server error ($statusCode)."
    }

    /** Another undocumented status code. */
    public data class UnexpectedStatus(val statusCode: Int) : MatchMatesError {
        override val description: String get() = "Unexpected response ($statusCode)."
    }

    /** No connection, timeout and other I/O errors. */
    public data class Network(override val description: String) : MatchMatesError

    /** Encoding/decoding or other client-side failure. */
    public data class Client(override val description: String) : MatchMatesError
}

/** Thrown by every [MatchMatesClient] call. */
public class MatchMatesException(
    public val error: MatchMatesError,
    cause: Throwable? = null,
) : Exception(error.description, cause)

internal fun MatchMatesError.toException(cause: Throwable? = null) = MatchMatesException(this, cause)
