#!/system/bin/sh
# 5 s battery logger, no process spawns besides sleep: epoch,current_ua,voltage_uv,capacity,status
out=/data/local/tmp/powerlog-$1.csv; n=$(( $2 * 12 ))
B=/sys/class/power_supply/battery
echo "epoch,current_ua,voltage_uv,capacity,status" > $out
i=0; while [ $i -lt $n ]; do
  read c < $B/current_now; read v < $B/voltage_now; read p < $B/capacity; read s < $B/status
  echo "$EPOCHREALTIME,$c,$v,$p,$s" >> $out; i=$((i+1)); sleep 5
done
