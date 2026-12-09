package ch.matchmates.sdk

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Static configuration of a [MatchMatesClient]. */
public data class MatchMatesConfiguration(
    /** Base path of API v1. */
    public val serverUrl: String = PRODUCTION_URL,
    /** Product token of the `User-Agent` header, e.g. `RacketSports`. */
    public val appName: String = "RacketSports",
    /** Version name, compared with `min_client.racketsports`. */
    public val appVersion: String,
    /** Version code. */
    public val appBuild: String,
    /** Hosts allowed to receive the group code. Defaults to matchmates.ch and its subdomains. */
    public val trustedHosts: Set<String> = setOf("matchmates.ch"),
    /**
     * Writes one line per request to Logcat (tag `MatchMates`): method, path, status, error `code`,
     * duration and `upload_id`. Never the group code or any body.
     */
    public val logsRequests: Boolean = true,
    /** Called with every request, for example to keep the last uploads in the app's own diagnostics. */
    public val requestLogHandler: ((MatchMatesRequestLog) -> Unit)? = null,
) {
    /** `RacketSports/<version> (<build>)` */
    public val userAgent: String get() = "$appName/$appVersion ($appBuild)"

    /** `<version> (<build>)`, sent as `source_version`. */
    public val sourceVersion: String get() = "$appVersion ($appBuild)"

    internal fun isTrusted(host: String?): Boolean {
        val lower = host?.lowercase() ?: return false
        return trustedHosts.any { lower == it || lower.endsWith(".$it") }
    }

    public companion object {
        /** Production server. */
        public const val PRODUCTION_URL: String = "https://matchmates.ch/api/v1"

        /** Reads version name and code of the app. */
        public fun fromContext(
            context: Context,
            appName: String = "RacketSports",
            serverUrl: String = PRODUCTION_URL,
        ): MatchMatesConfiguration {
            val info = try {
                context.packageManager.getPackageInfo(context.packageName, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            @Suppress("DEPRECATION")
            val build = when {
                info == null -> 0L
                Build.VERSION.SDK_INT >= 28 -> info.longVersionCode
                else -> info.versionCode.toLong()
            }
            return MatchMatesConfiguration(
                serverUrl = serverUrl,
                appName = appName,
                appVersion = info?.versionName ?: "0.0.0",
                appBuild = build.toString(),
            )
        }
    }
}

/** Minimal semantic version comparison ("1.4" < "1.4.1" < "1.10"). */
public class SemanticVersion(string: String) : Comparable<SemanticVersion> {
    public val components: List<Int> = string.trim().substringBefore(' ').split('.')
        .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    override fun compareTo(other: SemanticVersion): Int {
        for (index in 0 until maxOf(components.size, other.components.size)) {
            val l = components.getOrElse(index) { 0 }
            val r = other.components.getOrElse(index) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is SemanticVersion && compareTo(other) == 0

    override fun hashCode(): Int = components.dropLastWhile { it == 0 }.hashCode()

    override fun toString(): String = components.joinToString(".")
}
