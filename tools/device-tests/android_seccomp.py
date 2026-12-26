"""Writes the list of system calls that Android lets an app use, which as_app.py goes by.

The lists are the ones Android itself is built from. Run it on Linux with the kernel headers.

    android_seccomp.py > android14-arm64-syscalls.txt
"""
import re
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


if __name__ == "__main__":
    header = open("/usr/include/asm-generic/unistd.h").read()
    numbers = {n: int(v) for n, v in re.findall(r"#define __NR(?:3264)?_(\w+)\s+(\d+)\b", header)}
    numbers["newfstatat"] = numbers["fstatat"]
    print("# System calls Android 14 allows an app on arm64, from bionic's SYSCALLS.TXT and SECCOMP_*.TXT.")
    print("# Written by android_seccomp.py.")
    for number, name in sorted((numbers[n], n) for n in allowed()):
        print(number, name)
