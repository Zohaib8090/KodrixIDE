package com.kodrix.zohaib.agent

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Small coding jobs with a pass or fail result. Run [main] against a real model to see whether a change
 * to the prompt, the tools or the loop helps. [check] runs after the agent has finished and holds
 * cases that the agent never sees, so passing its own tests isn't enough.
 */
class AgentJob(
    val name: String,
    val prompt: String,
    val files: Map<String, String>,
    /** Written into the project just before the check, over anything the agent did to them. */
    val hidden: Map<String, String>,
    val check: String,
    /** A known good answer. It proves that the job can be passed. */
    val solution: List<ToolCall>,
)

private fun py(vararg lines: String) = lines.joinToString("\n") + "\n"

val agentJobs = listOf(
    AgentJob(
        "fix a bug from a failing test", "The tests fail. Fix the code, not the tests.",
        mapOf(
            "stats.py" to py("def median(xs):", "    xs = sorted(xs)", "    return xs[len(xs) // 2]"),
            "test_stats.py" to py("import unittest", "from stats import median", "", "class T(unittest.TestCase):", "    def test_even(self):", "        self.assertEqual(median([1, 2, 3, 4]), 2.5)"),
        ),
        mapOf("hidden.py" to py("from stats import median", "assert median([3, 1, 2]) == 2 and median([4, 1]) == 2.5 and median([5]) == 5", "x = [3, 1, 2]; median(x); assert x == [3, 1, 2]")),
        "python3 hidden.py && python3 -m unittest -q",
        listOf(call("read_file", "path" to "stats.py"), call("edit_file", "path" to "stats.py", "old_string" to "    return xs[len(xs) // 2]", "new_string" to "    m = len(xs) // 2\n    return xs[m] if len(xs) % 2 else (xs[m - 1] + xs[m]) / 2"), call("run_command", "command" to "python3 -m unittest")),
    ),
    AgentJob(
        "write a program from nothing", "Create todo.js, a command line todo list for node without packages. `node todo.js add <text>` adds, `node todo.js list` prints one per line as `1. [ ] text`, `node todo.js done <number>` marks it `[x]`. Keep the list in todo.json. An unknown number must exit with code 1 and change nothing.",
        emptyMap(),
        mapOf("hidden.sh" to "set -e\nrm -f todo.json\nnode todo.js add 'buy milk' >/dev/null\nnode todo.js add tea >/dev/null\nnode todo.js done 2 >/dev/null\ntest \"\$(node todo.js list)\" = \"1. [ ] buy milk\n2. [x] tea\"\nif node todo.js done 9 >/dev/null 2>&1; then exit 1; fi\ntest \"\$(node todo.js list | wc -l)\" -eq 2\n"),
        "sh hidden.sh",
        listOf(call("write_file", "path" to "todo.js", "content" to """
            const fs = require('fs');
            const file = 'todo.json';
            const items = fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : [];
            const save = () => fs.writeFileSync(file, JSON.stringify(items));
            const [cmd, ...rest] = process.argv.slice(2);
            if (cmd === 'add') { items.push({ text: rest.join(' '), done: false }); save(); }
            else if (cmd === 'done') {
              const item = items[Number(rest[0]) - 1];
              if (!item) { console.error('No such number'); process.exit(1); }
              item.done = true; save();
            } else items.forEach((t, i) => console.log((i + 1) + '. [' + (t.done ? 'x' : ' ') + '] ' + t.text));
        """.trimIndent()), call("run_command", "command" to "node todo.js list")),
    ),
    AgentJob(
        "rename across files", "Rename the function getUsr to getUser everywhere. The word in messages shown to people stays as it is.",
        mapOf(
            "src/db.js" to "exports.getUsr = (id) => ({ id });\n",
            "src/a.js" to "const { getUsr } = require('./db');\nmodule.exports = (id) => getUsr(id).id;\n",
            "src/deep/b.js" to "const db = require('../db');\nmodule.exports = () => 'getUsr failed: ' + db.getUsr(7).id;\n",
        ),
        mapOf("hidden.js" to "const a = require('assert');\nconst db = require('./src/db');\na(db.getUser && !db.getUsr);\na.equal(require('./src/a')(3), 3);\na.equal(require('./src/deep/b')(), 'getUsr failed: 7');\n"),
        "node hidden.js",
        listOf(
            call("search", "pattern" to "getUsr"), call("read_file", "path" to "src/db.js"), call("read_file", "path" to "src/a.js"), call("read_file", "path" to "src/deep/b.js"),
            call("edit_file", "path" to "src/db.js", "old_string" to "getUsr", "new_string" to "getUser"), call("edit_file", "path" to "src/a.js", "old_string" to "getUsr", "new_string" to "getUser", "replace_all" to true),
            call("edit_file", "path" to "src/deep/b.js", "old_string" to "db.getUsr", "new_string" to "db.getUser"), call("run_command", "command" to "node src/a.js"),
        ),
    ),
    AgentJob(
        "find the cause in a long log", "`python3 build.py` fails. Find out why and fix it.",
        mapOf(
            "build.py" to py("import json", "for i in range(4000):", "    print('compiling module', i)", "cfg = json.load(open('config/app.json'))", "assert cfg['port'] == int(cfg['port']), 'port must be a whole number'", "print('built for port', cfg['port'])"),
            "config/app.json" to "{\n  \"name\": \"demo\",\n  \"port\": \"8080\"\n}\n",
        ),
        mapOf("hidden.py" to py("import json", "c = json.load(open('config/app.json'))", "assert c == {'name': 'demo', 'port': 8080}, c", "assert 'must be a whole number' in open('build.py').read()")),
        "python3 build.py > /dev/null && python3 hidden.py",
        listOf(call("run_command", "command" to "python3 build.py"), call("read_file", "path" to "config/app.json"), call("edit_file", "path" to "config/app.json", "old_string" to "\"8080\"", "new_string" to "8080"), call("run_command", "command" to "python3 build.py")),
    ),
    AgentJob(
        "add a feature and keep the old behaviour", "Add an optional second argument to slugify, a maximum length. Never cut a word in half and never end with a dash. Without it nothing changes. Add a test.",
        mapOf(
            "slug.py" to py("import re", "", "def slugify(text):", "    return re.sub(r'[^a-z0-9]+', '-', text.lower()).strip('-')"),
            "test_slug.py" to py("import unittest", "from slug import slugify", "", "class T(unittest.TestCase):", "    def test_plain(self):", "        self.assertEqual(slugify('Hello, World!'), 'hello-world')"),
        ),
        mapOf("hidden.py" to py(
            "from slug import slugify", "assert slugify('Hello, World!') == 'hello-world'", "assert slugify('Hello big World', 9) == 'hello-big'", "assert slugify('Hello big World', 8) == 'hello'",
            "assert slugify('Hello big World', 6) == 'hello'", "assert slugify('Hello', 50) == 'hello'", "assert open('test_slug.py').read().count('def test') >= 2",
        )),
        "python3 hidden.py && python3 -m unittest -q",
        listOf(
            call("read_file", "path" to "slug.py"), call("read_file", "path" to "test_slug.py"),
            call("edit_file", "path" to "slug.py", "old_string" to "def slugify(text):\n    return re.sub(r'[^a-z0-9]+', '-', text.lower()).strip('-')", "new_string" to "def slugify(text, limit=None):\n    slug = re.sub(r'[^a-z0-9]+', '-', text.lower()).strip('-')\n    if limit is None or len(slug) <= limit:\n        return slug\n    cut = slug[:limit + 1]\n    return cut.rsplit('-', 1)[0] if '-' in cut else ''"),
            call("edit_file", "path" to "test_slug.py", "old_string" to "        self.assertEqual(slugify('Hello, World!'), 'hello-world')", "new_string" to "        self.assertEqual(slugify('Hello, World!'), 'hello-world')\n\n    def test_limit(self):\n        self.assertEqual(slugify('Hello big World', 8), 'hello')"),
            call("run_command", "command" to "python3 -m unittest"),
        ),
    ),
    AgentJob(
        "build a small web page", "Make index.html with style.css and script.js: a counter that starts at 0, with buttons + and - (ids plus and minus) and the number in an element with id count. It must never go below 0.",
        emptyMap(),
        mapOf("hidden.js" to """
            const fs = require('fs'), a = require('assert');
            const html = fs.readFileSync('index.html', 'utf8');
            a(/style\.css/.test(html) && /script\.js/.test(html) && fs.existsSync('style.css'));
            const el = {};
            for (const id of ['plus', 'minus', 'count']) { a(new RegExp('id=["\']' + id + '["\']').test(html), id); el[id] = { textContent: '0', on: [], addEventListener(t, f) { if (t === 'click') this.on.push(f); }, set onclick(f) { this.on.push(f); }, set innerText(v) { this.textContent = String(v); }, get innerText() { return this.textContent; }, set innerHTML(v) { this.textContent = String(v); }, setAttribute() {}, classList: { toggle() {}, add() {}, remove() {} }, style: {} }; }
            const ready = [];
            const document = { getElementById: (i) => el[i], querySelector: (s) => el[s.replace('#', '')], addEventListener: (t, f) => ready.push(f) };
            new Function('document', 'window', fs.readFileSync('script.js', 'utf8'))(document, { addEventListener: document.addEventListener, document });
            ready.forEach((f) => f({}));
            const press = (id) => el[id].on.forEach((f) => f({ preventDefault() {} }));
            press('minus'); a.equal(String(el.count.textContent), '0');
            press('plus'); press('plus'); press('minus'); a.equal(String(el.count.textContent), '1');
        """.trimIndent()),
        "node hidden.js",
        listOf(
            call("write_file", "path" to "index.html", "content" to "<!doctype html>\n<html lang=\"en\">\n<head><meta charset=\"utf-8\"><title>Counter</title><link rel=\"stylesheet\" href=\"style.css\"></head>\n<body><button id=\"minus\">-</button><output id=\"count\">0</output><button id=\"plus\">+</button><script src=\"script.js\"></script></body>\n</html>\n"),
            call("write_file", "path" to "style.css", "content" to "body { font: 2rem sans-serif; }\n"),
            call("write_file", "path" to "script.js", "content" to "let n = 0;\nconst show = () => { document.getElementById('count').textContent = n; };\ndocument.getElementById('plus').addEventListener('click', () => { n++; show(); });\ndocument.getElementById('minus').addEventListener('click', () => { n = Math.max(0, n - 1); show(); });\n"),
        ),
    ),
)

