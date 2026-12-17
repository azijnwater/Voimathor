#!/bin/bash
# Waits for the Thor (up to ~2 h), then pushes and starts thermlog.sh for $1 hours (default 14).
A=~/tools/platform-tools/adb
for i in $(seq 1 120); do
  S=$($A devices | awk '$2=="device"{print $1; exit}')
  if [ -z "$S" ] && [ $((i % 5)) -eq 1 ]; then ~/tools/thor-connect.sh >/dev/null 2>&1; S=$($A devices | awk '$2=="device"{print $1; exit}'); fi
  if [ -n "$S" ]; then
    $A -s "$S" push ~/voimathor-thermal/thermlog.sh /data/local/tmp/thermlog.sh >/dev/null &&
    $A -s "$S" shell "setsid nohup sh /data/local/tmp/thermlog.sh ${1:-14} > /dev/null 2>&1 < /dev/null &" &&
    sleep 12 && $A -s "$S" shell 'cat /data/local/tmp/thermlog.csv' && echo "STARTED on $S at $(date)" && exit 0
  fi
  sleep 60
done
echo "Thor never came online"; exit 1
