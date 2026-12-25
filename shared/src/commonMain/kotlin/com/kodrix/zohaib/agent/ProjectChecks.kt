package com.kodrix.zohaib.agent

import java.io.File

/** Works out from a project's own files how it is checked, tested and built. */
object ProjectChecks {
    enum class Kind { CHECK, TEST, BUILD }

    data class Command(val kind: Kind, val command: String)

    fun detect(root: File): List<Command> {
        val out = mutableListOf<Command>()
        fun has(name: String) = File(root, name).isFile
        fun add(kind: Kind, command: String) { out.add(Command(kind, command)) }

        if (has("package.json")) {
            val scripts = try {
                (agentJson.parseToJsonElement(File(root, "package.json").readText()) as? kotlinx.serialization.json.JsonObject)
                    ?.get("scripts") as? kotlinx.serialization.json.JsonObject
            } catch (_: Exception) { null }
            fun script(name: String) = scripts?.get(name).textOrNull()
            val run = when {
                has("pnpm-lock.yaml") -> "pnpm run"
                has("yarn.lock") -> "yarn run"
                else -> "npm run"
            }
            listOf("typecheck", "type-check", "check", "lint").firstOrNull { script(it) != null }?.let { add(Kind.CHECK, "$run $it") }
            if (out.isEmpty() && has("tsconfig.json")) add(Kind.CHECK, "npx tsc --noEmit")
            script("test")?.takeIf { "no test specified" !in it }?.let { add(Kind.TEST, "$run test") }
            if (script("build") != null) add(Kind.BUILD, "$run build")
        }
        if (has("Cargo.toml")) { add(Kind.CHECK, "cargo check"); add(Kind.TEST, "cargo test"); add(Kind.BUILD, "cargo build") }
        if (has("go.mod")) { add(Kind.CHECK, "go vet ./..."); add(Kind.TEST, "go test ./..."); add(Kind.BUILD, "go build ./...") }
        if (has("pyproject.toml") || has("requirements.txt") || has("setup.py") || root.listFiles().orEmpty().any { it.extension == "py" }) {
            add(Kind.CHECK, "python3 -m compileall -q -x '(venv|node_modules)' .")
            val testDirs = listOf(root, File(root, "tests"), File(root, "test"))
            val tests = testDirs.flatMap { it.listFiles().orEmpty().toList() }.filter { it.name.startsWith("test") && it.extension == "py" }
            if (tests.isNotEmpty()) {
                val pytest = has("pytest.ini") || has("conftest.py") || tests.any { t -> t.useLines { l -> l.take(200).any { "import pytest" in it } } }
                add(Kind.TEST, when {
                    pytest -> "python3 -m pytest -q"
                    tests.first().parentFile != root -> "python3 -m unittest discover -s ${tests.first().parentFile.name}"
                    else -> "python3 -m unittest"
                })
            }
        }
        if (has("gradlew")) { add(Kind.TEST, "sh ./gradlew test"); add(Kind.BUILD, "sh ./gradlew assemble") }
        if (has("Makefile")) {
            val targets = File(root, "Makefile").useLines { l -> l.mapNotNull { Regex("^([A-Za-z_-]+):").find(it)?.groupValues?.get(1) }.toSet() }
            if ("test" in targets && out.none { it.kind == Kind.TEST }) add(Kind.TEST, "make test")
            if (out.none { it.kind == Kind.BUILD }) add(Kind.BUILD, "make")
        }
        return out
    }

    /** A quick syntax check of one file, or null when there is no reliable cheap one. */
    fun syntaxCommand(f: File): String? {
        val q = "'" + f.path.replace("'", "'\\''") + "'"
        return when (f.extension.lowercase()) {
            "py" -> "python3 -c 'import ast,sys; ast.parse(open(sys.argv[1],encoding=\"utf-8\").read(), sys.argv[1])' $q"
            "mjs", "cjs" -> "node --check $q"
            // Without a build step only a plain script can be checked: node rejects JSX and, by file name, module syntax.
            "js" -> if (f.length() < 500_000 && !Regex("(?m)^\\s*(import|export)\\b|</|/>").containsMatchIn(f.readText())) "node --check $q" else null
            "sh" -> "sh -n $q"
            else -> null
        }
    }
}
