"""Installs an old APK, makes a project in it, installs the new APK over it and checks that
the project is still there and that the terminal still works.

    update.py <old.apk> <new.apk>
"""
import base64
import sys

from device import *
from screens import first_start, leave_welcome


def version():
    out = sh(f"dumpsys package {PKG}")
    return re.search(r"versionName=(\S+)", out).group(1)


def install(apk, *flags):
    out = adb("install", *flags, apk, timeout=300)
    if "Success" not in out:
        raise AssertionError(out.strip() or "adb install said nothing")
    return version()


def old_app(apk):
    detail = install(apk, "-g")
    launch()
    time.sleep(15)  # its first start unpacks Node and npm
    shot("1-old-app")
    app("mkdir -p files/projects/kept")
    text = base64.b64encode(b"kept from the old version\n").decode()
    app(f"echo {text} | base64 -d > files/projects/kept/kept.txt")
    if "kept.txt" not in app("ls files/projects/kept"):
        raise AssertionError("could not write into the old app")
    sh(f"am force-stop {PKG}")
    return detail


def project_is_there():
    open_panel("Projects", "Options for kept")
    tap("kept", last=True, wait=2)
    open_panel("Explorer", "New file")
    tap("kept.txt", last=True, wait=3)
    if not find("kept from the old version", contains=True):
        raise AssertionError("the file does not show its text")
    shot("3-project-kept")


def terminal_works():
    """The terminal's text can't be read from outside, so a command leaves its answer in a file."""
    open_terminal()
    time.sleep(5)
    type_text("node -p 40+2 > answer.txt; git --version >> answer.txt")
    key("ENTER", 8)
    shot("4-terminal")
    hide_keyboard()
    open_panel("Explorer", "New file")
    if not find("answer.txt", timeout=2):
        tap("More")
        tap("Refresh", wait=2)
    tap("answer.txt", last=True, wait=3)
    shot("5-answer")
    node = find("git version", contains=True)
    if node is None or "42" not in node.text:
        raise AssertionError(f"the terminal answered {node and node.text!r}")


def main(old, new):
    adb("logcat", "-c", "-b", "all")
    r = Report()
    r.step("install the old version", lambda: old_app(old))
    r.step("update", lambda: install(new, "-r"))
    r.step("first start after the update", first_start)
    shot("2-after-update")
    r.step("welcome", leave_welcome)
    r.step("the project is still there", project_is_there)
    r.step("node and git run in the terminal", terminal_works)
    return r.finish()


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
