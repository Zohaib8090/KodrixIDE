package com.kodrix.zohaib.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlin.math.roundToInt

private const val REPOSITORY = "https://github.com/Zohaib8090/KodrixIDE"

@Composable
fun SettingsContent(viewModel: TerminalViewModel) {
    val terminalSize by viewModel.fontSize.collectAsState()
    val editorSize by viewModel.editorFontSize.collectAsState()
    val zoom by viewModel.zoom.collectAsState()
    val lineNumbers by viewModel.showLineNumbers.collectAsState()
    val safeMode by viewModel.isSafeMode.collectAsState()
    val beta by viewModel.isBetaMode.collectAsState()
    val user by viewModel.githubUser.collectAsState()

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Settings")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Section("Appearance", first = true)
            StepperRow("Terminal text", "$terminalSize", { viewModel.updateFontSize(-1) }, { viewModel.updateFontSize(1) })
            StepperRow("Editor text", "$editorSize", { viewModel.updateEditorFontSize(-1) }, { viewModel.updateEditorFontSize(1) })
            StepperRow("App size", "${(zoom * 100).roundToInt()}%", { viewModel.updateUIScale(-0.05f) }, { viewModel.updateUIScale(0.05f) })
            SwitchRow("Line numbers", "", lineNumbers) { viewModel.updateLineNumbers(it) }

            Section("GitHub")
            if (user == null) SettingsActionRow("Sign in", "To clone private repositories, push and pull", Icons.Default.Login) { viewModel.loginGithub() }
            else SettingsActionRow("Sign out", "Signed in as $user", Icons.Default.Logout) { viewModel.logoutGithub() }

            Section("Updates")
            InfoRow("Version", viewModel.appVersion)
            SettingsActionRow("Check for updates", "", Icons.Default.Refresh) { viewModel.checkUpdate(askedFor = true) }
            SettingsActionRow("What changed", "Notes for every release", Icons.Default.OpenInNew) { viewModel.openExternalBrowser("$REPOSITORY/releases") }

            Section("Terminal")
            SwitchRow(
                "Safe mode", "Ignores downloaded languages and tools and uses only the built-in ones. Turn it on if one of them breaks the terminal.",
                safeMode
            ) { viewModel.setSafeMode(it) }

            Section("Developer")
            SwitchRow("Beta mode", "Shows features that are still being tested.", beta) { viewModel.setBetaMode(it) }
            if (beta) BetaSettings(viewModel)

            Section("About")
            InfoRow("Device", Build.MODEL)
            InfoRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            InfoRow("Processor", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            SettingsActionRow("Source code", "KodrixIDE on GitHub, by Zohaib Baig", Icons.Default.OpenInNew) { viewModel.openExternalBrowser(REPOSITORY) }
        }
    }
}

@Composable
private fun BetaSettings(viewModel: TerminalViewModel) {
    val bridge by viewModel.isExecBridgeEnabled.collectAsState()
    var showLog by remember { mutableStateOf(false) }
    var confirmCrash by remember { mutableStateOf(false) }
    SshServerSettings(onChanged = { viewModel.manageBackgroundService() })
    SwitchRow(
        "Native exec bridge", "Lets programs you download start other programs. If terminal commands stop working, turn it off.", bridge
    ) { viewModel.setExecBridgeEnabled(it) }
    SettingsActionRow("Exec bridge log", "What the bridge did on this device", Icons.Default.Article) { showLog = true }
    SettingsActionRow("Test crash", "Closes the app to check that crash reports arrive", Icons.Default.BugReport) { confirmCrash = true }

    if (showLog) {
        KodrixDialog(
            "Exec bridge log", "Close", onConfirm = { showLog = false }, onDismiss = { viewModel.clearExecLog(); showLog = false }, dismiss = "Clear"
        ) {
            Text(
                viewModel.readExecLog(), color = Color(0xFFC9D1D9), fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
            )
        }
    }
    if (confirmCrash) {
        ConfirmDialog(
            "Crash Kodrix now?", "Unsaved changes are lost. The report is sent the next time the app opens.", "Crash",
            onConfirm = { throw RuntimeException("Test crash from Settings") }, onDismiss = { confirmCrash = false }
        )
    }
}

@Composable
private fun Section(title: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(top = 8.dp), color = Palette.Line)
    Text(title, color = Palette.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))
}

@Composable
private fun StepperRow(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        PanelAction(Icons.Default.Remove, "Smaller $label", onClick = onMinus)
        Text(value, color = Palette.Accent, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
        PanelAction(Icons.Default.Add, "Larger $label", onClick = onPlus)
    }
}

@Composable
fun SwitchRow(label: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Palette.Text, fontSize = 14.sp)
            if (description.isNotEmpty()) Text(description, color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked, onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Palette.Green,
                uncheckedThumbColor = Palette.Muted, uncheckedTrackColor = Palette.Raised, uncheckedBorderColor = Palette.Line
            )
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, color = Palette.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
fun SettingsActionRow(label: String, description: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Palette.Text, fontSize = 14.sp)
            if (description.isNotEmpty()) Text(description, color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(12.dp))
        Icon(icon, null, tint = Palette.Muted, modifier = Modifier.size(20.dp))
    }
}
