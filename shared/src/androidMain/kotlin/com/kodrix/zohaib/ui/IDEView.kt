package com.kodrix.zohaib.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    // for it would push the terminal up. Typing in the terminal or editor still lifts them, and so
    // does the AI panel, which has its field at the bottom.
    val aiFullScreen by viewModel.aiFullScreen.collectAsState()
    val mode by viewModel.sidebarMode.collectAsState()
    var sidebarFocused by remember { mutableStateOf(false) }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Palette.Panel).statusBarsPadding().navigationBarsPadding()
            .then(if (sidebarFocused && !aiFullScreen && mode != SidebarMode.AI) Modifier.consumeWindowInsets(WindowInsets.ime) else Modifier.imePadding())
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
                    androidx.compose.animation.AnimatedVisibility(sidebarOpen, enter = fadeIn(), exit = fadeOut()) {
                        Box(
                            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(
                                interactionSource = remember { MutableInteractionSource() }, indication = null
                            ) { viewModel.toggleSidebar(false) }.semantics { contentDescription = "Close panel" }
                        )
                    }
                    androidx.compose.animation.AnimatedVisibility(sidebarOpen, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
                        Box(Modifier.width(panelWidth).fillMaxHeight().onFocusChanged { sidebarFocused = it.hasFocus }) { SidePanel(viewModel) }
                    }
                }
            }
        }
        if (aiFullScreen) Box(
            Modifier.fillMaxSize().background(Palette.Background)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) { AiScreen(viewModel, full = true) }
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
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(project ?: "Kodrix", color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (project != null && isRepository) {
                        Spacer(Modifier.width(10.dp))
                        Text(branch, color = Palette.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    }
                }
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
            SidebarMode.AI -> AiScreen(viewModel, full = false)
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
