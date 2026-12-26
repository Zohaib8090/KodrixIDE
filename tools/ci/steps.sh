#!/usr/bin/env bash
# Runs a device test and puts its results on the run's summary page.
set -uo pipefail
log=$(mktemp)
python3 "$@" 2>&1 | sed -u "s/\x00//g; s/\x1b\[[0-9;]*m//g" | tee "$log"
code=${PIPESTATUS[0]}
text=$(grep -vE '^(PASS|$)' "$log" | head -c 3500)
passed=$(grep -c '^PASS' "$log")
text="$passed passed"$'\n'"$text"
text=${text//'%'/'%25'}
level=notice; [ "$code" = 0 ] || level=error
echo "::$level title=$(basename "$1")::${text//$'\n'/'%0A'}"
exit "$code"
