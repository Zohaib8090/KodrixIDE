package com.kodrix.zohaib.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.ssh.SshServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** SSH server controls. [onChanged] runs after the server starts or stops, so the app can stay alive while it is on. */
@Composable
fun SshServerSettings(onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(SshServerManager.isEnabled(context)) }
    var problem by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(SshServerManager.isRunning) }
    var showAccess by remember { mutableStateOf(false) }

    fun apply(on: Boolean) {
        enabled = on
        SshServerManager.setEnabled(context, on)
        scope.launch {
            problem = withContext(Dispatchers.IO) {
                if (on) SshServerManager.start(context) else { SshServerManager.stop(); null }
            }
            running = SshServerManager.isRunning
            onChanged()
        }
    }

    SwitchRow(
        "SSH server",
        problem ?: if (running) "Running. Connect with:\n" + SshServerManager.connectHint(context) else "Open this app's terminal from a computer.",
        enabled
    ) { apply(it) }
    SettingsActionRow("SSH keys and password", "Who may connect, and from where", Icons.Default.Key) { showAccess = true }

    if (!showAccess) return
    var keys by remember { mutableStateOf(SshServerManager.readAuthorizedKeys(context).trim()) }
    var password by remember { mutableStateOf("") }
    var removePassword by remember { mutableStateOf(false) }
    var wifi by remember { mutableStateOf(SshServerManager.isLanAccess(context)) }
    val hasPassword = remember { SshServerManager.hasPassword(context) }
    val tooShort = password.isNotEmpty() && password.length < SshServerManager.MIN_PASSWORD_LENGTH

    KodrixDialog("SSH access", "Save", confirmEnabled = !tooShort, onDismiss = { showAccess = false }, onConfirm = {
        SshServerManager.saveAuthorizedKeys(context, keys)
        SshServerManager.setLanAccess(context, wifi)
        if (removePassword) SshServerManager.setPassword(context, "")
        else if (password.isNotEmpty()) SshServerManager.setPassword(context, password)
        showAccess = false
        if (enabled) apply(true)
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Public keys, one per line", color = Palette.Muted, fontSize = 13.sp)
            PanelField(keys, { keys = it }, "ssh-ed25519 ...", Modifier.heightIn(min = 90.dp, max = 180.dp), singleLine = false)
            Text(if (hasPassword) "New password (empty keeps the current one)" else "Password (optional)", color = Palette.Muted, fontSize = 13.sp)
            PanelField(password, { password = it; removePassword = false }, "password", secret = true)
            if (tooShort) Text("At least ${SshServerManager.MIN_PASSWORD_LENGTH} characters", color = Palette.Red, fontSize = 12.sp)
            if (hasPassword) SwitchRow("Remove the password", "", removePassword) { removePassword = it; password = "" }
            SwitchRow("Allow over Wi-Fi", "Off: only through USB. On: anyone on your network can try to sign in.", wifi) { wifi = it }
        }
    }
}
