package com.kodrix.zohaib.editor

enum class TokenType { KEYWORD, STRING, COMMENT, NUMBER, FUNCTION, TAG, ATTRIBUTE, PROPERTY, HEADING, EMPHASIS, LINK }

data class Token(val start: Int, val end: Int, val type: TokenType)

/** What a language looks like, as far as colouring needs to know. */
class Syntax(
    val keywords: Set<String> = emptySet(),
    val lineComments: List<String> = emptyList(),
    val blockComment: Pair<String, String>? = null,
    /** Longest first, so `"""` is tried before `"`. */
    val quotes: List<String> = listOf("\"", "'"),
    /** Quotes whose text may run over several lines. */
    val multiline: Set<String> = emptySet(),
    val ignoreCase: Boolean = false,
    /** A word followed by a colon is a key: JSON, YAML, CSS. */
    val keys: Boolean = false,
    /** Characters besides letters, digits and _ that belong to a word. */
    val wordExtras: String = "",
    val functions: Boolean = true,
)

/**
 * Splits code into coloured pieces in one pass, so a `//` inside a string is text and a quote
 * inside a comment stays a comment.
 */
object Tokenizer {
    fun tokens(text: String, extension: String): List<Token> = when (val ext = extension.lowercase()) {
        "md", "markdown" -> markdown(text)
        "html", "htm", "xml", "svg", "vue", "svelte" -> markup(text, embeds = ext != "xml" && ext != "svg")
        else -> syntaxFor(ext)?.let { code(text, it) }.orEmpty()
    }

    fun syntaxFor(extension: String): Syntax? = when (extension.lowercase()) {
        "kt", "kts" -> KOTLIN
        "java" -> JAVA
        "js", "jsx", "mjs", "cjs", "ts", "tsx", "mts", "cts" -> JAVASCRIPT
        "json", "jsonc" -> JSON
        "c", "h", "cpp", "cc", "cxx", "hpp", "hh" -> CPP
        "cs" -> CSHARP
        "py", "pyw" -> PYTHON
        "rs" -> RUST
        "go" -> GO
        "php" -> PHP
        "rb" -> RUBY
        "lua" -> LUA
        "swift" -> SWIFT
        "dart" -> DART
        "sh", "bash", "zsh" -> SHELL
        "css", "scss", "less" -> CSS
        "yml", "yaml" -> YAML
        "toml", "ini", "properties", "conf", "env" -> TOML
        "sql" -> SQL
        "gradle", "groovy" -> JAVA
        "zig" -> ZIG
        else -> null
    }

    fun code(text: String, syntax: Syntax, from: Int = 0, to: Int = text.length): List<Token> {
        val tokens = ArrayList<Token>()
        var i = from
        while (i < to) {
            val c = text[i]
            val comment = syntax.lineComments.firstOrNull { text.startsWith(it, i) && startsComment(text, i, it, from) }
            if (comment != null) {
                val end = text.indexOf('\n', i).let { if (it == -1 || it > to) to else it }
                tokens += Token(i, end, TokenType.COMMENT)
                i = end
                continue
            }
            val block = syntax.blockComment
            if (block != null && text.startsWith(block.first, i)) {
                val end = text.indexOf(block.second, i + block.first.length).let { if (it == -1) to else minOf(it + block.second.length, to) }
                tokens += Token(i, end, TokenType.COMMENT)
                i = end
                continue
            }
            val quote = syntax.quotes.firstOrNull { text.startsWith(it, i) }
            if (quote != null) {
                val end = stringEnd(text, i + quote.length, quote, quote in syntax.multiline, to)
                val isKey = syntax.keys && nextVisible(text, end, to) == ':'
                tokens += Token(i, end, if (isKey) TokenType.PROPERTY else TokenType.STRING)
                i = end
                continue
            }
            if (c.isDigit()) {
                var end = i + 1
                while (end < to && (text[end].isLetterOrDigit() || text[end] == '.' && end + 1 < to && text[end + 1].isDigit() || text[end] == '_')) end++
                tokens += Token(i, end, TokenType.NUMBER)
                i = end
                continue
            }
            if (isWordStart(c, syntax)) {
                var end = i + 1
                while (end < to && (text[end].isLetterOrDigit() || text[end] == '_' || text[end] in syntax.wordExtras)) end++
                val word = text.substring(i, end)
                val type = when {
                    (if (syntax.ignoreCase) word.lowercase() else word) in syntax.keywords -> TokenType.KEYWORD
                    syntax.keys && nextVisible(text, end, to) == ':' -> TokenType.PROPERTY
                    syntax.functions && end < to && text[end] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (type != null) tokens += Token(i, end, type)
                i = end
                continue
            }
            i++
        }
        return tokens
    }

    private fun isWordStart(c: Char, syntax: Syntax) = c.isLetter() || c == '_' || c in syntax.wordExtras

    /** In shell and YAML a # in the middle of a word is just a character. */
    private fun startsComment(text: String, at: Int, marker: String, from: Int) =
        marker != "#" || at == from || text[at - 1].isWhitespace() || text[at - 1] in ";(){}[],"

    private fun nextVisible(text: String, from: Int, to: Int): Char? {
        var i = from
        while (i < to && (text[i] == ' ' || text[i] == '\t')) i++
        return if (i < to) text[i] else null
    }

    private fun stringEnd(text: String, from: Int, quote: String, multiline: Boolean, to: Int): Int {
        var i = from
        while (i < to) {
            when {
                text[i] == '\\' && quote.length == 1 -> i += 2
                text.startsWith(quote, i) -> return minOf(i + quote.length, to)
                text[i] == '\n' && !multiline -> return i
                else -> i++
            }
        }
        return to
    }

    private fun markup(text: String, embeds: Boolean): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '<') { i++; continue }
            if (text.startsWith("<!--", i)) {
                val end = text.indexOf("-->", i).let { if (it == -1) text.length else it + 3 }
                tokens += Token(i, end, TokenType.COMMENT)
                i = end
                continue
            }
            var at = i + 1
            if (at < text.length && text[at] in "/!?") at++
            if (at >= text.length || !text[at].isLetter()) { i++; continue }
            var nameEnd = at
            while (nameEnd < text.length && (text[nameEnd].isLetterOrDigit() || text[nameEnd] in "-:._")) nameEnd++
            tokens += Token(at, nameEnd, TokenType.TAG)
            val name = text.substring(at, nameEnd).lowercase()
            val closing = text[i + 1] == '/'

