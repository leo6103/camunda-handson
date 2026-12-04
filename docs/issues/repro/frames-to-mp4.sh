#!/usr/bin/env bash
# Turn browser screenshots into a short MP4 (2.5 s per frame).
#   frames-to-mp4.sh out.mp4 frame1.jpg frame2.png ...
set -euo pipefail
out=$1; shift
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT; list="$tmp/list.txt"; i=0
# Normalise every frame to PNG of one size first: concat cannot mix JPEG and PNG.
for f in "$@"; do
  i=$((i+1)); png="$tmp/$(printf %03d $i).png"
  ffmpeg -loglevel error -y -i "$f" -vf "scale=1512:760:force_original_aspect_ratio=decrease,pad=1512:760:0:0:color=white" "$png"
  printf "file '%s'\nduration 2.5\n" "$png" >> "$list"
done
printf "file '%s'\n" "$png" >> "$list"   # concat demuxer needs the last frame twice
ffmpeg -loglevel error -y -f concat -safe 0 -i "$list" \
  -vf "format=yuv420p" \
  -r 25 -c:v libx264 -movflags +faststart "$out"
echo "wrote $out"
