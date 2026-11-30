#!/system/bin/sh
# DD Thor Helper RAM fix. Starts AYNRAMSCRIPT's dropcache_body.sh (v7.2, MIT, see
# LICENSE-AYNRAMSCRIPT.txt) with parked RAM switched on, then copies its log every 10 s to places
# the helper app and a file manager can read. Runs as root until the script stops or a reboot.
T=/data/local/tmp
L=$T/dropcache_log.txt
LOCK=$T/dropcache.lock
STOP=$T/dropcache_stop
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/ramfix
DL=/data/media/0/Download/DDThorHelper

rm -rf $T/ddh
rm -f "$STOP"
ONLINE_MOVABLE=1 sh $T/dropcache_body.sh > /dev/null 2>&1 &

uid=$(stat -c %u "$APP" 2>/dev/null)
mkdir -p "$OUT" "$DL" 2>/dev/null
[ -n "$uid" ] && chown "$uid:$uid" "$OUT" 2>/dev/null
chmod 755 "$OUT" 2>/dev/null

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
  if running; then st="running pid $p"; else st=stopped; fi
  echo "$st|$(date +%s)|$(date '+%m-%d %T')|uid=$(id -u) $ctx" | put "$OUT/state.txt"
  if [ -f "$L" ]; then
    tail -c 65536 "$L" | put "$OUT/log.txt"
    tail -c 65536 "$L" | put "$DL/ramfix_log.txt"
  fi
  # Give the script 30 s to start; after that, a stopped script ends this loop too.
  if [ "$st" = stopped ] && [ $i -ge 3 ]; then break; fi
  i=$((i + 1))
  sleep 10
done
