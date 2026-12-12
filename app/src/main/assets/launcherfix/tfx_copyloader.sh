#!/system/bin/sh
# ThorFixer NeoForge loader copy. When DroidBridge Launcher's NeoForge install never generates its
# jars (the patched Minecraft client jar in libraries/net/minecraft/client/<version>/ and NeoForge's
# own jars in libraries/net/neoforged/neoforge/<version>/), every mod reports minecraft and neoforge as
# [MISSING] and the game stops at the early loading screen. Zalith Launcher's working install has
# those jars, so this copies the ones DroidBridge lacks (missing or empty files only, nothing is
# overwritten), then runs tfx_owner.sh so DroidBridge owns everything it got.
# Usage: sh tfx_copyloader.sh <zalith package> <droidbridge package> [droidbridge uid] [ThorFixer uid]
# Without arguments it reads them from /data/local/tmp/tfx_cl.args (the Thor's Run Script sends
# one short line at a time, so the arguments come as a file).
T=/data/local/tmp
if [ $# -eq 0 ] && [ -f $T/tfx_cl.args ]; then . $T/tfx_cl.args; else ZP=$1; DP=$2; DU=$3; ME=$4; fi
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/launcherfix
DL=/data/media/0/Download/ThorFixer
NAME=loader_copy_$DP.txt
MC=/data/media/0/Android/data/$DP/files/.minecraft
S=/data/media/0/Android/data/$ZP/files/.minecraft/libraries
D=$MC/libraries

copy() {
  echo "$(date '+%m-%d %T') NeoForge loader copy from $ZP to $DP (uid=$(id -u) $(cat /proc/self/attr/current 2>/dev/null))"
  if [ -z "$ZP" ] || [ ! -d "$S" ]; then
    echo "RESULT: Zalith's libraries folder isn't there ($S). Install the same NeoForge version in Zalith and launch it once."
    return
  fi
  if [ -z "$DP" ] || [ ! -d "$MC" ]; then
    echo "RESULT: DroidBridge's .minecraft folder isn't there ($MC). Open DroidBridge and create the instance first."
    return
  fi
  n=0; k=0; bad=0
  for sub in net/minecraft/client net/neoforged/neoforge; do
    if [ ! -d "$S/$sub" ]; then echo "Zalith has no $sub"; continue; fi
    echo "Zalith has $sub: $(ls "$S/$sub" | tr '\n' ' ')"
    # Maven paths have no spaces, so a plain word list is safe here.
    for f in $(cd "$S" && find "$sub" -type f); do
      if [ -s "$D/$f" ]; then k=$((k + 1)); continue; fi
      if mkdir -p "$D/${f%/*}" && cp "$S/$f" "$D/$f"; then
        echo "copied $f"; n=$((n + 1))
      else
        echo "couldn't copy $f"; bad=$((bad + 1))
      fi
    done
  done
  echo "copied $n file(s), $k already there, $bad failed"
  echo "--- giving DroidBridge its files"
  own=$(sh $T/tfx_owner.sh "$DP" "$DU" "$ME" 2>&1)
  echo "$own" | grep -v "^  " | grep -v "^RESULT: "
  ores=$(echo "$own" | grep "^RESULT: " | tail -n 1 | sed 's/^RESULT: //')
  if [ $bad -gt 0 ]; then
    echo "RESULT: $bad file(s) couldn't be copied ($n copied). Ownership: $ores"
  elif [ $n -eq 0 ]; then
    echo "RESULT: nothing was missing ($k file(s) already there). Ownership: $ores"
  else
    echo "RESULT: copied $n missing file(s) from Zalith ($k already there). Ownership: $ores"
  fi
}

out=$(copy 2>&1)
echo "$out"

uid=$ME
[ -z "$uid" ] && uid=$(stat -c %u $APP 2>/dev/null)
mkdir -p $OUT $DL 2>/dev/null
[ -n "$uid" ] && chown $uid:$uid $OUT 2>/dev/null
chmod 755 $OUT 2>/dev/null
for f in $OUT/$NAME $DL/$NAME; do
  echo "$out" > $f.tmp 2>/dev/null || continue
  chmod 644 $f.tmp
  case $f in $OUT/*) [ -n "$uid" ] && chown $uid:$uid $f.tmp ;; esac
  mv -f $f.tmp $f
done
