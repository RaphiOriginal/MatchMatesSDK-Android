package ch.matchmates.demo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import ch.matchmates.sdk.Match
import ch.matchmates.sdk.MatchMatesException
import ch.matchmates.sdk.Player
import ch.matchmates.sdk.Round
import ch.matchmates.sdk.RoundScoring
import ch.matchmates.sdk.Spieltag
import ch.matchmates.sdk.SpieltagDetail
import ch.matchmates.sdk.formatted
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun SpieltageScreen(model: AppModel, onOpen: (Spieltag) -> Unit) {
    var spieltage by remember { mutableStateOf<List<Spieltag>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showsGroups by remember { mutableStateOf(false) }

    LaunchedEffect(model.group?.id, model.client) {
        spieltage = null
        try {
            spieltage = model.client.activeSpieltage()
            error = null
        } catch (e: MatchMatesException) {
            model.report(e)
            error = e.error.description
            spieltage = emptyList()
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
            item { SectionHeader("Running Spieltage") }
            items(spieltage.orEmpty(), key = { it.id }) { spieltag ->
                ListItem(
                    headlineContent = { Text(spieltag.title) },
                    supportingContent = { Text(spieltag.subtitle) },
                    trailingContent = {
                        if (spieltag.isTournament) Icon(Icons.Default.EmojiEvents, "Tournament", tint = Color(0xFFF57C00))
                    },
                    modifier = Modifier.clickable { onOpen(spieltag) },
                )
                HorizontalDivider()
            }
            item { Footer("Only running Spieltage are listed, newest first.") }
        }
        when {
            spieltage == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            spieltage!!.isEmpty() && error == null -> Text("No running Spieltag", Modifier.align(Alignment.Center))
        }
        ExtendedFloatingActionButton(
            onClick = { showsGroups = true },
            icon = { Icon(Icons.Default.Groups, null) },
            text = { Text("Groups") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
    if (showsGroups) GroupsSheet(model, onDismiss = { showsGroups = false })
}

@Composable
fun SpieltagScreen(model: AppModel, summary: Spieltag, onOpen: (Match) -> Unit) {
    var detail by remember { mutableStateOf<SpieltagDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val load: suspend () -> Unit = {
        try {
            detail = model.client.spieltag(summary.id)
            error = null
        } catch (e: MatchMatesException) {
            model.report(e)
            error = e.error.description
        }
    }
    LaunchedEffect(summary.id) { load() }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
            detail?.let { detail ->
                val spieltag = detail.spieltag
                if (!spieltag.sport.isSupported || !spieltag.resultFormat.isSupported) {
                    item { Footer("This app cannot count ${spieltag.sport} / ${spieltag.resultFormat}.") }
                }
                detail.rounds.forEach { round ->
                    item(key = "round-${round.number}") { SectionHeader(round.title(spieltag.isTournament)) }
                    items(round.matches, key = { it.id }) { match ->
                        MatchRow(model, match, Modifier.clickable { onOpen(match) })
                        HorizontalDivider()
                    }
                    if (round.sittingOut.isNotEmpty()) {
                        item(key = "out-${round.number}") { Footer("Sitting out: ${round.sittingOut.joinToString { it.name }}") }
                    }
                }
            }
        }
        if (detail == null && error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
    LaunchedEffect(model.pendingUploads.size) { if (detail != null) scope.launch { load() } }
}

@Composable
fun MatchRow(model: AppModel, match: Match, modifier: Modifier = Modifier) {
    val me = model.meKnownPlayerId
    fun line(team: List<Player>) = buildAnnotatedString {
        val text = team.joinToString(" / ") { it.name }
        if (me != null && team.any { it.knownPlayerId == me }) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text) } else append(text)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Court ${match.court}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if (!match.editable) Icon(Icons.Default.Lock, "Locked", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (match.isCompleted) Icon(Icons.Default.CheckCircle, "Completed", Modifier.size(18.dp), tint = Color(0xFF2E7D32))
            if (match.hasDetails) Icon(Icons.Default.QueryStats, "Has protocol", Modifier.size(18.dp), tint = Color(0xFF1565C0))
            if (match.hasResult) Text(match.sets.formatted(), fontWeight = FontWeight.Bold)
        }
        Text(
            buildAnnotatedString {
                append(line(match.team1))
                withStyle(SpanStyle(color = Color.Gray)) { append("  vs  ") }
                append(line(match.team2))
            },
        )
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
fun Footer(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

val Spieltag.title: String
    get() = location ?: day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)) ?: date

val Spieltag.subtitle: String
    get() {
        val date = day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: date
        return "$date${startTime?.let { " $it" }.orEmpty()} · $roundCount rounds · $numCourts courts"
    }

fun Round.title(isTournament: Boolean): String {
    if (!isTournament) return "Round $number"
    val phase = if (isFinalRound) "Final round" else "Preliminary round"
    val scoring = if (scoring == RoundScoring.Points) " · points" else ""
    return "Round $number · $phase$scoring"
}
