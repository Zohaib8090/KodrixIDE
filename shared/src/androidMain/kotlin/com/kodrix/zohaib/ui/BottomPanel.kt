package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import com.kodrix.zohaib.viewmodel.TerminalViewModel.BottomTab
import java.io.File

@Composable
fun BottomPanel(viewModel: TerminalViewModel, height: Dp) {
    val selected by viewModel.bottomTab.collectAsState()
    val diagnostics by viewModel.languageServers.diagnostics.collectAsState()
    val problemCount = diagnostics.values.sumOf { list -> list.count { (it.severity ?: 1) <= 2 } }

    Column(Modifier.fillMaxWidth().height(height).background(Palette.Background)) {
        Row(Modifier.fillMaxWidth().height(40.dp).background(Palette.Panel), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                BottomTab.entries.forEach { tab ->
                    Box(Modifier.fillMaxHeight().clickable { viewModel.showBottomTab(tab) }) {
                        Row(Modifier.fillMaxHeight().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tab.title, color = if (tab == selected) Palette.Text else Palette.Muted, fontSize = 13.sp, maxLines = 1)
                            if (tab == BottomTab.PROBLEMS && problemCount > 0) {
                                Spacer(Modifier.width(6.dp))
                                Text("$problemCount", color = Palette.Yellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        if (tab == selected) Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth().height(2.dp).background(Palette.Accent))
                        }
                    }
                }
            }
            PanelAction(Icons.Default.Close, "Hide panel") { viewModel.togglePanel(false) }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (selected) {
                BottomTab.TERMINAL -> TerminalTabContent(viewModel)
                BottomTab.PROBLEMS -> ProblemsView(viewModel)
                BottomTab.CONSOLE -> ConsoleView(viewModel)
                BottomTab.PORTS -> PortsView(viewModel)
                BottomTab.LOG -> AppLogView(viewModel)
            }
        }
    }
}

