#!/system/bin/sh
# Full-load test: one busy loop per CPU core for up to <minutes>, with a watchdog that stops early if the
# hottest big core reaches 105C (3C under the kernel's first trip), the board reaches 78C, or the battery 45C.
# Run on the Thor as the shell user: setsid nohup sh stress.sh <minutes> &   Stop early: touch /data/local/tmp/stress.stop
MIN=${1:-15}
LOG=/data/local/tmp/stress.log
STOP=/data/local/tmp/stress.stop
rm -f $STOP
BIG=""; XO=""
for z in /sys/class/thermal/thermal_zone*; do
  read t < $z/type
  case $t in cpu-1-*) BIG="$BIG $z/temp" ;; xo-therm) XO=$z/temp ;; esac
done
PIDS=""
# Second argument "little" pins one loop to each little core (0-2) and leaves the big cores to the game.
# Or a quoted core list, e.g. "3 4 5 6 7" (mid + prime) or "7" (prime only).
case "$2" in little) CORES="0 1 2" ;; "") CORES="0 1 2 3 4 5 6 7" ;; *) CORES="$2" ;; esac
for c in $CORES; do taskset $((1 << c)) sh -c 'while :; do :; done' & PIDS="$PIDS $!"; done
echo "start $(date +%T) burners:$PIDS limit ${MIN} min cores $CORES" > $LOG
read u0 rest < /proc/uptime; u0=${u0%.*}
why="time"
while :; do
  read u rest < /proc/uptime; [ $(( ${u%.*} - u0 )) -ge $(( MIN * 60 )) ] && break
  [ -e $STOP ] && { why="stopped by hand"; break; }
  m=0; for f in $BIG; do read v < $f; [ "$v" -gt "$m" ] && m=$v; done
  read x < $XO; read b < /sys/class/power_supply/battery/temp
  [ $m -ge 105000 ] && { why="big core ${m}"; break; }
  [ $x -ge 78000 ] && { why="board ${x}"; break; }
  [ $b -ge 450 ] && { why="battery ${b}"; break; }
  sleep 2
done
kill $PIDS
echo "end $(date +%T) reason: $why" >> $LOG
