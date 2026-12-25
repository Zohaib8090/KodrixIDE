# Does Claude Code start on Android?

A small throwaway app that starts the official, unmodified Claude Code file from npm inside an Android app process.
The file is checked against npm's integrity hash and is never changed. Only its surroundings are supplied:
a musl loader, a shell, and a local proxy that looks up names, because Android has no /etc/resolv.conf.
No account is used: a stand-in server on the build machine plays the API.
