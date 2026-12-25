package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonObject

/** How much the agent does without asking. Each session has its own, and a new session starts with [ASK]. */
enum class AgentMode(val label: String, val explanation: String) {
    ASK("Ask every time", "Every edit and command waits for you"),
    EDIT("Edit automatically", "Edits project files and runs the project's own checks. Asks before other commands and deletes"),
    FULL("Bypass permissions", "Never asks. It can delete files, install packages and send data without telling you first"),
}

sealed class Decision {
    object Allow : Decision()
    data class Ask(val reason: String) : Decision()
}

/**
 * Decides what needs the user's yes. The idea of the modes and the list of risky commands come from
 * Zohara Agent's policy.rs. The reason that goes with a question says what is special about the step.
 */
class AgentPolicy {
    private val allowed = HashSet<String>()

    /** The user chose "Always" for this command in the current chat. */
    fun remember(command: String) { allowed.add(normalize(command)) }
    fun forgetAll() = allowed.clear()

    /** [checks] are the test, lint and build commands found in the project; editing automatically includes running them. */
    fun decide(mode: AgentMode, tool: Tool, args: JsonObject, checks: Collection<String> = emptyList()): Decision {
        // Another project is always the user's to open, whatever the mode.
        if (tool.kind == ToolKind.GRANT) return Decision.Ask(tool.reason(args) ?: "it reaches beyond this project")
        if (mode == AgentMode.FULL) return Decision.Allow
        return when (tool.kind) {
            ToolKind.READ -> {
                val path = args.optionalString("path")
                if (isSecretPath(path)) Decision.Ask("this file can hold passwords or keys, and the AI provider would see it") else Decision.Allow
            }
            ToolKind.EDIT -> when {
                mode == AgentMode.ASK -> Decision.Ask("it changes a file")
                tool.name == "delete_file" -> Decision.Ask("it deletes a file")
                isSecretPath(args.optionalString("path")) -> Decision.Ask("this file can hold passwords, keys or git settings")
                else -> Decision.Allow
            }
            ToolKind.COMMAND -> {
                val cmd = args.optionalString("command")
                val risk = risk(cmd)
                when {
                    normalize(cmd) in allowed -> Decision.Allow
                    risk != null -> Decision.Ask(risk)
                    isReadOnly(cmd) -> Decision.Allow
                    mode == AgentMode.EDIT && checks.any { normalize(it) == normalize(cmd) } -> Decision.Allow
                    else -> Decision.Ask("it runs a command")
                }
            }
            ToolKind.APP -> tool.reason(args)?.let { Decision.Ask(it) } ?: Decision.Allow
            ToolKind.INTERNAL, ToolKind.GRANT -> Decision.Allow
        }
    }

