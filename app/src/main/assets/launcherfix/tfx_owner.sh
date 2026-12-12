#!/system/bin/sh
# ThorFixer file access fix. Files copied into an app's Android/data folder by a PC, a file
# manager or another app belong to whoever copied them, so the app can read them but not write
# them (Minecraft launchers then crash when mods can't save their configs). As root, this gives
# every file there back to the app: owner and group, read/write bits, and SELinux labels.
# Usage: sh tfx_owner.sh <package>. Writes its report where ThorFixer and a file manager can read it.
P=$1
T=/data/local/tmp
D=/data/media/0/Android/data/$P
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/launcherfix
DL=/data/media/0/Download/ThorFixer
NAME=owner_fix_$P.txt

rm -rf $T/tfx

fix() {
  echo "$(date '+%m-%d %T') file access fix for $P (uid=$(id -u))"
  if [ -z "$P" ] || [ ! -d "$D" ]; then
    echo "RESULT: not found: $D. Open the launcher once so Android makes its folder, then try again."
    return
  fi
  u=$(stat -c %u /data/data/$P 2>/dev/null)
  if [ -z "$u" ]; then
    echo "RESULT: $P is not installed."
    return
  fi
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

uid=$(stat -c %u $APP 2>/dev/null)
mkdir -p $OUT $DL 2>/dev/null
[ -n "$uid" ] && chown $uid:$uid $OUT 2>/dev/null
chmod 755 $OUT 2>/dev/null
for f in $OUT/$NAME $DL/$NAME; do
  echo "$out" > $f.tmp 2>/dev/null || continue
  chmod 644 $f.tmp
  case $f in $OUT/*) [ -n "$uid" ] && chown $uid:$uid $f.tmp ;; esac
  mv -f $f.tmp $f
done
