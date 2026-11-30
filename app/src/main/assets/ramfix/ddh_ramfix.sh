#!/system/bin/sh
# DD Thor Helper RAM fix. Starts AYNRAMSCRIPT's dropcache_body.sh (v7.2, MIT, see
# LICENSE-AYNRAMSCRIPT.txt) with parked RAM switched on, then copies its log every 10 s to places
# the helper app and a file manager can read. Runs as root until the script stops or a reboot.
# With start at boot on, /data/boot_start.sh (run as root by AYN's pservice at boot) starts it.
T=/data/local/tmp
L=$T/dropcache_log.txt
LOCK=$T/dropcache.lock
STOP=$T/dropcache_stop
BOOT=/data/boot_start.sh
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/ramfix
DL=/data/media/0/Download/DDThorHelper

rm -rf $T/ddh
rm -f "$STOP"
chmod 644 $T/dropcache_body.sh $T/ddh_ramfix.sh 2>/dev/null
ONLINE_MOVABLE=1 sh $T/dropcache_body.sh > /dev/null 2>&1 &

uid=
# At boot the app's folder and Download stay locked until the device is first unlocked, so this
# is retried until it works.
prepare() {
  [ -n "$uid" ] && [ -d "$OUT" ] && return 0
  uid=$(stat -c %u "$APP" 2>/dev/null)
  mkdir -p "$OUT" "$DL" 2>/dev/null || return 1
  [ -n "$uid" ] && chown "$uid:$uid" "$OUT" 2>/dev/null
  chmod 755 "$OUT" 2>/dev/null
}

running() {
  p=
  [ -r "$LOCK/pid" ] && read -r p < "$LOCK/pid"
  [ -n "$p" ] && grep -q dropcache_body "/proc/$p/cmdline" 2>/dev/null
}

# Writes stdin to $1 in one step, readable by everyone.
put() {
  cat > "$1.tmp" 2>/dev/null || return 1
  chmod 644 "$1.tmp" 2>/dev/null
  [ -n "$uid" ] && case $1 in "$OUT"/*) chown "$uid:$uid" "$1.tmp" 2>/dev/null ;; esac
  mv -f "$1.tmp" "$1" 2>/dev/null
}

ctx=$(cat /proc/self/attr/current 2>/dev/null)
i=0
while :; do
  prepare
  if running; then st="running pid $p"; else st=stopped; fi
  if grep -q ddh_ramfix.sh "$BOOT" 2>/dev/null; then boot=1; else boot=0; fi
  echo "$st|$(date +%s)|$(date '+%m-%d %T')|uid=$(id -u) $ctx|boot=$boot" | put "$OUT/state.txt"
  if [ -f "$L" ]; then
    tail -c 65536 "$L" | put "$OUT/log.txt"
    tail -c 65536 "$L" | put "$DL/ramfix_log.txt"
  fi
  # Give the script 30 s to start; after that, a stopped script ends this loop too.
  if [ "$st" = stopped ] && [ $i -ge 3 ]; then break; fi
  i=$((i + 1))
  sleep 10
done