class JobResult(val passed: Boolean, val steps: Int, val seconds: Long, val why: String)

suspend fun runJob(job: AgentJob, client: ModelClient, provider: String, model: String, limitMs: Long = 600_000): JobResult {
    val p = TestProject()
    p.mode = AgentMode.EDIT
    // Ordinary project commands get a yes, as a user would give; nothing risky is needed for any job.
    p.approve = { it.name == "run_command" && AgentPolicy.risk((agentJson.parseToJsonElement(it.arguments) as kotlinx.serialization.json.JsonObject).optionalString("command")) == null }
    job.files.forEach { (path, text) -> p.put(path, text) }
    val start = System.nanoTime()
    var why = ""
    try {
        val end = withTimeoutOrNull(limitMs) { AgentLoop(client, provider, model, StandardTools.all, p.policy, { p.mode }, p.context, p, p.history).run(job.prompt) }
        if (end != AgentLoop.End.DONE) why = "ended with ${end ?: "the time limit"}"
    } catch (e: ModelException) {
        why = e.message.orEmpty()
    }
    p.commands.stopAll()
    job.hidden.forEach { (path, text) -> p.put(path, text) }
    val check = p.commands.run(job.check, 60_000)
    if (check.exitCode != 0) why = (why + " " + check.output.trim().takeLast(300)).trim()
    val result = JobResult(check.exitCode == 0, p.history.count { it.role == "tool" }, (System.nanoTime() - start) / 1_000_000_000, why)
    p.dir.deleteRecursively()
    return result
}

