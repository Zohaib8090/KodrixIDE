package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.lsp.CompletionItem
import com.kodrix.zohaib.lsp.Diagnostic
import com.kodrix.zohaib.lsp.LanguageServers
import com.kodrix.zohaib.run.CodeBlocks
import com.kodrix.zohaib.run.Runner
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@Composable
fun CodeEditor(viewModel: TerminalViewModel, viewportId: Int = 0) {
    val openTabs = viewModel.shownTabs
    val activeTabIndices by viewModel.activeTabIndices.collectAsState()
    val focusedViewportId by viewModel.focusedViewportId.collectAsState()
    val allDiagnostics by viewModel.languageServers.diagnostics.collectAsState()
    val index = activeTabIndices[viewportId] ?: -1
    val tab = openTabs.getOrNull(index)
    val split = activeTabIndices.size > 1

    if (tab == null) {
        NoFileOpen(viewModel, viewportId, split)
        return
    }
    val diagnostics = allDiagnostics[tab.file.absolutePath].orEmpty()
    var editorFocused by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(Palette.Background)
            // Only worth marking when there is another half to confuse it with.
            .then(if (split && focusedViewportId == viewportId) Modifier.border(1.dp, Palette.Accent) else Modifier)
    ) {
        TabStrip(viewModel, viewportId, index)
        EditorToolbar(viewModel, viewportId, tab, diagnostics, split)
        HorizontalDivider(color = Palette.Line)
        // Each file keeps its own scroll position while it is open.
        key(tab.file.absolutePath) {
            EditorText(viewModel, viewportId, tab, diagnostics, Modifier.weight(1f)) {
                editorFocused = it
                if (it) viewModel.updateFocusedViewport(viewportId)
            }
        }
        if (editorFocused && focusedViewportId == viewportId && WindowInsets.ime.getBottom(LocalDensity.current) > 0) {
            SymbolKeys { viewModel.insertInEditor(viewportId, it) }
        }
    }
}

@Composable
private fun NoFileOpen(viewModel: TerminalViewModel, viewportId: Int, split: Boolean) {
    val project by viewModel.activeProject.collectAsState()
    Column(
        Modifier.fillMaxSize().background(Palette.Background).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(if (project == null) "No project open" else "No file open", color = Palette.Muted, fontSize = 15.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(14.dp))
        if (project == null) {
            PlainButton("Open a project") { viewModel.setSidebarMode(TerminalViewModel.SidebarMode.PROJECTS) }
        } else {
            PlainButton("Browse files") { viewModel.setSidebarMode(TerminalViewModel.SidebarMode.EXPLORER) }
        }
        if (split) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { viewModel.removeViewport(viewportId) }) { Text("Close this half", color = Palette.Muted) }
        }
    }
}

@Composable
private fun TabStrip(viewModel: TerminalViewModel, viewportId: Int, activeIndex: Int) {
    val tabs = viewModel.shownTabs
    val state = rememberLazyListState()
    LaunchedEffect(activeIndex) { if (activeIndex >= 0) state.animateScrollToItem(activeIndex) }
    LazyRow(Modifier.fillMaxWidth().height(40.dp).background(Palette.Panel), state = state) {
        itemsIndexed(tabs, key = { _, it -> it.file.path }) { index, tab ->
            val active = index == activeIndex
            Box(Modifier.fillMaxHeight().background(if (active) Palette.Background else Palette.Panel).clickable { viewModel.switchTab(viewportId, index) }) {
                Row(Modifier.fillMaxHeight().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (tab.isModified) {
                        Box(Modifier.size(7.dp).background(Palette.Accent, CircleShape))
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        tab.file.name, color = if (active) Palette.Text else Palette.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)
                    )
                    // Two files with one name, often from two projects: the folder tells them apart.
                    if (tabs.count { it.file.name == tab.file.name } > 1) {
                        Spacer(Modifier.width(6.dp))
                        Text(tab.file.parentFile?.name.orEmpty(), color = Palette.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 90.dp))
                    }
                    IconButton(onClick = { viewModel.requestCloseTab(index) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, "Close ${tab.file.name}", tint = Palette.Muted, modifier = Modifier.size(15.dp))
                    }
                }
                if (active) Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xFFF78166)))
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.Line))
        }
    }
}

