#!/system/bin/sh
# LMh/DCVSH hardware frequency limits (kHz) for cpu0 (little), cpu3 (mid), cpu7 (prime) every 5 s; no spawns but sleep.
OUT=/data/local/tmp/dcvslog.csv
rm -f /data/local/tmp/dcvslog.stop
T0=$(date +%s); read U0 rest < /proc/uptime; U0=${U0%.*}
END=$(( U0 + ${1:-6}*3600 ))
echo "epoch,lim0,lim3,lim7,gpu_max_khz" > $OUT
while [ ! -e /data/local/tmp/dcvslog.stop ]; do
  read up rest < /proc/uptime; up=${up%.*}
  [ $up -gt $END ] && break
  read a < /sys/devices/system/cpu/cpu0/dcvsh_freq_limit
  read b < /sys/devices/system/cpu/cpu3/dcvsh_freq_limit
  read c < /sys/devices/system/cpu/cpu7/dcvsh_freq_limit
  read g < /sys/class/kgsl/kgsl-3d0/max_gpuclk
  echo "$(( T0 + up - U0 )),$a,$b,$c,$(( g / 1000 ))" >> $OUT
  sleep 5
done
