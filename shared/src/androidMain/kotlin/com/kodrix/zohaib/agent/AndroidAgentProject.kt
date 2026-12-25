package com.kodrix.zohaib.agent

import android.content.Context
import com.kodrix.zohaib.bridge.PtyBridge
import java.io.File

/** The project at [root], with commands running in the same environment as the app's terminal. */
fun androidAgentProject(context: Context, root: File, editorProblems: suspend (File) -> String?): AgentProject {
    val files = ProjectFiles(root)
    val app = context.applicationContext
    val filesDir = app.filesDir.absolutePath
    val nativeLibs = app.applicationInfo.nativeLibraryDir
    val runner = CommandRunner { script ->
        val init = File(filesDir, "init.sh")
        if (!init.exists()) PtyBridge().setupEnvironment(app)
        val quotedRoot = "'" + files.root.path.replace("'", "'\\''") + "'"
        // init.sh puts node, npm, git and the installed runtimes on the path. It is read from filesDir,
        // because in a project with node_modules it would also repair that folder, before every command.
        ProcessBuilder("/system/bin/sh", "-c", ". '${init.path}' >/dev/null 2>&1\ncd $quotedRoot || exit 1\n$script")
            .directory(app.filesDir)
            .apply {
                environment().apply {
                    put("PATH", "$filesDir/bin:$filesDir/usr/git-exec:/system/bin:/system/xbin:/vendor/bin")
                    put("HOME", filesDir)
                    put("TMPDIR", app.cacheDir.absolutePath)
                    put("APP_FILES_DIR", filesDir)
                    put("APP_LIB_DIR", nativeLibs)
                    put("GIT_EXEC_PATH", nativeLibs)
                }
            }
    }
    return AgentProject(files, runner, root.name) { path -> editorProblems(files.resolve(path)) }
}
