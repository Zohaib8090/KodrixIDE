package com.kodrix.zohaib.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import com.kodrix.zohaib.viewmodel.TerminalViewModel.SidebarMode

@Composable
fun IDEView(viewModel: TerminalViewModel) {
    val zoom by viewModel.zoom.collectAsState()
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density * zoom, density.fontScale)) {
        Workspace(viewModel)
        Dialogs(viewModel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Workspace(viewModel: TerminalViewModel) {
    val sidebarOpen by viewModel.sidebarOpen.collectAsState()
    val browserOpen by viewModel.browserOpen.collectAsState()
    val previewFile by viewModel.previewFile.collectAsState()
    val focus = LocalFocusManager.current
    // While a field in the side panel has focus the keyboard just covers the screen: making room
    // for it would push the terminal up. Typing in the terminal or editor still lifts them.
    var sidebarFocused by remember { mutableStateOf(false) }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Palette.Panel).statusBarsPadding().navigationBarsPadding()
            .then(if (sidebarFocused) Modifier.consumeWindowInsets(WindowInsets.ime) else Modifier.imePadding())
    ) {
        // A tablet has room for the panel beside the editor. On a phone it slides over it.
        val docked = maxWidth >= 840.dp
        val panelWidth = if (docked) 340.dp else (maxWidth - ActivityBarWidth - 24.dp).coerceAtMost(400.dp)

        BackHandler(enabled = browserOpen) { viewModel.closeBrowser() }
        BackHandler(enabled = sidebarOpen && !docked) { viewModel.toggleSidebar(false) }

        // On a phone, picking a file should show it.
        val opened by viewModel.openedFiles.collectAsState()
        LaunchedEffect(opened) { if (opened > 0 && !docked) viewModel.toggleSidebar(false) }
        LaunchedEffect(sidebarOpen) { if (!sidebarOpen && sidebarFocused) focus.clearFocus() }

        Row(Modifier.fillMaxSize()) {
            ActivityBar(viewModel)
            Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.Line))
            if (docked && sidebarOpen) {
                Box(Modifier.width(panelWidth).fillMaxHeight().onFocusChanged { sidebarFocused = it.hasFocus }) { SidePanel(viewModel) }
                Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.Line))
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                EditorArea(viewModel, browserOpen)
                if (!docked) {
                    AnimatedVisibility(sidebarOpen, enter = fadeIn(), exit = fadeOut()) {
                        Box(
                            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(
                                interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close panel"
                            ) { viewModel.toggleSidebar(false) }
                        )
                    }
                    AnimatedVisibility(sidebarOpen, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
                        Box(Modifier.width(panelWidth).fillMaxHeight().onFocusChanged { sidebarFocused = it.hasFocus }) { SidePanel(viewModel) }
                    }
                }
            }
        }
        previewFile?.let { FilePreview(it) { viewModel.closePreview() } }
    }
}

@Composable
private fun Dialogs(viewModel: TerminalViewModel) {
    val update by viewModel.availableUpdate.collectAsState()
    val thirdParty by viewModel.showThirdPartyDialog.collectAsState()
    SignInDialog(viewModel)
    UnsavedDialog(viewModel)
    update?.let { found ->
        KodrixDialog(
            "Kodrix ${found.version} is out", "Download", dismiss = "Later",
            onConfirm = { viewModel.openExternalBrowser(found.downloadUrl); viewModel.dismissUpdate() }, onDismiss = { viewModel.dismissUpdate() }
        ) {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                MarkdownText(found.releaseNotes, color = Palette.Muted, fontSize = 13.sp)
            }
        }
    }
    if (thirdParty) ThirdPartyServicesDialog { viewModel.acceptThirdPartyServices() }
}

@Composable
private fun EditorArea(viewModel: TerminalViewModel, browserOpen: Boolean) {
    val panelVisible by viewModel.isPanelVisible.collectAsState()
    val panelHeight by viewModel.panelHeight.collectAsState()
    val project by viewModel.activeProject.collectAsState()
    val branch by viewModel.gitBranch.collectAsState()
    val isRepository by viewModel.isGitRepository.collectAsState()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxHeight
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(40.dp).background(Palette.Panel).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(project ?: "Kodrix", color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (project != null && isRepository) {
                    Spacer(Modifier.width(10.dp))
                    Text(branch, color = Palette.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
                Spacer(Modifier.weight(0.01f))
                InstallsButton(viewModel)
            }
            HorizontalDivider(color = Palette.Line)
            Box(Modifier.fillMaxWidth().weight(1f).background(Palette.Background)) {
                if (browserOpen) BrowserView(viewModel) else {
                    val viewports by viewModel.activeTabIndices.collectAsState()
                    Row(Modifier.fillMaxSize()) {
                        viewports.keys.sorted().forEachIndexed { position, id ->
                            if (position > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.Line))
                            Box(Modifier.weight(1f).fillMaxHeight()) { CodeEditor(viewModel, id) }
                        }
                    }
                }
            }
            if (panelVisible) {
                val density = LocalDensity.current
                Box(
                    Modifier.fillMaxWidth().height(14.dp).background(Palette.Panel).draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta -> viewModel.updatePanelHeight(-with(density) { delta.toDp() }) }
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    HorizontalDivider(Modifier.align(Alignment.TopCenter), color = Palette.Line)
                    Box(Modifier.width(36.dp).height(3.dp).background(Palette.Line, CircleShape))
                }
                // With the keyboard open little is left, and what is being typed into must stay visible.
                BottomPanel(viewModel, panelHeight.coerceAtMost(room * 0.6f))
            }
        }
    }
}

