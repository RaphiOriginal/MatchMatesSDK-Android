package ch.matchmates.sdk

import android.content.Context
import ch.matchmates.api.apis.DefaultApi
import ch.matchmates.api.infrastructure.ApiResponse
import ch.matchmates.api.infrastructure.ClientError
import ch.matchmates.api.infrastructure.ServerError
import ch.matchmates.api.infrastructure.Success
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException

/**
 * Entry point of the SDK: loads Spieltage and matches from MatchMates and uploads results and point
 * protocols. Every call throws [MatchMatesException].
 *
 * ```kotlin
 * val client = MatchMatesClient.create(context)
 * val group = client.connect("SMASH567")
 * val spieltage = client.activeSpieltage()            // active group
 * client.savedGroups                                  // every saved group
 * client.activate(otherGroup)                         // switch
 * val schedule = client.spieltag(spieltage[0].id)
 * ```
 *
 * @param httpClient defaults to a plain OkHttp client; pass `MockMatchMatesServer().httpClient` for
 *   offline development. Redirects are never followed, so the group code cannot be forwarded elsewhere.
 */
public class MatchMatesClient(
    public val configuration: MatchMatesConfiguration,
    public val groupStore: GroupStore,
    public val identityStore: PlayerIdentityStore,
    httpClient: OkHttpClient? = null,
) {
    private val http: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    public companion object {
        /** Characters a group code may contain (no 0, O, 1, I, L). */
        public const val GROUP_CODE_ALPHABET: String = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"

        /** Normalises user input as the contract requires: keeps ASCII letters and digits, uppercased. */
        public fun normalize(groupCode: String): String =
            groupCode.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.uppercase()

        public fun isValid(groupCode: String): Boolean {
            val code = normalize(groupCode)
            return code.length == 8 && code.all { it in GROUP_CODE_ALPHABET }
        }

        /**
         * A client with the app's version and build, the encrypted group store and "who am I" in
         * `SharedPreferences`.
         */
        public fun create(
            context: Context,
            configuration: MatchMatesConfiguration = MatchMatesConfiguration.fromContext(context),
            httpClient: OkHttpClient? = null,
        ): MatchMatesClient = MatchMatesClient(
            configuration = configuration,
            groupStore = KeystoreGroupStore(context.applicationContext),
            identityStore = SharedPreferencesPlayerIdentityStore(context.applicationContext),
            httpClient = httpClient,
        )
    }

    // Groups

    /** The groups saved on this device, in the order they were added. Reads the store. */
    public val savedGroups: List<Group>
        get() = try {
            groupStore.groups()
        } catch (_: Exception) {
            emptyList()
        }

    /** The group requests use when none is passed. Falls back to the first saved group; `null` when none is saved. */
    public val activeGroup: Group?
        get() {
            val groups = savedGroups
            val id = try {
                groupStore.activeGroupId()
            } catch (_: Exception) {
                null
            }
            return groups.firstOrNull { it.id == id } ?: groups.firstOrNull()
        }

    public fun savedGroup(id: String): Group? = savedGroups.firstOrNull { it.id == id }

    /**
     * Validates the code against the server (`GET /group`) and saves the group in the encrypted store on
     * success. Adding a group that is already saved updates it. Call once per entered code, never in a
     * loop: wrong codes count against a limit of 20 per 10 minutes and IP address.
     *
     * @param activate make the group the active one (default).
     */
    public suspend fun connect(groupCode: String, activate: Boolean = true): Group {
        val code = normalize(groupCode)
        if (!isValid(code)) throw MatchMatesError.InvalidGroupCode.toException()
        val group = fetchGroup(code)
        store("Could not store the group") {
            groupStore.save(group)
            if (activate) groupStore.setActiveGroupId(group.id)
        }
        return group
    }

    /** Makes a saved group the active one. */
    public fun activate(group: Group) {
        if (savedGroup(group.id) == null) throw MatchMatesError.UnknownGroup.toException()
        store("Could not store the active group") { groupStore.setActiveGroupId(group.id) }
    }

    /**
     * Removes a saved group and its "who am I". If it was active, the first remaining group becomes
     * active. Queued uploads for it fail with [MatchMatesError.UnknownGroup].
     */
    public fun remove(group: Group) {
        val wasActive = activeGroup?.id == group.id
        runCatching { groupStore.delete(group.id) }
        identityStore.setKnownPlayerId(null, group.id)
        if (wasActive) runCatching { groupStore.setActiveGroupId(savedGroups.firstOrNull()?.id) }
    }

    /** Removes every saved group. */
    public fun removeAllGroups() {
        savedGroups.forEach(::remove)
        runCatching { groupStore.setActiveGroupId(null) }
    }

    /**
     * Deletes everything the SDK stored on this device: the encrypted group store with its key (also
     * when it can no longer be read) and every "who am I". Pass the app's queue to also drop uploads that
     * were not sent yet and delete its file. Use for logout or "reset app" flows.
     */
    public suspend fun wipeAllData(queue: UploadQueue? = null) {
        queue?.wipe()
        identityStore.removeAll()
        store("Could not delete the saved groups") { groupStore.deleteAll() }
    }

    // Meta

    /** `GET /meta`, without group code. Call at app start. */
    public suspend fun meta(): Meta = execute(code = null) { it.getMetaWithHttpInfo() }.toSdk()

    /** Compares the app version with `min_client.racketsports`. If an update is required, show a hint and do not write. */
    public suspend fun checkCompatibility(): Compatibility {
        val meta = meta()
        return if (SemanticVersion(configuration.appVersion) < SemanticVersion(meta.minAppVersion)) {
            Compatibility.UpdateRequired(meta.minAppVersion, meta)
        } else {
            Compatibility.Supported(meta)
        }
    }

    // Reads

    /** Reloads a group (default: the active one) and updates the saved copy. */
    public suspend fun group(group: Group? = null): Group = authorized(group) { code ->
        val fresh = fetchGroup(code)
        if (savedGroup(fresh.id) != null) runCatching { groupStore.save(fresh) }
        fresh
    }

    /** Running Spieltage, newest first. Spieltage being set up or completed are not listed. */
    public suspend fun activeSpieltage(group: Group? = null): List<Spieltag> = authorized(group) { code ->
        execute(code) { it.listSpieltageWithHttpInfo(DefaultApi.StatusListSpieltage.active) }.spieltage.map { it.toSdk() }
    }

    /** The schedule: players, rounds and matches with sets and `base`. */
    public suspend fun spieltag(id: String, group: Group? = null): SpieltagDetail = authorized(group) { code ->
        execute(code) { it.getSpieltagWithHttpInfo(id) }.toSdk()
    }

    // Uploads

    /** Uploads a result. Throws [MatchMatesError.Conflict] / [MatchMatesError.LineupChanged] (409), [MatchMatesError.Locked] (423), … */
    public suspend fun upload(result: ResultSubmission, group: Group? = null): ResultReceipt {
        result.validate()
        val roster = result.roster
        return authorized(group) { code ->
            val body = execute(code, roster) { it.putResultWithHttpInfo(result.matchId, result.toWire()) }
            ResultReceipt(match = body.match.toSdk(0, roster), replayed = body.replayed)
        }
    }

    /** Uploads the point protocol. Accepted even when the result is locked; a new upload for the same match replaces the old one. */
    public suspend fun upload(details: DetailsSubmission, group: Group? = null): DetailsReceipt {
        details.validate()
        val body = details.toWire(configuration.sourceVersion)
        return authorized(group) { code ->
            val response = execute(code) { it.putDetailsWithHttpInfo(details.matchId, body) }
            DetailsReceipt(details.matchId, details.uploadId, response.evaluated, response.replayed)
        }
    }

    // Who am I

    public fun knownPlayerId(group: Group): String? = identityStore.knownPlayerId(group.id)

    public fun setMe(player: Player?, group: Group) {
        identityStore.setKnownPlayerId(player?.knownPlayerId, group.id)
    }

    // Internals

    private suspend fun fetchGroup(code: String): Group = execute(code) { it.getGroupWithHttpInfo() }.toSdk()

    /**
     * Runs a request with the code of [group] (default: the active group). On 404 `group_not_found` the
     * saved group is removed, as the contract requires.
     */
    private suspend fun <T> authorized(group: Group?, body: suspend (String) -> T): T {
        val target = group ?: activeGroup
        if (target == null || target.code.isEmpty()) throw MatchMatesError.MissingGroupCode.toException()
        try {
            return body(target.code)
        } catch (e: MatchMatesException) {
            if (e.error is MatchMatesError.GroupNotFound && savedGroup(target.id) != null) remove(target)
            throw e
        }
    }

    private fun api(code: String?): DefaultApi {
        val client = http.newBuilder().apply {
            // Logging first, so it never sees the group code. The headers go after the app's own
            // interceptors (an HttpLoggingInterceptor there cannot log the code either), but before
            // an interceptor that answers requests itself, such as the mock server.
            val interceptors = interceptors()
            val terminal = interceptors.indexOfFirst { it is MatchMatesServerInterceptor }
            interceptors.add(if (terminal >= 0) terminal else interceptors.size, HeadersInterceptor(configuration, code))
            interceptors.add(0, LoggingInterceptor(configuration))
        }.build()
        return DefaultApi(basePath = configuration.serverUrl.trimEnd('/'), client = client)
    }

    /** Runs a blocking generated call on the IO dispatcher and maps every failure to [MatchMatesException]. */
    private suspend fun <T> execute(code: String?, roster: Roster = emptyMap(), call: (DefaultApi) -> ApiResponse<T?>): T =
        withContext(Dispatchers.IO) {
            val response = try {
                call(api(code))
            } catch (e: MatchMatesException) {
                throw e
            } catch (e: UntrustedHostException) {
                throw MatchMatesError.UntrustedHost(e.host).toException(e)
            } catch (e: IOException) {
                throw MatchMatesError.Network(e.message ?: e.javaClass.simpleName).toException(e)
            } catch (e: Exception) {
                throw MatchMatesError.Client("Unexpected response: ${e.message}").toException(e)
            }
            when (response) {
                is Success -> response.data ?: throw MatchMatesError.Client("Empty response body").toException()
                is ClientError -> throw errorFor(response.statusCode, response.body as? String, response.headers, roster).toException()
                is ServerError -> throw MatchMatesError.Server(response.statusCode).toException()
                else -> throw MatchMatesError.UnexpectedStatus(response.statusCode).toException()
            }
        }

    private fun errorFor(status: Int, body: String?, headers: Map<String, List<String>>, roster: Roster): MatchMatesError {
        val wire = Wire.decodeError(body)
        val error = wire?.toSdk(status, roster) ?: errorForStatus(status)
        if (error is MatchMatesError.RateLimited) {
            val header = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                ?.value?.firstOrNull()?.trim()?.toIntOrNull()
            return MatchMatesError.RateLimited(header ?: error.retryAfter)
        }
        return error
    }

    private inline fun store(message: String, body: () -> Unit) {
        try {
            body()
        } catch (e: Exception) {
            throw MatchMatesError.Client("$message: ${e.message}").toException(e)
        }
    }
}

/**
 * An interceptor that answers requests itself instead of sending them, like the mock server.
 * [MatchMatesClient] adds its headers right before it.
 */
public interface MatchMatesServerInterceptor : Interceptor

internal class UntrustedHostException(val host: String) : IOException("Refusing to send the group code to $host.")

/** Adds `User-Agent` and `X-Group-Code` and refuses to send the code to untrusted hosts. */
internal class HeadersInterceptor(
    private val configuration: MatchMatesConfiguration,
    private val groupCode: String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val builder = request.newBuilder().header("User-Agent", configuration.userAgent)
        if (groupCode != null) {
            if (!configuration.isTrusted(request.url.host)) throw UntrustedHostException(request.url.host)
            builder.header(GROUP_CODE_HEADER, groupCode)
        }
        return chain.proceed(builder.build())
    }

    companion object {
        const val GROUP_CODE_HEADER = "X-Group-Code"
    }
}
