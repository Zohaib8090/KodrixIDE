"""Compiles and runs the same small programs on a real ARM processor.

The emulator in CI is an x86_64 one, while phones are ARM. This takes the same packages as
Marketplace and runs them in Termux's own container image on an ARM machine: once freely, and once
with only the system calls Android allows an app. It says that the packages work on ARM, not that Kodrix sets them up right: the emulator tests check that part.

    arm-packages.py [tool...]   the named languages or all of them, one container each
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(__file__))
from language_cases import CASES

SOURCE = "shared/src/androidMain/kotlin/com/kodrix/zohaib/runtime/BuiltinCatalog.kt"
IMAGE = "termux/termux-docker:aarch64"
HERE = os.path.dirname(os.path.abspath(__file__))


def run(args, timeout=1500):
    try:
        p = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        return p.stdout.decode(errors="replace")
    except subprocess.TimeoutExpired as e:
        return (e.stdout or b"").decode(errors="replace") + "(stopped, it took too long)"


def quoted(command):
    return json.dumps(command).replace("$", chr(92) + "$")


def check(tool, entry, extra):
    case = CASES[tool]
    server = entry.get("lsp") or {}
    here = server.get("command", ["%node%"])[0].startswith("%install%")
    packages = entry["versions"][0]["packages"] + extra + (server.get("packages", []) if here else [])
    env = " ".join(f'{k}="{v}"' for k, v in entry.get("env", {}).items() if "%install%" not in v)
    links = [b.split("=") for b in entry["binaries"] if "=" in b and "/" not in b]
    tests = [(command, expected) for command, expected in case.get("run", [])]
    texts = {**case["files"], **case.get("more", {})}
    if here:
        command = " ".join(server["command"]).replace("%install%", "$PREFIX")
        for path, expected in case.get("suggest", []):
            language = entry["languages"].get(path.rsplit(".", 1)[-1], tool)
            tests.append((f"python3 /tools/lsp_probe.py {path} {len(texts[path].partition('¦')[0])} {language} '{expected}' {command}", "SUGGESTED"))
    name = f"kodrix-{tool}"
    with tempfile.TemporaryDirectory() as folder:
        for path, text in texts.items():
            os.makedirs(os.path.dirname(f"{folder}/{path}") or folder, exist_ok=True)
            with open(f"{folder}/{path}", "w") as f:
                f.write(text.replace("¦", ""))
        os.chmod(folder, 0o755)
        # One place for the packages: a mirror picked at random can be slow or refuse.
        setup = ["echo 'deb https://packages.termux.dev/apt/termux-main stable main' > $PREFIX/etc/apt/sources.list",
                 "export DEBIAN_FRONTEND=noninteractive",
                 "for i in 1 2 3; do apt-get update && apt-get -y -o Dpkg::Options::=--force-confnew dist-upgrade && break; sleep 15; done >$HOME/log 2>&1",
                 f"apt-get install -y {' '.join(packages + ['ca-certificates', 'python'])} >>$HOME/log 2>&1 || {{ tail -5 $HOME/log; exit 9; }}",
                 "mkdir -p $HOME/tmp && cp -r /work $HOME/work"]
        setup += [f"ln -sf $PREFIX/bin/{b} $PREFIX/bin/{a}" for a, b in links]
        if here and "pack" in case and "files_from_web" not in case:
            setup.append(f"(cd $HOME/work && {env} sh -c {quoted(case['pack'])}) >/dev/null 2>&1")
        programs = [f"echo '=== {i}'; {env} sh -c {quoted(c)} 2>&1" for i, (c, _) in enumerate(tests)]
        with open(f"{folder}/programs.sh", "w") as f:
            f.write("cd $HOME/work\n" + "\n".join(programs) + "\n")
        with open(f"{folder}/settings.json", "w") as f:
            json.dump(case.get("settings", {}), f)
        # /bin leads to /system/bin on a phone.
        shell = f"{folder}/system-bin"
        os.mkdir(shell)
        os.symlink("/system/bin/sh", f"{shell}/sh")
        # Part of every phone, but not of the container.
        with open(f"{folder}/getprop", "w") as f:
            f.write("#!/system/bin/sh\necho 34\n")
        os.chmod(f"{folder}/getprop", 0o755)
        os.mkdir(f"{folder}/cacerts")
        for certificate in glob.glob("/etc/ssl/certs/*.0"):
            shutil.copy(certificate, f"{folder}/cacerts")
        # First freely, so that programs can download what they need, then like an app.
        steps = setup + ["bash /work/programs.sh", "echo '=== LIKE AN APP'",
                         # 435 is clone3, which Android does not allow.
                         "python3 /tools/as_app.py python3 -c 'import ctypes; ctypes.CDLL(None).syscall(435, 0, 0)' || echo LIMITS WORK",
                         "python3 /tools/as_app.py bash /work/programs.sh"]
        out = run(["docker", "run", "--name", name, "--security-opt", "seccomp=unconfined", "-v", f"{folder}:/work:ro", "-v", f"{HERE}:/tools:ro",
                   "-v", f"{shell}:/bin:ro", "-v", f"{folder}/getprop:/system/bin/getprop:ro",
                   "-v", f"{folder}/cacerts:/system/etc/security/cacerts:ro", IMAGE, "bash", "-lc", "\n".join(steps)])
        run(["docker", "rm", "-f", name])
    first, _, second = out.partition("=== LIKE AN APP\n")
    lines = []
    if "LIMITS WORK" not in out:
        lines.append(f"FAIL  {tool}: Android's limits were not in place, so running as an app proves nothing")
    for where, out in (("", first), (", as an app", second)):
        parts = re.split(r"=== \d+\n", out)[1:]
        for i, (command, expected) in enumerate(tests):
            answer = parts[i] if i < len(parts) else out
            ok = i < len(parts) and expected in answer
            title = f"suggest {expected and command.split(chr(39))[1]}" if "lsp_probe" in command else command.split(" && ")[0]
            lines.append(("PASS  " if ok else "FAIL  ") + f"{tool}: {title}{where}" + ("" if ok else f"  ({answer.strip()[-400:]})"))
    print("\n".join(lines), flush=True)
    return "\n".join(lines)


def main():
    source = open(SOURCE).read()
    tools = json.loads(source.split('"""')[1])
    extra = {k: re.findall(r'"([^"]+)"', v) for k, v in re.findall(r'"(\w+)" to listOf\(([^)]*)\)', source)}
    subprocess.run(["docker", "pull", "-q", IMAGE], check=True)
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(lambda t: check(t, tools[t], extra.get(t, [])), [t for t in sys.argv[1:] or CASES if t in tools and (CASES[t].get("run") or CASES[t].get("suggest"))]))
    return 1 if any(line.startswith("FAIL") for r in results for line in r.splitlines()) else 0


if __name__ == "__main__":
    sys.exit(main())
