package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What works without installing anything from the Marketplace. */
private val BUILT_IN = listOf(
    "JavaScript, TypeScript" to "Run on the built-in Node.js",
    "HTML, CSS, JSON" to "Preview in the built-in browser",
    "Shell" to "Runs in the built-in terminal",
    "Git" to "In the terminal and in Source Control",
)

/** First-run screen: what already works, and where to add more. Nothing is downloaded from here. */
@Composable
fun WelcomeScreen(onOpenRuntimes: () -> Unit, onFinished: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.Background).systemBarsPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Text("Kodrix", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Text("These work right away:", color = Palette.Muted, fontSize = 15.sp)
            Spacer(Modifier.height(16.dp))
            BUILT_IN.forEach { (name, how) ->
                HorizontalDivider(color = Palette.Line)
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text(name, color = Palette.Text, fontSize = 15.sp, fontFamily = FontFamily.Monospace)
                    Text(how, color = Palette.Muted, fontSize = 13.sp)
                }
            }
            HorizontalDivider(color = Palette.Line)
            Spacer(Modifier.height(16.dp))
            Text(
                "Autocomplete for these languages is set up the first time you open such a file, which needs internet once. " +
                    "Python, C, C++, Rust, Go, PHP, Lua, Zig and others install from the Marketplace.",
                color = Palette.Muted, fontSize = 14.sp, lineHeight = 20.sp
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton("Start coding", onClick = onFinished)
                PlainButton("Add a language", onClick = onOpenRuntimes)
            }
        }
    }
}
