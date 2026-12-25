package com.kodrix.zohaib.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.GitChange
import com.kodrix.zohaib.viewmodel.GitCommit
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import java.io.File

@Composable
fun SourceControlContent(viewModel: TerminalViewModel) {
    val project by viewModel.activeProject.collectAsState()
    val isRepository by viewModel.isGitRepository.collectAsState()
    val branch by viewModel.gitBranch.collectAsState()
    val changes by viewModel.gitChanges.collectAsState()
    val log by viewModel.gitLog.collectAsState()
    val remote by viewModel.gitRemoteUrl.collectAsState()
    val busy by viewModel.gitBusy.collectAsState()
    var message by remember { mutableStateOf("") }
    var choosingBranch by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf<GitChange?>(null) }
    val staged = changes.filter { it.isStaged }
    val unstaged = changes.filter { !it.isStaged }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Source control") {
            if (project != null && isRepository) {
                if (remote != null) {
                    PanelAction(Icons.Default.ArrowDownward, "Pull", enabled = busy == null) { viewModel.gitPull() }
                    PanelAction(Icons.Default.ArrowUpward, "Push", enabled = busy == null) { viewModel.gitPush() }
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    PanelAction(Icons.Default.MoreVert, "More") { menu = true }
                    DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                        MenuRow("Refresh", Icons.Default.Refresh) { menu = false; viewModel.refreshGitStatus() }
                        if (remote != null) MenuRow("Fetch", Icons.Default.CloudDownload) { menu = false; viewModel.gitFetch() }
                        if (unstaged.isNotEmpty()) MenuRow("Stage everything", Icons.Default.Add) { menu = false; viewModel.gitStageAll() }
                    }
                }
            }
        }
        if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Palette.Accent, trackColor = Color.Transparent)

        LazyColumn(Modifier.weight(1f)) {
            item(key = "account") { AccountRow(viewModel) }
            when {
                project == null -> item { EmptyNote("Open a project to see its changes.") }
                !isRepository -> item {
                    EmptyNote("$project is not a Git repository yet. Create one to keep a history of your changes.", "Create repository") { viewModel.gitInit() }
                }
                else -> {
                    item(key = "branch") {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { choosingBranch = true }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.AccountTree, null, tint = Palette.Muted, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(branch, color = Palette.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    remote?.removePrefix("https://")?.substringAfter('@')?.removeSuffix(".git") ?: "No remote",
                                    color = Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(Icons.Default.UnfoldMore, "Switch branch", tint = Palette.Muted, modifier = Modifier.size(18.dp))
                        }
                    }
                    item(key = "commit") {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            PanelField(message, { message = it }, "What did you change?", singleLine = false, keyboardType = androidx.compose.ui.text.input.KeyboardType.Text)
                            Spacer(Modifier.height(8.dp))
                            PrimaryButton(
                                if (staged.isEmpty()) "Commit everything" else "Commit ${staged.size} staged",
                                Modifier.fillMaxWidth(), enabled = message.isNotBlank() && changes.isNotEmpty() && busy == null
                            ) { viewModel.gitCommit(message.trim()) { message = "" } }
                        }
                    }
                    if (changes.isEmpty()) item { EmptyNote("No changes since the last commit.") }
                    if (staged.isNotEmpty()) {
                        item(key = "staged") { SectionTitle("Staged", staged.size) }
                        items(staged, key = { "s:" + it.path }) { change ->
                            ChangeRow(change, viewModel) { PanelAction(Icons.Default.Remove, "Unstage ${change.path}") { viewModel.gitUnstage(change.path) } }
                        }
                    }
                    if (unstaged.isNotEmpty()) {
                        item(key = "changes") { SectionTitle("Changes", unstaged.size) }
                        items(unstaged, key = { "u:" + it.path }) { change ->
                            ChangeRow(change, viewModel) {
                                PanelAction(Icons.Default.Undo, "Discard ${change.path}") { discarding = change }
                                PanelAction(Icons.Default.Add, "Stage ${change.path}") { viewModel.gitStage(change.path) }
                            }
                        }
                    }
                    if (log.isNotEmpty()) {
                        item(key = "history") { SectionTitle("History", null) }
                        items(log, key = { "c:" + it.hash }) { CommitRow(it) }
                    }
                }
            }
        }
    }

    if (choosingBranch) BranchDialog(viewModel, branch) { choosingBranch = false }
    discarding?.let { change ->
        ConfirmDialog(
            "Discard ${change.path.substringAfterLast('/')}?",
            if (change.status == "?") "This file is not in Git yet, so discarding deletes it." else "The file goes back to how it was in the last commit. Your changes to it are lost.",
            "Discard", onConfirm = { viewModel.gitDiscard(change); discarding = null }, onDismiss = { discarding = null }
        )
    }
}