@Composable
private fun EditorToolbar(viewModel: TerminalViewModel, viewportId: Int, tab: TerminalViewModel.EditorTab, diagnostics: List<Diagnostic>, split: Boolean) {
    val statuses by viewModel.languageServers.status.collectAsState()
    val status = statuses[tab.file.extension.lowercase()]
    Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val (text, color) = when (status?.state) {
            LanguageServers.State.INSTALLING -> "Setting up ${status.name}..." to Palette.Muted
            LanguageServers.State.STARTING -> "Starting ${status.name}..." to Palette.Muted
            LanguageServers.State.FAILED -> "${status.name} help is off" to Palette.Yellow
            else -> tab.file.path.substringAfter("/projects/").substringAfter('/') to Palette.Muted
        }
        Text(text, color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        for (severity in 1..2) {
            val count = diagnostics.count { (it.severity ?: 1) == severity }
            if (count > 0) {
                Row(
                    Modifier.height(40.dp).clickable(onClickLabel = "Show problems") { viewModel.showBottomTab(TerminalViewModel.BottomTab.PROBLEMS) }.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (severity == 1) Icons.Default.Error else Icons.Default.Warning, if (severity == 1) "Errors" else "Warnings", tint = problemColor(severity), modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("$count", color = problemColor(severity), fontSize = 12.sp)
                }
            }
        }
        val picked = !tab.text.selection.collapsed
        if (remember(tab.file) { Runner.canRun(tab.file.extension) || tab.file.extension.lowercase() in setOf("html", "htm", "svg") }) {
            Row(
                Modifier.height(40.dp).clickable(onClickLabel = if (picked) "Run the selection" else "Run the file") { viewModel.runFromEditor(viewportId) }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, if (picked) "Run the selection" else "Run the file", tint = Palette.GreenText, modifier = Modifier.size(22.dp))
                if (picked) Text("Selection", color = Palette.GreenText, fontSize = 12.sp, maxLines = 1)
            }
        }
        PanelAction(Icons.Default.Undo, "Undo", enabled = tab.history.canUndo) { viewModel.undo(viewportId) }
        PanelAction(Icons.Default.Redo, "Redo", enabled = tab.history.canRedo) { viewModel.redo(viewportId) }
        PanelAction(Icons.Default.Save, "Save", tint = Palette.Accent, enabled = tab.isModified) { viewModel.saveCurrentFile(viewportId) }
        var menu by remember { mutableStateOf(false) }
        Box {
            PanelAction(Icons.Default.MoreVert, "Editor options") { menu = true }
            DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                if (tab.file.extension.lowercase() in setOf("html", "htm", "svg")) {
                    MenuRow("Preview", Icons.Default.Visibility) { menu = false; viewModel.previewFile(tab.file) }
                }
                if (Runner.canRun(tab.file.extension)) {
                    MenuRow("Run the block at the cursor", Icons.Default.PlayArrow) { menu = false; viewModel.runBlockAtCursor(viewportId) }
                }
                if (split) MenuRow("Close this half", Icons.Default.Close) { menu = false; viewModel.removeViewport(viewportId) }
                else MenuRow("Split the editor", Icons.Default.VerticalSplit) { menu = false; viewModel.splitViewport(viewportId) }
            }
        }
    }
}

