package ch.matchmates.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SportsBaseball
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ch.matchmates.sdk.Compatibility
import ch.matchmates.sdk.DeuceRule
import ch.matchmates.sdk.FinalSet
import ch.matchmates.sdk.LiveScore
import ch.matchmates.sdk.Match
import ch.matchmates.sdk.MatchRecorder
import ch.matchmates.sdk.PlayerSlot
import ch.matchmates.sdk.Scoring
import ch.matchmates.sdk.Team
import ch.matchmates.sdk.formatted
import kotlinx.coroutines.launch

@Composable
fun MatchScreen(model: AppModel, match: Match, onFinished: () -> Unit) {
    var deuce by remember { mutableStateOf(DeuceRule.GoldenPoint) }
    var bestOf by remember { mutableStateOf(0) }
    var superTiebreak by remember { mutableStateOf(true) }
    var firstServer by remember { mutableStateOf(PlayerSlot.T1P1) }
    var meId by remember { mutableStateOf(model.meKnownPlayerId?.let { id -> match.playerByKnownId(id)?.knownPlayerId }) }
    var recorder by remember { mutableStateOf<MatchRecorder?>(null) }
    val scope = rememberCoroutineScope()

    val meta = model.compatibility?.meta
    val canRecord = match.editable && meta?.supportsResults != false && model.group?.canRecord != false &&
        model.compatibility !is Compatibility.UpdateRequired

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionHeader("Teams")
        Text("Team 1: ${match.team1.joinToString(" / ") { it.name }}", Modifier.padding(horizontal = 16.dp))
        Text("Team 2: ${match.team2.joinToString(" / ") { it.name }}", Modifier.padding(horizontal = 16.dp))
        if (match.hasResult) Text("Current result: ${match.sets.formatted()}", Modifier.padding(horizontal = 16.dp))

        if (!match.editable) {
            Footer("The result of this match is locked. Recording is not offered.")
        } else if (meta?.supportsResults == false || model.group?.canRecord == false) {
            Footer("MatchMates does not accept results from this app for this group.")
        }
        if (match.hasDetails) {
            Text(
                "Somebody already recorded this match. A new protocol replaces the existing one.",
                color = Color(0xFFF57C00),
                modifier = Modifier.padding(16.dp),
            )
        }

        SectionHeader("Who am I?")
        ChipRow {
            FilterChip(selected = meId == null, onClick = { meId = null; model.setMe(null) }, label = { Text("Not playing") })
            match.players.filter { it.knownPlayerId != null }.forEach { player ->
                FilterChip(
                    selected = meId == player.knownPlayerId,
                    onClick = { meId = player.knownPlayerId; model.setMe(player) },
                    label = { Text(player.name) },
                )
            }
        }
        Footer("Stored on this device only, per group.")

        SectionHeader("Scoring")
        ChipRow {
            listOf(DeuceRule.GoldenPoint to "Golden point", DeuceRule.StarPoint to "Star point", DeuceRule.Advantage to "Advantage")
                .forEach { (rule, label) -> FilterChip(selected = deuce == rule, onClick = { deuce = rule }, label = { Text(label) }) }
        }
        ChipRow {
            listOf(0 to "Open (timed)", 1 to "1 set", 3 to "Best of 3")
                .forEach { (value, label) -> FilterChip(selected = bestOf == value, onClick = { bestOf = value }, label = { Text(label) }) }
        }
        if (bestOf == 3) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Super tie-break instead of 3rd set", Modifier.weight(1f))
                Switch(checked = superTiebreak, onCheckedChange = { superTiebreak = it })
            }
        }
        Text("First serve", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge)
        ChipRow {
            PlayerSlot.entries.forEach { slot ->
                FilterChip(selected = firstServer == slot, onClick = { firstServer = slot }, label = { Text(match.player(slot)?.name ?: slot.wireName) })
            }
        }

        Button(
            onClick = {
                recorder = MatchRecorder(
                    match,
                    Scoring(
                        deuce = deuce, tiebreakAt = 6,
                        bestOf = bestOf.takeIf { it != 0 },
                        finalSet = if (bestOf == 3) (if (superTiebreak) FinalSet.SuperTiebreak else FinalSet.Full) else null,
                    ),
                    firstServer = firstServer,
                )
            },
            enabled = canRecord,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Icon(Icons.Default.PlayArrow, null)
            Text("Start counting", Modifier.padding(start = 8.dp))
        }
    }

    recorder?.let { start ->
        ScoringDialog(start) { finished ->
            recorder = null
            if (finished != null) {
                scope.launch {
                    model.submit(finished)
                    onFinished()
                }
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** Stand-in for the watch: counts points and hands the recorder back when done. */
@Composable
private fun ScoringDialog(start: MatchRecorder, onClose: (MatchRecorder?) -> Unit) {
    var recorder by remember { mutableStateOf(start) }
    var confirmFinish by remember { mutableStateOf(false) }
    val state = recorder.state

    Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onClose(null) }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                    Text(
                        when {
                            state.isSuperTiebreak -> "Super tie-break"
                            state.isTiebreak -> "Tie-break"
                            else -> "Set ${state.setNumber}"
                        },
                        Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = { recorder = recorder.undo() }, enabled = recorder.points.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Filled.Undo, "Undo")
                    }
                    TextButton(onClick = { confirmFinish = true }, enabled = recorder.points.isNotEmpty()) { Text("Finish") }
                }
                SetsHeader(recorder, state)
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Team.entries.forEach { team ->
                        Button(
                            onClick = { recorder = recorder.pointWon(team) },
                            enabled = !state.isMatchOver,
                            colors = ButtonDefaults.buttonColors(containerColor = if (team == Team.One) Color(0xFF1565C0) else Color(0xFF00897B)),
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(names(recorder, team), textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                                Text(state.pointsDisplay(team), fontSize = 64.sp, fontWeight = FontWeight.Bold)
                                if (state.servingTeam == team) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.SportsBaseball, "Serving")
                                        Text(recorder.player(state.server)?.name.orEmpty(), Modifier.padding(start = 4.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                if (state.isMatchOver) Text("Match over", style = MaterialTheme.typography.titleMedium)
                Text("Result to send: ${recorder.resultSets.formatted()}", style = MaterialTheme.typography.bodySmall)
                Text("${recorder.points.size} points recorded", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Finish match?") },
            text = { Text("Only finished games count. The point protocol includes the running game.") },
            confirmButton = { TextButton(onClick = { confirmFinish = false; onClose(recorder) }) { Text("Upload ${recorder.resultSets.formatted()}") } },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SetsHeader(recorder: MatchRecorder, state: LiveScore) {
    Column {
        Team.entries.forEach { team ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(names(recorder, team), Modifier.width(180.dp), maxLines = 1)
                state.completedSets.forEach { Text("${it[team]}") }
                Text("${state.currentGames[team]}", fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun names(recorder: MatchRecorder, team: Team) = recorder.match.players(team).joinToString(" / ") { it.name }
