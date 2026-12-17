#!/bin/bash
# Overnight thermal matrix (2026-12-16). Runs detached on the host and drives the Thor over adb.
# Every step writes "epoch,step,detail" to markers.csv; screenshots of each fan switch go to shots/.
# Start: setsid nohup ./night.sh [first_step] > night.log 2>&1 < /dev/null &    Stop: touch night.stop
cd ~/voimathor-thermal
A=~/tools/platform-tools/adb
S=$($A devices | awk '$2=="device"{print $1; exit}')
D4=4630946482288158084
RACIT=com.racit.android.independent
mkdir -p shots
FIRST=${1:-1}

sh_() { timeout 60 $A -s "$S" shell "$@" 2>/dev/null; }
now() { date +%s; }
mark() { echo "$(now),$1,$2" >> markers.csv; echo "$(date +%T) MARK $1 $2"; }
reconnect() {
  for i in $(seq 1 30); do
    S=$($A devices | awk '$2=="device"{print $1; exit}')
    [ -n "$S" ] && return 0
    sleep 20
  done
  echo "$(date +%T) Thor unreachable for 10 min"; exit 2
}
latest() { sh_ 'tail -1 /data/local/tmp/thermlog.csv'; }

# Bottom-screen state from two pixels: (150,1000) is a bright card normally, a grey scrim under a dialog and
# near-black when the panel is dimmed for idle; (940,140) is the dialog's white card or the panel's blue tile.
pstate() {
  $A -s "$S" exec-out screencap -d $D4 -p > /tmp/night_px.png 2>/dev/null
  python3 -I -c "
from PIL import Image
im=Image.open('/tmp/night_px.png').convert('L'); a=im.getpixel((150,1000)); b=im.getpixel((940,140))
print('dialog' if a<180 and b>230 else 'dimmed' if a<120 else 'normal')"
}

# setmode <name> <y-of-row> : tap the panel Fan tile, check the dialog opened, pick the row, check it closed.
setmode() {
  local name=$1 y=$2 t st
  for attempt in 1 2 3 4; do
    st=$(pstate)
    [ "$st" = dimmed ] && { sh_ input -d 4 tap 620 40; sleep 2; st=$(pstate); }
    [ "$st" = dialog ] && { sh_ input -d 4 keyevent BACK; sleep 2; }
    sh_ input -d 4 tap 780 175; sleep 2
    if [ "$(pstate)" = dialog ]; then
      t=$(now); $A -s "$S" exec-out screencap -d $D4 -p > shots/$t-$name-dialog.png
      sh_ input -d 4 tap 620 $y; sleep 3
      $A -s "$S" exec-out screencap -d $D4 -p > shots/$t-$name-after.png
      if [ "$(pstate)" != dialog ]; then
        mark "mode" "$name fan_mode=$(sh_ settings get system fan_mode | tr -d '\r')"
        return 0
      fi
    fi
    echo "$(date +%T) setmode $name attempt $attempt failed (state $st)"; sleep 3
  done
  mark "error" "setmode $name failed"; return 1
}
AUTO=255; PERF=363; BAL=471; QUIET=579; STOCK=795; OFF=903

# hold <seconds> [guard]: wait, checking every 10 s. Global limits stop any stress load and force Performance.
# guard "off" also ends the step early (returns 1) at big >= 100, board >= 75 or battery >= 38.
hold() {
  local end=$(( $(now) + $1 )) l big xo bat
  while [ $(now) -lt $end ]; do
    [ -e night.stop ] && { mark "stop" "night.stop"; sh_ touch /data/local/tmp/stress.stop; exit 0; }
    sleep 10
    l=$(latest); [ -z "$l" ] && { reconnect; continue; }
    IFS=, read -r _ big _ _ _ xo bat _ <<< "$l"
    if [ "$2" = off ] && { [ "$big" -ge 100000 ] || [ "$xo" -ge 75000 ] || [ "$bat" -ge 380 ]; }; then
      mark "off-abort" "big=$big board=$xo batt=$bat"; return 1
    fi
    if [ "$big" -ge 102000 ] || [ "$xo" -ge 76500 ] || [ "$bat" -ge 400 ]; then
      mark "limit" "big=$big board=$xo batt=$bat -> stop stress, Performance"
      sh_ touch /data/local/tmp/stress.stop; setmode perf $PERF; sleep 120; return 1
    fi
  done
  return 0
}

