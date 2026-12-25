#!/usr/bin/env bash
# Stops a release whose APKs are not what they claim to be.
#
#   tools/release/check-apks.sh <folder> <version>
set -euo pipefail

folder=$1 version=$2
aapt=$(command -v aapt || find "${ANDROID_HOME:?}/build-tools" -type f -name aapt | sort -V | tail -n1)
bad=0
problem() { echo "PROBLEM  $*" >&2; bad=1; }

for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
  apk="$folder/kodrix-$version-$abi.apk"
  [ -f "$apk" ] || { problem "$apk is missing"; continue; }
  about=$("$aapt" dump badging "$apk")
  grep -q "package: name='com.kodrix.zohaib' " <<< "$about" || problem "$abi: wrong package name"
  grep -q "versionName='$version'" <<< "$about" || problem "$abi: is not version $version"
  code=$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<< "$about" | head -n1)
  # 1.1.2 has code 4, and Android refuses to go back.
  [ "${code:-0}" -gt 4 ] || problem "$abi: version code ${code:-none} is not above 1.1.2's"
  grep -q "application-debuggable" <<< "$about" && problem "$abi: is a debug build"
  inside=$(unzip -Z1 "$apk" 'lib/*' | cut -d/ -f2 | sort -u | paste -sd' ' -)
  expected=$abi
  [ "$abi" = universal ] && expected="arm64-v8a armeabi-v7a x86 x86_64"
  [ "$inside" = "$expected" ] || problem "$abi: holds libraries for '$inside'"
  for lib in libnode_bin.so libgit_bin.so libnative-lib.so; do
    for each in $expected; do
      size=$(unzip -Zl "$apk" "lib/$each/$lib" 2>/dev/null | awk '/lib\//{print $4; exit}')
      # A Git LFS pointer that was not downloaded is about 130 bytes.
      [ "${size:-0}" -gt 10000 ] || problem "$abi: lib/$each/$lib is missing or a placeholder"
    done
  done
  echo "ok  $(basename "$apk")  code $code  $(du -h "$apk" | cut -f1)"
done
(cd "$folder" && sha256sum --quiet -c SHA256SUMS) || problem "checksums do not match"
exit $bad