            at = nameEnd
            while (at < text.length && text[at] != '>') {
                val c = text[at]
                when {
                    c == '"' || c == '\'' -> {
                        val end = stringEnd(text, at + 1, c.toString(), true, text.length)
                        tokens += Token(at, end, TokenType.STRING)
                        at = end
                    }
                    c.isLetter() || c in "@:_" -> {
                        var end = at + 1
                        while (end < text.length && (text[end].isLetterOrDigit() || text[end] in "-:._@")) end++
                        tokens += Token(at, end, TokenType.ATTRIBUTE)
                        at = end
                    }
                    c == '<' -> break // an unfinished tag while typing must not swallow the next one
                    else -> at++
                }
            }
            if (at < text.length && text[at] == '>') at++
            if (embeds && !closing && (name == "script" || name == "style")) {
                val end = text.indexOf("</$name", at, ignoreCase = true).let { if (it == -1) text.length else it }
                tokens += code(text, if (name == "script") JAVASCRIPT else CSS, at, end)
                at = end
            }
            i = at
        }
        return tokens
    }

    private val INLINE = Regex("(`[^`\\n]+`)|(\\*\\*[^*\\n]+\\*\\*|__[^_\\n]+__)|(!?\\[[^\\]\\n]*\\]\\([^)\\n]*\\))")

    private fun markdown(text: String): List<Token> {
        val tokens = ArrayList<Token>()
        var start = 0
        var fence: String? = null
        while (start <= text.length) {
            val end = text.indexOf('\n', start).let { if (it == -1) text.length else it }
            val line = text.substring(start, end)
            val trimmed = line.trimStart()
            val marker = if (trimmed.startsWith("```")) "```" else if (trimmed.startsWith("~~~")) "~~~" else null
            when {
                fence != null -> {
                    tokens += Token(start, end, TokenType.STRING)
                    if (marker == fence) fence = null
                }
                marker != null -> {
                    fence = marker
                    tokens += Token(start, end, TokenType.STRING)
                }
                Regex("^#{1,6}\\s").containsMatchIn(line) -> tokens += Token(start, end, TokenType.HEADING)
                trimmed.startsWith(">") -> tokens += Token(start, end, TokenType.COMMENT)
                else -> {
                    val bullet = Regex("^\\s*(?:[-*+]|\\d+\\.)(?=\\s)").find(line)
                    if (bullet != null) tokens += Token(start + bullet.range.first, start + bullet.range.last + 1, TokenType.KEYWORD)
                    INLINE.findAll(line).forEach {
                        val type = when {
                            it.groups[1] != null -> TokenType.STRING
                            it.groups[2] != null -> TokenType.EMPHASIS
                            else -> TokenType.LINK
                        }
                        tokens += Token(start + it.range.first, start + it.range.last + 1, type)
                    }
                }
            }
            start = end + 1
        }
        return tokens.filter { it.start < it.end }
    }

    private fun words(text: String) = text.trim().split(Regex("\\s+")).toSet()
    private val SLASHES = listOf("//")
    private val STARS = "/*" to "*/"

    private val KOTLIN = Syntax(
        words("package import class interface fun val var if else for while do when is in as return try catch finally throw object companion private public protected internal override data sealed enum typealias this super null true false open abstract suspend inline lateinit by init constructor const vararg break continue where operator infix"),
        SLASHES, STARS, listOf("\"\"\"", "\"", "'"), setOf("\"\"\"")
    )
    private val JAVA = Syntax(
        words("package import class interface enum record extends implements public private protected static final abstract void int long short byte char float double boolean if else for while do switch case default break continue return try catch finally throw throws new this super null true false instanceof synchronized volatile transient native var def"),
        SLASHES, STARS, listOf("\"\"\"", "\"", "'"), setOf("\"\"\"")
    )
    private val JAVASCRIPT = Syntax(
        words("import from export default class extends function const let var if else for of in while do switch case break continue return try catch finally throw new this super null true false undefined async await yield static typeof instanceof delete void interface type enum implements private public protected readonly as declare namespace abstract keyof"),
        SLASHES, STARS, listOf("\"", "'", "`"), setOf("`"), wordExtras = "$"
    )
    private val JSON = Syntax(words("true false null"), SLASHES, STARS, listOf("\""), keys = true, functions = false)
    private val CPP = Syntax(
        words("auto break case char const continue default do double else enum extern float for goto if inline int long register return short signed sizeof static struct switch typedef union unsigned void volatile while class namespace template typename public private protected virtual override final new delete this true false nullptr NULL bool catch throw try using operator friend explicit constexpr noexcept decltype static_cast dynamic_cast reinterpret_cast const_cast #include #define #ifdef #ifndef #if #else #elif #endif #pragma #undef"),
        SLASHES, STARS, wordExtras = "#"
    )
    private val CSHARP = Syntax(
        words("using namespace class interface struct enum record public private protected internal static readonly const void int long short byte char float double decimal bool string object var if else for foreach in while do switch case default break continue return try catch finally throw new this base null true false is as async await override virtual abstract sealed get set params ref out where yield"),
        SLASHES, STARS
    )
    private val PYTHON = Syntax(
        words("False None True and as assert async await break class continue def del elif else except finally for from global if import in is lambda match nonlocal not or pass raise return self try while with yield"),
        listOf("#"), null, listOf("\"\"\"", "'''", "\"", "'"), setOf("\"\"\"", "'''")
    )
    private val RUST = Syntax(
        words("as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while"),
        SLASHES, STARS, listOf("\""), setOf("\"") // ' also marks lifetimes
    )
    private val GO = Syntax(
        words("break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var true false nil iota"),
        SLASHES, STARS, listOf("\"", "'", "`"), setOf("`")
    )
    private val PHP = Syntax(
        words("abstract and array as break case catch class clone const continue declare default do echo else elseif extends final finally fn for foreach function global if implements include include_once instanceof interface isset match namespace new null or private protected public readonly require require_once return static switch throw trait true false try use var while yield"),
        listOf("//", "#"), STARS, multiline = setOf("\"", "'"), wordExtras = "$"
    )
    private val RUBY = Syntax(
        words("alias and begin break case class def defined? do else elsif end ensure false for if in module next nil not or redo rescue retry return self super then true undef unless until when while yield require attr_accessor attr_reader puts"),
        listOf("#"), multiline = setOf("\"", "'")
    )
    private val LUA = Syntax(
        words("and break do else elseif end false for function goto if in local nil not or repeat return then true until while"),
        listOf("--"), "--[[" to "]]"
    )
    private val SWIFT = Syntax(
        words("import class struct enum protocol extension func var let if else for in while repeat switch case default break continue return guard defer do try catch throw throws async await init deinit self Self super nil true false private public internal fileprivate open static final override mutating where as is some any"),
        SLASHES, STARS, listOf("\"\"\"", "\""), setOf("\"\"\"")
    )
    private val DART = Syntax(
        words("import export library part class extends implements with mixin enum abstract static final const var void int double bool String dynamic if else for in while do switch case default break continue return try catch finally throw rethrow new this super null true false async await yield late required get set factory as is"),
        SLASHES, STARS, listOf("'''", "\"\"\"", "\"", "'"), setOf("'''", "\"\"\"")
    )
    private val SHELL = Syntax(
        words("if then else elif fi for in do done while until case esac function return exit export local readonly set unset shift source echo cd true false"),
        listOf("#"), multiline = setOf("\"", "'"), functions = false, wordExtras = "-"
    )
    private val CSS = Syntax(
        emptySet(), listOf(), STARS, keys = true, wordExtras = "-@", functions = true
    )
    private val YAML = Syntax(words("true false null yes no on off"), listOf("#"), keys = true, functions = false, wordExtras = "-./")
    private val TOML = Syntax(words("true false"), listOf("#", ";"), null, listOf("\"\"\"", "\"", "'"), setOf("\"\"\""), functions = false, wordExtras = "-")
    private val SQL = Syntax(
        words("select from where insert into values update set delete create table drop alter add column primary key foreign references not null unique default index view join left right inner outer full on as and or in is like between order by group having limit offset union all distinct case when then else end begin commit rollback exists if int integer text varchar boolean real date timestamp"),
        listOf("--"), STARS, multiline = setOf("'"), ignoreCase = true
    )
    private val ZIG = Syntax(
        words("const var fn pub return if else for while switch break continue defer errdefer try catch orelse struct enum union error comptime inline export extern test and or true false null undefined usingnamespace async await suspend resume"),
        SLASHES, functions = true, wordExtras = "@"
    )
}
