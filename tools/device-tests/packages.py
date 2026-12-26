"""Checks that every language in Marketplace can be put together for each kind of processor: all its
packages and what they depend on are in the package index. Needs no phone; it looks at the same
catalog, registry and index as the app.
"""
import json
import re
import sys
import urllib.request

MIRRORS = ["https://packages-cf.termux.dev/apt/termux-main", "https://packages.termux.dev/apt/termux-main",
           "https://grimler.se/termux/termux-main"]
REGISTRY = "https://raw.githubusercontent.com/Zohaib8090/KodrixMarketplace/main/versions.json"
SOURCE = "shared/src/androidMain/kotlin/com/kodrix/zohaib/runtime/BuiltinCatalog.kt"
IGNORED = {"termux-tools", "termux-exec", "termux-keyring", "termux-am", "termux-am-socket", "termux-core", "termux-licenses", "apt", "dpkg"}


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "kodrix"}), timeout=60).read().decode()


def index(arch):
    for mirror in MIRRORS:
        try:
            text = fetch(f"{mirror}/dists/stable/main/binary-{arch}/Packages")
            break
        except OSError as e:
            print(mirror, e)
    packages, provided = {}, {}
    for block in text.split("\n\n"):
        fields = dict(re.findall(r"^([A-Za-z-]+): (.*)$", block, re.M))
        if "Package" in fields:
            packages[fields["Package"]] = fields
            for name in fields.get("Provides", "").split(","):
                provided.setdefault(name.split("(")[0].strip(), fields["Package"])
    return packages, provided


def resolve(roots, packages, provided):
    done, missing, todo = {}, [], list(roots)
    while todo:
        name = todo.pop()
        name = name if name in packages else provided.get(name, name)
        if name in done or name in IGNORED:
            continue
        if name not in packages:
            missing.append(name)
            continue
        done[name] = packages[name]
        for wanted in filter(None, packages[name].get("Depends", "").split(",")):
            options = [o.split("(")[0].strip() for o in wanted.split("|")]
            todo.append(next((o for o in options if o in packages or o in provided or o in IGNORED), options[0]))
    return done, missing


def main():
    source = open(SOURCE).read()
    tools = json.loads(source.split('"""')[1])
    extra = {k: re.findall(r'"([^"]+)"', v) for k, v in re.findall(r'"(\w+)" to listOf\(([^)]*)\)', source)}
    tools.update({k: v for k, v in json.loads(fetch(REGISTRY)).items() if not k.startswith("_")})
    bad = 0
    for arch in ("aarch64", "arm", "x86_64"):
        packages, provided = index(arch)
        line = []
        for tool, entry in tools.items():
            for version in entry.get("versions", []):
                if not version.get("packages"):
                    continue
                roots = version["packages"] + extra.get(tool, []) + entry.get("lsp", {}).get("packages", [])
                done, missing = resolve(roots, packages, provided)
                size = sum(int(p.get("Size", 0)) for p in done.values()) // 1_000_000
                main_package = packages.get(version.get("versionPackage", version["packages"][0]), {})
                line.append(f"{tool} {main_package.get('Version', '-')} {size} MB" + (f" MISSING {missing}" if missing else ""))
                bad += bool(missing) and arch == "aarch64"
        print(f"{arch}: " + "; ".join(line))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
