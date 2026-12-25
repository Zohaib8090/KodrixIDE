package com.kodrix.zohaib.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.agent.*
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The one AI screen: beside the editor, or over the whole window for work without typing code by hand. */
@Composable
fun AiScreen(viewModel: TerminalViewModel, full: Boolean) {
    val isFull by viewModel.aiFullScreen.collectAsState()
    // Drawn in one place at a time. Line height follows each text's size; the theme's is made for bigger text.
    if (isFull == full) ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = 1.4.em)) { AiScreenContent(viewModel, full) }
}

@Composable
private fun AiScreenContent(viewModel: TerminalViewModel, full: Boolean) {
    val uiScale by viewModel.uiScale.collectAsState()
    val project by viewModel.activeProject.collectAsState()
    LaunchedEffect(project) { viewModel.openProjectInAgent(project) }

    val agent = viewModel.autoAgent
    val session by agent.current.collectAsState()
    val sessions by agent.sessions.collectAsState()
    val providers by agent.providers.collectAsState()
    val mode by session.mode.collectAsState()
    var settingUp by remember { mutableStateOf(false) }
    var showSessions by remember { mutableStateOf(false) }
    var pickingModel by remember { mutableStateOf(false) }
    var pickingProjects by remember { mutableStateOf(false) }
    var confirmBypass by remember { mutableStateOf(false) }
    var attaching by remember { mutableStateOf(false) }

    BackHandler(enabled = full || settingUp || showSessions) {
        when {
            settingUp -> settingUp = false
            showSessions -> showSessions = false
            else -> viewModel.setAiFullScreen(false)
        }
    }

    // An empty pointer handler: touches must not reach the editor underneath.
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink).pointerInput(Unit) {}) {
        val wide = full && maxWidth >= 760.dp
        Row(Modifier.fillMaxSize()) {
            if (wide) {
                SessionList(viewModel, sessions, session, uiScale, Modifier.width(260.dp).fillMaxHeight().background(Raised)) { settingUp = false }
                VerticalDivider(color = Line)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val title by session.title.collectAsState()
                Row(Modifier.fillMaxWidth().background(Raised).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (settingUp) {
                        BarButton(Icons.Default.ArrowBack, "Back to the chat", uiScale) { settingUp = false }
                        Text("Models and keys", color = Color.White, fontSize = (13 * uiScale).sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
                    } else {
                        Row(
                            Modifier.weight(1f).clickable(enabled = !wide) { showSessions = !showSessions }.padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f, fill = false)) {
                                Text(title.ifEmpty { "New chat" }, color = Color.White, fontSize = (13 * uiScale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(session.project.ifEmpty { "No project" }, color = Quiet, fontSize = (10 * uiScale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (!wide) Icon(if (showSessions) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown, "Chats", tint = Quiet, modifier = Modifier.size((18 * uiScale).dp))
                        }
                        BarButton(Icons.Default.Add, "New chat", uiScale) { agent.newSession(); showSessions = false }
                        BarButton(Icons.Default.Tune, "Models and keys", uiScale) { settingUp = true; showSessions = false }
                    }
                    if (full) BarButton(Icons.Default.CloseFullscreen, "Back to the editor", uiScale) { viewModel.setAiFullScreen(false) }
                    else BarButton(Icons.Default.OpenInFull, "Full screen", uiScale) { viewModel.setAiFullScreen(true) }
                }
                HorizontalDivider(color = Line)
                if (mode == AgentMode.FULL && !settingUp) Row(Modifier.fillMaxWidth().background(Amber.copy(alpha = 0.15f)), verticalAlignment = Alignment.CenterVertically) {
                    Text("Bypass is on: nothing asks you first", color = Amber, fontSize = (11 * uiScale).sp, modifier = Modifier.weight(1f).padding(horizontal = 16.dp))
                    TextAction("Turn off", Color.White, uiScale) { session.setMode(AgentMode.ASK) }
                }
                when {
                    settingUp -> AiSetup(viewModel, uiScale, Modifier.weight(1f).fillMaxWidth())
                    showSessions && !wide -> SessionList(viewModel, sessions, session, uiScale, Modifier.weight(1f).fillMaxWidth()) { showSessions = false }
                    else -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        // A new state for each chat, so that scrolling in one doesn't move another.
                        key(session.id) {
                            AgentPanel(
                                session = session,
                                draft = viewModel.aiDraft(session.id),
                                onDraft = { viewModel.setAiDraft(session.id, it) },
                                uiScale = uiScale,
                                ready = providers.isNotEmpty(),
                                onSend = viewModel::sendToAgent,
                                onOpenFile = { p, path -> viewModel.openAgentFile(p, path); viewModel.setAiFullScreen(false) },
                                onSetUp = { settingUp = true },
                                onMode = { if (it == AgentMode.FULL && mode != it) confirmBypass = true else session.setMode(it) },
                                onPickModel = { pickingModel = true },
                                onAttach = { attaching = true },
                                modifier = Modifier.widthIn(max = 820.dp).fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmBypass) Ask(
        "Bypass permissions in this chat?",
        "The AI will change and delete files, run any command, install packages and use the network without asking. A mistake, or a harmful text in a file or web page it reads, takes effect at once. Undo covers project files that it edits, not what commands do.\n\nOnly this chat changes. Opening another project still asks, except in Claude Code.",
        "Bypass", uiScale, { confirmBypass = false },
    ) { session.setMode(AgentMode.FULL); confirmBypass = false }

    if (pickingModel) ModelDialog(providers, session, uiScale) { pickingModel = false }
    if (pickingProjects) ProjectsDialog(viewModel, session, uiScale) { pickingProjects = false }

    fun addToDraft(text: String) {
        val now = viewModel.aiDraft(session.id)
        viewModel.setAiDraft(session.id, if (now.isBlank()) text else "${now.trimEnd()}\n$text")
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { readPicked(context, uri) }.getOrNull() }
            if (text != null) addToDraft(text) else android.widget.Toast.makeText(context, "Only text files can be attached", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (attaching) AlertDialog(
        onDismissRequest = { attaching = false },
        containerColor = Raised,
        shape = MaterialTheme.shapes.small,
        confirmButton = {},
        text = {
            Column {
                val open = viewModel.activeFilePath()
                if (open != null) DialogRow("The open file", open, uiScale) { attaching = false; addToDraft("Look at $open") }
                DialogRow("A text file from the phone", "Its text goes into the message", uiScale) { attaching = false; picker.launch("*/*") }
                DialogRow("Another project", "This chat may then read and change it", uiScale) { attaching = false; pickingProjects = true }
            }
        },
    )
}

/** The file's text, cut where it gets too long for a message. Null when it isn't text. */
private fun readPicked(context: android.content.Context, uri: android.net.Uri): String? {
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
    val limit = 40_000
    val chars = CharArray(limit + 1)
    var n = 0
    (context.contentResolver.openInputStream(uri) ?: return null).bufferedReader().use { r ->
        while (n < chars.size) { val got = r.read(chars, n, chars.size - n); if (got < 0) break; n += got }
    }
    val text = String(chars, 0, minOf(n, limit))
    if ('\u0000' in text || text.count { it == '\uFFFD' } > text.length / 100) return null
    return "$name:\n```\n$text\n```" + if (n > limit) "\n(cut after $limit characters)" else ""
}

@Composable
private fun BarButton(icon: ImageVector, label: String, uiScale: Float, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size((38 * uiScale).dp)) { Icon(icon, label, tint = Quiet, modifier = Modifier.size((17 * uiScale).dp)) }
}

@Composable
private fun SessionList(viewModel: TerminalViewModel, sessions: List<SessionInfo>, current: AgentSession, uiScale: Float, modifier: Modifier, onPicked: () -> Unit) {
    val agent = viewModel.autoAgent
    var deleting by remember { mutableStateOf<SessionInfo?>(null) }
    val byProject = sessions.groupBy { it.project }
    LazyColumn(modifier) {
        if (sessions.isEmpty()) item { Text("Your chats will be listed here.", color = Quiet, fontSize = (12 * uiScale).sp, modifier = Modifier.padding(16.dp)) }
        byProject.forEach { (project, list) ->
            item(key = "project $project") { Box(Modifier.padding(top = 8.dp)) { SectionTitle(project.ifEmpty { "WITHOUT A PROJECT" }, uiScale, list.size) } }
            items(list, key = { it.id }) { info ->
                val live = remember(info) { agent.liveSession(info.id) }
                val working = live?.running?.collectAsState()?.value == true
                val waiting = live?.approval?.collectAsState()?.value != null || live?.question?.collectAsState()?.value != null
                Row(
                    Modifier.fillMaxWidth().background(if (info.id == current.id) Color(0xFF21262D) else Color.Transparent)
                        .clickable { agent.openSession(info.id); onPicked() }.padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(info.title.ifEmpty { "New chat" }, color = Body, fontSize = (12 * uiScale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when { waiting -> "Waiting for you"; working -> "Working"; else -> whenText(info.updatedAt) },
                            color = when { waiting -> Amber; working -> Green; else -> Quiet }, fontSize = (10 * uiScale).sp,
                        )
                    }
                    BarButton(Icons.Default.Close, "Delete this chat", uiScale) { deleting = info }
                }
            }
        }
    }
    deleting?.let { info ->
        Ask("Delete this chat?", "\"${info.title}\" is deleted for good. Files that it changed stay as they are.", "Delete", uiScale, { deleting = null }) { agent.deleteSession(info.id); deleting = null }
    }
}

private fun whenText(time: Long): String {
    val today = SimpleDateFormat("yyyyMMdd", Locale.US)
    return if (today.format(Date(time)) == today.format(Date())) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(time))
    else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time))
}

@Composable
internal fun Ask(title: String, text: String, yes: String, uiScale: Float, onNo: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        containerColor = Raised,
        shape = MaterialTheme.shapes.small,
        title = { Text(title, color = Color.White, fontSize = (15 * uiScale).sp, fontWeight = FontWeight.Bold) },
        text = { Text(text, color = Body, fontSize = (12 * uiScale).sp, lineHeight = (18 * uiScale).sp) },
        confirmButton = { TextAction(yes, Red, uiScale, onClick = onYes) },
        dismissButton = { TextAction("Cancel", Color.White, uiScale, onClick = onNo) },
    )
}

@Composable
private fun DialogRow(title: String, detail: String, uiScale: Float, chosen: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text(title, color = if (chosen) Blue else Color.White, fontSize = (13 * uiScale).sp)
        if (detail.isNotEmpty()) Text(detail, color = Quiet, fontSize = (11 * uiScale).sp)
    }
}

@Composable
private fun ModelDialog(providers: List<ProviderInfo>, session: AgentSession, uiScale: Float, onClose: () -> Unit) {
    var search by remember { mutableStateOf("") }
    val active by session.provider.collectAsState()
    val words = search.lowercase().split(' ').filter { it.isNotEmpty() }
    val found = remember(providers, search) {
        providers.flatMap { p -> p.models.filter { m -> words.all { it in m.lowercase() || it in p.label.lowercase() } }.map { p to it } }
    }
    fun pick(p: ProviderInfo, model: String) { session.setProvider(ActiveProvider(p.id, model)); onClose() }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Raised,
        shape = MaterialTheme.shapes.small,
        confirmButton = { TextAction("Close", Color.White, uiScale, onClick = onClose) },
        title = { Field(search, { search = it }, "Find a model", uiScale, Modifier.fillMaxWidth()) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(found) { (p, m) -> DialogRow(m, p.label, uiScale, active?.id == p.id && active?.model == m) { pick(p, m) } }
                val typed = search.trim()
                if (typed.isNotEmpty() && ' ' !in typed) items(providers.filter { it.anyModel && typed !in it.models }) { p -> DialogRow("Use \"$typed\"", "With ${p.label}, though it isn't in the list", uiScale) { pick(p, typed) } }
            }
        },
    )
}

@Composable
private fun ProjectsDialog(viewModel: TerminalViewModel, session: AgentSession, uiScale: Float, onClose: () -> Unit) {
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    var added by remember { mutableStateOf(session.otherProjects) }
    val running by session.running.collectAsState()
    LaunchedEffect(Unit) { names = withContext(Dispatchers.IO) { viewModel.projectsRoot.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && it.name != session.project }.map { it.name }.sorted() } }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Raised,
        shape = MaterialTheme.shapes.small,
        confirmButton = { TextAction("Done", Color.White, uiScale, onClick = onClose) },
        title = { Text("Projects this chat may use", color = Color.White, fontSize = (15 * uiScale).sp, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                if (running) item { Text("Wait until the AI has finished to change this.", color = Amber, fontSize = (12 * uiScale).sp) }
                if (session.project.isNotEmpty()) item { DialogRow(session.project, "This chat's own project", uiScale, chosen = true) {} }
                items(names) { n ->
                    val on = n in added
                    DialogRow(n, if (on) "Open in this chat. Tap to take it away" else "", uiScale, on) {
                        if (on) session.removeProject(n) else session.addProject(n)
                        added = session.otherProjects
                    }
                }
            }
        },
    )
}
