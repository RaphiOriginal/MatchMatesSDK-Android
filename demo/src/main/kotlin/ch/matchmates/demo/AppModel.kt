package ch.matchmates.demo

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ch.matchmates.mock.MockMatchMatesServer
import ch.matchmates.sdk.Compatibility
import ch.matchmates.sdk.Group
import ch.matchmates.sdk.KeystoreGroupStore
import ch.matchmates.sdk.LockReason
import ch.matchmates.sdk.Match
import ch.matchmates.sdk.MatchMatesClient
import ch.matchmates.sdk.MatchMatesConfiguration
import ch.matchmates.sdk.MatchMatesError
import ch.matchmates.sdk.MatchMatesException
import ch.matchmates.sdk.MatchRecorder
import ch.matchmates.sdk.PendingUpload
import ch.matchmates.sdk.Player
import ch.matchmates.sdk.ResultSubmission
import ch.matchmates.sdk.SharedPreferencesPlayerIdentityStore
import ch.matchmates.sdk.UploadOutcome
import ch.matchmates.sdk.UploadQueue
import ch.matchmates.sdk.formatted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.UUID

/** App-wide state: the SDK client, the upload queue and (in mock mode) the mock server. */
class AppModel(application: Application) : AndroidViewModel(application) {
    enum class Backend(val label: String) {
        Mock("Mock server"),
        Production("matchmates.ch"),
    }

    private val context: Context get() = getApplication()
    private val preferences = application.getSharedPreferences("demo", Context.MODE_PRIVATE)

    val mockServer = MockMatchMatesServer()
    val queue = UploadQueue(UploadQueue.defaultFile(application))

    var backend by mutableStateOf(
        preferences.getString("backend", null)?.let { name -> Backend.entries.firstOrNull { it.name == name } } ?: Backend.Mock,
    )
        private set
    var client by mutableStateOf(makeClient(backend))
        private set

    /** The active group. */
    var group by mutableStateOf<Group?>(null)
        private set

    /** Every group saved on this device. */
    var groups by mutableStateOf<List<Group>>(emptyList())
        private set
    var compatibility by mutableStateOf<Compatibility?>(null)
    var pendingUploads by mutableStateOf<List<PendingUpload>>(emptyList())
        private set

