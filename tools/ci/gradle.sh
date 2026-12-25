#!/usr/bin/env bash
# Runs Gradle and, when it fails, puts the compiler errors and failed tests on the run's summary page.
set -uo pipefail
log=$(mktemp)
./gradlew --no-daemon "$@" 2>&1 | tee "$log"
code=${PIPESTATUS[0]}
if [ "$code" != 0 ]; then
  found=$( { grep -E '^e: ' "$log" | sed "s#file://$PWD/##"; grep -E -A4 ' FAILED$' "$log"; grep -A8 '^\* What went wrong' "$log"; } | head -c 30000)
  found=${found//'%'/'%25'}
  echo "::error title=Gradle::${found//$'\n'/'%0A'}"
fi
exit "$code"
