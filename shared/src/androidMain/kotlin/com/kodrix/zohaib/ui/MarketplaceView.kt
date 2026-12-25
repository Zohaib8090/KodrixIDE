package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.lifecycle.viewModelScope
import com.kodrix.zohaib.bridge.BinaryManager
import com.kodrix.zohaib.runtime.TermuxRepo
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class MarketplaceTab(val title: String, val hint: String) {
    RUNTIMES("Languages and tools", "Search languages and 3,000+ packages"),
    NPM("npm packages", "Search npm"),
}

@Composable
fun MarketplaceView(viewModel: TerminalViewModel) {
    var tab by remember { mutableStateOf(MarketplaceTab.RUNTIMES) }
    var query by remember { mutableStateOf("") }
    val openRuntimes by viewModel.openRuntimesTab.collectAsState()
    LaunchedEffect(openRuntimes) {
        if (openRuntimes) {
            tab = MarketplaceTab.RUNTIMES
            query = ""
            viewModel.consumeOpenRuntimesTab()
        }
    }
    Column(Modifier.fillMaxSize()) {
        PanelHeader("Marketplace")
        Row(Modifier.fillMaxWidth().height(40.dp)) {
            MarketplaceTab.entries.forEach { each ->
                Box(Modifier.weight(1f).fillMaxHeight().clickable { tab = each; query = "" }, contentAlignment = Alignment.Center) {
                    Text(each.title, color = if (each == tab) Palette.Text else Palette.Muted, fontSize = 13.sp, maxLines = 1)
                    if (each == tab) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(Palette.Accent))
                }
            }
        }
        HorizontalDivider(color = Palette.Line)
        PanelField(query, { query = it }, tab.hint, Modifier.padding(12.dp))
        when (tab) {
            MarketplaceTab.RUNTIMES -> Runtimes(viewModel, query.trim())
            MarketplaceTab.NPM -> NpmPackages(viewModel, query.trim())
        }
    }
}

@Composable
private fun NpmPackages(viewModel: TerminalViewModel, query: String) {
    val results by viewModel.npmResults.collectAsState()
    val searching by viewModel.isNpmSearching.collectAsState()
    LaunchedEffect(query) {
        delay(350)
        viewModel.searchNpm(query)
    }
    when {
        query.isEmpty() -> EmptyNote("Packages are added to the open project with npm install.")
        searching && results.isEmpty() -> EmptyNote("Searching...")
        results.isEmpty() -> EmptyNote("Nothing found for \"$query\".")
        else -> LazyColumn(Modifier.fillMaxSize()) {
            items(results, key = { it.name }) { pkg ->
                Entry(pkg.name, pkg.version, pkg.description) { PrimaryButton("Add") { viewModel.installNpmPackage(pkg.name) } }
            }
        }
    }
}