    /** Outcomes needing the user's attention (409, 423, failures). */
    val attention = mutableStateListOf<UploadNotice>()
    var lastMessage by mutableStateOf<String?>(null)
    var isBusy by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch { queue.items.collectLatest { pendingUploads = it } }
        start()
    }

    private fun makeClient(backend: Backend): MatchMatesClient {
        val configuration = MatchMatesConfiguration.fromContext(context)
        return when (backend) {
            Backend.Mock -> MatchMatesClient(
                configuration = configuration,
                groupStore = KeystoreGroupStore(context, "ch.matchmates.sdk.groups.mock"),
                identityStore = SharedPreferencesPlayerIdentityStore(context, "ch.matchmates.sdk.identity.mock"),
                httpClient = mockServer.httpClient,
            )
            Backend.Production -> MatchMatesClient.create(context, configuration)
        }
    }

    fun switchBackend(backend: Backend) {
        if (backend == this.backend) return
        preferences.edit().putString("backend", backend.name).apply()
        queue.stopAutoFlush(context)
        this.backend = backend
        client = makeClient(backend)
        compatibility = null
        start()
    }

    // Lifecycle

    private fun start() {
        syncGroups()
        viewModelScope.launch {
            try {
                compatibility = client.checkCompatibility()
            } catch (e: MatchMatesException) {
                lastMessage = e.error.description
            }
            if (group != null) {
                try {
                    client.group()
                } catch (e: MatchMatesException) {
                    report(e)
                    lastMessage = e.error.description
                }
                syncGroups()
            }
            queue.startAutoFlush(context, client, viewModelScope) { handle(it) }
        }
    }

    suspend fun connect(code: String) {
        isBusy = true
        try {
            client.connect(code)
        } finally {
            isBusy = false
            syncGroups()
        }
    }

    fun activate(group: Group) {
        try {
            client.activate(group)
        } catch (e: MatchMatesException) {
            lastMessage = e.error.description
        }
        syncGroups()
    }

    /** Removes the group and drops its queued uploads. */
    suspend fun remove(group: Group) {
        queue.removeAll(group)
        client.remove(group)
        syncGroups()
    }

    /** Deletes every group code, "who am I" and queued upload of this backend. */
    suspend fun wipeAllData() {
        try {
            client.wipeAllData(queue)
        } catch (e: MatchMatesException) {
            lastMessage = e.error.description
        }
        attention.clear()
        syncGroups()
    }

    fun pendingCount(group: Group) = pendingUploads.count { it.groupId == group.id }

    /** A wrong or deleted group code: the SDK has removed that group. */
    fun report(error: Throwable) {
        if ((error as? MatchMatesException)?.error is MatchMatesError.GroupNotFound) {
            lastMessage = "A group was deleted on MatchMates and removed from this device."
            syncGroups()
        }
    }

    fun syncGroups() {
        groups = client.savedGroups
        group = client.activeGroup
    }

    // Who am I

    val meKnownPlayerId: String? get() = group?.let { client.knownPlayerId(it) }

    fun setMe(player: Player?) {
        group?.let { client.setMe(player, it) }
    }

    // Uploads

    suspend fun submit(recorder: MatchRecorder) {
        val group = group ?: return
        queue.enqueue(recorder.makeResultSubmission(), group)
        queue.enqueue(recorder.makeDetailsSubmission(), group)
        flush()
    }

    suspend fun flush() {
        isBusy = true
        val outcomes = queue.flush(client)
        isBusy = false
        handle(outcomes)
    }

    suspend fun keepMine(notice: UploadNotice) {
        val kind = notice.kind as? UploadNotice.Kind.Conflict ?: return
        val current = kind.current ?: return
        queue.enqueue(kind.submission.rebasedOn(current), kind.groupId)
        attention.remove(notice)
        flush()
    }

    fun dismiss(notice: UploadNotice) {
        attention.remove(notice)
    }

    private fun handle(outcomes: List<UploadOutcome>) {
        for (outcome in outcomes) {
            when (outcome) {
                is UploadOutcome.ResultUploaded -> lastMessage = "Result uploaded: ${outcome.receipt.match.sets.formatted()}" +
                    if (outcome.receipt.replayed) " (already stored)" else ""
                is UploadOutcome.DetailsUploaded -> lastMessage = if (outcome.receipt.evaluated) {
                    "Point protocol uploaded."
                } else {
                    "Point protocol stored; MatchMates does not evaluate this format yet."
                }
                is UploadOutcome.Conflict -> attention += UploadNotice(UploadNotice.Kind.Conflict(outcome.submission, outcome.current, outcome.groupId))
                is UploadOutcome.LineupChanged -> attention += UploadNotice(UploadNotice.Kind.LineupChanged(outcome.submission))
                is UploadOutcome.Locked -> attention += UploadNotice(UploadNotice.Kind.Locked(outcome.submission, outcome.reason))
                is UploadOutcome.Failed -> {
                    report(MatchMatesException(outcome.error))
                    val message = if (outcome.error == MatchMatesError.UnknownGroup) {
                        "The group of this upload was removed from this device."
                    } else {
                        outcome.error.description
                    }
                    attention += UploadNotice(UploadNotice.Kind.Failed(outcome.item, message))
                }
            }
        }
    }

    override fun onCleared() {
        queue.stopAutoFlush(context)
    }
}

class UploadNotice(val kind: Kind, val id: UUID = UUID.randomUUID()) {
    sealed interface Kind {
        data class Conflict(val submission: ResultSubmission, val current: Match?, val groupId: String?) : Kind
        data class LineupChanged(val submission: ResultSubmission) : Kind
        data class Locked(val submission: ResultSubmission, val reason: LockReason) : Kind
        data class Failed(val item: PendingUpload, val message: String) : Kind
    }

    val title: String
        get() = when (kind) {
            is Kind.Conflict -> "Another result was stored"
            is Kind.LineupChanged -> "Lineup changed"
            is Kind.Locked -> if (kind.reason == LockReason.PrelimClosed) "Preliminary round closed" else "Result locked"
            is Kind.Failed -> "${kind.item.kind} upload failed"
        }

    val message: String
        get() = when (kind) {
            is Kind.Conflict -> "Yours: ${kind.submission.uploadedSets.formatted()}. Stored: ${kind.current?.sets.orEmpty().formatted()}."
            is Kind.LineupChanged -> "The lineup of this match changed. Please enter the result on matchmates.ch."
            is Kind.Locked -> "MatchMates no longer accepts this result. The point protocol was uploaded anyway."
            is Kind.Failed -> kind.message
        }
}
