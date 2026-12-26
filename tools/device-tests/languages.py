"""Installs one language from Marketplace and checks it the way someone would use it: compile and
run a program, use a downloaded library, and get suggestions in the editor.

    languages.py <tool>

Commands go through the app's own SSH server, so they run with the app's rights and settings.
`kodrix install` and `kodrix complete` use the same code as Marketplace and the editor.
"""
import json
import shlex
import sys
import urllib.request

from device import *
from language_cases import CASES
from screens import first_start, leave_welcome

KEY = "/tmp/kodrix-test-key"
tool = sys.argv[1]
case = CASES[tool]
root = f"files/projects/{tool}"


def ssh(command, timeout=120):
    """(exit code, everything it printed)."""
    try:
        p = subprocess.run(
            ["ssh", "-i", KEY, "-p", "8022", "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null",
             "-o", "LogLevel=ERROR", "-o", "ServerAliveInterval=15", "kodrix@127.0.0.1", command],
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        return p.returncode, p.stdout.decode(errors="replace")
    except subprocess.TimeoutExpired as e:
        return -1, (e.stdout or b"").decode(errors="replace") + f"\n(stopped after {timeout} s)"


def push(path, text):
    local = "/tmp/kodrix-file"
    with open(local, "w") as f:
        f.write(text)
    adb("push", local, "/data/local/tmp/kodrix-file", check=True)
    app(f"mkdir -p {shlex.quote(os.path.dirname(path))}")
    sh(f"cat /data/local/tmp/kodrix-file | run-as {PKG} sh -c 'cat > {path}'")


def open_ssh():
    """Turns developer mode and the SSH server on, as the switches in Settings do."""
    if not os.path.exists(KEY):
        subprocess.run(["ssh-keygen", "-q", "-t", "ecdsa", "-N", "", "-f", KEY], check=True)
    sh(f"am force-stop {PKG}")
    push("files/ssh/authorized_keys", open(KEY + ".pub").read())
    push("shared_prefs/ssh_server.xml", '<map><boolean name="enabled" value="true" /></map>')
    prefs = app("cat shared_prefs/kodrix_settings.xml")
    if "<map />" in prefs:
        prefs = prefs.replace("<map />", "<map></map>")
    prefs = re.sub(r'<(string|boolean) name="(active_project|beta_mode)"[^\n]*\n', "", prefs)
    prefs = prefs.replace("</map>", f'<boolean name="beta_mode" value="true" />\n<string name="active_project">{tool}</string>\n</map>')
    push("shared_prefs/kodrix_settings.xml", prefs)
    write_files(case["files"])
    adb("forward", "tcp:8022", "tcp:8022")
    launch()
    for _ in range(40):
        code, out = ssh("echo ready", 20)
        if "ready" in out:
            return
        time.sleep(3)
    raise AssertionError(f"no answer from the app: {out[-300:]}")


def write_files(files):
    for path, text in files.items():
        push(f"{root}/{path}", text.replace("¦", ""))


def install():
    code, out = ssh(f"kodrix install {tool}", 1500)
    last = out.strip().splitlines()[-1] if out.strip() else "no answer"
    if code:
        raise AssertionError(out.strip()[-700:])
    size = app(f"du -sm files/versions/{tool} 2>/dev/null", 120).split()
    return f"{last}, {size[0] if size else '?'} MB"


def unavailable():
    code, out = ssh(f"kodrix install {tool}", 300)
    if "No installable version" not in out:
        raise AssertionError(out.strip()[-700:])
    return f"only for {case['only']}"


def program(command, expected, timeout=600):
    began = time.time()
    code, out = ssh(f"mkdir -p ~/tmp; cd ~/projects/{tool} && {{ {command}; }}", timeout)
    if expected not in out:
        if "explain" in case:
            print(ssh(f"cd ~/projects/{tool}; {case['explain']}")[1])
        refused = [l for l in adb("logcat", "-d", "-b", "all").splitlines() if "type=1326" in l or "seccomp" in l.lower()][-2:]
        raise AssertionError(f"`{command}` ended with {code}: {out.strip()[-900:]} {refused or ''}")
    return f"{time.time() - began:.0f} s"


def offered(expected, labels):
    return any(l.strip().lstrip("•").strip().startswith(e) for e in expected.split("|") for l in labels)


def around_cursor(path):
    """The text before and after the cursor, which is at the end unless the case marks it."""
    before, _, after = {**case["files"], **case.get("more", {})}[path].partition("¦")
    return before, after


def suggestions(path, expected):
    """What the language server answers."""
    at = len(around_cursor(path)[0])
    out = ""
    for patience in (170, 60):
        code, out = ssh(f"kodrix complete /data/user/0/{PKG}/files/projects/{tool}/{path} {at}", patience)
        if offered(expected, out.splitlines()[1:]):
            return expected
        time.sleep(10)
    log = adb("logcat", "-d", "-s", "LanguageServers:*", "LspClient:*", "LspSession:*")
    raise AssertionError(f"wanted {expected}, got {out.strip()[:300]!r}; log: {log.strip()[-700:]}")


def in_editor(path, expected):
    """Opens the file, types its last two letters and looks for the list under the cursor."""
    text, after = around_cursor(path)
    sh(f"am force-stop {PKG}")
    full = f"/data/user/0/{PKG}/files/projects/{tool}/{path}"
    push(f"{root}/{path}", text[:-2] + after)
    push("files/open_files.json", json.dumps({"files": [{"path": full, "cursor": len(text) - 2}], "active": 0}))
    launch()
    name = path.split("/")[-1]
    if not find(f"Close {name}", timeout=40):
        raise AssertionError(f"{name} was not opened again")
    if find("Hide panel", timeout=3):
        tap("Hide panel")
    w, h = (int(n) for n in sh("wm size").split()[-1].split("x"))
    for _ in range(6):
        tap_at(w // 2, int(h * 0.45), wait=2)  # below the text: the cursor goes to its last line
        if "mInputShown=true" in sh("dumpsys input_method"):
            break
    for _ in range(after.count("\n")):
        key("DPAD_UP")
    key("MOVE_END")
    end = time.time() + 150
    while time.time() < end:
        type_text(text[-2:], wait=4)
        labels = [n.text for n in dump() if n.text and len(n.text) < 80]
        if offered(expected, labels):
            shot(f"suggest-{tool}-{re.sub(r'[^a-z0-9]+', '-', path.lower())}")
            return expected
        key("DEL", 0.2)
        key("DEL", 6)
    type_text(text[-2:], wait=4)
    shot(f"missing-{tool}-{path.split('/')[-1]}")
    raise AssertionError(f"no {expected} under the cursor")


def network():
    """Where the names the package managers use lead to, here and in the emulator."""
    for name in ("api.github.com", "github.com"):
        here = subprocess.run(["getent", "ahostsv4", name], stdout=subprocess.PIPE, text=True).stdout.split("\n")[0]
        print(name, "runner:", here, "emulator:", sh(f"ping -c1 -W2 {name} 2>&1 | head -1").strip())


def main():
    adb("logcat", "-c", "-b", "all")
    r = Report()
    network()
    r.step("start", lambda: first_start() or leave_welcome())
    r.step("connect", open_ssh)
    if "only" in case:
        r.step("says it is not available", unavailable)
        return r.finish()
    if tool != "web":
        r.step("install", install)
        if not r.results[-1][1] or case.get("only_installs_here"):
            return r.finish()
    for command, expected in case.get("run", []):
        r.step(f"run {command.split()[0]}", lambda: program(command, expected))
    for name, url in case.get("files_from_web", {}).items():
        urllib.request.urlretrieve(url, "/tmp/kodrix-web")
        adb("push", "/tmp/kodrix-web", "/data/local/tmp/kodrix-file", timeout=120, check=True)
        sh(f"cat /data/local/tmp/kodrix-file | run-as {PKG} sh -c 'cat > {root}/{name}'")
    if "pack" in case:
        # A second try, because a download can fail for reasons of its own.
        pack = f"{{ {case['pack']}; }}"
        r.step("get a library", lambda: program(f"{{ {pack} || {{ sleep 20; {pack}; }}; }} && echo PACKED", "PACKED"))
    if "library" in case:
        r.step("use a library", lambda: program(*case["library"]))
    if "commands" in case:
        r.step("installed command", lambda: program(*case["commands"]))
    write_files(case.get("more", {}))
    for path, expected in case.get("suggest", []):
        r.step(f"suggest {expected.split('|')[0]}", lambda: suggestions(path, expected))
    for path, expected in case.get("suggest", []):
        r.step(f"in the editor {expected.split('|')[0]}", lambda: in_editor(path, expected))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
