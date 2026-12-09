package com.kodrix.zohaib.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.ssh.SshServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** SSH server controls shown under Settings → Developer while developer mode is on. */
@Composable
fun SshServerSettings(uiScale: Float) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(SshServerManager.isEnabled(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(SshServerManager.isRunning) }
    var showDialog by remember { mutableStateOf(false) }

    fun apply(on: Boolean) {
        enabled = on
        SshServerManager.setEnabled(context, on)
        scope.launch {
            message = withContext(Dispatchers.IO) {
                if (on) SshServerManager.start(context) else { SshServerManager.stop(); null }
            }
            running = SshServerManager.isRunning
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = (12 * uiScale).dp, vertical = (10 * uiScale).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("SSH Server", color = Color.White, fontSize = (13 * uiScale).sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height((2 * uiScale).dp))
            Text(
                text = message ?: if (running) "Running:\n" + SshServerManager.connectHint(context)
                else "Open this app's terminal from a computer over SSH.",
                color = Color(0xFF8B949E),
                fontSize = (10 * uiScale).sp,
                lineHeight = (14 * uiScale).sp
            )
        }
        Spacer(Modifier.width((8 * uiScale).dp))
        Switch(checked = enabled, onCheckedChange = { apply(it) })
    }
    SettingsActionRow(
        label = "SSH Keys & Password",
        description = "Who may connect, and from where",
        icon = Icons.Default.Key,
        uiScale = uiScale,
        onClick = { showDialog = true }
    )

    if (showDialog) {
        var keys by remember { mutableStateOf(SshServerManager.readAuthorizedKeys(context).trim()) }
        var password by remember { mutableStateOf("") }
        var removePassword by remember { mutableStateOf(false) }
        var lan by remember { mutableStateOf(SshServerManager.isLanAccess(context)) }
        val passwordTooShort = password.isNotEmpty() && password.length < SshServerManager.MIN_PASSWORD_LENGTH

        AlertDialog(
            onDismissRequest = { showDialog = false },
            containerColor = Color(0xFF161B22),
            title = { Text("SSH Access", color = Color.White, fontSize = (14 * uiScale).sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = keys,
                        onValueChange = { keys = it },
                        label = { Text("Authorized public keys (one per line)") },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = Color.White, fontFamily = FontFamily.Monospace, fontSize = (11 * uiScale).sp
                        ),
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; removePassword = false },
                        label = {
                            Text(if (SshServerManager.hasPassword(context)) "New password (blank keeps current)" else "Password (optional)")
                        },
                        isError = passwordTooShort,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (SshServerManager.hasPassword(context)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = removePassword, onCheckedChange = { removePassword = it; password = "" })
                            Text("Remove password", color = Color.White, fontSize = (12 * uiScale).sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Allow over Wi-Fi", color = Color.White, fontSize = (12 * uiScale).sp)
                            Text(
                                "Off: only through USB or ADB port forwarding. On: anyone on your network can try to log in.",
                                color = Color(0xFF8B949E), fontSize = (10 * uiScale).sp
                            )
                        }
                        Switch(checked = lan, onCheckedChange = { lan = it })
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !passwordTooShort, onClick = {
                    SshServerManager.saveAuthorizedKeys(context, keys)
                    SshServerManager.setLanAccess(context, lan)
                    if (removePassword) SshServerManager.setPassword(context, "")
                    else if (password.isNotEmpty()) SshServerManager.setPassword(context, password)
                    showDialog = false
                    if (enabled) apply(true)
                }) { Text("Save", color = Color(0xFF58A6FF)) }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text("Cancel", color = Color(0xFF8B949E)) }
            }
        )
    }
}
