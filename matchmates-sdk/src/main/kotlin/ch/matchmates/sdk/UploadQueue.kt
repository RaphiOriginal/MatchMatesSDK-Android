package ch.matchmates.sdk

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** A queued upload waiting for the network. */
@Serializable
public data class PendingUpload(
    public val payload: Payload,
    /**
     * The group the upload belongs to (its hashed id, never the code). `null`: the active group at
     * upload time.
     */
    public val groupId: String? = null,
    public val attempts: Int = 0,
    public val lastError: String? = null,
) {
    @Serializable
    public sealed interface Payload {
        @Serializable
        @SerialName("result")
        public data class Result(val submission: ResultSubmission) : Payload

        @Serializable
        @SerialName("details")
        public data class Details(val submission: DetailsSubmission) : Payload
    }

    public val id: UUID
        get() = when (payload) {
            is Payload.Result -> payload.submission.uploadId
            is Payload.Details -> payload.submission.uploadId
        }

    public val matchId: String
        get() = when (payload) {
            is Payload.Result -> payload.submission.matchId
            is Payload.Details -> payload.submission.matchId
        }

    public val kind: String
        get() = when (payload) {
            is Payload.Result -> "Result"
            is Payload.Details -> "Details"
        }
}

/** What happened to an upload during [UploadQueue.flush]. */
public sealed interface UploadOutcome {
    public data class ResultUploaded(val submission: ResultSubmission, val receipt: ResultReceipt) : UploadOutcome

    public data class DetailsUploaded(val submission: DetailsSubmission, val receipt: DetailsReceipt) : UploadOutcome

    /**
     * 409 `conflict`: the web has another result. Let the user choose; to keep the recorded result,
     * re-enqueue `submission.rebasedOn(current)` with [groupId].
     */
    public data class Conflict(val submission: ResultSubmission, val current: Match?, val groupId: String?) : UploadOutcome

    /** 409 `lineup_changed`: the schedule changed; point the user to the web. */
    public data class LineupChanged(val submission: ResultSubmission, val current: Match?) : UploadOutcome

    /** 423: the result is locked (Spieltag completed or preliminary round closed). The details are uploaded anyway. */
    public data class Locked(val submission: ResultSubmission, val reason: LockReason) : UploadOutcome

    /** A permanent failure (404, 413, 422, 426, group removed, …). The upload was dropped. */
    public data class Failed(val item: PendingUpload, val error: MatchMatesError) : UploadOutcome
}

/**
 * Persistent FIFO queue for uploads. Survives app restarts; retries on network, 5xx and 429 errors;
 * `upload_id` makes retries idempotent on the server.
 *
 * @param file where to persist the queue; `null` keeps it in memory only. Use [defaultFile].
 */
public class UploadQueue(private val file: File?) {
    private val mutex = Mutex()
    private val flushing = Mutex()
    private val _items = MutableStateFlow(load())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** The queued uploads, in order. */
    public val items: StateFlow<List<PendingUpload>> = _items.asStateFlow()

    public companion object {
        /** `noBackupFilesDir/matchmates/upload-queue.json`: not part of backups. */
        public fun defaultFile(context: Context): File = File(context.noBackupFilesDir, "matchmates/upload-queue.json")

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(PendingUpload.serializer())
    }

    /** Queues a result for [group], the group the match belongs to. */
    public suspend fun enqueue(result: ResultSubmission, group: Group): Unit = enqueue(result, group.id)

    /** Queues a result for the group with this id (`null`: the active group at upload time). */
    public suspend fun enqueue(result: ResultSubmission, groupId: String?): Unit = mutate { items ->
        append(items, PendingUpload(PendingUpload.Payload.Result(result), groupId))
    }

    /** Queues a point protocol for [group]. One protocol per match: a newer one replaces a queued older one. */
    public suspend fun enqueue(details: DetailsSubmission, group: Group): Unit = mutate { items ->
        val others = items.filterNot { (it.payload as? PendingUpload.Payload.Details)?.submission?.matchId == details.matchId }
        append(others, PendingUpload(PendingUpload.Payload.Details(details), group.id))
    }

