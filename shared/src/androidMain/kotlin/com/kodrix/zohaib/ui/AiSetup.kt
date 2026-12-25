package com.kodrix.zohaib.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.agent.*
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which AI answers: services with a key, and the experimental use of a coding program with the user's own plan. */
@Composable
fun AiSetup(viewModel: TerminalViewModel, uiScale: Float, modifier: Modifier) {
    val setups by viewModel.aiServices.setups.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<ProviderSetup?>(null) }
    val scope = rememberCoroutineScope()

    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        if (setups.isNotEmpty()) {
            Header("CONNECTED", uiScale)
            setups.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.label, color = Color.White, fontSize = (13 * uiScale).sp)
                        Text(
                            (if (s.models.size == 1) "1 model" else "${s.models.size} models") + if (s.key.length > 8) ", key ends in ${s.key.takeLast(4)}" else "",
                            color = Quiet, fontSize = (11 * uiScale).sp,
                        )
                    }
                    TextAction("Remove", Red, uiScale) { removing = s }
                }
            }
        }

        Header("CONNECT WITH AN API KEY", uiScale)
        Note("You pay the service for what you use. The key is encrypted on this phone and goes only to that service.", uiScale)
        KnownProviders.all.forEach { p ->
            Row(Modifier.fillMaxWidth().clickable { open = if (open == p.id) null else p.id }.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.label, color = Color.White, fontSize = (13 * uiScale).sp)
                    if (p.hint.isNotEmpty()) Text(p.hint, color = Quiet, fontSize = (11 * uiScale).sp)
                }
                if (setups.any { it.id == p.id }) Text("Change key", color = Quiet, fontSize = (11 * uiScale).sp)
            }
            if (open == p.id) KeyForm(viewModel, p, uiScale) { open = null }
        }
        Row(Modifier.fillMaxWidth().clickable { open = if (open == "own") null else "own" }.padding(horizontal = 16.dp, vertical = 9.dp)) {
            Column {
                Text("Another service", color = Color.White, fontSize = (13 * uiScale).sp)
                Text("Any address that speaks the OpenAI or Anthropic format", color = Quiet, fontSize = (11 * uiScale).sp)
            }
        }
        if (open == "own") KeyForm(viewModel, null, uiScale) { open = null }

        Programs(viewModel, uiScale)
    }

    removing?.let { s ->
        Ask("Remove ${s.label}?", "Its key is deleted from this phone. Your chats stay.", "Remove", uiScale, { removing = null }) {
            scope.launch(Dispatchers.IO) { viewModel.aiServices.remove(s.id) }
            removing = null
        }
    }
}

@Composable
private fun Header(text: String, uiScale: Float) { Box(Modifier.padding(start = 4.dp, top = 16.dp)) { SectionTitle(text, uiScale) } }

@Composable
private fun Note(text: String, uiScale: Float, color: Color = Quiet) =
    Text(text, color = color, fontSize = (11 * uiScale).sp, lineHeight = (16 * uiScale).sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))

