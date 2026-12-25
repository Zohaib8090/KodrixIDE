package com.kodrix.zohaib.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The colours every panel shares. */
object Palette {
    val Background = Color(0xFF0D1117)
    val Panel = Color(0xFF161B22)
    val Raised = Color(0xFF21262D)
    val Line = Color(0xFF30363D)
    val Text = Color(0xFFE6EDF3)
    val Muted = Color(0xFF8B949E)
    val Accent = Color(0xFF58A6FF)
    val Green = Color(0xFF238636)
    val GreenText = Color(0xFF3FB950)
    val Red = Color(0xFFF85149)
    val Yellow = Color(0xFFD29922)
}

/** The top of every side panel: its name, then what it can do. */
@Composable
fun PanelHeader(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().height(44.dp).background(Palette.Panel).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title.uppercase(), color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        actions()
    }
    HorizontalDivider(color = Palette.Line)
}

@Composable
fun PanelAction(icon: ImageVector, description: String, tint: Color = Palette.Muted, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp)) {
        Icon(icon, description, tint = if (enabled) tint else Palette.Line, modifier = Modifier.size(20.dp))
    }
}

/** What an empty panel says, with the one thing to do about it. */
@Composable
fun EmptyNote(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(text, color = Palette.Muted, fontSize = 13.sp, lineHeight = 18.sp)
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            PlainButton(action, onClick = onAction)
        }
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 36.dp),
        shape = RoundedCornerShape(6.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Green, contentColor = Color.White,
            disabledContainerColor = Palette.Raised, disabledContentColor = Palette.Muted
        )
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
fun PlainButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 36.dp),
        shape = RoundedCornerShape(6.dp), border = BorderStroke(1.dp, Palette.Line),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.Text, containerColor = Palette.Raised, disabledContentColor = Palette.Muted)
    ) { Text(text, fontSize = 13.sp, maxLines = 1) }
}

@Composable
fun PanelField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Ascii,
    onDone: (() -> Unit)? = null,
) {
    BasicTextField(
        value = value, onValueChange = onValueChange, singleLine = singleLine,
        modifier = modifier.fillMaxWidth().background(Palette.Background, RoundedCornerShape(6.dp))
            .border(1.dp, Palette.Line, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
        textStyle = TextStyle(color = Palette.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
        cursorBrush = SolidColor(Palette.Accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            autoCorrect = false,
            keyboardType = if (secret) KeyboardType.Password else keyboardType,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        decorationBox = { inner ->
            Box(contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
                if (value.isEmpty()) Text(hint, color = Color(0xFF6E7681), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        }
    )
}

@Composable
fun KodrixDialog(
    title: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismiss: String = "Cancel",
    confirmEnabled: Boolean = true,
    danger: Boolean = false,
    extra: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Panel,
        shape = RoundedCornerShape(10.dp),
        title = { Text(title, color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(confirm, color = if (!confirmEnabled) Palette.Muted else if (danger) Palette.Red else Palette.Accent)
            }
        },
        dismissButton = {
            Row {
                extra?.invoke()
                TextButton(onClick = onDismiss) { Text(dismiss, color = Palette.Muted) }
            }
        }
    )
}
