package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import com.kodrix.zohaib.viewmodel.TerminalViewModel.SidebarMode

val ActivityBarWidth = 48.dp

@Composable
fun ActivityBar(viewModel: TerminalViewModel) {
    val panelVisible by viewModel.isPanelVisible.collectAsState()
    val sidebarOpen by viewModel.sidebarOpen.collectAsState()
    val sidebarMode by viewModel.sidebarMode.collectAsState()
    val browserOpen by viewModel.browserOpen.collectAsState()
    val changes by viewModel.gitChanges.collectAsState()

    @Composable
    fun panel(mode: SidebarMode, icon: ImageVector, name: String, marked: Boolean = false) =
        BarButton(icon, name, sidebarOpen && sidebarMode == mode, marked) { viewModel.setSidebarMode(mode) }

    Column(Modifier.fillMaxHeight().width(ActivityBarWidth).background(Palette.Panel)) {
        // Scrolls when the screen is short, as in landscape or with the keyboard open.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            panel(SidebarMode.PROJECTS, Icons.Default.Menu, "Projects")
            panel(SidebarMode.EXPLORER, Icons.Default.Folder, "Explorer")
            panel(SidebarMode.SEARCH, Icons.Default.Search, "Search")
            panel(SidebarMode.GIT, Icons.Default.AccountTree, "Source Control", marked = changes.isNotEmpty())
            panel(SidebarMode.RUN, Icons.Default.PlayArrow, "Run")
            panel(SidebarMode.AI, Icons.Default.Forum, "AI Assistant")
            panel(SidebarMode.MARKETPLACE, Icons.Default.Storefront, "Marketplace")
            BarButton(Icons.Default.Language, "Browser", browserOpen) { viewModel.toggleBrowser() }
            BarButton(Icons.Default.Terminal, "Terminal", panelVisible) { viewModel.togglePanel(!panelVisible) }
        }
        panel(SidebarMode.SETTINGS, Icons.Default.Settings, "Settings")
    }
}

@Composable
private fun BarButton(icon: ImageVector, name: String, active: Boolean, marked: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(ActivityBarWidth).clickable(onClickLabel = name, onClick = onClick), contentAlignment = Alignment.Center) {
        if (active) Box(Modifier.align(Alignment.CenterStart).width(2.dp).height(24.dp).background(Palette.Accent))
        Icon(icon, name, tint = if (active) Palette.Text else Palette.Muted, modifier = Modifier.size(24.dp))
        if (marked) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp).size(7.dp)
                    .background(Palette.Accent, androidx.compose.foundation.shape.CircleShape)
            )
        }
    }
}
