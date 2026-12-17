#!/bin/bash
# Host-side long-run watch: every 5 min read the logger's newest sample; exit on a threshold or lost device.
A=~/tools/platform-tools/adb; miss=0
for i in $(seq 1 ${1:-24}); do
  sleep 300
  S=$($A devices | awk '$2=="device"{print $1; exit}')
  L=$(timeout 30 $A -s "$S" shell 'tail -1 /data/local/tmp/thermlog.csv; settings get system fan_mode' 2>/dev/null | tr '\n' ' ' | sed 's/ *$//')
  if [ -z "$L" ]; then miss=$((miss+1)); [ $miss -ge 3 ] && { echo "$(date +%T) Thor unreachable 3x"; exit 2; }; continue; fi
  miss=0; echo "$(date +%T) $L"
  set -- $(echo "$L" | awk -F'[, ]' '{print $2, $6, $7, $NF}')
  [ "${1:-0}" -ge 102000 ] && { echo ALERT big core $1; exit 1; }
  [ "${2:-0}" -ge 77000 ] && { echo ALERT board $2; exit 1; }
  [ "${3:-0}" -ge 420 ] && { echo ALERT battery $3; exit 1; }
  [ "${4:-6}" != "6" ] && { echo ALERT fan_mode $4; exit 1; }
done
echo "watch finished"
