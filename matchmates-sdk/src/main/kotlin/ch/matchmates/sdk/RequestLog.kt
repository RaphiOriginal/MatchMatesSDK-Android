package ch.matchmates.sdk

import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.UnknownHostException

/**
 * One request to MatchMates, as the SDK logs it.
 *
 * Never contains the group code, request or response bodies, or player data: only the method, the
 * path (ids of Spieltage and matches), the outcome and, for uploads, the `upload_id`.
 */
public data class MatchMatesRequestLog(
    public val method: String,
    /** Path below the API base URL, with query, e.g. `/matches/<id>/result`. */
    public val path: String,
    public val outcome: Outcome,
    public val durationMillis: Long,
    /** `upload_id` of a result or details upload. */
    public val uploadId: String? = null,
    /** Size of the request body in bytes, if any. */
    public val requestBytes: Long? = null,
    /** Upload answers: `true` when the server had already stored this `upload_id`. */
    public val replayed: Boolean? = null,
    /** Details answers: `false` when the protocol was stored but its format is not evaluated yet. */
    public val evaluated: Boolean? = null,
    /** 429 answers: seconds to wait, from `Retry-After` or the body's `retry_after`. */
    public val retryAfterSeconds: Int? = null,
) {
    public sealed interface Outcome {
        /** The server answered. [errorCode] is the machine-readable `code` of an error response. */
        public data class Answered(val status: Int, val errorCode: String? = null) : Outcome

        /** No answer: offline, timeout, untrusted host, … */
        public data class Failed(val reason: String) : Outcome
    }

    public val isFailure: Boolean
        get() = when (outcome) {
            is Outcome.Answered -> outcome.status !in 200..299
            is Outcome.Failed -> true
        }

    /** `PUT /matches/<id>/result → 409 conflict (182 ms, upload_id <uuid>, 412 B)` */
    override fun toString(): String {
        val details = buildList {
            add("$durationMillis ms")
            uploadId?.let { add("upload_id $it") }
            requestBytes?.let { add("$it B") }
            if (replayed == true) add("replayed")
            if (evaluated == false) add("not evaluated")
            retryAfterSeconds?.let { add("retry after $it s") }
        }
        val result = when (outcome) {
            is Outcome.Answered -> listOfNotNull(outcome.status.toString(), outcome.errorCode).joinToString(" ")
            is Outcome.Failed -> "failed: ${outcome.reason}"
        }
        return "$method $path → $result (${details.joinToString()})"
    }
}

/**
 * Logs every request. Runs first in the chain, before the group code is added, so it never sees it.
 */
internal class LoggingInterceptor(private val configuration: MatchMatesConfiguration) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!configuration.logsRequests && configuration.requestLogHandler == null) return chain.proceed(request)

        val basePath = configuration.serverUrl.toHttpPathOrNull().orEmpty().trimEnd('/')
        val fullPath = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
        val path = fullPath.removePrefix(basePath).ifEmpty { "/" }

        var uploadId: String? = null
        var bytes: Long? = null
        request.body?.let { body ->
            bytes = body.contentLength().takeIf { it >= 0 }
            if (!body.isOneShot() && (bytes ?: Long.MAX_VALUE) <= INSPECTED_BODY_LIMIT) {
                val buffer = Buffer().also { body.writeTo(it) }
                uploadId = stringField(buffer.readUtf8(), "upload_id")
            }
        }

        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        val response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            emit(MatchMatesRequestLog(request.method, path, MatchMatesRequestLog.Outcome.Failed(reason(e)), elapsed(), uploadId, bytes))
            throw e
        }
        // Only upload answers and errors are read: they are small and hold the flags we log.
        val fields = if (!response.isSuccessful || request.method == "PUT") {
            runCatching { json.parseToJsonElement(response.peekBody(INSPECTED_BODY_LIMIT).string()).jsonObject }.getOrNull()
        } else null
        fun field(key: String) = fields?.get(key) as? JsonPrimitive
        val retryAfter = if (response.code == 429) {
            response.header("Retry-After")?.trim()?.toIntOrNull() ?: field("retry_after")?.intOrNull
        } else null
        emit(
            MatchMatesRequestLog(
                method = request.method,
                path = path,
                outcome = MatchMatesRequestLog.Outcome.Answered(
                    response.code,
                    if (response.isSuccessful) null else field("code")?.takeIf { it.isString }?.content,
                ),
                durationMillis = elapsed(),
                uploadId = uploadId,
                requestBytes = bytes,
                replayed = if (response.isSuccessful) field("replayed")?.booleanOrNull else null,
                evaluated = if (response.isSuccessful) field("evaluated")?.booleanOrNull else null,
                retryAfterSeconds = retryAfter,
            ),
        )
        return response
    }

    private fun emit(entry: MatchMatesRequestLog) {
        configuration.requestLogHandler?.invoke(entry)
        if (!configuration.logsRequests) return
        // Ids and status codes are not personal data; everything else stays out of the log.
        val line = entry.toString()
        runCatching {
            when {
                entry.outcome is MatchMatesRequestLog.Outcome.Failed -> Log.w(TAG, line)
                entry.isFailure -> Log.w(TAG, line)
                else -> Log.i(TAG, line)
            }
        }
    }

    internal companion object {
        const val TAG = "MatchMates"
        /** Bodies are read only up to this size to find `upload_id` or the error `code`. */
        const val INSPECTED_BODY_LIMIT = 512L * 1024

        private val json = Json { ignoreUnknownKeys = true }

        fun stringField(body: String, key: String): String? = runCatching {
            (json.parseToJsonElement(body).jsonObject[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }.getOrNull()

        /** A short, non-personal reason: the error type, never a message with hosts or URLs. */
        fun reason(e: IOException): String = when (e) {
            is UntrustedHostException -> "untrusted host"
            is UnknownHostException -> "offline (UnknownHostException)"
            else -> e.javaClass.simpleName
        }

        private fun String.toHttpPathOrNull(): String? = runCatching { java.net.URI(this).rawPath }.getOrNull()
    }
}