@Composable
private fun SidePanel(viewModel: TerminalViewModel) {
    val mode by viewModel.sidebarMode.collectAsState()
    Box(
        Modifier.fillMaxSize().background(Palette.Panel)
            // Keeps taps on empty parts from reaching the editor below.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
    ) {
        when (mode) {
            SidebarMode.PROJECTS -> ProjectsPanel(viewModel)
            SidebarMode.EXPLORER -> FileExplorerContent(viewModel)
            SidebarMode.SEARCH -> SearchContent(viewModel)
            SidebarMode.GIT -> SourceControlContent(viewModel)
            SidebarMode.RUN -> RunPanel(viewModel)
            SidebarMode.MARKETPLACE -> MarketplaceView(viewModel)
            SidebarMode.SETTINGS -> SettingsContent(viewModel)
            SidebarMode.AI -> AIChatContent(viewModel)
        }
    }
}

@Composable
fun AIChatContent(viewModel: TerminalViewModel) {
    val uiScale by viewModel.uiScale.collectAsState()
    val messages by viewModel.aiChatMessages.collectAsState()
    val isThinking by viewModel.isAiThinking.collectAsState()
    var text by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val openTabs by viewModel.openTabs.collectAsState()
    val activeIndices by viewModel.activeTabIndices.collectAsState()
    var showAttachmentMenu by remember { mutableStateOf(false) }
    var attachedFileName by remember { mutableStateOf<String?>(null) }
    var attachedFileContent by remember { mutableStateOf<String?>(null) }
    
    val chatSessions by viewModel.chatSessions.collectAsState()
    var showHistoryMenu by remember { mutableStateOf(false) }
    
    var attachedFileUri by remember { mutableStateOf<android.net.Uri?>(null) }
    
    val isAgentMode by viewModel.isAgentMode.collectAsState()
    
    val context = LocalContext.current
    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                var name = "unknown_file"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) name = cursor.getString(nameIndex)
                    }
                }
                attachedFileName = name
                val mimeType = context.contentResolver.getType(uri)
                if (mimeType?.startsWith("image/") == true) {
                    attachedFileUri = uri
                    attachedFileContent = null
                } else {
                    attachedFileContent = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    attachedFileUri = null
                }
            } catch (e: Exception) {
                android.widget.Toast.makeText(context, "Failed to read file", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(messages.size, isThinking) {
        if (messages.isNotEmpty() || isThinking) {
            kotlinx.coroutines.delay(100)
            val displayCount = messages.takeLast(10).size
            val targetIndex = if (isThinking) displayCount else displayCount - 1
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0D1117)),
        verticalArrangement = Arrangement.Top
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (isAgentMode) "AGENT WORKSPACE" else "AI ASSISTANT", color = Color.White.copy(alpha = 0.7f), fontSize = (12 * uiScale).sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.Switch(
                checked = isAgentMode,
                onCheckedChange = { viewModel.toggleAgentMode(it) },
                modifier = Modifier.scale(0.7f * uiScale),
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color(0xFF238636),
                    uncheckedThumbColor = Color.Gray,
                    uncheckedTrackColor = Color(0xFF30363D)
                )
            )
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(onClick = { showHistoryMenu = true }, modifier = Modifier.size((24 * uiScale).dp)) {
                    Icon(Icons.Default.History, "History", tint = Color.Gray, modifier = Modifier.size((16 * uiScale).dp))
                }
                DropdownMenu(
                    expanded = showHistoryMenu,
                    onDismissRequest = { showHistoryMenu = false },
                    modifier = Modifier.background(Color(0xFF161B22)).widthIn(max = 250.dp)
                ) {
                    if (chatSessions.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No history", color = Color.Gray) },
                            onClick = { showHistoryMenu = false }
                        )
                    } else {
                        chatSessions.sortedByDescending { it.timestamp }.forEach { session ->
                            DropdownMenuItem(
                                text = { 
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(session.title, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontSize = (12 * uiScale).sp)
                                            Text(java.text.SimpleDateFormat("MMM dd, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(session.timestamp)), color = Color.Gray, fontSize = (9 * uiScale).sp)
                                        }
                                        IconButton(
                                            onClick = { viewModel.deleteChatSession(session.id) },
                                            modifier = Modifier.size((24 * uiScale).dp)
                                        ) {
                                            Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFF85149).copy(alpha = 0.7f), modifier = Modifier.size((14 * uiScale).dp))
                                        }
                                    }
                                },
                                onClick = {
                                    viewModel.switchSession(session.id)
                                    showHistoryMenu = false
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = { if (isAgentMode) viewModel.autoAgent.stop() else viewModel.clearAiChat() }, modifier = Modifier.size((28 * uiScale).dp)) {
                Icon(if (isAgentMode) Icons.Default.AddCircleOutline else Icons.Default.Refresh, "New", tint = Color.Gray, modifier = Modifier.size((18 * uiScale).dp))
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Default.AutoAwesome, null, tint = Color(0xFF58A6FF), modifier = Modifier.size((18 * uiScale).dp))
        }
        
        HorizontalDivider(color = Color(0xFF30363D).copy(alpha = 0.5f))
        Spacer(Modifier.height(8.dp))

        if (isAgentMode) {
            // Poll the agent server's health + wire the tool context for the
            // current project. The tool context is what the agent uses when
            // it calls read_file / write_file / run_shell etc.
            val context = LocalContext.current
            val viewModelRef = viewModel
            val currentProject: String? = viewModelRef.activeProject.value
            androidx.compose.runtime.LaunchedEffect(Unit) {
                while (true) {
                    // LaunchedEffect runs on the main thread, where network calls
                    // throw NetworkOnMainThreadException (and were reported as
                    // "server not healthy"), so do the request on IO.
                    viewModelRef.agentServerHealthy.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        try {
                            val conn = java.net.URL("http://127.0.0.1:3080/healthz").openConnection() as java.net.HttpURLConnection
                            conn.connectTimeout = 1_000
                            conn.readTimeout = 1_000
                            val ok = conn.responseCode == 200
                            conn.disconnect()
                            ok
                        } catch (_: Throwable) { false }
                    }
                    kotlinx.coroutines.delay(2_000)
                }
            }
            androidx.compose.runtime.LaunchedEffect(currentProject) {
                val proj: String? = currentProject
                val ctx = if (proj != null) {
                    com.kodrix.zohaib.agent.AndroidToolContext(
                        appContext = context,
                        projectRootPath = java.io.File(viewModelRef.projectsRoot, proj).absolutePath,
                    )
                } else null
                if (ctx != null) viewModelRef.autoAgent.setToolContext(ctx)
            }

            // The Hermes-style agent panel: chat + auto-run + tool approval + status.
            val serverHealthy by viewModelRef.agentServerHealthy.collectAsState()
            com.kodrix.zohaib.ui.AgentPanel(
                agent = viewModel.autoAgent,
                serverHealthy = serverHealthy,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            LazyColumn(
                state = listState,
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val displayMessages = messages.takeLast(10)
            items(displayMessages) { msg ->
                val isUser = msg.role == "user"
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                color = if (isUser) Color(0xFF238636).copy(alpha = 0.2f) else Color.Transparent,
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                            )
                            .padding(if (isUser) 12.dp else 0.dp)
                    ) {
                        Column {
                            SelectionContainer {
                                if (isUser) {
                                    Text(
                                        text = msg.content,
                                        color = Color(0xFF3FB950),
                                        fontSize = (13 * uiScale).sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                } else {
                                    MarkdownText(
                                        text = msg.content,
                                        color = Color(0xFFCDD9E5),
                                        fontSize = (13 * uiScale).sp
                                    )
                                }
                            }
                            
                            val clipboardManager = LocalClipboardManager.current
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                            ) {
                                IconButton(
                                    onClick = { clipboardManager.setText(AnnotatedString(msg.content)) },
                                    modifier = Modifier.size((24 * uiScale).dp).padding(top = 4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Copy",
                                        tint = Color.Gray.copy(alpha = 0.5f),
                                        modifier = Modifier.size((14 * uiScale).dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (isThinking) {
                item {
                    Text("AI is thinking...", color = Color.Gray, fontSize = (11 * uiScale).sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                }
            }
        }

        Box(modifier = Modifier.padding(16.dp)) {
            Column {
                if (attachedFileName != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .background(Color(0xFF161B22), androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.AttachFile, null, tint = Color.Gray, modifier = Modifier.size((14 * uiScale).dp))
                        Spacer(Modifier.width(4.dp))
                        Text(attachedFileName!!, color = Color.LightGray, fontSize = (11 * uiScale).sp)
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Default.Close, 
                            null, 
                            tint = Color.Gray, 
                            modifier = Modifier.size((14 * uiScale).dp).clickable { 
                                attachedFileName = null
                                attachedFileContent = null
                                attachedFileUri = null
                            }
                        )
                    }
                }
                
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Ask AI something...", color = Color.Gray, fontSize = (13 * uiScale).sp) },
                    textStyle = TextStyle(color = Color.White, fontSize = (14 * uiScale).sp),
                    maxLines = 4,
                    leadingIcon = {
                        Box {
                            IconButton(onClick = { showAttachmentMenu = true }) {
                                Icon(Icons.Default.AttachFile, null, tint = Color.Gray)
                            }
                            DropdownMenu(
                                expanded = showAttachmentMenu,
                                onDismissRequest = { showAttachmentMenu = false },
                                modifier = Modifier.background(Color(0xFF161B22))
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Attach Active File", color = Color.White) },
                                    onClick = {
                                        val activeTab = openTabs.getOrNull(activeIndices[0] ?: -1)
                                        if (activeTab != null) {
                                            attachedFileName = activeTab.file.name
                                            attachedFileContent = try { activeTab.file.readText() } catch (e: Exception) { null }
                                            attachedFileUri = null
                                        }
                                        showAttachmentMenu = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Browse Files...", color = Color.White) },
                                    onClick = {
                                        filePickerLauncher.launch("*/*")
                                        showAttachmentMenu = false
                                    }
                                )
                            }
                        }
                    },
                    trailingIcon = {
                        IconButton(onClick = {
                            if (text.isNotBlank()) {
                                viewModel.sendAiMessage(text, attachedFileName, attachedFileContent, attachedFileUri)
                                text = ""
                                attachedFileName = null
                                attachedFileContent = null
                                attachedFileUri = null
                            }
                        }) {
                            Icon(Icons.Default.Send, null, tint = Color(0xFF58A6FF))
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF58A6FF),
                        unfocusedBorderColor = Color(0xFF30363D)
                    )
                )
            }
        }
        }
    }
}

@Composable
fun SplashScreen(viewModel: TerminalViewModel) {
    val status by viewModel.setupStatus.collectAsState()
    Column(
        Modifier.fillMaxSize().background(Palette.Background), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Kodrix", color = Palette.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(20.dp))
        LinearProgressIndicator(Modifier.width(160.dp).height(2.dp), color = Palette.Accent, trackColor = Palette.Line)
        Spacer(Modifier.height(14.dp))
        Text(status, color = Palette.Muted, fontSize = 13.sp)
    }
}

/** An HTML or SVG file, drawn without starting a server. */
@Composable
private fun FilePreview(file: java.io.File, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(Palette.Panel)) {
        PanelHeader(file.name) { PanelAction(Icons.Default.Close, "Close preview", onClick = onClose) }
        AndroidView(
            factory = { context ->
                android.webkit.WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    webViewClient = android.webkit.WebViewClient()
                    loadUrl(android.net.Uri.fromFile(file).toString())
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxWidth().weight(1f).background(Color.White)
        )
    }
}

/** Downloads and installs: what is running and how the last ones ended. */
@Composable
private fun InstallsButton(viewModel: TerminalViewModel) {
    val entries by viewModel.binaryManager.notificationsList.collectAsState()
    var open by remember { mutableStateOf(false) }
    val running = entries.any { it.isOngoing }
    Box {
        PanelAction(Icons.Default.Notifications, "Installs", tint = if (running) Palette.Accent else Palette.Muted) { open = true }
        if (entries.isNotEmpty()) {
            Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(7.dp).background(if (running) Palette.Accent else Palette.Yellow, CircleShape))
        }
        DropdownMenu(open, { open = false }, Modifier.background(Palette.Panel).width(300.dp)) {
            if (entries.isEmpty()) EmptyNote("Downloads and installs show up here.")
            entries.forEach { entry ->
                val failed = entry.title.contains("Failed", ignoreCase = true)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(entry.title, color = if (failed) Palette.Red else Palette.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(entry.text, color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp)
                    if (entry.isOngoing) entry.progress?.let { done ->
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { done }, modifier = Modifier.fillMaxWidth().height(3.dp), color = Palette.Accent, trackColor = Palette.Line)
                    }
                }
            }
            if (entries.any { !it.isOngoing }) TextButton(onClick = { viewModel.binaryManager.clearNotifications() }) { Text("Clear", color = Palette.Muted) }
        }
    }
}
