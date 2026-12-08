package ch.matchmates.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.SportsTennis
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.matchmates.sdk.Compatibility
import ch.matchmates.sdk.Match
import ch.matchmates.sdk.Spieltag

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Root(viewModel()) }
            }
        }
    }
}

/** Screens of the Matches tab. */
sealed interface Screen {
    data class SpieltagScreen(val summary: Spieltag) : Screen
    data class MatchScreen(val match: Match) : Screen
}

private enum class Tab(val label: String) { Matches("Matches"), Uploads("Uploads"), Developer("Developer") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(model: AppModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.Matches) }
    // A new active group (switch, removal, wipe) starts the Matches tab from its root again.
    val stack = remember(model.group?.id) { mutableStateListOf<Screen>() }
    val screen = stack.lastOrNull().takeIf { tab == Tab.Matches }
    BackHandler(enabled = screen != null) { stack.removeAt(stack.lastIndex) }

    val title = when {
        tab != Tab.Matches -> tab.label
        screen is Screen.SpieltagScreen -> screen.summary.title
        screen is Screen.MatchScreen -> "Round ${screen.match.round} · Court ${screen.match.court}"
        model.group == null -> if (model.groups.isEmpty()) "Connect" else "Add group"
        else -> model.group?.name ?: "Spieltage"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (screen != null) {
                        IconButton(onClick = { stack.removeAt(stack.lastIndex) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { if (tab == entry && entry == Tab.Matches) stack.clear() else tab = entry },
                        label = { Text(entry.label) },
                        icon = {
                            val count = if (entry == Tab.Uploads) model.pendingUploads.size + model.attention.size else 0
                            BadgedBox(badge = { if (count > 0) Badge { Text("$count") } }) {
                                Icon(
                                    when (entry) {
                                        Tab.Matches -> Icons.Default.SportsTennis
                                        Tab.Uploads -> Icons.Default.CloudUpload
                                        Tab.Developer -> Icons.Default.Build
                                    },
                                    contentDescription = null,
                                )
                            }
                        },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            UpdateBanner(model)
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.Matches -> when (screen) {
                        null -> if (model.group == null) ConnectScreen(model) else SpieltageScreen(model) { stack += Screen.SpieltagScreen(it) }
                        is Screen.SpieltagScreen -> SpieltagScreen(model, screen.summary) { stack += Screen.MatchScreen(it) }
                        is Screen.MatchScreen -> MatchScreen(model, screen.match, onFinished = { stack.removeAt(stack.lastIndex) })
                    }
                    Tab.Uploads -> UploadsScreen(model)
                    Tab.Developer -> DeveloperScreen(model)
                }
            }
        }
    }
}

@Composable
private fun UpdateBanner(model: AppModel) {
    val required = model.compatibility as? Compatibility.UpdateRequired ?: return
    Surface(color = Color(0xFFF57C00), contentColor = Color.White, modifier = Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Row(Modifier.padding(12.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null)
            Text(
                "Update required: MatchMates needs version ${required.minimumVersion} or later.",
                Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
