"""Small helpers for driving the app on an emulator or phone through adb.

Only the Python standard library and `adb` are needed.
"""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "com.kodrix.zohaib"
OUT = os.environ.get("KODRIX_SHOTS", "screens")
os.makedirs(OUT, exist_ok=True)


def adb(*args, timeout=60, check=False, binary=False):
    p = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    if check and p.returncode:
        raise RuntimeError(f"adb {args[0]} failed: {p.stdout.decode()} {p.stderr.decode()}")
    return p.stdout if binary else p.stdout.decode(errors="replace")


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def app(cmd, timeout=60):
    """Runs a shell command as the app itself (debug builds only)."""
    quoted = cmd.replace("'", "'\\''")
    return sh(f"run-as {PKG} sh -c '{quoted}'", timeout)


class Node:
    def __init__(self, el):
        self.text = el.get("text") or ""
        self.desc = el.get("content-desc") or ""
        self.cls = el.get("class") or ""
        self.package = el.get("package") or ""
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", el.get("bounds")))
        self.box = (x1, y1, x2, y2)

    @property
    def center(self):
        return (self.box[0] + self.box[2]) // 2, (self.box[1] + self.box[3]) // 2


def dump():
    """What is on screen. A slow emulator's own complaints about other apps are waved away."""
    nodes = read_screen()
    if any("isn't responding" in n.text and "Kodrix" not in n.text for n in nodes):
        button = next((n for n in nodes if n.text == "Wait"), None)
        if button:
            tap_at(*button.center, wait=2)
            return read_screen()
    return nodes


def read_screen():
    for _ in range(4):
        out = sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml; rm -f /sdcard/ui.xml")
        start = out.find("<?xml")
        if start >= 0:
            try:
                return [Node(e) for e in ET.fromstring(out[start:]).iter("node")]
            except ET.ParseError:
                pass
        time.sleep(1)
    return []


def matches(node, label, contains):
    values = (node.text, node.desc)
    return any(label in v for v in values) if contains else label in values


def find(label, contains=False, timeout=8, last=False):
    end = time.time() + timeout
    while True:
        hits = [n for n in dump() if matches(n, label, contains) and n.box[2] > n.box[0]]
        if hits:
            return hits[-1] if last else hits[0]
        if time.time() > end:
            return None
        time.sleep(0.5)


def tap(label, contains=False, timeout=8, last=False, wait=0.8):
    node = find(label, contains, timeout, last)
    if node is None:
        raise AssertionError(f"not on screen: {label!r}")
    tap_at(*node.center, wait=wait)
    return node


def tap_at(x, y, wait=0.8):
    sh(f"input tap {x} {y}")
    time.sleep(wait)


def type_text(text, wait=0.5):
    escaped = re.sub(r"([\\\"'`$&|;<>()*?\[\]{}~#!])", r"\\\1", text).replace(" ", "%s")
    sh(f"input text {escaped}")
    time.sleep(wait)


def fill(text):
    """Types into a field and waits for all of it: a busy emulator shows the letters late."""
    type_text(text)
    if not find(text, contains=True, timeout=15):
        raise AssertionError(f"the field did not get {text!r}")


def key(code, wait=0.5):
    sh(f"input keyevent {code}")
    time.sleep(wait)


def hide_keyboard():
    """Back closes the keyboard, but without one it would leave the app."""
    if "mInputShown=true" in sh("dumpsys input_method"):
        key("BACK", 1.5)
    if PKG not in sh("dumpsys window | grep mCurrentFocus"):
        launch()  # Android had only a thin bar up, which lets Back through
        time.sleep(1.5)


def open_panel(label, inside, wait=1.5):
    """Opens a side panel. Pressing the button of an open one would close it."""
    if not find(inside, contains=True, timeout=0.5):
        tap(label, wait=wait)
    if not find(inside, contains=True, timeout=5):
        raise AssertionError(f"{label} did not open")


def open_terminal():
    if not find("Hide panel", timeout=0.5):
        tap("Terminal", wait=2)
    tap("Terminal", last=True, wait=2)
    esc = find("ESC", timeout=20)
    if esc is None:
        raise AssertionError("the terminal has no keys")
    tap_at(esc.center[0] + 300, esc.center[1] - 200, wait=2)


def shot(name):
    png = adb("exec-out", "screencap", "-p", binary=True)
    with open(os.path.join(OUT, f"{name}.png"), "wb") as f:
        f.write(png)


def crashes():
    """Crash reports for the app since logcat was last cleared."""
    log = adb("logcat", "-d", "-b", "crash")
    return log if PKG in log else ""


def launch():
    sh(f"am start -W -n {PKG}/{PKG}.MainActivity", timeout=90)


def visible():
    """The first texts on screen, to tell from a log what a failed step was looking at."""
    try:
        return ", ".join([n.text for n in read_screen() if n.text][:12])[:300] or "nothing"
    except Exception as e:
        return f"unknown ({type(e).__name__})"


class Report:
    """Runs named steps, keeps going after a failure and prints one line for each."""

    def __init__(self):
        self.results = []

    def step(self, name, fn):
        try:
            detail = fn()
            self.results.append((name, True, detail or ""))
        except Exception as e:  # a failed step must not hide the ones after it
            self.results.append((name, False, f"{type(e).__name__}: {e}; on screen: {visible()}"))
            shot("failed-" + re.sub(r"\W+", "-", name.lower()))
        ok, detail = self.results[-1][1:]
        print(("PASS  " if ok else "FAIL  ") + name + (f"  ({detail})" if detail else ""), flush=True)

    def finish(self):
        crash = crashes()
        if crash:
            print("FAIL  no crashes\n" + crash[:6000])
        failed = sum(not ok for _, ok, _ in self.results) + bool(crash)
        print(f"\n{len(self.results)} steps, {failed} failed")
        return 1 if failed else 0
