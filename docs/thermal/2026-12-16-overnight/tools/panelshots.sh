#!/bin/bash
# Bottom-panel screenshot every 5 min (FPS, fan %, panel temp as the user sees them) until night.stop or 07:00.
A=~/tools/platform-tools/adb
while [ ! -e night.stop ] && [ $(date +%H%M) -lt 0700 -o $(date +%H) -ge 12 ]; do
  S=$($A devices | awk '$2=="device"{print $1; exit}')
  [ -n "$S" ] && timeout 30 $A -s "$S" exec-out screencap -d 4630946482288158084 -p > panel/$(date +%s).png
  sleep 60
done