@Composable
private fun ProblemsView(viewModel: TerminalViewModel) {
    val diagnostics by viewModel.languageServers.diagnostics.collectAsState()
    if (diagnostics.isEmpty()) {
        EmptyNote("No problems in the open files.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        diagnostics.toSortedMap().forEach { (path, problems) ->
            item(key = path) { SectionTitle(File(path).name, problems.size) }
            items(problems.sortedWith(compareBy({ it.severity ?: 1 }, { it.range.start.line }))) { problem ->
                val severity = problem.severity ?: 1
                Row(
                    Modifier.fillMaxWidth().clickable { viewModel.openFile(File(path), line = problem.range.start.line + 1) }.padding(horizontal = 16.dp, vertical = 9.dp)
                ) {
                    Icon(
                        when (severity) { 1 -> Icons.Default.Error; 2 -> Icons.Default.Warning; else -> Icons.Default.Info },
                        when (severity) { 1 -> "Error"; 2 -> "Warning"; else -> "Hint" }, tint = problemColor(severity), modifier = Modifier.padding(top = 1.dp).size(15.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(problem.message, color = Color(0xFFC9D1D9), fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                    Text("${problem.range.start.line + 1}", color = Color(0xFF6E7681), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** What pages in the built-in browser print to their console. */
@Composable
private fun ConsoleView(viewModel: TerminalViewModel) {
    val lines by viewModel.browserConsole.collectAsState()
    if (lines.isEmpty()) {
        EmptyNote("console.log and errors from the page in the built-in browser show up here.", "Open the browser") {
            if (!viewModel.browserOpen.value) viewModel.toggleBrowser()
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        LogLines(lines.map { it.text to problemOr(it.level) }, Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { viewModel.clearBrowserConsole() }) { Text("Clear", color = Palette.Muted, fontSize = 13.sp) }
        }
    }
}

private fun problemOr(level: Int) = if (level <= 2) problemColor(level) else Color(0xFFC9D1D9)

@Composable
private fun AppLogView(viewModel: TerminalViewModel) {
    val lines by viewModel.logcatOutput.collectAsState()
    val filter by viewModel.logcatFilter.collectAsState()
    val paused by viewModel.isLogsPaused.collectAsState()
    DisposableEffect(Unit) {
        viewModel.setLogVisible(true)
        onDispose { viewModel.setLogVisible(false) }
    }
    val shown = remember(lines, filter) {
        val words = filter.trim()
        when {
            words.isEmpty() || words == "!" -> lines
            words.startsWith("!") -> lines.filterNot { it.contains(words.drop(1), ignoreCase = true) }
            else -> lines.filter { it.contains(words, ignoreCase = true) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            PanelField(filter, { viewModel.updateLogcatFilter(it) }, "Filter, or !word to hide", Modifier.weight(1f))
            PanelAction(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "Resume" else "Pause", tint = if (paused) Palette.Yellow else Palette.Muted) { viewModel.toggleLogsPause() }
            PanelAction(Icons.Default.DeleteSweep, "Clear") { viewModel.clearLog() }
        }
        LogLines(shown.map { it to logColor(it) }, Modifier.weight(1f))
    }
}

/** logcat's "time" format puts the level first in the tag, as in `12-25 16:00:00.000 E/Tag`. */
private val LEVEL = Regex("^\\S+ \\S+ ([VDIWEF])/")

private fun logColor(line: String): Color = when (LEVEL.find(line)?.groupValues?.get(1)) {
    "E", "F" -> Palette.Red
    "W" -> Palette.Yellow
    "I" -> Color(0xFFC9D1D9)
    else -> Palette.Muted
}

/** Follows new lines while the end is on screen, and stays put when someone has scrolled up. */
@Composable
private fun LogLines(lines: List<Pair<String, Color>>, modifier: Modifier) {
    val state = rememberLazyListState()
    val atEnd by remember { derivedStateOf { !state.canScrollForward } }
    LaunchedEffect(lines) { if (atEnd && lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    SelectionContainer(modifier.fillMaxWidth()) {
        LazyColumn(state = state) {
            items(lines) { (text, color) ->
                Text(text, color = color, fontSize = 11.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp))
            }
        }
    }
}

@Composable
private fun PortsView(viewModel: TerminalViewModel) {
    val tunnels by viewModel.activeTunnels.collectAsState()
    var port by remember { mutableStateOf("") }
    val valid = port.toIntOrNull() in 1..65535
    val start = { port.toIntOrNull()?.let { viewModel.startTunnel(it) }; port = "" }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PanelField(port, { text -> port = text.filter { it.isDigit() }.take(5) }, "3000", Modifier.weight(1f), keyboardType = KeyboardType.Number, onDone = { if (valid) start() })
                Spacer(Modifier.width(8.dp))
                PrimaryButton("Share port", enabled = valid) { start() }
            }
        }
        if (tunnels.isEmpty()) item {
            EmptyNote("Share a server running on this device through bore.pub. Anyone with the address can open it until you stop it.")
        }
        items(tunnels, key = { it.port }) { tunnel ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val ready = tunnel.url.startsWith("http")
                Column(Modifier.weight(1f)) {
                    Text("Port ${tunnel.port}", color = Palette.Text, fontSize = 14.sp)
                    Text(
                        tunnel.url, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (ready) Palette.Accent else if (tunnel.url.startsWith("Error")) Palette.Red else Palette.Muted
                    )
                }
                if (ready) {
                    PanelAction(Icons.Default.ContentCopy, "Copy address") { viewModel.copyText("Address", tunnel.url) }
                    PanelAction(Icons.Default.OpenInNew, "Open in browser") { viewModel.openExternalBrowser(tunnel.url) }
                }
                PanelAction(Icons.Default.StopCircle, "Stop sharing port ${tunnel.port}", tint = Palette.Red) { viewModel.stopTunnel(tunnel.port) }
            }
        }
    }
}