@Composable
private fun KeyForm(viewModel: TerminalViewModel, known: KnownProviders.Known?, uiScale: Float, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(ApiFormat.OPENAI) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (known == null) {
            Field(name, { name = it }, "Name", uiScale, Modifier.fillMaxWidth())
            Field(address, { address = it }, "https://example.com/v1", uiScale, Modifier.fillMaxWidth())
            Picker(format.label, Body, uiScale) { close ->
                ApiFormat.values().forEach { f -> DropdownMenuItem(text = { Text(f.label, color = Color.White, fontSize = (13 * uiScale).sp) }, onClick = { format = f; close() }) }
            }
        }
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(if (known == null) "API key, if it needs one" else "API key", color = Quiet, fontSize = (13 * uiScale).sp) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            textStyle = TextStyle(color = Color.White, fontSize = (13 * uiScale).sp),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Blue, unfocusedBorderColor = Line),
        )
        if (known == null) Field(model, { model = it }, "Model name, if it has no list", uiScale, Modifier.fillMaxWidth())
        error?.let { Text(it, color = Red, fontSize = (11 * uiScale).sp) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlatButton(if (busy) "Checking…" else "Connect", Color(0xFF238636), uiScale, enabled = !busy && (if (known != null) key.isNotBlank() else address.isNotBlank())) {
                busy = true
                error = null
                scope.launch {
                    try {
                        val setup = if (known != null) ProviderSetup(known.id, known.label, known.format, known.baseUrl, key)
                        else ProviderSetup(
                            "own-" + address.trim().trimEnd('/').hashCode().toUInt().toString(16), name.trim().ifEmpty { Uri.parse(address.trim()).host ?: "My service" },
                            format, address, key, listOf(model.trim()).filter { it.isNotEmpty() }.map { ModelInfo(it) },
                        )
                        withContext(Dispatchers.IO) { viewModel.aiServices.connect(setup) }
                        onDone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "It didn't work"
                    } finally {
                        busy = false
                    }
                }
            }
            if (known != null) TextAction("Get a key", Blue, uiScale) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(known.keyPage))) } }
        }
    }
}

@Composable
private fun Programs(viewModel: TerminalViewModel, uiScale: Float) {
    val enabled by viewModel.aiProgramsEnabled.collectAsState()
    Header("USE A PLAN YOU ALREADY PAY FOR", uiScale)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Coding programs", color = Color.White, fontSize = (13 * uiScale).sp)
            Text("Experimental. Runs another company's program on this phone, signed in to your own plan.", color = Quiet, fontSize = (11 * uiScale).sp, lineHeight = (16 * uiScale).sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = enabled, onCheckedChange = viewModel::setAiPrograms,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF238636), uncheckedThumbColor = Quiet, uncheckedTrackColor = Color(0xFF21262D)),
        )
    }
    if (!enabled) return
    val claude = viewModel.claudeCode
    val s by claude.state.collectAsState()
    var removing by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("Claude Code", color = Color.White, fontSize = (13 * uiScale).sp)
            Text(
                when {
                    !claude.isSupported -> "Needs a 64-bit phone"
                    s.version == null -> "Not installed. The download comes straight from Anthropic's npm package"
                    s.signedIn -> "${s.version}, signed in"
                    else -> "${s.version}, not signed in"
                },
                color = if (s.signedIn) Green else Quiet, fontSize = (11 * uiScale).sp,
            )
        }
        s.busy?.let {
            Note(if (s.progress > 0f && s.progress < 1f) "$it, ${(s.progress * 100).toInt()}%" else it, uiScale, Body)
            if (s.progress > 0f && s.progress < 1f) LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = Blue, trackColor = Line)
        }
        s.error?.let { Note(it, uiScale, Red) }
        if (s.signingIn) Note(if (s.pageOpen) "Finish the sign-in on the page that opened in your browser, then come back here." else "Opening the sign-in page…", uiScale, Body)
        if (claude.isSupported && s.busy == null) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                s.version == null -> FlatButton("Install SDK", Color(0xFF238636), uiScale) { claude.install() }
                s.signingIn -> TextAction("Cancel", Color.White, uiScale) { claude.cancelSignIn() }
                else -> {
                    if (!s.signedIn) FlatButton("Sign in", Color(0xFF238636), uiScale) { claude.signIn() }
                    s.update?.let { v -> TextAction("Update to $v", Blue, uiScale) { claude.install() } }
                    if (s.signedIn) TextAction("Sign out", Color.White, uiScale) { claude.signOut() }
                    TextAction("Remove", Red, uiScale) { removing = true }
                }
            }
        }
    }
    if (removing) Ask("Remove Claude Code?", "The program is deleted from this phone. You can install it again.", "Remove", uiScale, { removing = false }) { claude.remove(); removing = false }
}
