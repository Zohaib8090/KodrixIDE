package com.kodrix.zohaib.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.TerminalViewModel

@Composable
fun ProjectsPanel(viewModel: TerminalViewModel) {
    val projects by viewModel.projects.collectAsState()
    val activeProject by viewModel.activeProject.collectAsState()
    val cloneStatus by viewModel.cloneStatus.collectAsState()
    val cloneProgress by viewModel.cloneProgress.collectAsState()
    val githubUser by viewModel.githubUser.collectAsState()
    var creating by remember { mutableStateOf(false) }
    var cloning by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<String?>(null) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(viewModel::importProjectZip) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val name = exporting
        if (uri != null && name != null) viewModel.exportProjectZip(name, uri)
        exporting = null
    }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Projects") {
            PanelAction(Icons.Default.Add, "New project") { creating = true }
            PanelAction(Icons.Default.CloudDownload, "Clone a repository") { cloning = true }
            PanelAction(Icons.Default.FileUpload, "Import a zip") { importer.launch("*/*") }
        }
        cloneStatus?.let {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(it, color = Palette.Muted, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { cloneProgress / 100f }, modifier = Modifier.fillMaxWidth().height(3.dp), color = Palette.Accent, trackColor = Palette.Line)
            }
        }
        if (projects.isEmpty() && cloneStatus == null) {
            EmptyNote("No projects yet. Start a new one, clone a repository, or import a zip.", "New project") { creating = true }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(projects, key = { it }) { name ->
                ProjectRow(
                    name, active = name == activeProject,
                    onOpen = { viewModel.openProject(name); viewModel.setSidebarMode(TerminalViewModel.SidebarMode.EXPLORER) },
                    onExport = { exporting = name; exporter.launch("$name.zip") },
                    onDelete = { deleting = name }
                )
            }
        }
    }

    if (creating) {
        NameDialog(
            "New project", "Create", hint = "my-project",
            check = { name -> com.kodrix.zohaib.files.ProjectFiles.problemWithName(name) ?: if (name.replace(' ', '-') in projects) "There is already a project with this name" else null },
            onConfirm = {
                if (viewModel.createProject(it) == null) {
                    creating = false
                    viewModel.setSidebarMode(TerminalViewModel.SidebarMode.EXPLORER)
                }
            },
            onDismiss = { creating = false }
        )
    }
    if (cloning) CloneDialog(githubUser != null, viewModel::cloneProject) { cloning = false }
    deleting?.let { name ->
        ConfirmDialog(
            "Delete $name?", "This deletes the project and all its files from this device. It can't be undone.", "Delete",
            onConfirm = { viewModel.deleteProject(name); deleting = null }, onDismiss = { deleting = null }
        )
    }
}

@Composable
private fun ProjectRow(name: String, active: Boolean, onOpen: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).background(if (active) Palette.Raised else Color.Transparent)
            .clickable(onClick = onOpen).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Folder, null, tint = if (active) Palette.Accent else Palette.Muted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(name, color = if (active) Palette.Text else Color(0xFFC9D1D9), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Box {
            PanelAction(Icons.Default.MoreVert, "Options for $name") { menu = true }
            DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                MenuRow("Export as zip", Icons.Default.FileDownload) { menu = false; onExport() }
                MenuRow("Delete", Icons.Default.Delete, Palette.Red) { menu = false; onDelete() }
            }
        }
    }
}

@Composable
fun MenuRow(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color = Palette.Text, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, color = color, fontSize = 14.sp) },
        leadingIcon = { Icon(icon, null, tint = if (color == Palette.Text) Palette.Muted else color, modifier = Modifier.size(18.dp)) },
        onClick = onClick
    )
}