/** `KODRIX_JOB_PROVIDER=openrouter KODRIX_JOB_KEY=... KODRIX_JOB_MODEL=...`; the provider is one of [KnownProviders]. */
fun main() = runBlocking {
    val provider = System.getenv("KODRIX_JOB_PROVIDER") ?: error("Set KODRIX_JOB_PROVIDER and KODRIX_JOB_MODEL")
    val model = System.getenv("KODRIX_JOB_MODEL") ?: error("Set KODRIX_JOB_MODEL")
    val known = KnownProviders.all.firstOrNull { it.id == provider } ?: error("No provider named $provider")
    val client = ProviderClient(object : ProviderVault { override fun read() = null; override fun write(text: String) {} })
    client.connect(ProviderSetup(known.id, known.label, known.format, known.baseUrl, System.getenv("KODRIX_JOB_KEY") ?: error("Set KODRIX_JOB_KEY")))
    var passed = 0
    for (job in agentJobs) {
        val r = runJob(job, client, provider, model)
        if (r.passed) passed++
        println("${if (r.passed) "PASS" else "FAIL"}  ${job.name}  (${r.steps} tool calls, ${r.seconds} s)${if (r.why.isEmpty()) "" else "  ${r.why}"}")
    }
    println("$passed of ${agentJobs.size} jobs passed with $provider/$model")
}
