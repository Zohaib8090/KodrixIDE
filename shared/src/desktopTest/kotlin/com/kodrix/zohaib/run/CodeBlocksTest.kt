package com.kodrix.zohaib.run

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CodeBlocksTest {
    private fun program(text: String, picked: String, ext: String): String {
        val at = text.indexOf(picked)
        assertTrue(at >= 0)
        return CodeBlocks.program(text, at, at + picked.length, ext)
    }

    @Test fun `a main function gets one mark`() {
        val go = "package main\n\nfunc helper() {}\n\nfunc main() {\n}\n"
        assertEquals(listOf(4 to CodeBlocks.Kind.MAIN), CodeBlocks.find(go, "go").map { it.line to it.kind })
        assertEquals(1, CodeBlocks.find("public class A {\n  public static void main(String[] a) {}\n}", "java").size)
        assertEquals(1, CodeBlocks.find("import x\nif __name__ == \"__main__\":\n  pass", "py").size)
        assertEquals(0, CodeBlocks.find("func main() {}", "txt").size)
    }

    @Test fun `cells run from one comment to the next`() {
        val text = "import os\n# %% first\nprint(1)\n# %%\nprint(2)\n"
        val cells = CodeBlocks.find(text, "py")
        assertEquals(listOf(1, 3), cells.map { it.line })
        assertEquals("print(1)\n", text.substring(cells[0].start, cells[0].end))
        assertEquals("print(2)\n", text.substring(cells[1].start, cells[1].end))
    }

    @Test fun `markdown fences run when the language is known`() {
        val text = "# Doc\n```python\nprint(1)\n```\ntext\n```\nplain\n```\n~~~rust\nlet a = 1;\n~~~\n"
        val blocks = CodeBlocks.find(text, "md")
        assertEquals(listOf("py", "rs"), blocks.map { it.extension })
        assertEquals("print(1)\n", text.substring(blocks[0].start, blocks[0].end))
    }

    @Test fun `the block around the cursor keeps a whole function`() {
        val text = "a = 1\n\ndef f():\n    x = 1\n\n    return x\n\nprint(f())\n"
        fun at(word: String) = CodeBlocks.around(text, text.indexOf(word))!!.let { text.substring(it.first, it.last + 1) }
        assertEquals("a = 1", at("a = 1"))
        assertEquals("def f():\n    x = 1\n\n    return x", at("return x"))
        assertEquals("print(f())", at("print"))
        assertNull(CodeBlocks.around("\n\n", 0))
    }

    @Test fun `imports of the file come along`() {
        val py = "import os\nfrom a import (\n  b,\n  c,\n)\n\nx = 1\n    print(os.name)\n"
        assertEquals("import os\nfrom a import (\n  b,\n  c,\n)\nprint(os.name)\n", program(py, "    print(os.name)", "py"))
        val js = "import {\n  a\n} from 'a'\nconst fs = require('fs')\nfoo()\nbar()\n"
        assertEquals("import {\n  a\n} from 'a'\nconst fs = require('fs')\nbar()\n", program(js, "bar()", "js"))
    }

    @Test fun `statements get a main function`() {
        assertEquals("#include <stdio.h>\n#include <math.h>\nint main(void) {\n    puts(\"a\");\n    return 0;\n}\n",
            program("#include <math.h>\nint main() {\n  puts(\"a\");\n}\n", "  puts(\"a\");", "c"))
        assertEquals("#![allow(unused)]\nuse std::fs;\nfn main() {\n    let a = 1;\n}\n", program("use std::fs;\nfn main() {\n    let a = 1;\n}", "let a = 1;", "rs"))
        assertEquals("import java.util.*;\nclass Block {\n    public static void main(String[] args) throws Exception {\n    f();\n    }\n}\n",
            program("import java.util.*;\nclass A { void a() {\n  f();\n} }", "  f();", "java"))
        assertEquals("fun main() {\n    println(1)\n}\n", program("println(1)", "println(1)", "kt"))
        assertEquals("<?php\necho 1;\n", program("<?php\n\necho 1;\n", "echo 1;", "php"))
    }

    @Test fun `go keeps only the imports the block uses`() {
        val go = "package main\n\nimport (\n\t\"fmt\"\n\t\"os\"\n\tj \"encoding/json\"\n\t\"math/rand/v2\"\n)\n\nfunc main() {\n\tfmt.Println(j.Valid(nil), rand.Int())\n}\n"
        val out = program(go, "\tfmt.Println(j.Valid(nil), rand.Int())", "go")
        assertEquals("package main\nimport (\n    \"fmt\"\n    j \"encoding/json\"\n    \"math/rand/v2\"\n)\nfunc main() {\n    fmt.Println(j.Valid(nil), rand.Int())\n}\n", out)
    }

    @Test fun `a whole program stays as it is`() {
        val c = "#include <stdio.h>\nint main(void) {\n  return 0;\n}\n"
        assertEquals(c, CodeBlocks.program(c, 0, c.length, "c"))
        val go = "package main\nfunc main() {}\n"
        assertEquals(go, CodeBlocks.program(go, 0, go.length, "go"))
    }

    @Test fun `python picked without its first indent still runs`() {
        val text = "def f():\n    for i in range(2):\n        print(i)\n"
        assertEquals("for i in range(2):\n        print(i)\n", program(text, "for i in range(2):\n        print(i)", "py"))
    }

    @Test fun `commands name the program and quote odd paths`() {
        assertEquals("python3 a.py", Runner.forFile("a.py")!!.command)
        assertEquals("python3 'my file.py'", Runner.forFile("my file.py")!!.command)
        assertEquals("clang a.c -lm -o \"\$HOME/.build/a\" && \"\$HOME/.build/a\"", Runner.forFile("a.c")!!.command)
        assertEquals("go", Runner.forFile("x/main.go")!!.program)
        assertNull(Runner.forFile("notes.txt"))
    }
}
