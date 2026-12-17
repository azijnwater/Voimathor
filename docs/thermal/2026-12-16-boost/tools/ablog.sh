#!/system/bin/sh
# ablog.sh <label> <minutes>: every 5 s, no spawns but sleep. Temps m°C, clocks kHz, current uA (negative = discharge).
OUT=/data/local/tmp/ab-$1.csv; N=$(( $2 * 12 ))
BIG=""; GPU=""; XO=""
for z in /sys/class/thermal/thermal_zone*; do read t < $z/type
  case $t in cpu-1-*) BIG="$BIG $z/temp";; gpuss-*) GPU="$GPU $z/temp";; xo-therm) XO=$z/temp;; esac; done
C=/sys/devices/system/cpu; P=/sys/class/power_supply/battery
echo "epoch,big,gpu,xo,panel,batt_dC,cur_ua,volt_uv,duty,f3,f7,lim3,lim7,max3,max7,gpu_mhz" > $OUT
i=0; while [ $i -lt $N ]; do
  m=0; for f in $BIG; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done; b=$m
  m=0; for f in $GPU; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done; g=$m
  read x < $XO; read pc < /sys/class/thermal/thermal_zone48/temp; read bt < $P/temp; read cu < $P/current_now; read vo < $P/voltage_now
  read d < /sys/class/gpio5_pwm2/duty
  read f3 < $C/cpufreq/policy3/scaling_cur_freq; read f7 < $C/cpufreq/policy7/scaling_cur_freq
  read l3 < $C/cpu3/dcvsh_freq_limit; read l7 < $C/cpu7/dcvsh_freq_limit
  read m3 < $C/cpufreq/policy3/scaling_max_freq; read m7 < $C/cpufreq/policy7/scaling_max_freq
  read gf < /sys/class/kgsl/kgsl-3d0/gpuclk
  echo "$EPOCHREALTIME,$b,$g,$x,$pc,$bt,$cu,$vo,$d,$f3,$f7,$l3,$l7,$m3,$m7,$((gf/1000000))" >> $OUT
  i=$((i+1)); sleep 5
done
