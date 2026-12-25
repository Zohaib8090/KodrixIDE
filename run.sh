#!/usr/bin/env bash
# Builds the app, starts an emulator, runs on-device.sh inside the app and prints what it said.
set -euo pipefail
api=34; sdk="$ANDROID_HOME"; export PATH="$sdk/platform-tools:$PATH"
manager=$(find "$sdk" -type f -name sdkmanager | sort -V | tail -n1); image="system-images;android-$api;google_apis;x86_64"
export ANDROID_AVD_HOME="$HOME/.android/avd"; mkdir -p "$ANDROID_AVD_HOME" work; cd work
( yes | "$manager" --licenses >/dev/null || true; "$manager" --install "$image" emulator platform-tools >/dev/null
  echo no | "$(dirname "$manager")/avdmanager" create avd --force -n t -k "$image" -d pixel_6 >/dev/null
  c=$(find "$HOME" -path '*/t.avd/config.ini' 2>/dev/null | head -1 || true); echo "avd: $c"; printf 'disk.dataPartition.size=8G\nhw.ramSize=4096\n' >> "$c"
  nohup "$sdk/emulator/emulator" -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect > emulator.log 2>&1 & ) &
starting=$!
# The official file, checked against npm's own hash
v=$(npm view @anthropic-ai/claude-code version); pkg=@anthropic-ai/claude-code-linux-x64-musl
want=$(npm view $pkg@$v dist.integrity); curl -sfL "$(npm view $pkg@$v dist.tarball)" -o cc.tgz
[ "sha512-$(openssl dgst -sha512 -binary cc.tgz | base64 -w0)" = "$want" ]; tar xzf cc.tgz; echo "Claude Code $v matches npm's hash"
sudo apt-get install -y musl >/dev/null
# bash from Termux, as Kodrix installs it
m=https://packages.termux.dev/apt/termux-main; curl -sfL $m/dists/stable/main/binary-x86_64/Packages -o Packages; mkdir -p tx
for p in bash readline ncurses libandroid-support libiconv; do f=$(awk -v p="$p" '$0=="Package: "p{x=1} x&&/^Filename:/{print $2;exit}' Packages); curl -sfL "$m/$f" -o p.deb; dpkg -x p.deb tx; done
bt=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1); jar=$(ls -d "$sdk"/platforms/android-3*/android.jar | sort -V | tail -1)
mkdir -p cls; javac -source 8 -target 8 -cp "$jar" -d cls ../app/src/test/claudeonandroid/Main.java 2>/dev/null
"$bt/d8" --min-api 28 --lib "$jar" --output . $(find cls -name '*.class'); "$bt/aapt2" link -o a.apk --manifest ../app/AndroidManifest.xml -I "$jar"; zip -q a.apk classes.dex
"$bt/zipalign" -f 4 a.apk b.apk; keytool -genkeypair -keystore k.jks -storepass android -alias a -dname CN=t -keyalg RSA 2>/dev/null; "$bt/apksigner" sign --ks k.jks --ks-pass pass:android b.apk
wait $starting; timeout 150 adb wait-for-device || { tail -30 emulator.log; df -h .; exit 1; }; for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
for _ in 1 2 3 4 5; do adb install b.apk && break; sleep 5; done
P=test.claudeonandroid; adb shell run-as $P mkdir -p files/bin files/lib
put(){ adb push "$1" /data/local/tmp/x >/dev/null; adb shell "cat /data/local/tmp/x | run-as $P sh -c 'cat > files/$2; chmod 700 files/$2'"; adb shell rm /data/local/tmp/x; }
put package/claude claude; put /lib/x86_64-linux-musl/libc.so ld-musl.so 2>/dev/null || put /usr/lib/x86_64-linux-musl/libc.so ld-musl.so
put ../on-device.sh test.sh; put ../env.sh env.sh; put tx/data/data/com.termux/files/usr/bin/bash bash.bin
for l in $(find tx -name '*.so*' \( -name 'libreadline*' -o -name 'libhistory*' -o -name 'libncursesw*' -o -name 'libandroid-support*' -o -name 'libiconv*' -o -name 'libtinfo*' \)); do put "$l" "lib/$(basename "$l")"; done
printf '#!/system/bin/sh\nLD_LIBRARY_PATH=/data/data/%s/files/lib exec /data/data/%s/files/bash.bin "$@"\n' $P $P > bash.sh; put bash.sh bin/bash
[ "$(adb shell run-as $P sha256sum files/claude | cut -d' ' -f1)" = "$(sha256sum package/claude | cut -d' ' -f1)" ] && echo "The file on the device is the published one, byte for byte"
node ../fake-api.js > api.log & adb reverse tcp:9911 tcp:9911
adb logcat -c; adb shell am start -n $P/.Main
for _ in $(seq 100); do adb shell run-as $P cat files/done.txt 2>/dev/null && break; sleep 3; done
echo "------ on the device"; adb shell run-as $P cat files/out.txt; 
# Android lets an app make folders only through the newer call that ARM programs use. The x86 build uses the
# old one, so the rest is tried as the same user without that filter.
echo "------ on the device, as the app's user without the call filter"
adb shell "run-as $P sh -c 'export D=/data/data/$P/files; export PROXY=\$(cat \$D/proxy.txt); sh \$D/test.sh'" 2>&1
echo "------ stand-in API"; cat api.log
echo "------ log"; adb logcat -d | grep -iE 'seccomp|avc: denied.*claude|SIGSYS|Fatal signal' | tail -20 || true
