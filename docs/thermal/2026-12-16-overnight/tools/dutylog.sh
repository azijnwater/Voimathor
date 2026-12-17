#!/system/bin/sh
# Fan PWM duty (period 50000) every 5 s, no spawns besides sleep. Stop: touch /data/local/tmp/dutylog.stop
OUT=/data/local/tmp/dutylog.csv
rm -f /data/local/tmp/dutylog.stop
T0=$(date +%s); read U0 rest < /proc/uptime; U0=${U0%.*}
END=$(( U0 + ${1:-8}*3600 ))
echo "epoch,duty_pct" > $OUT
while [ ! -e /data/local/tmp/dutylog.stop ]; do
  read up rest < /proc/uptime; up=${up%.*}
  [ $up -gt $END ] && break
  read d < /sys/class/gpio5_pwm2/duty
  echo "$(( T0 + up - U0 )),$(( d / 500 ))" >> $OUT
  sleep 5
done
