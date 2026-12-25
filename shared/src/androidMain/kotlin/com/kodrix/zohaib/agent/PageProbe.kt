package com.kodrix.zohaib.agent

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

/** Loads a page out of sight and tells what a person with developer tools would see. */
@SuppressLint("SetJavaScriptEnabled")
suspend fun probePage(context: Context, url: String): String = withContext(Dispatchers.Main) {
    val problems = mutableListOf<String>()
    val console = mutableListOf<String>()
    val loaded = CompletableDeferred<Unit>()
    val web = WebView(context.applicationContext)
    try {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (console.size < 60) console.add("${m.messageLevel().name.lowercase()}: ${m.message().take(500)} (${m.sourceId().substringAfterLast('/')}:${m.lineNumber()})")
                return true
            }
        }
        web.webViewClient = object : WebViewClient() {
            // Stays where it was sent: a page may not lead this hidden browser to another site.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame && request.url.host != Uri.parse(url).host
            override fun onPageFinished(view: WebView, u: String) { loaded.complete(Unit) }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (problems.size < 30) problems.add("${request.method} ${request.url}: ${error.description}")
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (problems.size < 30) problems.add("${request.method} ${request.url}: HTTP ${response.statusCode}")
            }
        }
        web.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        web.layout(0, 0, 1080, 1920)
        web.loadUrl(url)
        val inTime = withTimeoutOrNull(45_000) { loaded.await(); true } ?: false
        delay(1_500) // scripts that run after the page is there
        suspend fun ask(script: String): String {
            val answer = CompletableDeferred<String?>()
            web.evaluateJavascript(script) { answer.complete(it) }
            val raw = withTimeoutOrNull(5_000) { answer.await() } ?: return ""
            return (try { agentJson.parseToJsonElement(raw) as? JsonPrimitive } catch (_: Exception) { null })?.textOrNull().orEmpty()
        }
        val title = ask("document.title")
        val text = ask("(document.body ? document.body.innerText : '').slice(0, 4000)")
        val size = ask("String(document.querySelectorAll('body *').length)")
        buildString {
            append(if (inTime) "Loaded $url\n" else "$url didn't finish loading within 45 seconds\n")
            append("Title: ${title.ifEmpty { "(none)" }}\nElements: $size\n")
            append(if (problems.isEmpty()) "No failed requests.\n" else "Failed requests:\n${problems.joinToString("\n")}\n")
            append(if (console.isEmpty()) "Nothing in the console.\n" else "Console:\n${console.joinToString("\n")}\n")
            append("Visible text:\n${text.ifBlank { "(none: the page looks empty)" }}")
        }
    } finally {
        web.stopLoading()
        web.destroy()
    }
}