    companion object {
        private val READ_ONLY = setOf(
            "ls", "cat", "pwd", "echo", "date", "uname", "df", "du", "head", "tail", "wc", "stat", "file", "which", "tree",
            "grep", "rg", "diff", "sort", "uniq", "cut", "true", "test", "[", "basename", "dirname", "cd", "printf",
        )
        private val PROJECT = setOf(
            "node", "npm", "npx", "yarn", "pnpm", "bun", "tsc", "python", "python3", "pytest", "go", "cargo", "rustc", "gcc", "g++",
            "cc", "clang", "clang++", "make", "cmake", "java", "javac", "kotlinc", "gradle", "gradlew", "php", "ruby", "git", "mkdir", "touch", "sleep", "sh",
        )
        private val NPM_OK = setOf("test", "t", "run", "run-script", "start", "ls", "list", "-v", "--version", "outdated", "view")
        private val NPX_OK = setOf("tsc", "eslint", "vite", "vitest", "jest", "prettier", "next", "svelte-check", "vue-tsc", "astro", "playwright", "mocha")
        private val GIT_READ = setOf("status", "diff", "log", "show", "ls-files", "blame", "rev-parse", "describe", "shortlog", "grep")
        private val SECRET = listOf(".env", ".git/", ".ssh", "id_rsa", "id_ed25519", ".npmrc", ".netrc", ".jks", ".keystore", ".p12", ".pem", "credentials", "secret", "keystore.properties")

        private fun normalize(c: String) = c.trim().replace(Regex("\\s+"), " ")

        fun isSecretPath(path: String): Boolean {
            val p = path.lowercase()
            if (p.endsWith(".env.example") || p.endsWith(".env.sample")) return false
            return SECRET.any { it in p } || p.trimEnd('/') == ".git"
        }

        /** Splits on ; & | and newlines outside quotes. Null when the shell would build part of the command itself. */
        fun segments(cmd: String): List<List<String>>? {
            val out = mutableListOf<List<String>>()
            var words = mutableListOf<String>()
            val word = StringBuilder()
            var started = false
            var quote: Char? = null
            fun endWord() { if (started) { words.add(word.toString()); word.clear(); started = false } }
            fun endSegment() { endWord(); if (words.isNotEmpty()) out.add(words); words = mutableListOf() }
            var i = 0
            while (i < cmd.length) {
                val c = cmd[i]
                when {
                    quote == '\'' -> if (c == '\'') quote = null else word.append(c)
                    c == '`' || (c == '$' && cmd.getOrNull(i + 1) == '(') -> return null
                    quote == '"' -> when {
                        c == '"' -> quote = null
                        c == '\\' && i + 1 < cmd.length -> word.append(cmd[++i])
                        else -> word.append(c)
                    }
                    c == '\'' || c == '"' -> { quote = c; started = true }
                    c == '\\' && i + 1 < cmd.length -> { i++; if (cmd[i] != '\n') { word.append(cmd[i]); started = true } }
                    c == '(' || c == ')' || c == '{' && word.isEmpty() -> return null
                    // 2>&1 and &> are redirects, not separators
                    c == '&' && (word.endsWith(">") || cmd.getOrNull(i + 1) == '>') -> { word.append(c); started = true }
                    c == ';' || c == '|' || c == '&' || c == '\n' -> endSegment()
                    c.isWhitespace() -> endWord()
                    c == '#' && !started -> { while (i < cmd.length && cmd[i] != '\n') i++; continue }
                    else -> { word.append(c); started = true }
                }
                i++
            }
            if (quote != null) return null
            endSegment()
            return out
        }

        /** True when every part of the command only looks. */
        fun isReadOnly(cmd: String): Boolean {
            val segs = segments(cmd) ?: return false
            return segs.isNotEmpty() && segs.all { s ->
                s.none { '>' in it && it !in HARMLESS_REDIRECTS } &&
                    (s[0] in READ_ONLY && !(s[0] == "sort" && s.any { it.startsWith("-o") || it.startsWith("--output") }) || s[0] == "git" && gitVerb(s) in GIT_READ && s.none { it.startsWith("--output") })
            }
        }

        private val HARMLESS_REDIRECTS = setOf("2>&1", "2>/dev/null", ">/dev/null", "1>/dev/null", "&>/dev/null")

        private fun gitVerb(s: List<String>): String? = s.drop(1).firstOrNull { !it.startsWith("-") }

        /** Why this command needs the user, or null when it is ordinary project work. */
        fun risk(cmd: String): String? {
            val segs = segments(cmd) ?: return "part of it is worked out only when it runs"
            if (segs.isEmpty()) return "it is empty"
            for (s in segs) segmentRisk(s)?.let { return it }
            return null
        }

        private fun leavesProject(p: String) =
            p.startsWith("/") || p.startsWith("~") || p.startsWith("\$") || p == ".." || p.startsWith("../") || "/../" in p || p.endsWith("/..")

        private fun segmentRisk(s: List<String>): String? {
            val prog = s[0].removePrefix("./").substringAfterLast('/')
            val rest = s.drop(1)
            if (Regex("^[A-Za-z_][A-Za-z0-9_]*=").containsMatchIn(s[0])) return "it changes the command's environment"
            if (s.any { isSecretPath(it) }) return "it touches a file that can hold passwords, keys or git settings"
            for ((i, w) in s.withIndex()) {
                if (w in HARMLESS_REDIRECTS) continue
                // A redirect can be glued to its file (a>/x), and an option to its value (--dir=/x).
                val parts = w.split('>', '<', '=').filter { it.isNotEmpty() } + w
                if (i > 0 && parts.any { it != "/dev/null" && leavesProject(it) }) return "it uses a path outside the project"
            }
            // A bare cd goes to the app's own folder, where its settings are.
            if (prog == "cd" && (rest.size != 1 || rest[0] == "-")) return "it leaves the project folder"
            if (s[0].startsWith("/") || s[0].startsWith("~") || s[0].startsWith("..")) return "it runs a program from outside the project"
            return when (prog) {
                "rm", "rmdir", "unlink", "shred", "mv", "find" -> "it can delete, move or overwrite files"
                "sudo", "su", "doas", "chmod", "chown", "kill", "pkill", "killall", "pm", "am", "settings" -> "it changes the system, not only the project"
                "curl", "wget", "ssh", "scp", "rsync", "nc", "gh" -> "it uses the network"
                "pip", "pip3", "apt", "apt-get", "pkg" -> "it installs software"
                "npm", "pnpm", "yarn", "bun" -> {
                    val verb = rest.firstOrNull { !it.startsWith("-") } ?: rest.firstOrNull()
                    when {
                        verb == null && prog == "yarn" -> "it installs packages"
                        verb in setOf("install", "i", "ci", "add", "update", "up", "remove", "uninstall") -> "it installs or removes packages"
                        verb in setOf("publish", "login", "adduser", "token") -> "it uses your npm account"
                        verb in NPM_OK || prog != "npm" && verb in setOf("build", "lint", "dev", "typecheck", "check") -> null
                        else -> "it isn't a usual project command"
                    }
                }
                "npx" -> {
                    val what = rest.firstOrNull { !it.startsWith("-") }
                    if (what in NPX_OK) null else "it can download and run a package"
                }
                "git" -> {
                    val verb = gitVerb(s)
                    when {
                        verb in GIT_READ && s[1] == verb && s.none { it.startsWith("--output") || it.startsWith("--ext") } -> null
                        verb == "branch" && rest.size <= 2 && rest.none { it.startsWith("-") && it !in setOf("-a", "-v", "-vv", "--list", "--show-current") } && rest.size == rest.count { it == "branch" || it.startsWith("-") } -> null
                        verb == "add" -> null
                        verb in setOf("push", "pull", "fetch", "clone") -> "it sends or fetches code"
                        else -> "it changes the git history or your files"
                    }
                }
                "node", "python", "python3", "php", "ruby", "sh" ->
                    if (prog == "python3" || prog == "python") pythonRisk(rest)
                    else if (rest.any { it == "-e" || it == "-c" || it == "-r" || it == "-p" || it == "--eval" || it == "--print" }) "it runs code written on the command line"
                    else if (prog == "sh" && rest.isEmpty()) "it isn't a usual project command"
                    else null
                "cargo" -> if (rest.firstOrNull() in setOf("publish", "install", "login")) "it installs or publishes" else null
                "go" -> if (rest.firstOrNull() in setOf("install", "get")) "it installs packages" else null
                "sed" -> if (rest.any { it.startsWith("-i") || it.startsWith("--in-place") } || rest.firstOrNull() != "-n") "it can overwrite files" else null
                "cp" -> "it can overwrite files"
                else -> if (prog in READ_ONLY || prog in PROJECT) null else "it isn't a usual project command"
            }
        }

        private fun pythonRisk(rest: List<String>): String? = when {
            "-c" in rest -> "it runs code written on the command line"
            rest.firstOrNull() == "-m" && rest.getOrNull(1) in setOf("pip", "ensurepip") -> "it installs packages"
            else -> null
        }
    }
}
