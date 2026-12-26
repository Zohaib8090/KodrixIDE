"""Compiles and runs the same small programs on a real ARM processor.

The emulator in CI is an x86_64 one, while phones are ARM. This takes the same packages as
Marketplace and runs them in Termux's own container image on an ARM machine. It says that the
packages work on ARM, not that Kodrix sets them up right: the emulator tests check that part.

    arm-packages.py            all languages, one container each
"""
import json
import os
import re
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(__file__))
from language_cases import CASES

SOURCE = "shared/src/androidMain/kotlin/com/kodrix/zohaib/runtime/BuiltinCatalog.kt"
IMAGE = "termux/termux-docker:aarch64"


def check(tool, entry, extra):
    version = entry["versions"][0]
    packages = version["packages"] + extra
    env = " ".join(f'{k}="{v}"' for k, v in entry.get("env", {}).items() if "%install%" not in v)
    links = [b.split("=") for b in entry["binaries"] if "=" in b and "/" not in b]
    with tempfile.TemporaryDirectory() as folder:
        for path, text in CASES[tool]["files"].items():
            os.makedirs(os.path.dirname(f"{folder}/{path}") or folder, exist_ok=True)
            with open(f"{folder}/{path}", "w") as f:
                f.write(text)
        os.chmod(folder, 0o755)
        steps = [f"export TERMUX_PKG_NO_MIRROR_SELECT=1; for i in 1 2 3; do yes | pkg upgrade -y >/dev/null 2>&1 && break; sleep 20; done; yes | pkg install -y {' '.join(packages + ['ca-certificates', 'pkg-config'])} >/dev/null 2>$HOME/err || {{ tail -5 $HOME/err; exit 9; }}",
                 "mkdir -p $HOME/tmp && cp -r /work $HOME/work && cd $HOME/work"]
        # Part of every phone, but not of the container.
        steps.append("command -v getprop >/dev/null || { printf '#!/system/bin/sh\\necho 30\\n' > $PREFIX/bin/getprop; chmod 755 $PREFIX/bin/getprop; }")
        steps += [f"ln -sf $PREFIX/bin/{b} $PREFIX/bin/{a}" for a, b in links]
        steps += [f"echo '=== {i}'; {env} sh -c {json.dumps(c).replace('$', chr(92) + '$')} 2>&1" for i, (c, _) in enumerate(CASES[tool].get("run", []))]
        try:
            p = subprocess.run(["docker", "run", "--rm", "--security-opt", "seccomp=unconfined", "-v", f"{folder}:/work:ro", IMAGE, "bash", "-lc", "\n".join(steps)],
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=1200)
            out = p.stdout.decode(errors="replace")
        except subprocess.TimeoutExpired as e:
            out = (e.stdout or b"").decode(errors="replace") + "(stopped after 20 minutes)"
    parts = re.split(r"=== \d+\n", out)[1:]
    lines = []
    for i, (command, expected) in enumerate(CASES[tool].get("run", [])):
        answer = parts[i] if i < len(parts) else out
        ok = i < len(parts) and expected in answer
        lines.append(("PASS  " if ok else "FAIL  ") + f"{tool}: {command.split(' && ')[0]}" + ("" if ok else f"  ({answer.strip()[-400:]})"))
    return "\n".join(lines)


def main():
    source = open(SOURCE).read()
    tools = json.loads(source.split('"""')[1])
    extra = {k: re.findall(r'"([^"]+)"', v) for k, v in re.findall(r'"(\w+)" to listOf\(([^)]*)\)', source)}
    subprocess.run(["docker", "pull", "-q", IMAGE], check=True)
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(lambda t: check(t, tools[t], extra.get(t, [])), [t for t in CASES if t in tools and CASES[t].get("run")]))
    print("\n".join(results))
    return 1 if any(line.startswith("FAIL") for r in results for line in r.splitlines()) else 0


if __name__ == "__main__":
    sys.exit(main())
