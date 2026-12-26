package com.kodrix.zohaib.run

import com.kodrix.zohaib.files.ProjectFiles
import java.io.File

/** Knows which command runs a file, a block of code or a project. Commands are for the terminal, in the project's folder. */
object Runner {
    /** Where programs that have to be compiled first end up. */
    const val BUILD_DIR = ".build"
    private const val OUT = "\"\$HOME/$BUILD_DIR/"

    /** [program] has to be installed for [command] to work. */
    data class Command(val program: String, val command: String)

    data class Target(val label: String, val detail: String, val command: String)

    private val interpreters = mapOf(
        "js" to "node", "ts" to "node", "py" to "python3", "sh" to "sh", "rb" to "ruby", "php" to "php",
        "lua" to "lua", "pl" to "perl", "exs" to "elixir", "java" to "java", "hs" to "runghc",
        "go" to "go run", "zig" to "zig run", "dart" to "dart run", "cr" to "crystal run",
    )

    private val compiled = setOf("c", "cpp", "rs", "swift", "nim", "kt")

    fun canRun(extension: String): Boolean = CodeBlocks.normal(extension).let { it in interpreters || it in compiled }

    /** How to run the single file at [path], or null when Kodrix does not know. */
    fun forFile(path: String, extension: String = path.substringAfterLast('.', "")): Command? {
        val ext = CodeBlocks.normal(extension)
        val file = quote(path)
        interpreters[ext]?.let { return Command(it.substringBefore(' '), "$it $file") }
        val out = OUT + path.substringAfterLast('/').substringBeforeLast('.').filter { it.isLetterOrDigit() || it in "_-" }.ifEmpty { "program" } + "\""
        return when (ext) {
            "c" -> Command("clang", "clang $file -lm -o $out && $out")
            "cpp" -> Command("clang++", "clang++ $file -o $out && $out")
            "rs" -> Command("rustc", "rustc $file -o $out && $out")
            "swift" -> Command("swiftc", "swiftc $file -o $out && $out")
            "nim" -> Command("nim", "nim c -r --hints:off --nimcache:${OUT}nim\" -o:$out $file")
            "kt" -> Command("kotlinc", "kotlinc $file -include-runtime -d ${out.dropLast(1)}.jar\" && java -jar ${out.dropLast(1)}.jar\"")
            else -> null
        }
    }

    /** Ways to start the project in [dir] as a whole. */
    fun forProject(dir: File): List<Target> = buildList {
        if (File(dir, "Cargo.toml").isFile) {
            add(Target("cargo run", "Builds and starts this Rust project", "cargo run"))
            add(Target("cargo test", "Runs its tests", "cargo test"))
        }
        if (File(dir, "go.mod").isFile) {
            add(Target("go run .", "Builds and starts this Go project", "go run ."))
            add(Target("go test", "Runs its tests", "go test ./..."))
        }
        if (File(dir, "gleam.toml").isFile) add(Target("gleam run", "Builds and starts this Gleam project", "gleam run"))
        if (File(dir, "build.zig").isFile) add(Target("zig build run", "Builds and starts this Zig project", "zig build run"))
        if (File(dir, "requirements.txt").isFile) add(Target("pip install", "Downloads the packages in requirements.txt", "pip install -r requirements.txt"))
        if (File(dir, "pubspec.yaml").isFile) add(Target("dart pub get", "Downloads the packages this project needs", "dart pub get"))
        if (File(dir, "Makefile").isFile) add(Target("make", "Runs the Makefile", "make"))
    }

    /** The folder with a Cargo.toml that [file] belongs to: such a file only builds with its project. */
    fun belongsToCargo(file: File, project: File): Boolean =
        file.extension == "rs" && File(project, "Cargo.toml").isFile && file.startsWith(File(project, "src"))

    private fun quote(path: String): String =
        if (path.isNotEmpty() && path.all { it.isLetterOrDigit() || it in "._/-" }) path else ProjectFiles.shellQuote(path)
}