    public suspend fun remove(id: UUID): Unit = mutate { items -> items.filter { it.id != id } }

    public suspend fun removeAll(): Unit = mutate { emptyList() }

    /** Drops every queued upload and deletes the queue file. */
    public suspend fun wipe() {
        mutex.withLock {
            _items.value = emptyList()
            withContext(Dispatchers.IO) { file?.delete() }
        }
    }

    /** The queued uploads of one group. */
    public fun items(group: Group): List<PendingUpload> = _items.value.filter { it.groupId == group.id }

    /** Drops the queued uploads of one group, e.g. before removing it. */
    public suspend fun removeAll(group: Group): Unit = mutate { items -> items.filter { it.groupId != group.id } }

    /**
     * Uploads queued items in order. Stops at the first retryable error and keeps the rest for the next
     * attempt. Returns at once (empty) while another flush runs.
     */
    public suspend fun flush(client: MatchMatesClient): List<UploadOutcome> {
        if (!flushing.tryLock()) return emptyList()
        try {
            val outcomes = mutableListOf<UploadOutcome>()
            val done = mutableSetOf<UUID>()
            while (true) {
                val item = _items.value.firstOrNull { it.id !in done } ?: break
                done += item.id
                try {
                    val group = item.groupId?.let {
                        client.savedGroup(it) ?: throw MatchMatesError.UnknownGroup.toException()
                    }
                    outcomes += when (val payload = item.payload) {
                        is PendingUpload.Payload.Result ->
                            UploadOutcome.ResultUploaded(payload.submission, client.upload(payload.submission, group))
                        is PendingUpload.Payload.Details ->
                            UploadOutcome.DetailsUploaded(payload.submission, client.upload(payload.submission, group))
                    }
                    mutate { items -> items.filter { it.id != item.id } }
                } catch (e: MatchMatesException) {
                    if (e.error.isRetryable) {
                        mutate { items ->
                            items.map { if (it.id == item.id) it.copy(attempts = it.attempts + 1, lastError = e.error.description) else it }
                        }
                        break
                    }
                    mutate { items -> items.filter { it.id != item.id } }
                    outcomes += outcome(item, e.error)
                }
            }
            return outcomes
        } finally {
            flushing.unlock()
        }
    }

    /** Flushes whenever a network becomes available, reporting outcomes. */
    public fun startAutoFlush(
        context: Context,
        client: MatchMatesClient,
        scope: CoroutineScope,
        onOutcomes: suspend (List<UploadOutcome>) -> Unit,
    ) {
        if (networkCallback != null) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    val outcomes = flush(client)
                    if (outcomes.isNotEmpty()) onOutcomes(outcomes)
                }
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }

    public fun stopAutoFlush(context: Context) {
        val callback = networkCallback ?: return
        context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        networkCallback = null
    }

    // Private

    private fun append(items: List<PendingUpload>, item: PendingUpload) =
        if (items.any { it.id == item.id }) items else items + item

    private suspend fun mutate(change: (List<PendingUpload>) -> List<PendingUpload>) {
        mutex.withLock {
            val updated = change(_items.value)
            _items.value = updated
            withContext(Dispatchers.IO) { persist(updated) }
        }
    }

    private fun outcome(item: PendingUpload, error: MatchMatesError): UploadOutcome {
        val payload = item.payload
        if (payload is PendingUpload.Payload.Result) {
            when (error) {
                is MatchMatesError.Conflict -> return UploadOutcome.Conflict(payload.submission, error.current, item.groupId)
                is MatchMatesError.LineupChanged -> return UploadOutcome.LineupChanged(payload.submission, error.current)
                is MatchMatesError.Locked -> return UploadOutcome.Locked(payload.submission, error.reason)
                else -> Unit
            }
        }
        return UploadOutcome.Failed(item.copy(lastError = error.description), error)
    }

    private fun load(): List<PendingUpload> {
        val file = file ?: return emptyList()
        return try {
            if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Best effort; the queue still works in memory. */
    private fun persist(items: List<PendingUpload>) {
        val file = file ?: return
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, items))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (_: Exception) {
        }
    }
}
