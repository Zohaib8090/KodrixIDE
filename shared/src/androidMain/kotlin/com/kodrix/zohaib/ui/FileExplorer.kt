package com.kodrix.zohaib.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.files.ProjectFiles
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

private data class TreeRow(val file: File, val depth: Int, val expanded: Boolean)

/** The rows on screen: the root's children, and those of every folder that is open. */
private fun visibleRows(root: File, tree: Map<String, List<File>>, expanded: Set<String>): List<TreeRow> {
    val rows = ArrayList<TreeRow>()
    fun add(folder: File, depth: Int) {
        for (file in tree[folder.absolutePath].orEmpty()) {
            val open = file.isDirectory && file.absolutePath in expanded
            rows += TreeRow(file, depth, open)
            if (open && depth < 40) add(file, depth + 1)
        }
    }
    add(root, 0)
    return rows
}

@Composable
fun FileExplorerContent(viewModel: TerminalViewModel) {
    val activeProject by viewModel.activeProject.collectAsState()
    val tree by viewModel.fileTree.collectAsState()
    val expanded by viewModel.expandedDirs.collectAsState()
    val clipboard by viewModel.clipboardFile.collectAsState()
    val openTabs by viewModel.openTabs.collectAsState()
    val active by viewModel.activeTabIndices.collectAsState()
    val viewport by viewModel.focusedViewportId.collectAsState()
    val openFile = openTabs.getOrNull(active[viewport] ?: -1)?.file
    val project = activeProject

    Column(Modifier.fillMaxSize()) {
        if (project == null) {
            PanelHeader("Explorer")
            EmptyNote("Open or create a project to see its files here.", "Projects") {
                viewModel.setSidebarMode(TerminalViewModel.SidebarMode.PROJECTS)
            }
            return@Column
        }
        val root = remember(project) { File(viewModel.projectsRoot, project) }
        var newFile by remember { mutableStateOf<File?>(null) }
        var newFolder by remember { mutableStateOf<File?>(null) }
        var upload by remember { mutableStateOf<File?>(null) }
        val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            val target = upload
            if (uri != null && target != null) viewModel.importFile(target, uri)
            upload = null
        }

        PanelHeader(project) {
            PanelAction(Icons.Default.NoteAdd, "New file") { newFile = root }
            PanelAction(Icons.Default.CreateNewFolder, "New folder") { newFolder = root }
            var menu by remember { mutableStateOf(false) }
            Box {
                PanelAction(Icons.Default.MoreVert, "More") { menu = true }
                DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                    clipboard?.let { MenuRow("Paste ${it.name}", Icons.Default.ContentPaste) { menu = false; viewModel.pasteFile(root) } }
                    MenuRow("Add a file from this phone", Icons.Default.FileUpload) { menu = false; upload = root; importer.launch("*/*") }
                    MenuRow("Refresh", Icons.Default.Refresh) { menu = false; viewModel.refreshFileTree(root) }
                }
            }
        }
        val rows = remember(root, tree, expanded) { visibleRows(root, tree, expanded) }
        if (rows.isEmpty()) EmptyNote("This project has no files yet.", "New file") { newFile = root }
        LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.file.path }) { row ->
                FileRow(
                    row, viewModel, selected = row.file == openFile, clipboard = clipboard,
                    onNewFile = { newFile = row.file }, onNewFolder = { newFolder = row.file },
                    onUpload = { upload = row.file; importer.launch("*/*") }
                )
            }
        }
        newFile?.let { folder ->
            NameDialog("New file", "Create", hint = "index.html", onConfirm = { viewModel.createFile(folder, it); newFile = null }, onDismiss = { newFile = null })
        }
        newFolder?.let { folder ->
            NameDialog("New folder", "Create", hint = "src", onConfirm = { viewModel.createFolder(folder, it); newFolder = null }, onDismiss = { newFolder = null })
        }
    }
}

