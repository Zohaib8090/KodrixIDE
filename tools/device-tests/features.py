"""Uses the app the way a person would and checks the result, on an emulator with a debug build.

Run it after screens.py, or alone on a fresh install. Some steps need internet.
"""
import base64
import sys
import time

from device import *
from screens import first_start, leave_welcome

r = Report()
PROJECT = "files/projects/tour"


def expect(ok, message):
    if not ok:
        raise AssertionError(message)


def wait_until(check, seconds, message):
    end = time.time() + seconds
    while time.time() < end:
        value = check()
        if value:
            return value
        time.sleep(2)
    raise AssertionError(message)


def read(path):
    return app(f"cat {PROJECT}/{path} 2>/dev/null")


def screen_size():
    w, h = sh("wm size").split()[-1].split("x")
    return int(w), int(h)


def close_panel():
    hide_keyboard()
    if find("Close panel", timeout=0.5):
        key("BACK", 1)


def new_project():
    open_panel("Projects", "New project")
    tap("New project")
    tap("my-project")
    fill("tour")
    tap("Create", wait=2)
    expect("tour" in app("ls files/projects"), "the project folder is missing")


def new_file(name):
    tap("New file")
    tap("index.html")
    fill(name)
    tap("Create", wait=2)
    expect(name in app(f"ls {PROJECT}"), f"{name} was not created")


