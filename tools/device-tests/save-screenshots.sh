#!/usr/bin/env bash
# Puts the pictures of this run on the test-screenshots branch, in a folder per commit.
set -euo pipefail
from="$1"
ls "$from"/*.png > /dev/null 2>&1 || { echo "no pictures"; exit 0; }
python3 -c 'import PIL' 2>/dev/null || python3 -m pip install -q --break-system-packages pillow
work=$(mktemp -d)
url="https://x-access-token:${TOKEN}@github.com/${GITHUB_REPOSITORY}.git"
git clone -q --depth 1 --branch test-screenshots "$url" "$work" 2>/dev/null || {
  git init -q "$work"; git -C "$work" remote add origin "$url"; git -C "$work" checkout -q --orphan test-screenshots; }
out="$work/${GITHUB_SHA:0:7}"; mkdir -p "$out"
python3 - "$from" "$out" <<'PY'
import glob, os, sys
from PIL import Image
for p in glob.glob(sys.argv[1] + "/*.png"):
    try:
        im = Image.open(p).convert("RGB")
    except Exception as e:
        print("skipped", p, e); continue
    im.thumbnail((720, 1600))
    im.save(os.path.join(sys.argv[2], os.path.basename(p)[:-4] + ".jpg"), quality=80)
PY
cd "$work"
git config user.name "Zohaib Baig"; git config user.email "zohaibbaig144@gmail.com"
git add -A
git commit -qm "Screenshots of ${GITHUB_SHA:0:7}"
# Another run may have added its pictures in the meantime.
for _ in $(seq 12); do
  git push -q origin test-screenshots && exit 0
  sleep $((RANDOM % 8))
  git pull -q --rebase origin test-screenshots || true
done
exit 1
