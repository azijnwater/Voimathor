#!/system/bin/sh
# Thermal logger for the Quiet-fan worst-case test. Runs on the Thor as the shell user:
#   nohup sh /data/local/tmp/thermlog.sh <hours> > /dev/null 2>&1 &
# Writes /data/local/tmp/thermlog.csv every 5 s until <hours> pass or /data/local/tmp/thermlog.stop exists.
# Sensors are resolved once; the loop reads them with the shell's `read` builtin so it spawns only `sleep`
# (a cat-per-zone sampler once pushed SurfaceFlinger from 0.8% to 19.6%). Temps in millidegrees.
HOURS=${1:-12}
OUT=/data/local/tmp/thermlog.csv
STOP=/data/local/tmp/thermlog.stop
rm -f $STOP
BIG=""; LIT=""; GPU=""; XO=""
for z in /sys/class/thermal/thermal_zone*; do
  read t < $z/type
  case $t in
    cpu-1-*) BIG="$BIG $z/temp" ;;
    cpu-0-*) LIT="$LIT $z/temp" ;;
    gpuss-*) GPU="$GPU $z/temp" ;;
    xo-therm) XO=$z/temp ;;
  esac
done
P=/sys/class/power_supply/battery
G=/sys/class/kgsl/kgsl-3d0
echo "epoch,big_max,little_max,panel_cpu01,gpu_max,xo,batt_dC,batt_status,batt_mA,gpu_busy,gpu_mhz" > $OUT
# Wall time = start epoch + boot-clock delta (/proc/uptime counts suspend and is read without spawning).
T0=$(date +%s); read U0 rest < /proc/uptime; U0=${U0%.*}
END=$(( T0 + HOURS * 3600 ))
PANEL=/sys/class/thermal/thermal_zone48/temp
while [ ! -e $STOP ]; do
  read u rest < /proc/uptime; now=$(( T0 + ${u%.*} - U0 ))
  [ $now -ge $END ] && break
  m=0; for f in $BIG; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done; b=$m
  m=0; for f in $LIT; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done; l=$m
  m=0; for f in $GPU; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done; g=$m
  read pc < $PANEL; read x < $XO; read bt < $P/temp; read st < $P/status; read ma < $P/current_now
  read gb < $G/gpu_busy_percentage; gb=${gb%%[!0-9]*}; read gf < $G/gpuclk
  echo "$now,$b,$l,$pc,$g,$x,$bt,$st,$((ma / 1000)),$gb,$((gf / 1000000))" >> $OUT
  sleep 5
done