@Composable
private fun EditorText(
    viewModel: TerminalViewModel, viewportId: Int, tab: TerminalViewModel.EditorTab, diagnostics: List<Diagnostic>,
    modifier: Modifier, onFocus: (Boolean) -> Unit
) {
    val fontSize by viewModel.editorFontSize.collectAsState()
    val showLineNumbers by viewModel.showLineNumbers.collectAsState()
    val completions by viewModel.completionItems.collectAsState()
    val focusedViewportId by viewModel.focusedViewportId.collectAsState()
    val vertical = rememberScrollState()
    val horizontal = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    val style = TextStyle(color = Color(0xFFCDD9E5), fontSize = fontSize.sp, fontFamily = FontFamily.Monospace, lineHeight = (fontSize * 1.5).sp)
    val text = tab.text.text
    val lineCount = remember(text) { text.count { it == '\n' } + 1 }
    val digits = lineCount.toString().length.coerceAtLeast(2)
    val blocks = remember(text, tab.file.extension) { CodeBlocks.find(text, tab.file.extension) }
    val gutter = if (showLineNumbers || blocks.isNotEmpty()) with(density) { (fontSize * 0.62f * digits).sp.toDp() } + 20.dp else 0.dp

    // After opening a search result: bring its line to the upper third of the screen.
    LaunchedEffect(tab.reveal) {
        if (tab.reveal == 0) return@LaunchedEffect
        val done = snapshotFlow { layout }.filterNotNull().first()
        val top = done.getCursorRect(tab.text.selection.start.coerceAtMost(done.layoutInput.text.length)).top
        vertical.scrollTo((top - vertical.viewportSize / 3f).toInt().coerceAtLeast(0))
        horizontal.scrollTo(0)
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val textWidth = maxWidth - gutter
        Row(Modifier.fillMaxSize().verticalScroll(vertical)) {
            if (gutter > 0.dp) Box(Modifier.width(gutter)) {
                // One text for all numbers: a long file would otherwise need thousands of them.
                val marked = blocks.map { it.line }.toSet()
                Text(
                    remember(lineCount, marked, showLineNumbers) {
                        (0 until lineCount).joinToString("\n") { if (!showLineNumbers || it in marked) "" else "${it + 1}" }
                    },
                    style = style.copy(color = Color(0xFF6E7681), textAlign = TextAlign.End),
                    modifier = Modifier.width(gutter).padding(top = 8.dp, end = 10.dp)
                )
                // A block that can run has a run mark in place of its number.
                val lineHeight = with(density) { (fontSize * 1.5).sp.toDp() }
                blocks.forEach { block ->
                    Box(
                        Modifier.offset(y = 8.dp + lineHeight * block.line).width(gutter).height(lineHeight).clickable { viewModel.runBlock(viewportId, block) }.padding(end = 6.dp),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Icon(Icons.Default.PlayArrow, "Run line ${block.line + 1}", tint = Palette.GreenText, modifier = Modifier.requiredSize(20.dp))
                    }
                }
            }
            Box(Modifier.horizontalScroll(horizontal)) {
                BasicTextField(
                    value = tab.text,
                    onValueChange = { viewModel.updateEditorText(viewportId, it) },
                    modifier = Modifier.widthIn(min = textWidth).heightIn(min = this@BoxWithConstraints.maxHeight)
                        .onFocusChanged { onFocus(it.isFocused) }
                        .padding(start = 6.dp, end = 24.dp, top = 8.dp, bottom = 48.dp),
                    textStyle = style,
                    cursorBrush = SolidColor(Palette.Accent),
                    visualTransformation = remember(tab.file.extension, diagnostics) { SyntaxVisualTransformation(tab.file.extension, diagnostics) },
                    onTextLayout = { layout = it },
                    keyboardOptions = KeyboardOptions(autoCorrect = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.None)
                )
            }
        }

        if (completions.isNotEmpty() && focusedViewportId == viewportId) {
            layout?.let { result ->
                val cursor = result.getCursorRect(tab.text.selection.end.coerceAtMost(result.layoutInput.text.length))
                val popupWidth = minOf(maxWidth - 16.dp, 340.dp)
                val x = with(density) { cursor.left.toDp() - horizontal.value.toDp() } + gutter
                val below = with(density) { (cursor.bottom - vertical.value).toDp() } + 12.dp
                val above = with(density) { (cursor.top - vertical.value).toDp() } + 4.dp
                val fits = maxHeight - below >= 120.dp || above < 120.dp
                val room = (if (fits) maxHeight - below else above).coerceIn(48.dp, 220.dp)
                CompletionList(
                    completions, Modifier
                        .align(if (fits) Alignment.TopStart else Alignment.BottomStart)
                        .offset(x = x.coerceIn(8.dp, (maxWidth - popupWidth - 8.dp).coerceAtLeast(8.dp)), y = if (fits) below else above - maxHeight)
                        .width(popupWidth).heightIn(max = room)
                ) { viewModel.applyCompletion(viewportId, it) }
            }
        }
    }
}

@Composable
private fun CompletionList(items: List<CompletionItem>, modifier: Modifier, onPick: (CompletionItem) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(items) { state.scrollToItem(0) }
    LazyColumn(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF1C2128)).border(1.dp, Palette.Line, RoundedCornerShape(6.dp)), state = state) {
        items(items) { item ->
            val (icon, color) = kindIcon(item.kind)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { onPick(item) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(10.dp))
                Text(item.label, color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (!item.detail.isNullOrBlank()) {
                    Spacer(Modifier.width(10.dp))
                    Text(item.detail, color = Color(0xFF6E7681), fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The kinds a language server can report, by its numbers. */
private fun kindIcon(kind: Int?): Pair<ImageVector, Color> = when (kind) {
    2, 3, 4 -> Icons.Default.Functions to Color(0xFFD2A8FF)
    5, 6, 10 -> Icons.Default.DataObject to Color(0xFF79C0FF)
    7, 8, 22, 25 -> Icons.Default.Category to Color(0xFFFFA657)
    9 -> Icons.Default.Inventory2 to Color(0xFFFFA657)
    14 -> Icons.Default.Key to Color(0xFFFF7B72)
    15 -> Icons.Default.ShortText to Color(0xFF7EE787)
    17 -> Icons.Default.InsertDriveFile to Palette.Muted
    19 -> Icons.Default.Folder to Palette.Accent
    else -> Icons.Default.Code to Palette.Muted
}

/** Characters that take two or three taps to reach on a phone keyboard. */
@Composable
private fun SymbolKeys(onKey: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().height(42.dp).background(Palette.Panel).horizontalScroll(rememberScrollState())) {
        SymbolKey("Tab") { onKey("    ") }
        for (symbol in listOf("{", "}", "(", ")", "[", "]", "<", ">", "=", "\"", "'", "`", ";", ":", "/", "\\", "|", "&", "!", "$", "#", "_", "+", "-", "*")) {
            SymbolKey(symbol) { onKey(symbol) }
        }
    }
}

@Composable
private fun SymbolKey(label: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().widthIn(min = 40.dp).clickable(onClick = onClick).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, color = Color(0xFFC9D1D9), fontSize = 15.sp, fontFamily = FontFamily.Monospace)
    }
}
