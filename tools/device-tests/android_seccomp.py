"""Prints a Docker seccomp profile that lets a program do what Android lets an app do.

Android kills an app's program that uses a system call missing from bionic's lists. Termux's
container has no such filter, so without this profile a program can pass there and still die on a
phone. The lists are the ones Android itself is built from.

    android_seccomp.py [arm64|x86_64] [android14-release]
"""
import json
import re
import sys
import urllib.request

BASE = "https://raw.githubusercontent.com/aosp-mirror/platform_bionic/{}/libc/{}"
GROUPS = {"arm64": {"all", "lp64", "arm64"}, "x86_64": {"all", "lp64", "x86_64"}}


def names(branch, file, arch):
    text = urllib.request.urlopen(BASE.format(branch, file), timeout=60).read().decode()
    found = set()
    for line in text.splitlines():
        m = re.match(r"^[\w\s*]*?[\s*]([\w|]+)(?::(\w+))?(?::\w+)*\s*\(.*\)\s+(\S+)$", line.split("#")[0].strip())
        if m and GROUPS[arch] & set(re.split(r"[,\s]+", m[3].strip())):
            found.add((m[2] or m[1].split('|')[0]).removeprefix("__"))
    return found


def allowed(arch="arm64", branch="android14-release"):
    blocked = names(branch, "SECCOMP_BLOCKLIST_COMMON.TXT", arch) | names(branch, "SECCOMP_BLOCKLIST_APP.TXT", arch)
    return sorted((names(branch, "SYSCALLS.TXT", arch) - blocked) | names(branch, "SECCOMP_ALLOWLIST_COMMON.TXT", arch) |
                  names(branch, "SECCOMP_ALLOWLIST_APP.TXT", arch))


def profile(*which):
    return {"defaultAction": "SCMP_ACT_TRAP", "syscalls": [{"names": allowed(*which), "action": "SCMP_ACT_ALLOW"}]}


if __name__ == "__main__":
    print(json.dumps(profile(*sys.argv[1:])))
