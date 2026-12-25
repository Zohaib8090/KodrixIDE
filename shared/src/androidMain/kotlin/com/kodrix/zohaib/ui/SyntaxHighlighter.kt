package com.kodrix.zohaib.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import com.kodrix.zohaib.editor.TokenType
import com.kodrix.zohaib.editor.Tokenizer
import com.kodrix.zohaib.lsp.Diagnostic
import com.kodrix.zohaib.lsp.TextPositions

private val TOKEN_STYLES = mapOf(
    TokenType.KEYWORD to SpanStyle(color = Color(0xFFFF7B72)),
    TokenType.STRING to SpanStyle(color = Color(0xFFA5D6FF)),
    TokenType.COMMENT to SpanStyle(color = Color(0xFF8B949E)),
    TokenType.NUMBER to SpanStyle(color = Color(0xFF79C0FF)),
    TokenType.FUNCTION to SpanStyle(color = Color(0xFFD2A8FF)),
    TokenType.TAG to SpanStyle(color = Color(0xFF7EE787)),
    TokenType.ATTRIBUTE to SpanStyle(color = Color(0xFF79C0FF)),
    TokenType.PROPERTY to SpanStyle(color = Color(0xFF79C0FF)),
    TokenType.HEADING to SpanStyle(color = Color(0xFF58A6FF), fontWeight = FontWeight.Bold),
    TokenType.EMPHASIS to SpanStyle(color = Color(0xFFE6EDF3), fontWeight = FontWeight.Bold),
    TokenType.LINK to SpanStyle(color = Color(0xFF58A6FF)),
)

/** Colouring a very long file on every key press would make typing slow. */
private const val MAX_COLOURED_LENGTH = 200_000

/** Colours code and underlines the problems a language server reported. */
class SyntaxVisualTransformation(
    private val extension: String,
    private val diagnostics: List<Diagnostic>
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val code = text.text
        val builder = AnnotatedString.Builder(code)
        if (code.length <= MAX_COLOURED_LENGTH) {
            Tokenizer.tokens(code, extension).forEach { builder.addStyle(TOKEN_STYLES.getValue(it.type), it.start, it.end) }
        }
        if (diagnostics.isNotEmpty()) {
            val positions = TextPositions(code)
            for (problem in diagnostics) {
                val start = positions.offsetAt(problem.range.start.line, problem.range.start.character)
                // A problem at a single spot still needs one character to underline.
                val end = positions.offsetAt(problem.range.end.line, problem.range.end.character).coerceAtLeast(start + 1).coerceAtMost(code.length)
                if (start >= end) continue
                builder.addStyle(SpanStyle(color = problemColor(problem.severity), textDecoration = TextDecoration.Underline), start, end)
            }
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}

/** 1 is an error, 2 a warning, the rest are hints. */
fun problemColor(severity: Int?): Color = when (severity ?: 1) {
    1 -> Color(0xFFF85149)
    2 -> Color(0xFFD29922)
    else -> Color(0xFF8B949E)
}
