#!/usr/bin/env bash
# Signs every APK in a folder and checks the result.
#
#   tools/release/sign.sh <folder with unsigned APKs> <output folder> <version>
#
# Environment:
#   KODRIX_KEYSTORE, KODRIX_KEYSTORE_PASSWORD          the release key
#   KODRIX_OLD_KEYSTORE, KODRIX_OLD_KEYSTORE_PASSWORD  the key that signed 1.1.2 (optional)
#
# With the old key, the APKs carry a proof that it handed over to the release key, so Android
# installs them over 1.1.2. Without it people have to uninstall 1.1.2 first.
set -euo pipefail

in=$1 out=$2 version=$3
: "${KODRIX_KEYSTORE:?is not set}" "${KODRIX_KEYSTORE_PASSWORD:?is not set}"
export KODRIX_KEYSTORE_PASSWORD
tool() { command -v "$1" || find "${ANDROID_HOME:?}/build-tools" -type f -name "$1" | sort -V | tail -n1; }
apksigner=$(tool apksigner)
zipalign=$(tool zipalign)

signers=(--ks "$KODRIX_KEYSTORE" --ks-pass env:KODRIX_KEYSTORE_PASSWORD)
if [ -n "${KODRIX_OLD_KEYSTORE:-}" ]; then
  export KODRIX_OLD_KEYSTORE_PASSWORD
  lineage=$(mktemp -u)
  trap 'rm -f "$lineage"' EXIT
  "$apksigner" rotate --out "$lineage" \
    --old-signer --ks "$KODRIX_OLD_KEYSTORE" --ks-pass env:KODRIX_OLD_KEYSTORE_PASSWORD \
    --new-signer --ks "$KODRIX_KEYSTORE" --ks-pass env:KODRIX_KEYSTORE_PASSWORD
  signers=(--ks "$KODRIX_OLD_KEYSTORE" --ks-pass env:KODRIX_OLD_KEYSTORE_PASSWORD --next-signer "${signers[@]}"
    --lineage "$lineage" --rotation-min-sdk-version 28)
fi

mkdir -p "$out"
for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
  apk=$(find "$in" -name '*.apk' | grep -E -- "[-_]$abi[-_.]" | head -n1 || true)
  [ -n "$apk" ] || { echo "No APK for $abi in $in" >&2; exit 1; }
  signed="$out/kodrix-$version-$abi.apk"
  "$zipalign" -f -p 4 "$apk" "$signed"
  "$apksigner" sign --min-sdk-version 28 "${signers[@]}" "$signed"
  "$apksigner" verify --min-sdk-version 28 --print-certs "$signed" | grep -i 'SHA-256' | sed "s/^/$abi: /"
done
(cd "$out" && sha256sum kodrix-*.apk > SHA256SUMS)
