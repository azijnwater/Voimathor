#!/bin/bash
# fps.sh <label> <seconds>: game FPS from SurfaceFlinger --latency every 30 s
A=~/tools/platform-tools/adb; S=$(cat ${THOR_SERIAL_FILE:-/tmp/thor_s}); end=$(( $(date +%s) + $2 ))
while [ $(date +%s) -lt $end ]; do
  L=$($A -s "$S" shell 'dumpsys SurfaceFlinger --list | grep -m1 droiddeck_wayland_game' | tr -d '\r')
  f=$($A -s "$S" shell "dumpsys SurfaceFlinger --latency '$L'" | awk 'NR>1 && $2>0 && $2<9e18 {n++; if(!f)f=$2; l=$2} END{if(n>1) printf "%.1f", (n-1)/((l-f)/1e9); else print "na"}')
  echo "$(date +%s),$1,$f" | tee -a fps.csv; sleep 30
done
