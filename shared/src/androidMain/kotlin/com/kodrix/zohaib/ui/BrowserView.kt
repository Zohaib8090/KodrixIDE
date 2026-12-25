package com.kodrix.zohaib.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.kodrix.zohaib.viewmodel.TerminalViewModel

private const val DESKTOP_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

/** Loads the page inspector the first time it is asked for, so pages run untouched until then. */
private const val OPEN_INSPECTOR = """
(function () {
  if (window.eruda) { eruda.show(); return; }
  var script = document.createElement('script');
  script.src = 'https://cdn.jsdelivr.net/npm/eruda@3';
  script.onload = function () { eruda.init(); eruda.show(); };
  script.onerror = function () { console.error('The page inspector needs internet the first time'); };
  document.body.appendChild(script);
})();
"""

private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")

/** What to load for what was typed: this device's own servers speak http, everything else https. */
internal fun addressToLoad(typed: String): String {
    val text = typed.trim()
    if (text.isEmpty() || SCHEME.matches(text) || text.startsWith("about:")) return text
    if (text.all { it.isDigit() }) return "http://localhost:$text"
    val host = text.substringBefore('/').substringBefore(':')
    val local = host == "localhost" || host.matches(Regex("[0-9.]+"))
    return (if (local) "http://" else "https://") + text
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserView(viewModel: TerminalViewModel) {
    val wanted by viewModel.browserUrl.collectAsState()
    var address by remember { mutableStateOf(wanted) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var desktop by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    /** The first page to load; there is no web view before that. */
    var page by remember { mutableStateOf(wanted) }
    var menu by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current

    var pickFiles by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        pickFiles?.onReceiveValue(uris.toTypedArray())
        pickFiles = null
    }

    // Asked for only when a page wants the camera or microphone.
    var pageRequest by remember { mutableStateOf<PermissionRequest?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pageRequest?.let { request -> answer(context, request) }
        pageRequest = null
    }

    LaunchedEffect(wanted) {
        if (wanted.isEmpty()) return@LaunchedEffect
        address = wanted
        if (webView == null) page = wanted else if (webView?.url != wanted) webView?.loadUrl(wanted)
    }

    Column(Modifier.fillMaxSize().background(Palette.Background)) {
        Row(Modifier.fillMaxWidth().height(44.dp).background(Palette.Panel), verticalAlignment = Alignment.CenterVertically) {
            PanelAction(Icons.Default.ArrowBack, "Back") { webView?.goBack() }
            BasicTextField(
                value = address, onValueChange = { address = it }, singleLine = true,
                modifier = Modifier.weight(1f).background(Palette.Background, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
                textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(Palette.Accent),
                keyboardOptions = KeyboardOptions(autoCorrect = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    // Dropping the focus here would hand a real keyboard's Enter to the first button of the app.
                    keyboard?.hide()
                    val url = addressToLoad(address)
                    if (webView == null) page = url else webView?.loadUrl(url)
                }),
                decorationBox = { inner ->
                    if (address.isEmpty()) Text("Address or port", color = Palette.Muted, fontSize = 13.sp)
                    inner()
                }
            )
            PanelAction(Icons.Default.Refresh, "Reload") { webView?.reload() }
            Box {
                PanelAction(Icons.Default.MoreVert, "Browser options") { menu = true }
                DropdownMenu(menu, { menu = false }, Modifier.background(Palette.Panel)) {
                    MenuRow("Forward", Icons.Default.ArrowForward) { menu = false; webView?.goForward() }
                    MenuRow(if (desktop) "Mobile site" else "Desktop site", if (desktop) Icons.Default.Smartphone else Icons.Default.DesktopWindows) {
                        menu = false
                        desktop = !desktop
                        webView?.let {
                            it.settings.userAgentString = if (desktop) DESKTOP_AGENT else WebSettings.getDefaultUserAgent(context)
                            it.reload()
                        }
                    }
                    MenuRow("Inspect page", Icons.Default.Code) { menu = false; webView?.evaluateJavascript(OPEN_INSPECTOR, null) }
                    MenuRow("Show console", Icons.Default.Terminal) { menu = false; viewModel.showBottomTab(TerminalViewModel.BottomTab.CONSOLE) }
                    MenuRow("Open in another browser", Icons.Default.OpenInNew) { menu = false; viewModel.openExternalBrowser(addressToLoad(address)) }
                }
            }
            PanelAction(Icons.Default.Close, "Close browser") { viewModel.closeBrowser() }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Palette.Accent, trackColor = Palette.Line)
        else HorizontalDivider(thickness = 2.dp, color = Palette.Panel)

        if (page.isEmpty()) {
            EmptyNote("Type a web address, or just a port number for a server running in the terminal.")
        } else {
            AndroidView(
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        webView = this
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            // Pages come from the network here; HTML files have their own preview.
                            allowFileAccess = false
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        WebView.setWebContentsDebuggingEnabled(viewContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (request.url.scheme in setOf("http", "https", "about", "data", "blob")) return false
                                viewModel.addConsoleLine(2, "Blocked a link to ${request.url.scheme}:")
                                return true
                            }

                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                loading = true
                                address = url
                            }

                            override fun onPageFinished(view: WebView, url: String) { loading = false }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                viewModel.addConsoleLine(1, "${request.url}: ${error.description}")
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                val level = when (message.messageLevel()) {
                                    ConsoleMessage.MessageLevel.ERROR -> 1
                                    ConsoleMessage.MessageLevel.WARNING -> 2
                                    else -> 3
                                }
                                val source = message.sourceId()?.substringAfterLast('/').orEmpty()
                                viewModel.addConsoleLine(level, message.message() + if (level == 1 && source.isNotEmpty()) "  ($source:${message.lineNumber()})" else "")
                                return true
                            }

                            override fun onPermissionRequest(request: PermissionRequest) {
                                val missing = request.resources.mapNotNull(::androidPermission).filterNot { allowed(context, it) }
                                if (missing.isEmpty()) answer(context, request) else {
                                    pageRequest?.deny()
                                    pageRequest = request
                                    permissions.launch(missing.toTypedArray())
                                }
                            }

                            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                                pickFiles?.onReceiveValue(null)
                                pickFiles = callback
                                filePicker.launch("*/*")
                                return true
                            }
                        }
                        loadUrl(page)
                    }
                },
                onRelease = {
                    webView = null
                    it.stopLoading()
                    it.destroy()
                },
                // A web view draws outside its place while it loads.
                modifier = Modifier.fillMaxSize().clipToBounds()
            )
        }
    }
}

private fun androidPermission(resource: String) = when (resource) {
    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
    else -> null
}

private fun allowed(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** Gives the page the camera or microphone only where Android gave it to Kodrix. */
private fun answer(context: Context, request: PermissionRequest) {
    val granted = request.resources.filter { resource -> androidPermission(resource)?.let { allowed(context, it) } ?: false }
    if (granted.isEmpty()) request.deny() else request.grant(granted.toTypedArray())
}
