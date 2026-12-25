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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.agent.*

internal val Ink = Color(0xFF0D1117)
internal val Raised = Color(0xFF161B22)
internal val Line = Color(0xFF30363D)
internal val Body = Color(0xFFCDD9E5)
internal val Quiet = Color(0xFF8B949E)
internal val Blue = Color(0xFF58A6FF)
internal val Green = Color(0xFF3FB950)
internal val Red = Color(0xFFF85149)
internal val Amber = Color(0xFFD29922)

/**
 * One chat with the agent, for the side panel and the full screen. It reads like the rest of the IDE: a log
 * of what was said and done, a CHANGES list as in Source Control, and whatever waits for the user docked
 * above the input.
 */
@Composable
fun AgentPanel(
    session: AgentSession,
    draft: String,
    onDraft: (String) -> Unit,
    uiScale: Float,
    ready: Boolean,
    onSend: (String) -> Unit,
    onOpenFile: (project: String, path: String) -> Unit,
    onSetUp: () -> Unit,
    onMode: (AgentMode) -> Unit,
    onPickModel: () -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items by session.items.collectAsState()
    val streaming by session.streaming.collectAsState()
    val running by session.running.collectAsState()
    val approval by session.approval.collectAsState()
    val question by session.question.collectAsState()
    val plan by session.plan.collectAsState()
    val changes by session.changes.collectAsState()
    val needsSignIn by session.needsSignIn.collectAsState()
    val list = rememberLazyListState()

    // Follow new entries, but not while the user has scrolled up to read.
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (!list.isScrollInProgress) follow = atEnd }
    LaunchedEffect(items, streaming) {
        val count = list.layoutInfo.totalItemsCount
        if (follow && count > 0) list.scrollToItem(count - 1, Int.MAX_VALUE / 2)
    }

    Column(modifier.background(Ink)) {
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (items.isEmpty()) item { EmptyState(session.project, ready, uiScale, onSetUp) }
            items(items, key = { it.id }) { item ->
                when (item) {
                    is AgentItem.User -> UserRow(item.text, uiScale)
                    is AgentItem.Answer -> AnswerRow(item.text, uiScale)
                    is AgentItem.Step -> StepRow(item, uiScale)
                    is AgentItem.Notice -> Text(
                        item.text,
                        color = if (item.isError) Red else Quiet,
                        fontSize = (11 * uiScale).sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
            if (needsSignIn) item(key = "sign-in") { TextAction("Sign in", Blue, uiScale, onClick = onSetUp) }
            if (streaming.isNotEmpty()) item(key = "streaming") { AnswerRow(streaming, uiScale) }
            else if (running && approval == null && question == null) item(key = "working") {
                Text("Working…", color = Quiet, fontSize = (11 * uiScale).sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }

        if (plan.isNotEmpty() && running) PlanSection(plan, uiScale)
        if (changes.isNotEmpty()) ChangesSection(changes, session.project, !running, uiScale, onOpenFile, session::undoChanges, session::keepChanges)
        approval?.let { a -> ApprovalSection(a, uiScale) { session.answer(a, it) } }
        question?.let { q -> QuestionSection(q, uiScale) { session.answer(q, it) } }
        HorizontalDivider(color = Line)
        InputSection(
            session, draft, onDraft, running, ready, uiScale, onMode, onPickModel, onAttach,
            onSend = { onSend(draft); onDraft(""); follow = true },
        )
    }
}

@Composable
private fun EmptyState(project: String, ready: Boolean, uiScale: Float, onSetUp: () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Text(
            if (project.isEmpty()) "Ask a question. To work on code, open a project first, or ask for a new one."
            else "Ask about $project, or say what to change, fix or build in it.",
            color = Quiet, fontSize = (12 * uiScale).sp, lineHeight = (18 * uiScale).sp,
        )
        if (!ready) {
            Spacer(Modifier.height(12.dp))
            Text("No AI is connected yet.", color = Body, fontSize = (12 * uiScale).sp)
            Spacer(Modifier.height(8.dp))
            FlatButton("Connect one", Color(0xFF238636), uiScale, onClick = onSetUp)
        }
    }
}

@Composable
private fun UserRow(text: String, uiScale: Float) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp).background(Raised).height(IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(Blue))
        SelectionContainer(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(text, color = Color.White, fontSize = (13 * uiScale).sp)
        }
    }
}

@Composable
private fun AnswerRow(text: String, uiScale: Float) {
    SelectionContainer(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        MarkdownText(text = text, color = Body, fontSize = (13 * uiScale).sp)
    }
}

private val VERBS = mapOf(
    "read_file" to "read", "list_files" to "list", "find_files" to "find", "search" to "search", "edit_file" to "edit", "write_file" to "write",
    "delete_file" to "delete", "run_command" to "$", "background_process" to "process", "ask_user" to "asked",
    "packages" to "packages", "check_page" to "check", "open_preview" to "open", "editor_problems" to "problems", "read_terminal" to "terminal",
    "open_project" to "project", "list_projects" to "projects",
)

