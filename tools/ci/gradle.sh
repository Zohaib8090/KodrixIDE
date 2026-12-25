#!/usr/bin/env bash
# Runs Gradle and, when it fails, puts the compiler errors and failed tests on the run's summary page.
set -uo pipefail
log=$(mktemp)
for pause in 60 180 0; do
  ./gradlew --no-daemon "$@" 2>&1 | tee "$log"
  code=${PIPESTATUS[0]}
  # Maven Central turns busy shared machines away for a while. Only that is worth another go.
  if [ "$code" = 0 ] || [ "$pause" = 0 ] || ! grep -q 'status code 429' "$log"; then break; fi
  sleep "$pause"
done
if [ "$code" != 0 ]; then
  found=$( { grep -E '^e: ' "$log" | sed "s#file://$PWD/shared/src/##; s#kotlin/com/kodrix/zohaib/##" | awk -F: '!seen[$2 $3]++'; grep -E -A4 ' FAILED$' "$log"; grep -A8 '^\* What went wrong' "$log"; } | head -c 30000)
  found=${found//'%'/'%25'}
  # One message holds about 4 KB, and a step may leave ten.
  while [ -n "$found" ]; do
    part=${found:0:3500}
    echo "::error title=Gradle::${part//$'\n'/'%0A'}"
    found=${found:3500}
  done
fi
exit "$code"
