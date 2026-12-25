#!/usr/bin/env bash
# Looks for the key that signed KodrixIDE 1.1.2 among the keystores on this computer.
#
#   tools/release/find-key.sh [folder ...]
#
# It only reads certificates, and changes nothing. Keystores that are not Android's standard
# debug ones ask for their password, which goes to keytool and nowhere else.
set -uo pipefail
wanted="4E:73:AD:8E:0E:24:72:11:B4:65:FC:4C:89:C8:BC:A6:CB:76:4C:DD:F4:CC:1C:3C:F8:D4:42:2A:60:1E:00:C3"
folders=("$@")
[ ${#folders[@]} -gt 0 ] || folders=("$HOME/Documents/keys" "$HOME/.android")
found=1
while IFS= read -r -d '' store <&3; do
  print=$(keytool -list -v -keystore "$store" -storepass android 2>/dev/null | grep -oE '([0-9A-F]{2}:){31}[0-9A-F]{2}' | sort -u)
  if [ -z "$print" ]; then
    read -rsp "Password for $store (Enter skips it): " password; echo
    [ -n "$password" ] || continue
    print=$(STOREPASS=$password keytool -list -v -keystore "$store" -storepass:env STOREPASS 2>/dev/null | grep -oE '([0-9A-F]{2}:){31}[0-9A-F]{2}' | sort -u)
  fi
  if grep -q "$wanted" <<< "$print"; then echo "MATCH  $store signed 1.1.2"; found=0; else echo "no     $store"; fi
done 3< <(find "${folders[@]}" -type f \( -name '*.jks' -o -name '*.keystore' -o -name '*.p12' \) -print0 2>/dev/null)
[ $found = 0 ] || echo "None of these signed 1.1.2."
exit $found
