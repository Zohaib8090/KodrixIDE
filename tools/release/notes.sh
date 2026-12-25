#!/usr/bin/env bash
# Prints one version's part of CHANGELOG.md, for the release page.
set -euo pipefail
version=$1
text=$(awk -v v="$version" '/^## /{on = index($0, "[" v "]") > 0; next} on' "$(dirname "$0")/../../CHANGELOG.md")
[ -n "${text//[[:space:]]/}" ] || { echo "CHANGELOG.md has no section for $version" >&2; exit 1; }
printf '%s\n' "$text"
