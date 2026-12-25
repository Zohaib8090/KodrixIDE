#!/usr/bin/env bash
# Runs the app that another workflow built, on an emulator, and works its AI screen like a person would.
set -uo pipefail
api=34; sdk="$ANDROID_HOME"; export PATH="$sdk/platform-tools:$PATH"; here=$PWD; mkdir -p shots work; cd work
manager=$(find "$sdk" -type f -name sdkmanager | sort -V | tail -n1); image="system-images;android-$api;google_apis;x86_64"
export ANDROID_AVD_HOME="$HOME/.android/avd"; mkdir -p "$ANDROID_AVD_HOME"
( yes | "$manager" --licenses >/dev/null; "$manager" --install "$image" emulator platform-tools >/dev/null
  echo no | "$(dirname "$manager")/avdmanager" create avd --force -n t -k "$image" -d pixel_6 >/dev/null
  c=$(find "$HOME" -path '*/t.avd/config.ini' | head -1); printf 'disk.dataPartition.size=8G\nhw.ramSize=6144\nhw.cpu.ncore=4\n' >> "$c"
  nohup "$sdk/emulator/emulator" -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect > emulator.log 2>&1 & ) 2>/dev/null &
get(){ id=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$1/artifacts?per_page=50" --jq ".artifacts[]|select(.name==\"$2\").id"); gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$id/zip" > a.zip && unzip -q a.zip && rm a.zip; }
get "$(cat "$here/appui/build")" kodrix-test-emulator; get "$(cat "$here/appui/usual")" kodrix-debug-apk-x86_64; ls -l *.apk; wait %1
timeout 200 adb wait-for-device; for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
for _ in 1 2 3 4 5; do adb install -g kodrix-debug-x86_64.apk && break; sleep 5; done; adb install -g kodrix-test-x86_64.apk; echo "installed side by side:"; adb shell pm list packages | grep kodrix
node "$here/appui/api.js" > api.log 2>&1 & adb reverse tcp:9911 tcp:9911
for a in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $a 0; done
P=com.kodrix.zohaib.test; n=0; adb logcat -c
dump(){ adb exec-out uiautomator dump /dev/tty 2>/dev/null > ui.xml; }
texts(){ grep -oE '(text|content-desc)="[^"]+"' ui.xml | cut -d'"' -f2 | paste -sd'|' | cut -c1-900; }
shot(){ n=$((n+1)); adb exec-out screencap -p > "$here/shots/$(printf %02d $n)-$1.png"; dump; echo "[$1] $(texts)"; }
finish(){ echo "------ stand-in AI"; cat api.log
echo "------ sizes"; adb shell run-as $P ls -la files/claude-code files/agent/sessions 2>&1
echo "------ log"; adb logcat -d | grep -E "E AndroidRuntime|FATAL|kodrix-agent|ANR in|SIGSYS" | tail -40; 
sudo apt-get install -y webp >/dev/null 2>&1; echo "------ pictures"; for f in "$here"/shots/*.png; do cwebp -quiet -resize 480 0 -q 55 "$f" -o p.webp && echo "PIC $(basename "$f" .png) $(base64 -w0 p.webp)"; done; exit 0; }
# tap "text" [which]: waits up to ~25 s for it
tap(){ for _ in $(seq 5); do dump; b=$(python3 - "$1" "${2:-0}" <<'P'
import re,sys,html
s=html.unescape(open('ui.xml',errors='ignore').read()); w=sys.argv[1]; k=int(sys.argv[2])
f=[m for m in re.findall(r'<node[^>]*>',s) if re.search(r'(text|content-desc)="'+re.escape(w),m)]
if f and len(f)>k:
    a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',f[k]).groups()); print((a+c)//2,(b+d)//2)
P
); if [ -n "$b" ]; then adb shell input tap $b; miss=0; sleep 1; return 0; fi; sleep 1; done; miss=$((${miss:-0}+1)); shot "missing"; echo "!! no '$1' on the screen"; [ $miss -ge 3 ] && finish; return 1; }
type_(){ adb shell input text "'$(echo "$1" | sed 's/ /%s/g')'"; sleep 2; adb shell input keyevent 111; sleep 1; }
waitfor(){ for _ in $(seq "$2"); do dump; grep -q "$1" ui.xml && return 0; sleep 2; done; echo "!! '$1' didn't come: $(texts)"; return 1; }
adb shell am start -W -n $P/com.kodrix.zohaib.MainActivity | sed 's/TotalTime/TotalTime/' | grep -i total; waitfor 'Accept\|Start coding' 60; shot start
tap 'Start coding'; tap 'I Understand'; sleep 1; adb shell run-as $P mkdir -p files/projects/demo; sleep 2; shot editor
tap 'Projects'; tap 'Refresh List'; tap '📁 demo' -1; sleep 2; tap 'AI Assistant'; sleep 2; shot ai-empty
if [ "$PART" = chat ]; then
tap 'Connect one'; shot setup; tap 'Another service'; sleep 1
tap 'https://example.com'; type_ 'http://localhost:9911/v1'; tap 'API key, if'; type_ 'test-key-1234'; adb shell input swipe 500 1500 500 500 300; sleep 1; shot own-service
tap 'Connect' -1; sleep 4; shot connected
tap 'Back to the chat'; tap 'Ask, or say'; type_ 'what is a closure'; shot typing; tap 'Send'; sleep 4; shot question
tap 'Ask, or say'; type_ 'build a small script'; tap 'Send'; sleep 4; shot asks-to-write
tap 'Allow'; sleep 3; shot asks-to-run; tap 'Run' -1; sleep 6; shot asks-to-edit; tap 'Allow'; sleep 3; tap 'Run' -1; sleep 6; shot done
tap 'Full screen'; sleep 1; shot full; tap 'Ask every time'; shot modes; tap 'Bypass permissions'; shot bypass-warning; tap 'Bypass' -1; sleep 1; shot bypass-on
tap 'New chat'; sleep 1; shot new-chat; tap 'New chat'; sleep 1; shot chats; adb shell input keyevent 4
echo "------ the file on the device"; adb shell run-as $P cat files/projects/demo/app.js
else
tap 'Models and keys'; adb shell input swipe 540 1900 540 300 300; adb shell input swipe 540 1900 540 300 300; sleep 1; shot programs-off
b=$(python3 - <<'P'
import re
f=[m for m in re.findall(r'<node[^>]*>',open('ui.xml').read()) if 'checkable="true"' in m]
if f:
    a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',f[-1]).groups()); print((a+c)//2,(b+d)//2)
P
); adb shell input tap $b; sleep 1; adb shell input swipe 540 1900 540 300 300; sleep 1; shot programs-on
tap 'Install SDK'; sleep 5; shot installing; for _ in $(seq 50); do dump; grep -qE ', (not )?signed in|start here|Try it|be reached|No space' ui.xml && break; sleep 4; done; shot installed
tap 'Sign in' -1; sleep 8; shot sign-in
# Android's filter for x86 blocks old system calls that ARM programs don't have. The same user without that filter starts the same sign-in; Kodrix has to open its page.
timeout 14 adb shell "run-as $P sh -c 'cd files; . ./init.sh; (sleep 10 | timeout 11 sh claude-code/claude.sh auth login --claudeai 2>&1 | grep -v http)'"
echo "------ pages the app opened"; adb logcat -d | grep -E "START u0.*VIEW" | sed -E 's/dat=(https:..[^/ ]*).*/dat=\1/' | tail -3
shot sign-in-page; adb shell dumpsys activity activities | grep -m3 -E 'ResumedActivity|dat=' | sed -E 's/(code_challenge|state)=[^& ]*/\1=…/g'
fi
finish
