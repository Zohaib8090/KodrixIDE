package com.kodrix.zohaib.agent

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentToolsTest {
    @Test
    fun filesStayInsideTheProject() = runBlocking {
        val p = TestProject()
        ProcessBuilder("ln", "-s", "/etc", File(p.dir, "link").path).start().waitFor()
        for (path in listOf("/etc/passwd", "../x", "a/../../x", "link/passwd", p.dir.path + "-other/x")) {
            assertFailsWith<ToolError> { p.tool("read_file", "path" to path) }
            assertFailsWith<ToolError> { p.tool("write_file", "path" to path, "content" to "x") }
        }
    }

    @Test
    fun editsNeedAFreshReadAndOneMatch() = runBlocking {
        val p = TestProject()
        p.put("a.kt", "val a = 1\nval b = 1\n")
        assertFailsWith<ToolError> { p.tool("edit_file", "path" to "a.kt", "old_string" to "a = 1", "new_string" to "a = 2") }
        p.tool("read_file", "path" to "a.kt")
        assertTrue("2 times" in assertFailsWith<ToolError> { p.tool("edit_file", "path" to "a.kt", "old_string" to "= 1", "new_string" to "= 2") }.message!!)
        p.tool("edit_file", "path" to "a.kt", "old_string" to "a = 1", "new_string" to "a = \$1\\n")
        assertEquals("val a = \$1\\n\nval b = 1\n", p.contentOf("a.kt"))
        p.put("a.kt", "the user typed this meanwhile")
        assertTrue("changed since" in assertFailsWith<ToolError> { p.tool("write_file", "path" to "a.kt", "content" to "x") }.message!!)
    }

    @Test
    fun aNearMissShowsTheRealLines() = runBlocking {
        val p = TestProject()
        p.put("a.py", "def f():\n\tx = 1\n\treturn x\n")
        p.tool("read_file", "path" to "a.py")
        val e = assertFailsWith<ToolError> { p.tool("edit_file", "path" to "a.py", "old_string" to "    x = 1\n    return x", "new_string" to "") }
        assertTrue("2\t\tx = 1" in e.message!!)
    }

    @Test
    fun windowsLineEndsSurvive() = runBlocking {
        val p = TestProject()
        p.put("a.txt", "one\r\ntwo\r\nthree\r\n")
        p.tool("read_file", "path" to "a.txt")
        p.tool("edit_file", "path" to "a.txt", "old_string" to "one\ntwo", "new_string" to "1\n2")
        assertEquals("1\r\n2\r\nthree\r\n", p.contentOf("a.txt"))
    }

    @Test
    fun syntaxErrorsShowUpAtOnce() = runBlocking {
        val p = TestProject()
        assertTrue("SyntaxError" in p.tool("write_file", "path" to "a.py", "content" to "def f(:\n  pass"))
        assertTrue("SyntaxError" in p.tool("write_file", "path" to "b.js", "content" to "function f( {"))
        assertTrue("not valid JSON" in p.tool("write_file", "path" to "c.json", "content" to "{\"a\":}"))
        assertFalse("SyntaxError" in p.tool("write_file", "path" to "ok.py", "content" to "print('hi')"))
        assertFalse("rror" in p.tool("write_file", "path" to "app.js", "content" to "export default () => <div/>"))
    }

    @Test
    fun undoPutsEverythingBack() = runBlocking {
        val p = TestProject()
        p.put("a.txt", "one\ntwo\n"); p.put("gone.txt", "bye")
        p.tool("read_file", "path" to "a.txt")
        p.tool("edit_file", "path" to "a.txt", "old_string" to "two", "new_string" to "2\n3")
        p.tool("write_file", "path" to "sub/new.txt", "content" to "x\ny\n")
        p.tool("delete_file", "path" to "gone.txt")
        val c = p.files.changes().associateBy { it.path }
        assertEquals(2 to 1, c["a.txt"]!!.let { it.added to it.removed })
        assertEquals(2 to 0, c["sub/new.txt"]!!.let { it.added to it.removed })
        assertEquals(ProjectFiles.Change.Kind.DELETED, c["gone.txt"]!!.kind)
        assertEquals(3, p.files.undoAll())
        assertEquals("one\ntwo\n", p.contentOf("a.txt")); assertEquals("bye", p.contentOf("gone.txt")); assertFalse(File(p.dir, "sub/new.txt").exists())
    }

    @Test
    fun searchSkipsDependenciesAndUsesRelativePaths() = runBlocking {
        val p = TestProject()
        p.put("src/a.ts", "const needle = 1"); p.put("node_modules/x/i.js", "needle"); p.put("src/b.py", "Needle")
        assertEquals("src/a.ts:1: const needle = 1", p.tool("search", "pattern" to "needle"))
        assertEquals(2, p.tool("search", "pattern" to "needle", "ignore_case" to true).lines().size)
        assertEquals("(no matches)", p.tool("search", "pattern" to "needle", "glob" to "*.py"))
        assertEquals("src/a.ts:1: const needle = 1", p.tool("search", "pattern" to "needle", "glob" to "src/**/*.{ts,tsx}"))
        assertEquals("src/a.ts", p.tool("find_files", "glob" to "*.ts"))
        assertTrue("(no matches)" == p.tool("search", "pattern" to "foo(")) // not a valid pattern: searched as plain text
    }

    @Test
    fun longFilesComeInParts() = runBlocking {
        val p = TestProject()
        p.put("l.txt", (1..2500).joinToString("\n") { "l$it" })
        val a = p.tool("read_file", "path" to "l.txt")
        assertTrue("offset=1001" in a)
        assertTrue(p.tool("read_file", "path" to "l.txt", "offset" to 2499).startsWith("2499\tl2499"))
    }

    @Test
    fun commandsKeepTheEndOfLongOutputAndTheExitCode() = runBlocking {
        val p = TestProject()
        val out = p.tool("run_command", "command" to "i=0; while [ \$i -lt 60000 ]; do echo line \$i; i=\$((i+1)); done; echo THE ERROR >&2; exit 3")
        assertTrue("THE ERROR" in out); assertTrue("line 0\n" in out); assertTrue("exit code 3" in out); assertTrue("left out" in out)
        assertTrue(out.length < 30_000)
        val slow = System.nanoTime()
        assertTrue("time limit" in p.tool("run_command", "command" to "echo begun; sleep 30", "timeout_seconds" to 1).also { assertTrue("begun" in it) })
        assertTrue(System.nanoTime() - slow < 5_000_000_000)
        assertTrue("[exit code 0]" in p.tool("run_command", "command" to "cat")) // nothing to type: must not hang
    }

    @Test
    fun backgroundProcessesCanBeReadAndStopped() = runBlocking {
        val p = TestProject()
        val s = p.tool("run_command", "command" to "echo up; sleep 63; echo never", "background" to true)
        assertTrue("up" in s && "process 1: running" in s)
        assertTrue("nothing printed" in p.tool("background_process", "id" to 1, "action" to "read"))
        assertTrue("Stopped" in p.tool("background_process", "id" to 1, "action" to "stop"))
        assertFailsWith<ToolError> { p.tool("background_process", "id" to 1, "action" to "read") }
        Unit
    }

    @Test
    fun findsHowAProjectIsChecked() {
        val p = TestProject()
        p.put("package.json", """{"scripts":{"build":"vite build","test":"echo \"Error: no test specified\" && exit 1"}}"""); p.put("tsconfig.json", "{}")
        assertEquals(listOf("npx tsc --noEmit", "npm run build"), ProjectChecks.detect(p.dir).map { it.command })
        val q = TestProject()
        q.put("calc.py", ""); q.put("test_calc.py", "import unittest")
        assertEquals("python3 -m unittest", ProjectChecks.detect(q.dir).last().command)
    }
}
