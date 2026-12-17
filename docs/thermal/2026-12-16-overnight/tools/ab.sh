#!/bin/bash
# usage: ab.sh <mode-name> <row-y> : switch the fan mode and dump vendor perf state before/after
source ~/voimathor-thermal/lib.sh
snap() { sh_ 'echo "perf_mode=$(settings get system performance_mode) fan_mode=$(settings get system fan_mode)"; for p in 0 3 7; do d=/sys/devices/system/cpu/cpufreq/policy$p; echo "p$p min=$(cat $d/scaling_min_freq) max=$(cat $d/scaling_max_freq)"; done' | tr '\n' ' '; echo; }
echo "before: $(snap)"
setmode "$1" "$2"
sleep 12
echo "after:  $(snap)"
