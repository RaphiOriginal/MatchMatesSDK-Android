package ch.matchmates.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ch.matchmates.mock.MockMatchMatesServer
import ch.matchmates.sdk.MatchMatesException
import ch.matchmates.sdk.SpieltagStatus
import kotlinx.coroutines.launch

@Composable
fun UploadsScreen(model: AppModel) {
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            model.lastMessage?.let { message -> item { Card(Modifier.fillMaxWidth().padding(16.dp)) { Text(message, Modifier.padding(16.dp)) } } }
            if (model.attention.isNotEmpty()) {
                item { SectionHeader("Needs attention") }
                items(model.attention.toList(), key = { it.id }) { notice ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(notice.title, style = MaterialTheme.typography.titleMedium)
                        Text(notice.message, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                            val kind = notice.kind
                            if (kind is UploadNotice.Kind.Conflict && kind.current != null) {
                                Button(onClick = { scope.launch { model.keepMine(notice) } }) { Text("Keep mine") }
                                OutlinedButton(onClick = { model.dismiss(notice) }) { Text("Keep stored") }
                            } else {
                                OutlinedButton(onClick = { model.dismiss(notice) }) { Text("OK") }
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
            item { SectionHeader("Waiting for network") }
            items(model.pendingUploads, key = { it.id }) { item ->
                ListItem(
                    headlineContent = { Text("${item.kind} · ${model.groups.firstOrNull { it.id == item.groupId }?.name ?: "Removed group"}") },
                    supportingContent = {
                        Column {
                            Text(item.matchId, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            Text("${item.attempts} attempts${item.lastError?.let { " · $it" }.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                        }
                    },
                )
            }
            item {
                Footer("Uploads are retried automatically when the network returns. Each upload carries an upload_id, so retries never create duplicates.")
            }
            item {
                Button(
                    onClick = { scope.launch { model.flush() } },
                    enabled = !model.isBusy,
                    modifier = Modifier.padding(16.dp),
                ) { Text("Retry now") }
            }
        }
        if (model.pendingUploads.isEmpty() && model.attention.isEmpty() && model.lastMessage == null) {
            Text("All uploaded", Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Switch backends and trigger the edge cases of the v1 contract on the mock server. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperScreen(model: AppModel) {
    val server = model.mockServer
    val scope = rememberCoroutineScope()
    var offline by remember { mutableStateOf(server.isOffline) }
    var minVersion by remember { mutableStateOf(server.minAppVersion) }
    var log by remember { mutableStateOf(server.requestLog) }
    val refs = remember(model.backend) { server.matchRefs() }
    var matchId by remember { mutableStateOf(refs.firstOrNull()?.id.orEmpty()) }
    var protocolJson by remember { mutableStateOf<String?>(null) }
    var confirmsWipe by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }

    fun refreshCompatibility() = scope.launch {
        model.compatibility = try {
            model.client.checkCompatibility()
        } catch (e: MatchMatesException) {
            model.lastMessage = e.error.description
            null
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionHeader("Backend")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppModel.Backend.entries.forEach { backend ->
                FilterChip(selected = model.backend == backend, onClick = { model.switchBackend(backend) }, label = { Text(backend.label) })
            }
        }
        Labeled("User-Agent", model.client.configuration.userAgent)
        model.compatibility?.meta?.let { meta ->
            Labeled("API version", "${meta.apiVersion}")
            Labeled("Features", meta.features.sorted().joinToString())
            Labeled("Min. app version", meta.minAppVersion)
        }
        TextButton(onClick = { refreshCompatibility() }, Modifier.padding(horizontal = 8.dp)) { Text("Check compatibility") }

        HorizontalDivider()
        TextButton(onClick = { confirmsWipe = true }, Modifier.padding(horizontal = 8.dp)) {
            Text("Wipe all data", color = MaterialTheme.colorScheme.error)
        }
        Footer("Deletes every saved group code, every \"who am I\" and all uploads not sent yet.")

        if (model.backend == AppModel.Backend.Mock) {
            SectionHeader("Mock server")
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Offline", Modifier.weight(1f))
                Switch(checked = offline, onCheckedChange = {
                    offline = it
                    server.isOffline = it
                    if (!it) scope.launch { model.flush() }
                })
            }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(minVersion, { minVersion = it }, label = { Text("Min. app version") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    server.minAppVersion = minVersion
                    refreshCompatibility()
                }) { Text("Set") }
            }
            TextButton(onClick = { server.rateLimitNext() }, Modifier.padding(horizontal = 8.dp)) { Text("Rate-limit next request (429)") }
            model.group?.let { group ->
                TextButton(onClick = { server.deleteGroup(group.code) }, Modifier.padding(horizontal = 8.dp)) {
                    Text("Delete ${group.name} on the web (→ 404 group_not_found)", color = MaterialTheme.colorScheme.error)
                }
            }

            SectionHeader("Match scenarios")
            ExposedDropdownMenuBox(expanded = pickerOpen, onExpandedChange = { pickerOpen = it }, modifier = Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(
                    value = refs.firstOrNull { it.id == matchId }?.label.orEmpty(),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Match") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(pickerOpen) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                )
                ExposedDropdownMenu(expanded = pickerOpen, onDismissRequest = { pickerOpen = false }) {
                    refs.forEach { ref -> DropdownMenuItem(text = { Text(ref.label) }, onClick = { matchId = ref.id; pickerOpen = false }) }
                }
            }
            TextButton(onClick = { server.simulateWebResult(matchId) }, Modifier.padding(horizontal = 8.dp)) { Text("Another result is stored (→ 409 conflict)") }
            TextButton(onClick = { server.simulateLineupChange(matchId) }, Modifier.padding(horizontal = 8.dp)) { Text("Schedule recalculated (→ 409 lineup_changed)") }
            TextButton(onClick = { protocolJson = server.storedDetailsJson(matchId) ?: "No protocol stored." }, Modifier.padding(horizontal = 8.dp)) {
                Text("Show stored point protocol")
            }
            Footer("Trigger a scenario after opening a match and before uploading.")

            SectionHeader("Spieltag scenarios")
            TextButton(onClick = { server.setStatus(SpieltagStatus.Completed, MockMatchMatesServer.ACTIVE_SPIELTAG_ID) }, Modifier.padding(horizontal = 8.dp)) {
                Text("Complete the regular Spieltag (→ 423 spieltag_completed)")
            }
            TextButton(onClick = { server.setStatus(SpieltagStatus.Active, MockMatchMatesServer.ACTIVE_SPIELTAG_ID) }, Modifier.padding(horizontal = 8.dp)) {
                Text("Reopen the regular Spieltag")
            }
            TextButton(onClick = { server.closePreliminaryRound(MockMatchMatesServer.TOURNAMENT_SPIELTAG_ID) }, Modifier.padding(horizontal = 8.dp)) {
                Text("Close the tournament's preliminary round (→ 423 prelim_closed)")
            }
            TextButton(onClick = { server.reset() }, Modifier.padding(horizontal = 8.dp)) { Text("Reset mock data", color = MaterialTheme.colorScheme.error) }

            SectionHeader("Request log")
            log.forEach { entry ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text("${entry.status} ${entry.method} ${entry.path}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${entry.userAgent ?: "–"} · code header: ${if (entry.sentGroupCode) "yes" else "no"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(onClick = { log = server.requestLog }, Modifier.padding(horizontal = 8.dp)) { Text("Refresh log") }
        }
    }

    if (confirmsWipe) {
        AlertDialog(
            onDismissRequest = { confirmsWipe = false },
            title = { Text("Wipe all data?") },
            text = { Text("Saved groups and unsent uploads cannot be restored.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmsWipe = false
                    scope.launch { model.wipeAllData() }
                }) { Text("Wipe", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmsWipe = false }) { Text("Cancel") } },
        )
    }
    protocolJson?.let { json ->
        AlertDialog(
            onDismissRequest = { protocolJson = null },
            title = { Text("Point protocol") },
            text = {
                SelectionContainer {
                    Text(json, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton(onClick = { protocolJson = null }) { Text("Done") } },
        )
    }
}

@Composable
private fun Labeled(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
