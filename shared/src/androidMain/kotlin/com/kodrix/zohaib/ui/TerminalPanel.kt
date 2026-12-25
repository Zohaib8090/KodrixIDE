package com.kodrix.zohaib.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodrix.zohaib.viewmodel.TerminalViewModel
import com.kodrix.zohaib.model.TerminalInstance

@Composable
fun TerminalTabContent(viewModel: TerminalViewModel) {
    val instances by viewModel.instances.collectAsState()
    val activeIndex by viewModel.activeInstanceIndex.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(40.dp).background(Palette.Background), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                instances.forEachIndexed { index, instance ->
                    val selected = activeIndex == index
                    Box(Modifier.height(40.dp).clickable { viewModel.switchTerminal(index) }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                        Text("sh ${instance.id}", color = if (selected) Palette.Text else Palette.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            PanelAction(Icons.Default.ContentCopy, "Copy output") { viewModel.copyTerminalLogs(activeIndex) }
            if (instances.size > 1) PanelAction(Icons.Default.Delete, "Close terminal") { viewModel.removeTerminal(activeIndex) }
            PanelAction(Icons.Default.Add, "New terminal") { viewModel.addNewTerminal() }
        }
        Box(modifier = Modifier.weight(1f)) {
            val instance = instances.getOrNull(activeIndex)
            if (instance == null) EmptyNote("Starting the terminal...") else TerminalComponent(viewModel, instance)
        }
        TerminalExtraKeys(viewModel)
    }
}

@Composable
fun TerminalExtraKeys(viewModel: TerminalViewModel) {
    val uiScale by viewModel.uiScale.collectAsState()
    val isCtrlActive by viewModel.isCtrlActive.collectAsState()
    val isAltActive by viewModel.isAltActive.collectAsState()

    val row1 = listOf("ESC", "/", "-", "HOME", "UP", "END", "PGUP")
    val row2 = listOf("TAB", "CTRL", "ALT", "LEFT", "DOWN", "RIGHT", "PGDN")

    Column(modifier = Modifier.fillMaxWidth().background(Palette.Panel).padding(horizontal = 2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            row1.forEach { key ->
                TerminalKeyButton(
                    text = key,
                    icon = if (key == "UP") Icons.Default.KeyboardArrowUp else null,
                    onClick = { viewModel.sendSpecialKey(key) },
                    uiScale = uiScale
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            row2.forEach { key ->
                val isActive = when (key) {
                    "CTRL" -> isCtrlActive
                    "ALT" -> isAltActive
                    else -> false
                }
                TerminalKeyButton(
                    text = key,
                    icon = when (key) {
                        "TAB" -> Icons.Default.KeyboardTab
                        "LEFT" -> Icons.Default.KeyboardArrowLeft
                        "DOWN" -> Icons.Default.KeyboardArrowDown
                        "RIGHT" -> Icons.Default.KeyboardArrowRight
                        else -> null
                    },
                    isActive = isActive,
                    onClick = {
                        when (key) {
                            "CTRL" -> viewModel.toggleCtrl()
                            "ALT" -> viewModel.toggleAlt()
                            else -> viewModel.sendSpecialKey(key)
                        }
                    },
                    uiScale = uiScale
                )
            }
        }
    }
}

@Composable
private fun RowScope.TerminalKeyButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    isActive: Boolean = false,
    onClick: () -> Unit,
    uiScale: Float
) {
    Box(
        modifier = Modifier
            .weight(1f)
            .height((38 * uiScale).dp)
            .clickable { onClick() }
            .background(if (isActive) Color(0xFF58A6FF).copy(alpha = 0.3f) else Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = text,
                tint = if (isActive) Color(0xFF58A6FF) else Color(0xFFC9D1D9),
                modifier = Modifier.size((18 * uiScale).dp)
            )
        } else {
            Text(
                text = text,
                color = if (isActive) Color(0xFF58A6FF) else Color(0xFFC9D1D9),
                fontSize = 12.sp,
                maxLines = 1,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}


@Composable
fun TerminalComponent(viewModel: TerminalViewModel, instance: TerminalInstance?) {
    if (instance == null) return
    val fontSize by viewModel.fontSize.collectAsState()
    // The view wants pixels; the setting is a size people know from other apps.
    val fontPixels = with(androidx.compose.ui.platform.LocalDensity.current) { fontSize.sp.toPx() }.toInt()

    androidx.compose.ui.viewinterop.AndroidView(
        factory = { context ->
            com.termux.view.TerminalView(context, null).apply {
                setTerminalViewClient(object : com.termux.view.TerminalViewClient {
                    override fun onScale(scale: Float): Float = scale
                    override fun onSingleTapUp(e: android.view.MotionEvent) {
                        requestFocus()
                        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                        imm.showSoftInput(this@apply, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
                    override fun shouldEnforceCharBasedInput(): Boolean = false
                    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
                    override fun isTerminalViewSelected(): Boolean = true
                    override fun copyModeChanged(copyMode: Boolean) {}
                    override fun onKeyDown(keyCode: Int, e: android.view.KeyEvent, session: com.termux.terminal.TerminalSession): Boolean = false
                    override fun onKeyUp(keyCode: Int, e: android.view.KeyEvent): Boolean = false
                    override fun onLongPress(event: android.view.MotionEvent): Boolean = false
                    override fun readControlKey(): Boolean = viewModel.isCtrlActive.value
                    override fun readAltKey(): Boolean = viewModel.isAltActive.value
                    override fun readShiftKey(): Boolean = false
                    override fun readFnKey(): Boolean = false
                    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: com.termux.terminal.TerminalSession): Boolean = false
                    override fun onEmulatorSet() {}
                    override fun logError(tag: String, message: String) {}
                    override fun logWarn(tag: String, message: String) {}
                    override fun logInfo(tag: String, message: String) {}
                    override fun logDebug(tag: String, message: String) {}
                    override fun logVerbose(tag: String, message: String) {}
                    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
                    override fun logStackTrace(tag: String, e: Exception) {}
                })
                
                isFocusable = true
                isFocusableInTouchMode = true
                setTextSize(fontPixels)
                attachSession(instance.session)
                
                // Bind this view to this instance for redraw updates
                instance.boundView = this
            }
        },
        update = { view ->
            // Rebind on every recompose so the correct instance always has the view
            if (instance.boundView != view) {
                // Clear old binding if any
                instance.boundView?.let { if (it == view) instance.boundView = null }
                instance.boundView = view
                view.attachSession(instance.session)
            }
            view.setTextSize(fontPixels)
        },
        modifier = Modifier.fillMaxSize().padding(start = 8.dp)
    )
}