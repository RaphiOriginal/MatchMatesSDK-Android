package ch.matchmates.demo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import ch.matchmates.mock.MockMatchMatesServer
import ch.matchmates.sdk.Group
import ch.matchmates.sdk.MatchMatesClient
import ch.matchmates.sdk.MatchMatesException
import kotlinx.coroutines.launch

@Composable
fun ConnectScreen(model: AppModel, onConnected: () -> Unit = {}) {
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun connect(value: String = code) {
        error = null
        scope.launch {
            try {
                model.connect(value)
                onConnected()
            } catch (e: MatchMatesException) {
                error = e.error.description
            }
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("MatchMates group", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text("Group code") },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (MatchMatesClient.isValid(code)) connect() }),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
        Text(
            "The 8-character code from your MatchMates group. Spaces and dashes are ignored. It is stored encrypted on " +
                "this device and only sent to matchmates.ch. You can add several groups and switch between them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
        Button(
            onClick = { connect() },
            enabled = MatchMatesClient.isValid(code) && !model.isBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        ) {
            if (model.isBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Connect")
        }
        if (model.backend == AppModel.Backend.Mock) {
            SectionHeader("Mock server")
            MockMatchMatesServer.DEMO_GROUP_CODES.forEach { demo ->
                OutlinedButton(
                    onClick = { code = demo; connect(demo) },
                    enabled = model.groups.none { it.code == demo } && !model.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Use demo code $demo") }
            }
        }
    }
}

/** Saved groups: switch the active one, add another, remove one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupsSheet(model: AppModel, onDismiss: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<Group?>(null) }
    val scope = rememberCoroutineScope()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        if (adding) {
            ConnectScreen(model, onConnected = onDismiss)
            return@ModalBottomSheet
        }
        SectionHeader("Saved groups")
        model.groups.forEach { group ->
            ListItem(
                headlineContent = { Text(group.name) },
                supportingContent = {
                    val pending = model.pendingCount(group)
                    Text(if (pending > 0) "$pending upload(s) waiting" else group.sport.rawValue.replaceFirstChar { it.uppercase() })
                },
                leadingContent = {
                    if (group.id == model.group?.id) Icon(Icons.Default.Check, "Active", tint = MaterialTheme.colorScheme.primary)
                    else Icon(Icons.Default.Check, null, tint = androidx.compose.ui.graphics.Color.Transparent)
                },
                trailingContent = { IconButton(onClick = { pendingRemoval = group }) { Icon(Icons.Default.Delete, "Remove") } },
                modifier = Modifier.clickable {
                    model.activate(group)
                    onDismiss()
                },
            )
        }
        Footer("Codes are stored encrypted on this device (Android Keystore) and never backed up.")
        Row(Modifier.fillMaxWidth().clickable { adding = true }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Add, null)
            Text("Add group", Modifier.padding(start = 12.dp))
        }
    }

    pendingRemoval?.let { group ->
        val pending = model.pendingCount(group)
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove ${group.name}?") },
            text = {
                Text(if (pending > 0) "$pending upload(s) of this group have not been sent yet and will be discarded." else "You can add it again with its code.")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    scope.launch {
                        model.remove(group)
                        if (model.groups.isEmpty()) onDismiss()
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } },
        )
    }
}