@Composable
private fun Runtimes(viewModel: TerminalViewModel, query: String) {
    val manager = viewModel.binaryManager
    val versions by manager.availableVersions.collectAsState()
    val metas by manager.toolMetas.collectAsState()
    val syncing by manager.isSyncing.collectAsState()
    val installs by manager.installStates.collectAsState()
    val progress by manager.downloadProgress.collectAsState()
    val errors by manager.installErrors.collectAsState()
    val verified by manager.verifiedVersions.collectAsState()
    val paused by manager.pausedTools.collectAsState()
    // Not tied to this panel: closing it must not cut off a download.
    val scope = viewModel.viewModelScope
    var askLanguageServer by remember { mutableStateOf<BinaryManager.RemoteVersion?>(null) }
    var toRemove by remember { mutableStateOf<BinaryManager.RemoteVersion?>(null) }

    LaunchedEffect(Unit) { manager.syncVersions() }

    var packages by remember { mutableStateOf<List<TermuxRepo.Pkg>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.length < 2) { packages = emptyList(); searching = false; return@LaunchedEffect }
        searching = true
        delay(300)
        packages = try { manager.searchPackages(query) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        searching = false
    }

    val byId = remember(metas) { metas.associateBy { it.id } }
    val tools = remember(versions, query, byId) {
        versions.filter {
            val meta = byId[it.tool]
            query.isEmpty() || it.tool.contains(query, true) || it.version.contains(query, true) || it.tag.contains(query, true) ||
                meta?.displayName?.contains(query, true) == true ||
                meta?.extensions?.any { ext -> ext.equals(query.removePrefix("."), true) } == true
        }.groupBy { it.tool }
    }
    val shownPackages = packages.distinctBy { it.name }

    askLanguageServer?.let { version ->
        val name = byId[version.tool]?.displayName ?: version.tool
        fun choose(withServer: Boolean) {
            askLanguageServer = null
            scope.launch { manager.install(version, withLanguageServer = withServer) }
        }
        KodrixDialog(
            "Install autocomplete too?", "With autocomplete", onConfirm = { choose(true) }, onDismiss = { askLanguageServer = null },
            extra = { TextButton(onClick = { choose(false) }) { Text("$name only", color = Palette.Muted) } }
        ) {
            Text(
                "Suggestions and error checking for $name are a separate download. You can add them later.",
                color = Palette.Muted, fontSize = 14.sp, lineHeight = 20.sp
            )
        }
    }
    toRemove?.let { version ->
        val name = byId[version.tool]?.displayName ?: version.tool
        ConfirmDialog(
            "Remove $name ${version.version.removePrefix("v")}?", "Its commands stop working in the terminal.", "Remove",
            onConfirm = { toRemove = null; scope.launch { manager.uninstall(version.tool, version.version) } }, onDismiss = { toRemove = null }
        )
    }

    when {
        syncing && versions.isEmpty() -> EmptyNote("Loading languages and tools...")
        tools.isEmpty() && shownPackages.isEmpty() -> EmptyNote(
            if (searching) "Searching all packages..."
            else if (query.isEmpty()) "The list could not be loaded. Check the connection."
            else "Nothing found for \"$query\".",
            if (query.isEmpty()) "Try again" else null
        ) { scope.launch { manager.syncVersions() } }
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            tools.forEach { (tool, list) ->
                val meta = byId[tool]
                val isPaused = tool in paused
                item(key = "tool_$tool") {
                    ToolHeader(
                        meta, tool, isPaused,
                        // Built-in tools are always on.
                        canPause = list.none { it.source == "bundled" } && list.any { it.isInstalled }
                    ) { viewModel.setRuntimePaused(tool, !isPaused) }
                }
                items(list, key = { "${it.tool}_${it.version}_${it.source}" }) { version ->
                    val key = BinaryManager.installKey(version.tool, version.version)
                    val problem = errors[key] ?: verified[tool]?.takeIf {
                        !it.isVerified && it.version.trimStart('v') == version.version.trimStart('v')
                    }?.errorReason
                    VersionRow(
                        version, progress[key], installs[key]?.stage, problem, isPaused,
                        onInstall = {
                            if (manager.optionalLanguageServer(tool) != null) askLanguageServer = version
                            else scope.launch { manager.install(version) }
                        },
                        onAddLanguageServer = { scope.launch { manager.addLanguageServer(tool, version.version) } },
                        onUse = {
                            scope.launch {
                                try { manager.setActiveVersion(tool, version.version) } catch (e: Exception) {
                                    viewModel.showMessage(e.message ?: "Could not switch to this version")
                                }
                            }
                        },
                        onRemove = { toRemove = version }
                    )
                }
            }
            if (shownPackages.isNotEmpty()) {
                item(key = "packages") { SectionTitle("All packages", shownPackages.size) }
                items(shownPackages, key = { "pkg_${it.name}" }) { pkg ->
                    val key = manager.packageErrorKey(pkg)
                    val installed = remember(versions, installs[key], pkg.name) { manager.isPackageInstalled(pkg.name) }
                    Entry(pkg.name, listOf(BinaryManager.displayVersion(pkg.version), sizeText(pkg.size)).filter { it.isNotEmpty() }.joinToString("  "), pkg.description, progress[key], installs[key]?.stage, errors[key]) {
                        when {
                            progress[key] != null -> Unit
                            installed -> Icon(Icons.Default.Check, "Installed", tint = Palette.GreenText, modifier = Modifier.size(20.dp))
                            else -> PrimaryButton(if (errors[key] != null) "Retry" else "Install") { scope.launch { manager.installPackage(pkg) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolHeader(meta: BinaryManager.ToolMeta?, tool: String, paused: Boolean, canPause: Boolean, onTogglePause: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!meta?.iconUrl.isNullOrEmpty()) {
                AsyncImage(meta!!.iconUrl, null, Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)))
                Spacer(Modifier.width(10.dp))
            }
            Text(meta?.displayName ?: tool, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (canPause) {
                TextButton(onClick = onTogglePause) { Text(if (paused) "Resume" else "Pause", color = if (paused) Palette.GreenText else Palette.Muted, fontSize = 13.sp) }
            }
        }
        val details = listOfNotNull(
            meta?.description?.ifEmpty { null },
            meta?.extensions?.ifEmpty { null }?.joinToString(" ") { ".$it" },
            if (meta?.hasLanguageServer == true) "autocomplete" else null
        )
        if (details.isNotEmpty()) {
            Text(details.joinToString(", "), color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }
        if (paused) Text("Paused: its commands and autocomplete are off.", color = Palette.Yellow, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun VersionRow(
    version: BinaryManager.RemoteVersion, progress: Float?, stage: String?, error: String?, paused: Boolean,
    onInstall: () -> Unit, onAddLanguageServer: () -> Unit, onUse: () -> Unit, onRemove: () -> Unit,
) {
    val label = version.label.ifEmpty { BinaryManager.friendlyLabel(version.tag, version.source) }
    val name = if (version.version.isEmpty()) version.tag else version.version.removePrefix("v")
    val state = when {
        version.isUnavailable -> version.note.ifEmpty { "Not available for this device" }
        version.isActive && paused -> "Paused"
        version.isActive -> "In use"
        version.source == "bundled" -> "Built in"
        version.isInstalled -> "Installed"
        else -> sizeText(version.sizeBytes)
    }
    Column {
        Entry(name, label, state, progress, stage, error) {
            when {
                version.isUnavailable || progress != null -> Unit
                version.isActive -> Icon(Icons.Default.Check, "In use", tint = if (paused) Palette.Yellow else Palette.GreenText, modifier = Modifier.size(20.dp))
                version.isInstalled -> PlainButton("Use", onClick = onUse)
                else -> PrimaryButton(if (error != null) "Retry" else "Install", onClick = onInstall)
            }
            if (version.isInstalled && version.source != "bundled" && progress == null) {
                PanelAction(Icons.Default.Delete, "Remove $name", onClick = onRemove)
            }
        }
        if (version.isInstalled && version.languageServerSkipped && progress == null) {
            TextButton(onClick = onAddLanguageServer, modifier = Modifier.padding(start = 4.dp)) { Text("Add autocomplete", color = Palette.Accent, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun Entry(
    name: String, version: String, description: String, progress: Float? = null, stage: String? = null, error: String? = null,
    action: @Composable RowScope.() -> Unit,
) {
    var wholeError by remember(error) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, color = Palette.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (version.isNotEmpty()) Text(version, color = Color(0xFF6E7681), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (description.isNotEmpty() && progress == null) {
                    Text(description, color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            action()
        }
        if (progress != null) {
            Text(stageText(stage, progress), color = Palette.Accent, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp), color = Palette.Accent, trackColor = Palette.Line)
        }
        if (error != null) {
            Text(
                if (wholeError) error else error.lineSequence().first() + if ('\n' in error) " (tap for more)" else "",
                color = Palette.Red, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.clickable { wholeError = !wholeError }.padding(vertical = 4.dp)
            )
        }
    }
}

private fun stageText(stage: String?, progress: Float) = when (stage) {
    "resolving" -> "Preparing..."
    "language server" -> "Installing autocomplete..."
    "verifying" -> "Checking that it runs..."
    "extracting" -> "Unpacking..."
    else -> "Downloading ${(progress * 100).toInt()}%"
}

private fun sizeText(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    else -> "${maxOf(1, bytes / 1_000)} KB"
}
