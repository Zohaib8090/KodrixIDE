"""Runs a command with only the system calls Android 14 allows an app, on a 64-bit ARM computer.

Android ends an app's program that uses any other call ("Bad system call"). Termux's container has
no such limit, so without this a program can pass there and still die on a phone.

    as_app.py <command> [argument...]
"""
import ctypes
import os
import struct
import sys

LIST = os.path.join(os.path.dirname(os.path.abspath(__file__)), "android14-arm64-syscalls.txt")
LOAD, EQUAL, RETURN = 0x20, 0x15, 0x06
ALLOW, TRAP = 0x7FFF0000, 0x00030000

numbers = [int(line.split()[0]) for line in open(LIST) if line[0] != "#"]
code = [(LOAD, 0, 0, 0)]  # the call's number
for number in numbers:
    code += [(EQUAL, 0, 1, number), (RETURN, 0, 0, ALLOW)]
code.append((RETURN, 0, 0, TRAP))
program = ctypes.create_string_buffer(b"".join(struct.pack("HBBI", *line) for line in code))


class Filter(ctypes.Structure):
    _fields_ = [("length", ctypes.c_ushort), ("code", ctypes.c_void_p)]


libc = ctypes.CDLL(None, use_errno=True)
PR_SET_NO_NEW_PRIVS, PR_SET_SECCOMP, SECCOMP_MODE_FILTER = 38, 22, 2
rules = Filter(len(code), ctypes.addressof(program))
if libc.prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) or libc.prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, ctypes.byref(rules)):
    sys.exit(f"the limits could not be set: {os.strerror(ctypes.get_errno())}")
os.execvp(sys.argv[1], sys.argv[1:])
