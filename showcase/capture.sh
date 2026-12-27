#!/bin/bash
# Takes every picture on the landing page from the running game, and the numbers beside them.
# Needs a client running from `mcdev start --size 1596x871`, because parts are cut out by position. Also needs
# mcdev on PATH, Python 3, and ffmpeg with libx264 and libwebp. PYTHON names a Python other than python3 or python.
set -eu
# What Windows calls python3 can be a placeholder that only points to its store, so it has to run.
runs() { "$1" -I -c 'import sys; sys.exit(sys.version_info < (3, 6))' </dev/null >/dev/null 2>&1; }
if [ -z "${PYTHON:-}" ]; then
  for PYTHON in python3 python; do runs "$PYTHON" && break; done
fi
runs "$PYTHON" || { echo "$PYTHON does not run Python 3. Set PYTHON to a command that does" >&2; exit 1; }
here="$(cd "$(dirname "$0")" && pwd)"
media="$here/../site/media"
work="$(mktemp -d "${XDG_CACHE_HOME:-$HOME/.cache}/heliograph-capture.XXXXXX")"
trap 'mcdev resume >/dev/null 2>&1 || true; mcdev camera reset >/dev/null 2>&1 || true; rm -r "${work:?}"' EXIT
crop=600,560,498,158  # Width, height, x and y of the kiln's screen in the picture.
mkdir -p "$media"

quiet() { "$@" >/dev/null; }
field() { mcdev state nbt "$1" "$2" "$3" | grep -o "$4:[-0-9]*" | cut -d: -f2; }
still() { mcdev shot > "$work/$1.png"; ffmpeg -v error -y -i "$work/$1.png" "${@:2}" -quality 86 "$media/$1.webp"; }
settle() { sleep 1.5; }  # Lets chunks redraw after a change.
lens() {  # Walks up to the lens and cycles it until it has this colour.
  quiet mcdev teleport 0.5 65 2.4
  for _ in 1 2 3; do
    [ "$(field -2 66 0 lens)" = "$1" ] && return
    quiet mcdev interact -2 66 0
    sleep 0.2
  done
}

"$here/scene.sh"
quiet mcdev command "data merge block -2 66 0 {stored:16000}"

# The same view with each lens, and how far a kiln gets in exactly 20 ticks.
view=(-0.6 67.7 7.2 188 11)
echo '[' > "$work/lenses"
for colour in "1 amber" "2 cyan" "3 violet"; do
  set -- $colour
  lens "$1"
  quiet mcdev command "data merge block 7 66 0 {progress:0,stored:1600}"
  quiet mcdev pause
  quiet mcdev step 1
  before="$(field 7 66 0 progress)"
  quiet mcdev step 20
  after="$(field 7 66 0 progress)"
  quiet mcdev resume
  [ "$1" = 1 ] || echo ',' >> "$work/lenses"
  echo "{\"lens\":\"$2\",\"ticks\":20,\"progress\":$((after - before))}" >> "$work/lenses"
  quiet mcdev teleport 0.5 65 16
  quiet mcdev camera pose "${view[@]}" --seconds 60
  quiet mcdev key f1
  settle
  still "lens-$2"
  quiet mcdev key f1
  quiet mcdev camera reset
done
echo ']' >> "$work/lenses"

# The kiln's screen. The game is paused, so the picture and the tree describe the same moment.
lens 2
quiet mcdev command "item replace block 7 66 0 container.1 with minecraft:copper_ingot 7"
quiet mcdev command "data merge block 7 66 0 {progress:0,stored:1600}"
quiet mcdev teleport 6.2 65 2.6
quiet mcdev interact 7 66 0
quiet mcdev wait screen heliograph:kiln
mcdev tree > "$work/tree"
quiet mcdev hover xy 2 2 --revision "$("$PYTHON" -I -c 'import json,sys; sys.stdout.write(str(json.load(open(sys.argv[1], encoding="utf-8"))["revision"]))' "$work/tree")"
quiet mcdev pause
quiet mcdev command "data merge block 7 66 0 {progress:128,stored:1180}"
quiet mcdev step 1
sleep 0.3
mcdev tree > "$work/tree"
still kiln -vf "crop=${crop//,/:}" -lossless 1
quiet mcdev resume
quiet mcdev key escape

# One bar missing, then complete.
lens 1
quiet mcdev setblock -3 67 1 minecraft:air
sleep 0.8
quiet mcdev interact -2 66 0
mcdev state block -2 66 0 > "$work/open"
quiet mcdev teleport 0.5 65 16
quiet mcdev key f1
quiet mcdev camera pose -0.6 68.6 4.6 153 24 --seconds 60
settle
still chamber-open
quiet mcdev setblock -3 67 1 heliograph:chamber_frame
sleep 0.8
mcdev state block -2 66 0 > "$work/closed"
settle
still chamber-closed

# The opening loop, one exact tick per frame. It repeats after 80; 8 more fade the clouds over the seam.
quiet mcdev command "data merge block -2 66 0 {stored:16000}"
quiet mcdev camera pose -6.8 67.6 7.6 198 -9 --seconds 120
settle
quiet mcdev pause
for i in $(seq -w 0 87); do
  quiet mcdev step 1
  mcdev shot > "$work/loop-$i.png"
done
quiet mcdev resume
quiet mcdev key f1
ffmpeg -v error -y -framerate 20 -i "$work/loop-%02d.png" -filter_complex \
  "[0]split[a][b];[a]trim=start_frame=8,setpts=PTS-STARTPTS[main];[b]trim=end_frame=8,setpts=PTS-STARTPTS[head];[main][head]xfade=transition=fade:duration=0.4:offset=3.6,crop=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p" \
  -c:v libx264 -crf 21 -preset slow -movflags +faststart -an "$media/loop.mp4"
ffmpeg -v error -y -i "$work/loop-08.png" -quality 86 "$media/loop.webp"

"$PYTHON" -I - "$work" "$media/captures.js" "$crop" <<'PY'
import json, sys
work, out, crop = sys.argv[1:]
# Windows would read and write another encoding and other line ends.
read = lambda name: json.load(open(f"{work}/{name}", encoding="utf-8"))
captures = {"lenses": read("lenses"), "tree": read("tree"), "open": read("open"), "closed": read("closed"), "crop": [int(n) for n in crop.split(",")]}
open(out, "w", encoding="utf-8", newline="\n").write("// Written by showcase/capture.sh from a running game.\nconst CAPTURES = " + json.dumps(captures, separators=(",", ":")) + ";\n")
PY
ls -l "$media"
