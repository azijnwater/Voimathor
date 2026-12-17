#!/bin/bash
# fps.sh <label> <seconds>: RACIT FPS from SurfaceFlinger --latency every 20 s (file-free, no screencap)
A=~/tools/platform-tools/adb; S=$(cat <thor-serial-file>); end=$(( $(date +%s) + $2 ))
while [ $(date +%s) -lt $end ]; do
  L=$($A -s "$S" shell 'dumpsys SurfaceFlinger --list | grep -m1 "SurfaceView\[dev.nxnative.android.peanuts.*BLAST"' | tr -d '\r')
  f=$($A -s "$S" shell "dumpsys SurfaceFlinger --latency '$L'" | awk 'NR>1 && $2>0 && $2<9e18 {n++; if(!f)f=$2; l=$2} END{if(n>1) printf "%.1f", (n-1)/((l-f)/1e9); else print "na"}')
  echo "$(date +%s),$1,$f" >> fps.csv; sleep 20
done
