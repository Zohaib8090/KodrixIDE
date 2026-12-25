package com.kodrix.zohaib.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.files.ProjectFiles
import com.kodrix.zohaib.git.GitClient
import com.kodrix.zohaib.git.GitHubAccount
import com.kodrix.zohaib.viewmodel.TerminalViewModel

/** Asks for a file, folder or branch name, and says what is wrong with it while typing. */
@Composable
fun NameDialog(
    title: String,
    confirm: String,
    initialValue: String = "",
    hint: String = "name",
    check: (String) -> String? = ProjectFiles::problemWithName,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialValue) }
    val problem = if (name.isBlank()) null else check(name.trim())
    val ready = name.isNotBlank() && problem == null
    KodrixDialog(title, confirm, confirmEnabled = ready, onConfirm = { onConfirm(name.trim()) }, onDismiss = onDismiss) {
        PanelField(name, { name = it }, hint, onDone = { if (ready) onConfirm(name.trim()) })
        if (problem != null) Text(problem, color = Palette.Red, fontSize = 12.sp)
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    KodrixDialog(title, confirm, onConfirm, onDismiss, danger = true) {
        Text(text, color = Palette.Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

/** [onClone] returns what is wrong, or null once the clone has started. */
@Composable
fun CloneDialog(signedIn: Boolean, onClone: (url: String, name: String, user: String, token: String) -> String?, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var withLogin by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    KodrixDialog(
        "Clone a repository", "Clone", confirmEnabled = url.isNotBlank(), onDismiss = onDismiss,
        onConfirm = { problem = onClone(url, name, user, token); if (problem == null) onDismiss() }
    ) {
        PanelField(url, { url = it; problem = null }, "https://github.com/user/repo")
        PanelField(name, { name = it; problem = null }, GitClient.nameOf(url).ifEmpty { "folder name" })
        if (withLogin) {
            PanelField(user, { user = it }, "user name")
            PanelField(token, { token = it }, "access token", secret = true)
        } else {
            Text(
                if (signedIn) "Private GitHub repositories use the account you are signed in with."
                else "For private GitHub repositories, sign in under Source Control first.",
                color = Palette.Muted, fontSize = 12.sp, lineHeight = 17.sp
            )
            TextButton(onClick = { withLogin = true }) { Text("Use a different login", color = Palette.Accent, fontSize = 13.sp) }
        }
        problem?.let { Text(it, color = Palette.Red, fontSize = 13.sp) }
    }
}

@Composable
fun SignInDialog(viewModel: TerminalViewModel) {
    val signIn by viewModel.signIn.collectAsState()
    var useToken by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    val state = signIn
    if (state == null) {
        if (useToken || token.isNotEmpty()) { useToken = false; token = "" }
        return
    }
    val cancel = { viewModel.cancelSignIn() }
    if (useToken) {
        KodrixDialog(
            "Sign in with a token", "Sign in", confirmEnabled = token.isNotBlank() && state !is GitHubAccount.SignIn.Starting,
            onConfirm = { viewModel.loginWithToken(token) }, onDismiss = cancel
        ) {
            Text(
                "Create one on github.com under Settings > Developer settings > Personal access tokens, with access to your repositories.",
                color = Palette.Muted, fontSize = 13.sp, lineHeight = 18.sp
            )
            PanelField(token, { token = it }, "github_pat_...", secret = true)
            if (state is GitHubAccount.SignIn.Failed) Text(state.reason, color = Palette.Red, fontSize = 13.sp)
        }
        return
    }
    val tokenButton: @Composable () -> Unit = {
        TextButton(onClick = { useToken = true }) { Text("Use a token", color = Palette.Muted) }
    }
    when (state) {
        is GitHubAccount.SignIn.Starting -> KodrixDialog("Sign in to GitHub", "Open GitHub", {}, cancel, confirmEnabled = false, extra = tokenButton) {
            CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Accent, strokeWidth = 2.dp)
        }
        is GitHubAccount.SignIn.EnterCode -> KodrixDialog(
            "Sign in to GitHub", "Copy and open GitHub", onConfirm = { viewModel.openSignInPage(state.code, state.address) },
            onDismiss = cancel, extra = tokenButton
        ) {
            Text("Enter this code on GitHub, then come back here:", color = Palette.Muted, fontSize = 14.sp)
            Text(state.code, color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        is GitHubAccount.SignIn.Failed -> KodrixDialog("Sign in to GitHub", "Try again", { viewModel.loginGithub() }, cancel, extra = tokenButton) {
            Text(state.reason, color = Palette.Text, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
fun UnsavedDialog(viewModel: TerminalViewModel) {
    val tab by viewModel.tabToClose.collectAsState()
    tab?.let {
        KodrixDialog(
            "Save ${it.file.name}?", "Save", onConfirm = { viewModel.answerCloseTab(true) }, onDismiss = { viewModel.answerCloseTab(null) },
            extra = { TextButton(onClick = { viewModel.answerCloseTab(false) }) { Text("Don't save", color = Palette.Red) } }
        ) { Text("It has changes that are not saved yet.", color = Palette.Muted, fontSize = 14.sp) }
    }
}

@Composable
fun ThirdPartyServicesDialog(onAccept: () -> Unit) {
    KodrixDialog("What Kodrix connects to", "Got it", onConfirm = onAccept, onDismiss = onAccept, dismiss = "Close") {
        Service("GitHub", "Signing in, cloning and pushing, and checking for new versions of Kodrix.")
        Service("AI services you add", "Get your messages and the project files the AI reads, under your own account with them.")
        Service("bore.pub", "Makes a local port reachable from outside while you forward it.")
        Service("npm and Termux", "Packages, languages and tools you install.")
        Service("Firebase", "Usage numbers, your phone model and crash reports.")
        Text("Your code stays on this device unless you push it, share it or ask the AI about it.", color = Palette.Muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun Service(name: String, use: String) {
    androidx.compose.foundation.layout.Column {
        Text(name, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(use, color = Palette.Muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}
