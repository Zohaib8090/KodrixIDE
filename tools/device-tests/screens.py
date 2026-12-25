"""Opens every screen of a fresh install and saves a picture of each."""
import base64
import sys
import time

from device import *

r = Report()


def first_start():
    launch()
    end = time.time() + 120
    while time.time() < end:
        shown = dump()
        for label in ("OK", "Allow", "Don't show again"):
            hit = next((n for n in shown if n.text == label and n.package != PKG), None)
            if hit:
                tap_at(*hit.center)
                break
        else:
            if any(n.package == PKG and (n.text or n.desc) not in ("", "Kodrix") for n in shown):
                time.sleep(2)
                return
        time.sleep(1)
    raise AssertionError("the app never got past its loading screen")


def leave_welcome():
    for _ in range(8):
        if find("Explorer", timeout=1):
            return
        shown = dump()
        for label in ("Got it", "I Understand & Accept", "Start coding"):
            hit = next((n for n in shown if n.text == label), None)
            if hit:
                tap_at(*hit.center, wait=1.5)
                break
        else:
            print("  on screen:", [n.text or n.desc for n in shown if n.text or n.desc][:30])
            tap_at(540, 2100)
    raise AssertionError("still on the welcome screen")


def make_project():
    tap("Projects")
    shot("02-projects-empty")
    add = find("New project", timeout=2)
    if add:
        tap_at(*add.center)
    else:  # older builds: the + has no name, it sits left of "Clone Git"
        clone = find("Clone Git")
        tap_at(clone.center[0] - 84, clone.center[1])
    shot("03-new-project")
    tap("my-project")
    type_text("demo")
    tap("Create", wait=3)


def add_files():
    app("mkdir -p files/projects/demo/src")
    files = {
        "index.html": "<!doctype html>\n<html>\n  <head>\n    <title>Demo</title>\n  </head>\n  <body>\n    <h1>Hello</h1>\n  </body>\n</html>\n",
        "main.js": "// says hello\nfunction greet(name) {\n  if (name) {\n    return `Hello ${name}`;\n  }\n  return \"https://example.com\";\n}\n\nconsole.log(greet(\"Kodrix\"));\n",
        "README.md": "# Demo\n\nA small project.\n",
        "src/app.py": "def add(a, b):\n    # adds two numbers\n    return a + b\n\nprint(add(2, 3))\n",
    }
    for path, text in files.items():
        data = base64.b64encode(text.encode()).decode()
        app(f"echo {data} | base64 -d > files/projects/demo/{path}")
    return app("ls -R files/projects/demo").replace("\n", " ")


def side(label, name, wait=1.5):
    def go():
        tap(label, wait=wait)
        shot(name)
    return go


def open_file():
    open_panel("Explorer", "New file")
    if not find("main.js", timeout=2):
        tap("More")
        tap("Refresh", wait=2)
    shot("04-explorer")
    tap("main.js", last=True, wait=3)
    shot("05-file-open")


def file_menu():
    open_panel("Explorer", "New file")
    n = find("main.js", timeout=3, last=True)
    row = [m for m in dump() if m.box[0] > n.box[2] - 5 and abs(m.center[1] - n.center[1]) < 30 and m.package == PKG]
    if row:
        tap_at(*row[0].center)
        shot("06-file-menu")
        key("BACK")


def main():
    adb("logcat", "-c", "-b", "all")
    r.step("first start", first_start)
    shot("00-first-start")
    r.step("welcome", leave_welcome)
    shot("01-home")
    r.step("new project", make_project)
    r.step("add files", add_files)
    r.step("open a file", open_file)
    r.step("file menu", file_menu)
    r.step("git", side("Source Control", "08-git"))
    r.step("search", side("Search", "09-search"))
    r.step("run", side("Run", "10-run"))
    r.step("marketplace", side("Marketplace", "11-marketplace", 12))
    r.step("npm", side("npm packages", "12-npm"))
    r.step("ai", side("AI Assistant", "13-ai", 3))
    r.step("settings", side("Settings", "16-settings"))

    def settings_rest():
        for i in range(1, 4):
            sh("input swipe 700 1900 700 700 400")
            time.sleep(1)
            shot(f"17-settings-{i}")
    r.step("rest of settings", settings_rest)
    r.step("back closes the panel", lambda: hide_keyboard() or key("BACK", 1.5) or shot("18-editor"))
    r.step("browser", side("Browser", "15-browser", 3))
    r.step("browser closes", lambda: tap("Close browser", wait=1) and None)
    r.step("terminal", lambda: open_terminal() or hide_keyboard() or shot("19-terminal"))
    for tab, name in (("Problems", "20-problems"), ("Console", "21-console"), ("Ports", "22-ports"), ("App log", "23-log")):
        r.step(tab.lower(), side(tab, name))
        if tab == "Console":  # the last tabs are off to the side
            sh("input swipe 900 " + str(find("Console").center[1]) + " 300 " + str(find("Console").center[1]) + " 300")
    print("\n".join(sorted({n.text or n.desc for n in dump()} - {""})))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
