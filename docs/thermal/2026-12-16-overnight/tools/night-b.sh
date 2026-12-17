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
panel_up() {
  sh_ 'dumpsys window windows | grep -A40 "VoimathorPanelOverlay}:" | grep -m1 -o "isOnScreen=[a-z]*"' | grep -q true
}
ensure_panel() {
  panel_up && return 0
  sh_ am start-foreground-service -n fi.voima.thor/.panel.service.ThorPanelService -a fi.voima.thor.panel.action.SHOW_OVERLAY > /dev/null
  sleep 4; panel_up && { mark "panel" "re-shown"; return 0; }
  mark "error" "panel not on screen; no taps"; return 1
}
setmode() {
  local name=$1 y=$2 t st
  for attempt in 1 2 3 4; do
    ensure_panel || return 1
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
  sleep 10; ensure_panel
  mark "install-done" "$2 pid=$(sh_ pidof fi.voima.thor | tr -d '\r') fan_mode=$(sh_ settings get system fan_mode | tr -d '\r')"
}

step() { [ "$1" -ge "$FIRST" ] && { mark "step" "$1 $2"; return 0; }; return 1; }

echo "$(date +%T) night-b start on $S from step $FIRST"
until_epoch() { local w=$(( $1 - $(now) )); [ $w -gt 0 ] && hold $w; }
step 5 "finish RACIT+5-core stress Perf"  && { until_epoch $(date -d 01:40:35 +%s); stress_end; }
step 6 "RACIT+5-core stress Stock 15m"    && { setmode stock $STOCK; stress 15 "3 4 5 6 7"; hold 900; stress_end; }
step 7 "RACIT+5-core stress Quiet 15m (dcvs)" && { setmode quiet $QUIET; stress 15 "3 4 5 6 7"; hold 900; stress_end; }
if [ -f apk/guard74.apk ]; then
step 8 "guard74 RACIT Quiet 25m"          && { [ "$RESUME8" = 1 ] || { install apk/guard74.apk guard74; setmode quiet $QUIET; }; hold 1500; }
step 9 "prod reinstall, RACIT Quiet 20m"  && { install apk/prod-048146d7.apk prod; setmode quiet $QUIET; hold 1200; }
else
  mark "skip" "no apk/guard74.apk, steps 8-9 skipped"
fi
step 10 "RACIT Performance 20m (dcvs)"    && { setmode perf $PERF; hold 1200; }
step 11 "RACIT Thor stock 15m (dcvs)"     && { setmode stock $STOCK; hold 900; }
step 12 "home idle Quiet 15m (cooldown)"  && { home; setmode quiet $QUIET; hold 900; }
step 13 "CPU all-core Quiet 15m + idle"   && { stress 15 ""; hold 900; stress_end; hold 600; }
step 14 "CPU all-core Perf 15m + idle"    && { setmode perf $PERF; stress 15 ""; hold 900; stress_end; hold 600; }
step 15 "CPU all-core Stock 15m + idle"   && { setmode stock $STOCK; stress 15 ""; hold 900; stress_end; hold 600; }
step 16 "prime-only Quiet 15m + idle"     && { setmode quiet $QUIET; stress 15 "7"; hold 900; stress_end; hold 600; }
step 17 "RACIT Quiet, held to morning"    && { game; setmode quiet $QUIET; hold 9000; }
mark "done" "matrix finished"
