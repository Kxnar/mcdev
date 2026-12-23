#!/bin/bash
# Builds the scene in the captures: three heliostats, a prism chamber and a kiln in one line.
# Needs a running game started with mcdev, and mcdev on PATH.
set -u
cd "$(dirname "$0")"
c() { mcdev command "$1" >/dev/null 2>&1 || echo "no effect: $1"; }

mcdev teleport 0.5 65 14.5 >/dev/null
c "time set ${TIME:-23350}"
c "weather clear"
c "fill -24 65 -20 24 80 20 minecraft:air"
c "fill -24 64 -20 24 64 20 minecraft:grass_block"

# Terrace.
c "fill -13 64 -6 11 64 6 minecraft:deepslate_tiles"
c "fill -12 64 -5 10 64 5 minecraft:polished_deepslate"
c "fill -12 64 -2 10 64 2 minecraft:smooth_stone"
c "fill -12 64 0 10 64 0 minecraft:waxed_cut_copper"
c "fill -11 64 -10 9 64 -8 minecraft:water"
for x in -13 -7 -1 5 11; do
  c "fill $x 65 -6 $x 68 -6 minecraft:polished_deepslate_wall"
  c "setblock $x 69 -6 minecraft:waxed_cut_copper"
  c "setblock $x 70 -6 minecraft:lantern"
done
c "fill -13 65 -6 11 65 -6 minecraft:deepslate_tile_wall keep"
for x in -12 -8 -4 0 4 8; do c "setblock $x 65 -5 minecraft:flowering_azalea"; done
i=0
for p in "-20 -12" "-15 -16" "-9 -14" "-3 -17" "4 -14" "10 -16" "16 -13" "20 -7" "-21 -4"; do
  set -- $p; i=$((i + 1))
  tree=spruce; [ $((i % 3)) = 0 ] && tree=pine
  c "place feature minecraft:$tree $1 65 $2"
done

# Machines, all at y=66.
for z in -1 0 1; do
  c "setblock -10 65 $z minecraft:chiseled_deepslate"
  c "setblock -10 66 $z heliograph:heliostat[facing=east]"
done
c "setblock 7 65 0 minecraft:chiseled_deepslate"
c "setblock 7 66 0 heliograph:kiln[facing=south]"
if [ "${1:-}" != unfinished ]; then
  c "fill -4 65 -1 -2 67 1 heliograph:chamber_frame"
  c "fill -3 66 -1 -3 66 1 heliograph:chamber_glass"
  c "fill -3 65 0 -3 67 0 heliograph:chamber_glass"
  c "setblock -4 66 0 heliograph:chamber_glass"
  c "setblock -3 66 0 minecraft:air"
  c "setblock -2 66 0 heliograph:prism_chamber[facing=east]"
fi
c "item replace block 7 66 0 container.0 with minecraft:raw_copper 24"
mcdev command "kill @e[type=item]" >/dev/null 2>&1 || true