def edit_and_save():
    new_file("main.js")
    tap("main.js", last=True, wait=2)
    w, h = screen_size()
    tap_at(w // 2, h // 3, wait=2)
    shot("30-keyboard")
    type_text("let a = 40;")
    key("ENTER")
    type_text("console.log(a + 2)", wait=2)
    tap("Save", wait=2)
    expect(read("main.js").split() == "let a = 40; console.log(a + 2)".split(), f"the file holds {read('main.js')!r}")
    shot("31-edited")


def undo():
    type_text(" x", wait=1)
    tap("Undo", wait=1)
    tap("Save", wait=2) if find("Save", timeout=1) else None
    expect(" x" not in read("main.js"), "undo left the typing in place")


def autocomplete():
    """The first time, this also installs the JavaScript language server from npm."""
    wait_until(lambda: "typescript-language-server" in app("ls files/lsp/node_modules/.bin 2>/dev/null"), 240, "the language server was not installed")
    time.sleep(15)
    key("ENTER")
    type_text("console.", wait=1)
    type_text("wa", wait=4)
    shot("32-autocomplete")
    tap("warn", wait=1)
    tap("Save", wait=2)
    expect("console.warn" in read("main.js"), f"the file holds {read('main.js')!r}")


def problems():
    key("ENTER")
    type_text("let a = 1;", wait=6)
    hide_keyboard()
    open_terminal()
    hide_keyboard()
    tap("Problems", wait=2)
    expect(find("redeclare", contains=True, timeout=20), "the doubled variable is not reported")
    shot("33-problems")
    tap("Save", wait=2)


def type_in_terminal(command, wait):
    type_text(command)
    key("ENTER", wait)


def terminal():
    app(f"mkdir -p {PROJECT} && echo '{{\"name\":\"tour\",\"scripts\":{{\"say\":\"node say.js\"}}}}' > {PROJECT}/package.json")
    app(f"echo 'console.log(process.argv.slice(2).join())' > {PROJECT}/say.js")
    open_terminal()
    type_in_terminal("node -p 40+2 > node.txt", 6)
    expect(read("node.txt").strip() == "42", f"node answered {read('node.txt')!r}")
    type_in_terminal("npm run say -- one 'two words' > npm.txt", 15)
    expect("one,two words" in read("npm.txt"), f"npm run gave {read('npm.txt')!r}")
    type_in_terminal("git --version > git.txt", 4)
    expect("git version" in read("git.txt"), f"git answered {read('git.txt')!r}")
    shot("34-terminal")
    hide_keyboard()


def run_panel():
    open_panel("Run", "Stop what is running")
    shot("35-run")
    tap("say", contains=True, wait=8)
    shot("36-run-output")


def run_blocks():
    """Each piece of code leaves its answer in a file, since the terminal can't be read from here."""
    put = "require(`fs`).writeFileSync(`{0}.txt`, String({1}))"
    code = "\n".join(["const base = 40", "", "// %% one", put.format("one", 1), "// %% two", put.format("two", 2), "",
                      "// %% all", put.format("all", "base + 2"), ""])
    note = "# Notes\n\n```js\n" + put.format("note", 3) + "\n```\n"
    for name, text in {"cells.js": code, "note.md": note}.items():
        data = base64.b64encode(text.encode()).decode()
        app(f"echo {data} | base64 -d > {PROJECT}/{name}")
    open_panel("Explorer", "New file")
    tap("More")
    tap("Refresh", wait=2)
    tap("cells.js", last=True, wait=3)
    shot("36-run-marks")
    tap("Run line 5", wait=6)
    expect(read("two.txt") == "2", "the second cell did not run")
    expect(not read("one.txt"), "the first cell ran as well")
    expect("run_block" not in app(f"ls {PROJECT}"), "the helper file was left behind")
    tap("Run the file", wait=6)
    expect(read("one.txt") == "1" and read("all.txt") == "42", "the whole file did not run")
    open_panel("Explorer", "New file")
    tap("note.md", last=True, wait=3)
    tap("Run line 3", wait=6)
    expect(read("note.txt") == "3", "the Markdown block did not run")
    shot("36-run-note")


def git():
    open_panel("Source Control", "GitHub")
    shot("37-git-none")
    tap("Create", contains=True, last=True, wait=3)
    tap("What did you change?")
    fill("First commit")
    hide_keyboard()
    tap("Commit everything", wait=4)
    expect("First commit" in read(".git/logs/HEAD"), "nothing was committed")
    app(f"echo more >> {PROJECT}/say.js")
    tap("More")
    tap("Refresh", wait=2)
    shot("38-git-changes")
    tap("Stage say.js", wait=2)
    expect(find("Commit 1 staged", timeout=5), "the file was not staged")
    tap("Unstage say.js", wait=2)
    expect(find("Stage say.js", timeout=5), "the file was not unstaged")


def clone():
    hide_keyboard()
    open_panel("Projects", "Clone a repository")
    tap("Clone a repository")
    tap("https://github.com/user/repo")
    fill("https://github.com/octocat/Hello-World")
    tap("Clone", last=True, wait=3)
    wait_until(lambda: "README" in app("ls files/projects/Hello-World 2>/dev/null"), 60, "the clone did not arrive")
    time.sleep(2)
    shot("39-cloned")
    open_panel("Projects", "Options for tour")
    tap("tour", last=True, wait=2)


def browser():
    app(f"echo 'require(\"http\").createServer((q,s)=>s.end(\"<h1>Served here</h1><script>console.log(\\\"from the page\\\")</script>\")).listen(3000)' > {PROJECT}/server.js")
    close_panel()
    open_terminal()
    type_in_terminal("node server.js &", 5)
    hide_keyboard()
    tap("Browser", wait=2)
    tap("Address or port")
    fill("3000")
    key("ENTER", 5)
    expect(find("Served here", timeout=10), "the page did not load")
    tap("Console", wait=2)
    expect(find("from the page", timeout=5), "console.log did not reach the console tab")
    shot("40-browser")
    tap("Close browser")


def unsaved_text_survives():
    hide_keyboard()
    open_panel("Explorer", "New file")
    tap("main.js", last=True, wait=2)
    w, h = screen_size()
    tap_at(w // 2, h // 4, wait=2)
    type_text("KEEPME", wait=1)
    key("HOME", 3)
    sh(f"am kill {PKG}")
    time.sleep(1)
    sh(f"am force-stop {PKG}")
    launch()
    time.sleep(6)
    shot("41-restored")
    expect(find("KEEPME", contains=True), "the unsaved text is gone")
    expect("KEEPME" not in read("main.js"), "it was saved without being asked")


def closing_asks():
    hide_keyboard()
    tap("Close main.js", last=True, wait=1)
    expect(find("Don't save"), "closing did not ask about unsaved changes")
    shot("42-unsaved")
    tap("Don't save", wait=1)
    expect(not find("KEEPME", contains=True, timeout=1), "the file is still open")


def language():
    """Installs a small language with its language server and runs it."""
    open_panel("Marketplace", "npm packages", 4)
    tap("Search languages", contains=True)
    type_text("lua", wait=6)
    hide_keyboard()
    shot("43-lua")
    tap("Install", wait=2)
    if find("With autocomplete", timeout=2):
        tap("With autocomplete")
    wait_until(lambda: "lua" in app("ls files/usr/bin | grep -i lua"), 300, "lua was not installed")
    shot("44-lua-installed")


def main():
    adb("logcat", "-c", "-b", "all")
    launch()
    if not find("Explorer", timeout=5):
        r.step("first start", first_start)
        r.step("welcome", leave_welcome)
    if find("Hide panel", timeout=1):
        tap("Hide panel")
    for step in (new_project, edit_and_save, undo, autocomplete, problems, terminal, run_panel, run_blocks, git, clone, browser,
                 unsaved_text_survives, closing_asks, language):
        r.step(step.__name__.replace("_", " "), step)
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