@Composable
private fun StepRow(step: AgentItem.Step, uiScale: Float) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (step.state) {
                AgentItem.Step.State.RUNNING -> CircularProgressIndicator(Modifier.size((10 * uiScale).dp), color = Amber, strokeWidth = 1.5.dp)
                AgentItem.Step.State.OK -> Icon(Icons.Default.Check, "Done", tint = Green, modifier = Modifier.size((12 * uiScale).dp))
                AgentItem.Step.State.FAILED -> Icon(Icons.Default.Close, "Failed", tint = Red, modifier = Modifier.size((12 * uiScale).dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(VERBS[step.tool] ?: step.tool, color = Quiet, fontSize = (11 * uiScale).sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.width(6.dp))
            Text(
                step.summary.replace('\n', ' '), color = Body, fontSize = (11 * uiScale).sp, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        val live = step.state == AgentItem.Step.State.RUNNING && step.output.isNotBlank()
        if (open || live) {
            val text = if (open) (if ('\n' in step.summary) step.summary + "\n\n" else "") + step.output.ifBlank { "No output yet" } else step.output.trimEnd().lines().takeLast(4).joinToString("\n")
            Box(
                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp, start = 20.dp).background(Raised)
                    .heightIn(max = 260.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
            ) {
                SelectionContainer { Text(text, color = Quiet, fontSize = (10 * uiScale).sp, fontFamily = FontFamily.Monospace, softWrap = false) }
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String, uiScale: Float, count: Int? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Quiet, fontSize = (11 * uiScale).sp, fontWeight = FontWeight.Bold)
        if (count != null) Text("  $count", color = Quiet, fontSize = (11 * uiScale).sp)
        Spacer(Modifier.weight(1f))
        actions()
    }
}

@Composable
internal fun TextAction(text: String, color: Color, uiScale: Float, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text, color = if (enabled) color else Quiet.copy(alpha = 0.5f), fontSize = (12 * uiScale).sp,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

@Composable
private fun PlanSection(plan: List<PlanStep>, uiScale: Float) {
    HorizontalDivider(color = Line)
    Column(Modifier.fillMaxWidth().background(Raised).padding(vertical = 4.dp)) {
        SectionTitle("PLAN", uiScale, plan.count { it.state == PlanStep.State.DONE }) {
            Text("of ${plan.size} done", color = Quiet, fontSize = (11 * uiScale).sp)
        }
        Column(Modifier.heightIn(max = 130.dp).verticalScroll(rememberScrollState())) {
            plan.forEach { s ->
                Text(
                    s.text, fontSize = (12 * uiScale).sp,
                    color = when (s.state) { PlanStep.State.DONE -> Green; PlanStep.State.DOING -> Color.White; PlanStep.State.TODO -> Quiet },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ChangesSection(
    changes: List<SessionChange>, home: String, canUndo: Boolean, uiScale: Float,
    onOpen: (String, String) -> Unit, onUndo: () -> Unit, onKeep: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    HorizontalDivider(color = Line)
    Column(Modifier.fillMaxWidth().background(Raised).clickable { open = !open }) {
        SectionTitle("CHANGES", uiScale, changes.size) {
            TextAction("Undo", Red, uiScale, canUndo, onUndo)
            TextAction("Keep", Blue, uiScale, canUndo, onKeep)
        }
        if (open) Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            changes.forEach { (project, c) ->
                val deleted = c.kind == ProjectFiles.Change.Kind.DELETED
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !deleted) { onOpen(project, c.path) }.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (project == home) c.path else "$project/${c.path}", color = if (deleted) Quiet else Body, fontSize = (12 * uiScale).sp, fontFamily = FontFamily.Monospace,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (c.added > 0) Text(" +${c.added}", color = Green, fontSize = (11 * uiScale).sp, fontFamily = FontFamily.Monospace)
                    if (c.removed > 0) Text(" -${c.removed}", color = Red, fontSize = (11 * uiScale).sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ApprovalSection(a: PendingApproval, uiScale: Float, onAnswer: (PendingApproval.Answer) -> Unit) {
    HorizontalDivider(color = Amber)
    Column(Modifier.fillMaxWidth().background(Raised).padding(12.dp)) {
        val title = when (a.tool) {
            "run_command" -> "Run this command?"
            "delete_file" -> "Delete ${a.summary}?"
            "read_file" -> "Let the agent read ${a.summary}?"
            "edit_file", "write_file" -> "Change ${a.summary}?"
            "open_project" -> "Let this chat work in another project?"
            "packages" -> "Change the installed packages?"
            else -> "Allow ${a.tool.replace('_', ' ')}?"
        }
        Text(title, color = Color.White, fontSize = (13 * uiScale).sp, fontWeight = FontWeight.Bold)
        Text("The agent asks because ${a.reason}.", color = Quiet, fontSize = (11 * uiScale).sp, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        // The whole command or change, never shortened: the user is agreeing to all of it.
        val lines = remember(a) {
            when (a.tool) {
                "run_command" -> a.summary.lines().map { it to Body }
                "edit_file" -> a.args.optionalString("old_string").lines().map { "- $it" to Red } + a.args.optionalString("new_string").lines().map { "+ $it" to Green }
                "write_file" -> a.args.optionalString("content").lines().map { "+ $it" to Green }
                "delete_file", "read_file" -> emptyList()
                else -> a.summary.lines().filter { it.isNotBlank() }.map { it to Body }
            }
        }
        if (lines.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp).background(Ink).padding(8.dp)) {
            items(lines) { (text, color) -> Text(text, color = color, fontSize = (11 * uiScale).sp, fontFamily = FontFamily.Monospace) }
        }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.padding(top = 8.dp)) {
            FlatButton(if (a.isCommand) "Run" else if (a.tool == "delete_file") "Delete" else "Allow", Color(0xFF238636), uiScale) { onAnswer(PendingApproval.Answer.YES) }
            if (a.canRemember) TextAction("Always in this chat", Blue, uiScale) { onAnswer(PendingApproval.Answer.ALWAYS) }
            TextAction("Don't allow", Red, uiScale) { onAnswer(PendingApproval.Answer.NO) }
        }
    }
}

@Composable
internal fun FlatButton(text: String, color: Color, uiScale: Float, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = color, disabledContainerColor = Color(0xFF21262D)),
        shape = MaterialTheme.shapes.extraSmall,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    ) { Text(text, color = if (enabled) Color.White else Quiet, fontSize = (12 * uiScale).sp) }
}

@Composable
private fun QuestionSection(q: PendingQuestion, uiScale: Float, onAnswer: (String) -> Unit) {
    var own by remember(q) { mutableStateOf("") }
    HorizontalDivider(color = Blue)
    Column(Modifier.fillMaxWidth().background(Raised).padding(12.dp)) {
        Text(q.question, color = Color.White, fontSize = (13 * uiScale).sp)
        q.options.forEach { o ->
            Text(o, color = Blue, fontSize = (13 * uiScale).sp, modifier = Modifier.fillMaxWidth().clickable { onAnswer(o) }.padding(vertical = 8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(own, { own = it }, "Or type an answer", uiScale, Modifier.weight(1f))
            TextAction("Answer", Blue, uiScale, own.isNotBlank()) { onAnswer(own.trim()) }
        }
    }
}

@Composable
internal fun Field(value: String, onChange: (String) -> Unit, hint: String, uiScale: Float, modifier: Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier, maxLines = 6,
        placeholder = { Text(hint, color = Quiet, fontSize = (13 * uiScale).sp) },
        textStyle = TextStyle(color = Color.White, fontSize = (13 * uiScale).sp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Blue, unfocusedBorderColor = Line),
    )
}

@Composable
private fun InputSection(
    session: AgentSession, input: String, onInput: (String) -> Unit, running: Boolean, ready: Boolean, uiScale: Float,
    onMode: (AgentMode) -> Unit, onPickModel: () -> Unit, onAttach: () -> Unit, onSend: () -> Unit,
) {
    val mode by session.mode.collectAsState()
    val active by session.provider.collectAsState()
    Column(Modifier.fillMaxWidth().background(Ink).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Picker(mode.label, if (mode == AgentMode.FULL) Amber else Quiet, uiScale) { close ->
                AgentMode.values().forEach { m ->
                    DropdownMenuItem(
                        text = {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(m.label, color = if (m == mode) Blue else if (m == AgentMode.FULL) Amber else Color.White, fontSize = (13 * uiScale).sp)
                                Text(m.explanation, color = Quiet, fontSize = (11 * uiScale).sp)
                            }
                        },
                        onClick = { close(); onMode(m) },
                    )
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { if (ready) Row(
                Modifier.clickable(enabled = !running, onClick = onPickModel).padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    active?.let { if (it.id == "claude-code") "Claude Code" + (if (it.model == "default") "" else " ${it.model}") else it.model.substringAfterLast('/') } ?: "Pick a model",
                    color = Quiet, fontSize = (12 * uiScale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Icons.Default.ArrowDropDown, null, tint = Quiet, modifier = Modifier.size((16 * uiScale).dp))
            } }
        }
        Field(input, onInput, "Ask, or say what to change", uiScale, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextAction("Attach", Quiet, uiScale, onClick = onAttach)
            Spacer(Modifier.weight(1f))
            if (running) FlatButton("Stop", Color(0xFFDA3633), uiScale) { session.stop() }
            else FlatButton("Send", Color(0xFF238636), uiScale, enabled = input.isNotBlank() && ready, onClick = onSend)
        }
    }
}

@Composable
internal fun Picker(label: String, color: Color, uiScale: Float, modifier: Modifier = Modifier, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.clickable { open = true }.padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = color, fontSize = (12 * uiScale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Default.ArrowDropDown, null, tint = color, modifier = Modifier.size((16 * uiScale).dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.background(Raised).widthIn(max = 300.dp)) {
            content { open = false }
        }
    }
}