stress() { # stress <minutes> "<cores>"
  sh_ "setsid nohup sh /data/local/tmp/stress.sh $1 '$2' > /dev/null 2>&1 < /dev/null &"
  mark "stress-start" "$1 min cores $2"
}
stress_end() { sh_ touch /data/local/tmp/stress.stop; sleep 5; mark "stress-end" "$(sh_ cat /data/local/tmp/stress.log | tr '\n' ' ')"; }
home() { sh_ input keyevent HOME; sleep 5; mark "home" "$(sh_ 'dumpsys activity activities | grep -m1 topResumedActivity' | tr -s ' ')"; }
game() {
  sh_ monkey -p $RACIT -c android.intent.category.LAUNCHER 1 > /dev/null; sleep 10
  mark "game" "$(sh_ 'dumpsys activity activities | grep -m1 topResumedActivity' | tr -s ' ')"
}
install() { # install <apk> <label>
  mark "install-start" "$2"
  $A -s "$S" install -r "$1" | tail -1
  sleep 20
  sleep 10
  mark "install-done" "$2 pid=$(sh_ pidof fi.voima.thor | tr -d '\r') fan_mode=$(sh_ settings get system fan_mode | tr -d '\r')"
}

step() { [ "$1" -ge "$FIRST" ] && { mark "step" "$1 $2"; return 0; }; return 1; }

echo "$(date +%T) night.sh start on $S from step $FIRST"
# --- Phase 1: RACIT in front ---
step 1 "RACIT Thor stock 20m"            && { setmode stock $STOCK; hold 1200; }
step 2 "RACIT Off guarded <=10m"         && { setmode off $OFF; hold 600 off; setmode quiet $QUIET; }
step 3 "RACIT Quiet recovery 15m"        && { hold 900; }
step 4 "RACIT+mid/prime stress Quiet 15m" && { stress 15 "3 4 5 6 7"; hold 900; stress_end; }
step 5 "RACIT+mid/prime stress Perf 15m"  && { setmode perf $PERF; stress 15 "3 4 5 6 7"; hold 900; stress_end; }
step 6 "RACIT+mid/prime stress Stock 15m" && { setmode stock $STOCK; stress 15 "3 4 5 6 7"; hold 900; stress_end; }
# --- Phase 2: board guard from 74C (test build, built beforehand into apk/guard74.apk) ---
if [ -f apk/guard74.apk ]; then
step 7 "guard74 RACIT Quiet 30m"         && { install apk/guard74.apk guard74; setmode quiet $QUIET; hold 1800; }
step 8 "guard74 RACIT Balanced 20m"      && { setmode bal $BAL; hold 1200; }
step 9 "prod reinstall, RACIT Quiet 10m" && { install apk/prod-048146d7.apk prod; setmode quiet $QUIET; hold 600; }
else
  mark "skip" "no apk/guard74.apk, steps 7-9 skipped"
fi
# --- Phase 3: no game ---
step 10 "home idle Quiet 20m (cooldown)"  && { home; setmode quiet $QUIET; hold 1200; }
step 11 "CPU all-core Quiet 20m"          && { stress 20 ""; hold 1200; stress_end; hold 600; }
step 12 "CPU all-core Performance 20m"    && { setmode perf $PERF; stress 20 ""; hold 1200; stress_end; hold 600; }
step 13 "CPU all-core Stock 20m + idle"   && { setmode stock $STOCK; stress 20 ""; hold 1200; stress_end; hold 900; }
step 14 "prime-only Quiet 15m + idle"     && { setmode quiet $QUIET; stress 15 "7"; hold 900; stress_end; hold 900; }
# --- Phase 4: cold start of RACIT on Quiet, then hold until morning ---
step 15 "RACIT Quiet heat-up, held"       && { game; setmode quiet $QUIET; hold 7200; }
mark "done" "matrix finished"
