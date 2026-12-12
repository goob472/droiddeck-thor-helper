#!/system/bin/sh
# ThorFixer file access fix. Files copied into an app's Android/data folder by a PC, a file
# manager or another app belong to whoever copied them, so the app can read them but not write
# them (Minecraft launchers then crash when mods can't save their configs). As root, this gives
# every file there back to the app: owner and group, read/write bits, and SELinux labels.
# Usage: sh tfx_owner.sh <package> [app uid] [ThorFixer uid]. ThorFixer passes both user ids from Android's
# package manager, because the root runner may not be allowed to look into /data/data. Writes its report
# where ThorFixer and a file manager can read it.
P=$1
U=$2
ME=$3
T=/data/local/tmp
D=/data/media/0/Android/data/$P
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/launcherfix
DL=/data/media/0/Download/ThorFixer
# ThorFixer's own Android/data folder: its downloads, its root helper's jobs, and a copy of every report.
X=/data/media/0/Android/data/com.goob.ddhelper/files/root
NAME=owner_fix_$P.txt

rm -rf $T/tfx

fix() {
  echo "$(date '+%m-%d %T') file access fix for $P (uid=$(id -u) $(cat /proc/self/attr/current 2>/dev/null))"
  if [ -z "$P" ] || [ ! -d "$D" ]; then
    echo "RESULT: not found: $D. Open the launcher once so Android makes its folder, then try again."
    return
  fi
  # The app's user id: from ThorFixer, else from its data folder, Android's package list or pm.
  u=$U; src="from ThorFixer"
  [ -z "$u" ] && { u=$(stat -c %u /data/data/$P 2>/dev/null); src="from /data/data"; }
  [ -z "$u" ] && { u=$(stat -c %u /data/user/0/$P 2>/dev/null); src="from /data/user/0"; }
  [ -z "$u" ] && { u=$(grep "^$P " /data/system/packages.list 2>/dev/null | cut -d' ' -f2); src="from packages.list"; }
  [ -z "$u" ] && { u=$(pm list packages -U $P 2>/dev/null | grep "^package:$P " | sed 's/.*uid://'); src="from pm"; }
  case $u in
    ''|*[!0-9]*)
      echo "RESULT: couldn't find $P's user id. Open ThorFixer and try again."
      return ;;
  esac
  echo "app user id: $u ($src)"
  # The group of the app's own Android/data folder, or ext_data_rw (1078) if something else made it.
  if [ "$(stat -c %u "$D")" = "$u" ]; then g=$(stat -c %g "$D"); else g=1078; fi
  echo "app owner: $u:$g"
  echo "folder before: $(stat -c '%u:%g %a' "$D") $(ls -dZ "$D" 2>/dev/null | cut -d' ' -f1)"
  n=$(find "$D" ! -user "$u" 2>/dev/null | wc -l)
  echo "items owned by something else: $n"
  find "$D" ! -user "$u" 2>/dev/null | head -n 15 | sed "s|^$D/||;s|^|  |"
  chown -R "$u:$g" "$D" || echo "chown reported errors"
  chmod -R u+rwX,g+rwX "$D" || echo "chmod reported errors"
  restorecon -R "$D" > /dev/null 2>&1 || echo "restorecon reported errors"
  left=$(find "$D" ! -user "$u" 2>/dev/null | wc -l)
  echo "folder after: $(stat -c '%u:%g %a' "$D") $(ls -dZ "$D" 2>/dev/null | cut -d' ' -f1)"
  if [ "$left" = 0 ]; then
    echo "RESULT: done. $n item(s) given back to the app; everything in the folder is now its own."
  else
    echo "RESULT: $left item(s) still owned by something else."
  fi
}

out=$(fix 2>&1)
echo "$out"

uid=$ME
[ -z "$uid" ] && uid=$(stat -c %u /data/media/0/Android/data/com.goob.ddhelper 2>/dev/null)
[ -z "$uid" ] && uid=$(stat -c %u $APP 2>/dev/null)
mkdir -p $OUT $DL 2>/dev/null
[ -n "$uid" ] && chown $uid:$uid $OUT 2>/dev/null
chmod 755 $OUT 2>/dev/null
xg=$(stat -c %g $X 2>/dev/null)
for f in $OUT/$NAME $DL/$NAME $X/$NAME; do
  echo "$out" > $f.tmp 2>/dev/null || continue
  chmod 644 $f.tmp
  case $f in $OUT/*) [ -n "$uid" ] && chown $uid:$uid $f.tmp ;; $X/*) [ -n "$uid" ] && chown $uid:${xg:-$uid} $f.tmp ;; esac
  mv -f $f.tmp $f
done