private fun iconFor(file: File, expanded: Boolean) = when {
    file.isDirectory -> if (expanded) Icons.Default.FolderOpen to Palette.Accent else Icons.Default.Folder to Palette.Accent
    else -> when (file.extension.lowercase()) {
        "png", "jpg", "jpeg", "gif", "webp", "svg", "ico" -> Icons.Default.Image to Color(0xFFD2A8FF)
        "md", "txt", "log" -> Icons.Default.Article to Palette.Muted
        "json", "yml", "yaml", "toml", "xml", "ini", "env", "gitignore" -> Icons.Default.DataObject to Palette.Yellow
        "html", "htm", "css", "scss", "js", "jsx", "ts", "tsx", "kt", "java", "py", "rs", "go", "c", "cpp", "h", "php", "rb", "lua", "sh", "swift", "dart" ->
            Icons.Default.Code to Color(0xFF79C0FF)
        else -> Icons.Default.InsertDriveFile to Palette.Muted
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    row: TreeRow, viewModel: TerminalViewModel, selected: Boolean, clipboard: File?,
    onNewFile: () -> Unit, onNewFolder: () -> Unit, onUpload: () -> Unit
) {
    val file = row.file
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let { uri -> viewModel.exportFile(file, uri) } }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).background(if (selected) Palette.Raised else Color.Transparent)
            .combinedClickable(
                onClick = { if (file.isDirectory) viewModel.toggleDir(file.absolutePath) else viewModel.openFile(file) },
                onLongClick = { menu = true }
            ).padding(start = (12 + row.depth.coerceAtMost(8) * 14).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (file.isDirectory) {
            Icon(if (row.expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight, null, tint = Palette.Muted, modifier = Modifier.size(16.dp))
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Spacer(Modifier.width(4.dp))
        val (icon, tint) = iconFor(file, row.expanded)
        Icon(icon, null, tint = tint, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            file.name, color = if (selected) Palette.Text else Color(0xFFC9D1D9), fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.MoreVert, "Options for ${file.name}", tint = Color(0xFF6E7681), modifier = Modifier.size(16.dp))
            }
            DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                if (file.isDirectory) {
                    MenuRow("New file", Icons.Default.NoteAdd) { menu = false; onNewFile() }
                    MenuRow("New folder", Icons.Default.CreateNewFolder) { menu = false; onNewFolder() }
                    MenuRow("Add a file from this phone", Icons.Default.FileUpload) { menu = false; onUpload() }
                } else {
                    if (file.extension.lowercase() in setOf("html", "htm", "svg")) {
                        MenuRow("Preview", Icons.Default.Visibility) { menu = false; viewModel.previewFile(file) }
                    }
                    MenuRow("Save a copy to this phone", Icons.Default.FileDownload) { menu = false; exporter.launch(file.name) }
                }
                HorizontalDivider(color = Palette.Line)
                MenuRow("Copy", Icons.Default.ContentCopy) { menu = false; viewModel.setClipboard(file, false) }
                MenuRow("Cut", Icons.Default.ContentCut) { menu = false; viewModel.setClipboard(file, true) }
                if (file.isDirectory && clipboard != null) {
                    MenuRow("Paste ${clipboard.name}", Icons.Default.ContentPaste) { menu = false; viewModel.pasteFile(file) }
                }
                MenuRow("Copy path", Icons.Default.Link) {
                    menu = false
                    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    manager.setPrimaryClip(android.content.ClipData.newPlainText("Path", file.absolutePath))
                }
                MenuRow("Open in the terminal", Icons.Default.Terminal) { menu = false; viewModel.openInTerminal(file) }
                HorizontalDivider(color = Palette.Line)
                MenuRow("Rename", Icons.Default.Edit) { menu = false; renaming = true }
                MenuRow("Delete", Icons.Default.Delete, Palette.Red) { menu = false; deleting = true }
            }
        }
    }
    if (renaming) {
        NameDialog("Rename ${file.name}", "Rename", initialValue = file.name, onConfirm = { viewModel.renameFile(file, it); renaming = false }, onDismiss = { renaming = false })
    }
    if (deleting) {
        ConfirmDialog(
            "Delete ${file.name}?", if (file.isDirectory) "This deletes the folder and everything in it. It can't be undone." else "It can't be undone.", "Delete",
            onConfirm = { viewModel.deleteFile(file); deleting = false }, onDismiss = { deleting = false }
        )
    }
}

@Composable
fun SearchContent(viewModel: TerminalViewModel) {
    val query by viewModel.searchQuery.collectAsState()
    val project by viewModel.activeProject.collectAsState()
    var results by remember { mutableStateOf<List<ProjectFiles.Match>>(emptyList()) }
    var searched by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(query, project) {
        val root = project?.let { File(viewModel.projectsRoot, it) }
        if (query.length < 2 || root == null) {
            results = emptyList()
            searching = false
            return@LaunchedEffect
        }
        delay(250) // wait until the word is typed
        searching = true
        results = withContext(Dispatchers.IO) { ProjectFiles.search(root, query, LIMIT) { !isActive } }
        searched = query
        searching = false
    }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Search")
        if (project == null) {
            EmptyNote("Open a project to search its files.")
            return@Column
        }
        PanelField(query, { viewModel.updateSearchQuery(it) }, "Search in $project", Modifier.padding(12.dp))
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Palette.Accent, trackColor = Color.Transparent)
        if (query.length >= 2 && !searching && searched == query) {
            val files = results.map { it.file }.distinct().size
            Text(
                when {
                    results.isEmpty() -> "Nothing found"
                    results.size >= LIMIT -> "The first $LIMIT results"
                    else -> "${results.size} ${if (results.size == 1) "result" else "results"} in $files ${if (files == 1) "file" else "files"}"
                },
                color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        val root = File(viewModel.projectsRoot, project!!)
        LazyColumn(Modifier.weight(1f)) {
            results.groupBy { it.file }.forEach { (file, matches) ->
                item(key = file.path) {
                    Text(
                        file.relativeTo(root).path, color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
                    )
                }
                items(matches, key = { "${it.file.path}:${it.line}" }) { match ->
                    Row(Modifier.fillMaxWidth().clickable { viewModel.openFile(match.file, line = match.line) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text("${match.line}", color = Color(0xFF6E7681), fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.widthIn(min = 30.dp))
                        Text(match.text, color = Color(0xFFC9D1D9), fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private const val LIMIT = 200
