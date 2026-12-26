package com.kodrix.zohaib.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.TerminalViewModel

/** Starts the open file or a script of the project in the terminal. */
@Composable
fun RunPanel(viewModel: TerminalViewModel) {
    val targets by viewModel.runTargets.collectAsState()
    val project by viewModel.activeProject.collectAsState()
    val tabs by viewModel.activeTabIndices.collectAsState()
    LaunchedEffect(project, tabs) { viewModel.refreshRunTargets() }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Run") {
            PanelAction(Icons.Default.Refresh, "Refresh") { viewModel.refreshRunTargets() }
            PanelAction(Icons.Default.Stop, "Stop what is running", tint = Palette.Red) { viewModel.stopRunning() }
        }
        if (targets.isEmpty()) {
            EmptyNote("Open a file with code to run it here. Scripts from package.json and ways to start the project are listed too.")
        }
        LazyColumn(Modifier.weight(1f)) {
            items(targets, key = { it.command }) { target ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { viewModel.run(target) }.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.PlayArrow, "Run ${target.label}", tint = Palette.GreenText, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(target.label, color = Palette.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(target.detail, color = Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
