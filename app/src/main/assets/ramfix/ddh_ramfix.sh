#!/system/bin/sh
# ThorFixer RAM fix. Starts AynRamScript's dropcache_body.sh (9.0, MIT, see LICENSE-AYNRAMSCRIPT.txt;
# https://github.com/asa07-salihg/AynRamScript) in plus mode, with its dropcache_tuning.sh and the
# dropcache.conf ThorFixer writes (the apps to watch; NOTIFY=off, ThorFixer is the UI). Then it copies
# its log every 10 s to places the helper app and a file manager can read. Runs as root until the script stops or a reboot.
# With start at boot on, /data/boot_start.sh (run as root by AYN's pservice at boot) starts it.
T=/data/local/tmp
L=$T/dropcache_log.txt
LOCK=$T/dropcache.lock
STOP=$T/dropcache_stop
BOOT=/data/boot_start.sh
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/ramfix
DL=/data/media/0/Download/ThorFixer
# ThorFixer's own Android/data folder: writable here even when the root runner may not look into
# /data/data (the Thor's Run Script, or Shizuku started through it). ThorFixer reads whichever is newer.
APPX=/data/media/0/Android/data/com.goob.ddhelper
OUTX=$APPX/files/root/ramfix
CONF=$T/dropcache.conf

running() {
  p=
  [ -r "$LOCK/pid" ] && read -r p < "$LOCK/pid"
  [ -n "$p" ] && grep -q dropcache_body "/proc/$p/cmdline" 2>/dev/null
}

rm -rf $T/ddh $T/tfx $T/ddh_boot.line
# dropcache.conf is shared with AynRamScript's own copy, if that is installed too (same /data/local/tmp
# files). ThorFixer's settings (APPS, NOTIFY) come from dropcache.conf.tfx; any other setting already
# there, such as limits set for AynRamScript, is kept.
if [ -f $T/dropcache.conf.tfx ]; then
  { cat $T/dropcache.conf.tfx
    [ -f $CONF ] && grep -v -E '^[[:space:]]*(APPS|NOTIFY)[[:space:]]*=|^# Written by ThorFixer' $CONF
  } > $CONF.new && mv -f $CONF.new $CONF
fi
chmod 644 $T/dropcache_body.sh $T/dropcache_tuning.sh $CONF $T/ddh_ramfix.sh 2>/dev/null
# A copy that is already running (an older version, or AynRamScript's own) would make the new one
# stop with "already running", so it is stopped first, the way AynRamScript's own start does it.
if running; then
  old=$p
  : > "$STOP"
  kill -TERM "$old" 2>/dev/null
  pkill -P "$old" sleep 2>/dev/null
  w=0
  while running && [ "$p" = "$old" ] && [ $w -lt 40 ]; do sleep 1; w=$((w + 1)); done
fi
rm -f "$STOP"
sh $T/dropcache_body.sh plus > /dev/null 2>&1 &
sleep 2

uid=
# At boot the app's folder and Download stay locked until the device is first unlocked, so this
# is retried until it works.
prepare() {
  [ -n "$uid" ] && [ -d "$OUTX" ] && return 0
  uid=$(stat -c %u "$APPX" 2>/dev/null)
  [ -z "$uid" ] && uid=$(stat -c %u "$APP" 2>/dev/null)
  xg=$(stat -c %g "$APPX" 2>/dev/null)
  mkdir -p "$OUT" "$DL" 2>/dev/null
  [ -n "$uid" ] && chown "$uid:$uid" "$OUT" 2>/dev/null
  chmod 755 "$OUT" 2>/dev/null
  [ -d "$APPX/files/root" ] || return 1
  mkdir -p "$OUTX" 2>/dev/null || return 1
  [ -n "$uid" ] && chown "$uid:${xg:-$uid}" "$OUTX" 2>/dev/null
  chmod 775 "$OUTX" 2>/dev/null
}

# Writes stdin to $1 in one step, readable by everyone.
put() {
  cat > "$1.tmp" 2>/dev/null || return 1
  chmod 644 "$1.tmp" 2>/dev/null
  [ -n "$uid" ] && case $1 in "$OUT"/*) chown "$uid:$uid" "$1.tmp" 2>/dev/null ;; "$OUTX"/*) chown "$uid:${xg:-$uid}" "$1.tmp" 2>/dev/null ;; esac
  mv -f "$1.tmp" "$1" 2>/dev/null
}

ctx=$(cat /proc/self/attr/current 2>/dev/null)
i=0
while :; do
  prepare
  if running; then st="running pid $p"; else st=stopped; fi
  if grep -q ddh_ramfix.sh "$BOOT" 2>/dev/null; then boot=1; else boot=0; fi
  # AynRamScript's own start leaves the folder it ran from here: both are installed.
  if [ -f $T/dropcache.folder ]; then upstream=1; else upstream=0; fi
  line="$st|$(date +%s)|$(date '+%m-%d %T')|uid=$(id -u) $ctx|boot=$boot|upstream=$upstream"
  echo "$line" | put "$OUT/state.txt"
  echo "$line" | put "$OUTX/state.txt"
  if [ -f "$L" ]; then
    tail -c 65536 "$L" | put "$OUT/log.txt"
    tail -c 65536 "$L" | put "$OUTX/log.txt"
    tail -c 65536 "$L" | put "$DL/ramfix_log.txt"
  fi
  # Give the script 30 s to start; after that, a stopped script ends this loop too.
  if [ "$st" = stopped ] && [ $i -ge 3 ]; then break; fi
  i=$((i + 1))
  sleep 10
done
