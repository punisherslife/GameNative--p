package app.gamenative.ui.screen.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.gamenative.PluviaApp
import app.gamenative.ui.component.settings.SettingsListDropdown
import app.gamenative.ui.theme.settingsTileColors
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import com.winlator.container.ContainerManager
import com.winlator.container.SharedPrefixManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SharedPrefixDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<Pair<Container, String>>()) }
    var sourceId by remember { mutableStateOf("") }
    var targetId by remember { mutableStateOf("") }
    var restoreId by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }

    LaunchedEffect(generation) {
        entries = withContext(Dispatchers.IO) {
            ContainerManager(context).containers.map { c ->
                val name = runCatching { ContainerUtils.resolveGameName(c.id) }.getOrNull()
                c to "${name?.takeUnless { it == "Unknown" } ?: c.name} (${c.id})" +
                    if (SharedPrefixManager.isLinked(c)) " — shared" else ""
            }.sortedBy { it.second }
        }
    }

    val sources = entries.filter { (c, _) ->
        c.runtime == Container.RUNTIME_WINE && c.getExtra("appVersion").isNotEmpty()
    }
    val source = sources.firstOrNull { it.first.id == sourceId }?.first
    val targets = entries.filter { (c, _) -> SharedPrefixManager.canShare(source, c) }
    val target = targets.firstOrNull { it.first.id == targetId }?.first
    val backups = entries.filter { SharedPrefixManager.canRestore(it.first) }
    val restore = backups.firstOrNull { it.first.id == restoreId }?.first

    fun execute(action: () -> Unit, success: String) {
        if (busy) return
        if (PluviaApp.xEnvironment != null) {
            message = "Close the running game first."
            return
        }
        busy = true
        message = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(action) }
            message = result.fold({ success }, { it.message ?: "Prefix operation failed." })
            busy = false
            generation++
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Shared Wine prefixes (experimental)") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Launch each game once, then close it. Choose matching Wine versions. Both original prefixes are kept; the source's prefix is copied into a shared pool. Shared registry changes and Windows saves are visible to both games. Extra disk space is required.")
                Spacer(Modifier.height(12.dp))
                SettingsListDropdown(
                    title = { Text("Use prefix from") },
                    colors = settingsTileColors(),
                    value = sources.indexOfFirst { it.first.id == sourceId },
                    items = sources.map { it.second },
                    fallbackDisplay = "Select source game",
                    enabled = !busy && sources.isNotEmpty(),
                    onItemSelected = { i -> sourceId = sources[i].first.id; targetId = "" },
                )
                SettingsListDropdown(
                    title = { Text("Share with") },
                    colors = settingsTileColors(),
                    value = targets.indexOfFirst { it.first.id == targetId },
                    items = targets.map { it.second },
                    fallbackDisplay = "Select compatible game",
                    enabled = !busy && targets.isNotEmpty(),
                    onItemSelected = { i -> targetId = targets[i].first.id },
                )
                TextButton(
                    enabled = !busy && source != null && target != null,
                    onClick = {
                        if (source != null && target != null) execute(
                            { SharedPrefixManager.share(source, target) },
                            "Linked. Both games now use the same writable prefix."
                        )
                    },
                ) { Text("Link selected games") }
                Spacer(Modifier.height(12.dp))
                Text("Restore an independent original prefix. Progress made in the shared prefix remains in the shared pool, not in the restored original.")
                SettingsListDropdown(
                    title = { Text("Restore original prefix") },
                    colors = settingsTileColors(),
                    value = backups.indexOfFirst { it.first.id == restoreId },
                    items = backups.map { it.second },
                    fallbackDisplay = "Select linked game",
                    enabled = !busy && backups.isNotEmpty(),
                    onItemSelected = { i -> restoreId = backups[i].first.id },
                )
                TextButton(
                    enabled = !busy && restore != null,
                    onClick = {
                        if (restore != null) execute(
                            { SharedPrefixManager.restore(restore) },
                            "Original independent prefix restored."
                        )
                    },
                ) { Text("Restore selected game") }
                if (busy) Text("Working… Keep this screen open.")
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } },
    )
}