@Composable
private fun AccountRow(viewModel: TerminalViewModel) {
    val user by viewModel.githubUser.collectAsState()
    var leaving by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.AccountCircle, null, tint = if (user != null) Palette.GreenText else Palette.Muted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(user ?: "GitHub", color = Palette.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (user == null) PrimaryButton("Sign in") { viewModel.loginGithub() } else PlainButton("Sign out") { leaving = true }
    }
    HorizontalDivider(color = Palette.Line)
    if (leaving) {
        ConfirmDialog(
            "Sign out of GitHub?", "Kodrix forgets the account on this device. Your repositories stay as they are.", "Sign out",
            onConfirm = { viewModel.logoutGithub(); leaving = false }, onDismiss = { leaving = false }
        )
    }
}

@Composable
fun SectionTitle(title: String, count: Int?) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        if (count != null) {
            Spacer(Modifier.width(8.dp))
            Text("$count", color = Palette.Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun ChangeRow(change: GitChange, viewModel: TerminalViewModel, actions: @Composable RowScope.() -> Unit) {
    val project by viewModel.activeProject.collectAsState()
    val (label, color) = when (change.status) {
        "M" -> "M" to Palette.Yellow
        "A" -> "A" to Palette.GreenText
        "D" -> "D" to Palette.Red
        "R" -> "R" to Palette.Accent
        "?" -> "New" to Palette.GreenText
        "!" -> "Conflict" to Palette.Red
        else -> change.status to Palette.Muted
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = change.status != "D") {
            project?.let { viewModel.openFile(File(File(viewModel.projectsRoot, it), change.path)) }
        }.padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(change.path.trimEnd('/').substringAfterLast('/'), color = Color(0xFFC9D1D9), fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val folder = change.path.trimEnd('/').substringBeforeLast('/', "")
            if (folder.isNotEmpty()) Text(folder, color = Color(0xFF6E7681), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        actions()
    }
}

@Composable
private fun CommitRow(commit: GitCommit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp)) {
        Text(commit.message, color = Color(0xFFC9D1D9), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("${commit.hash}  ${commit.author}, ${commit.date}", color = Color(0xFF6E7681), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BranchDialog(viewModel: TerminalViewModel, current: String, onDismiss: () -> Unit) {
    val branches by viewModel.gitBranches.collectAsState()
    var name by remember { mutableStateOf("") }
    val valid = Regex("[A-Za-z0-9._/-]+").matches(name.trim()) && !name.startsWith("-")
    KodrixDialog(
        "Branches", "Create", confirmEnabled = valid && name.trim() !in branches,
        onConfirm = { viewModel.gitCreateBranch(name.trim()); onDismiss() }, onDismiss = onDismiss, dismiss = "Close"
    ) {
        LazyColumn(Modifier.heightIn(max = 280.dp)) {
            items(branches) { branch ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = branch != current) { viewModel.gitCheckout(branch); onDismiss() },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (branch == current) Icons.Default.Check else Icons.Default.AccountTree, null, tint = if (branch == current) Palette.GreenText else Palette.Muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(branch, color = Palette.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        PanelField(name, { name = it }, "new-branch")
    }
}
