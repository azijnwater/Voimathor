#!/bin/bash
# A/B/A: boost build, previous build (no boost), boost build. 8 min each, RACIT on Auto, on battery.
cd ~/voimathor-thermal/boost
A=~/tools/platform-tools/adb; S=$(cat <thor-serial-file>); M=8
NEW=~/voimathor-thermal/apk/boost-4c1dc508.apk
OLD=~/voimathor-thermal/apk/fixes2-605b50c2-dirty.apk
phase() { echo "$(date +%T) phase $1 start" | tee -a run.log
  $A -s $S shell "cat /sys/devices/system/cpu/cpufreq/policy3/scaling_max_freq /sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq | tr '\n' ' '; dumpsys window | grep -m1 mFocusedApp=.*racit >/dev/null && echo ingame || echo NOT-IN-GAME" | tee -a run.log
  $A -s $S shell "nohup sh /data/local/tmp/ablog.sh $1 $M >/dev/null 2>&1 &"
  ./fps.sh $1 $((M*60)); sleep 10
  $A -s $S pull /data/local/tmp/ab-$1.csv . >/dev/null; echo "$(date +%T) phase $1 done" | tee -a run.log; }
phase A1
$A -s $S install -r -d $OLD 2>&1 | tail -1 | tee -a run.log; sleep 30
phase B
$A -s $S install -r -d $NEW 2>&1 | tail -1 | tee -a run.log; sleep 30
phase A2
echo "$(date +%T) all done" | tee -a run.log
