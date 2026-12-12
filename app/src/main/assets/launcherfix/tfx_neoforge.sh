#!/system/bin/sh
# ThorFixer NeoForge repair for DroidBridge Launcher. NeoForge's installer has to generate some jars
# on the device: the patched Minecraft client (libraries/net/minecraft/client/<mcp>/…-srg.jar and
# -extra.jar) and neoforge-<v>-client.jar. When DroidBridge's own installer run fails (Android can kill
# the Java process it starts), those jars never appear, every mod reports minecraft and neoforge as
# [MISSING], and the game stops at the early loading screen.
# This runs the official NeoForge installer (downloaded by ThorFixer from maven.neoforged.net) as root,
# with DroidBridge's own Java, straight into DroidBridge's .minecraft. Then it cleans up the extra files
# the installer leaves for the desktop launcher and runs tfx_owner.sh so DroidBridge owns everything.
# Usage: sh tfx_neoforge.sh <neoforge version> <droidbridge package> [droidbridge uid] [ThorFixer uid]
# Without arguments it reads them from /data/local/tmp/tfx_nf.args (NV= DP= DU= ME=).
T=/data/local/tmp
if [ $# -eq 0 ] && [ -f $T/tfx_nf.args ]; then . $T/tfx_nf.args; else NV=$1; DP=$2; DU=$3; ME=$4; fi
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/launcherfix
DL=/data/media/0/Download/ThorFixer
NAME=neoforge_repair_$DP.txt
JAR=$OUT/neoforge-$NV-installer.jar
MC=/data/media/0/Android/data/$DP/files/.minecraft
W=$T/tfx_nf
NFL=$MC/libraries/net/neoforged/neoforge/$NV
# Tests point these at stand-ins.
[ -n "$TFX_RUNTIMES" ] || TFX_RUNTIMES=/data/data/$DP/runtimes

save() {
  uid=$ME
  [ -z "$uid" ] && uid=$(stat -c %u $APP 2>/dev/null)
  mkdir -p $OUT $DL 2>/dev/null
  [ -n "$uid" ] && chown $uid:$uid $OUT 2>/dev/null
  chmod 755 $OUT 2>/dev/null
  for f in $OUT/$NAME $DL/$NAME; do
    echo "$1" > $f.tmp 2>/dev/null || continue
    chmod 644 $f.tmp
    case $f in $OUT/*) [ -n "$uid" ] && chown $uid:$uid $f.tmp ;; esac
    mv -f $f.tmp $f
  done
}

generated() {
  # Prints the generated jars that exist and aren't empty.
  for f in "$NFL/neoforge-$NV-client.jar" "$NFL/neoforge-$NV-universal.jar" \
      $MC/libraries/net/minecraft/client/*/client-*-srg.jar $MC/libraries/net/minecraft/client/*/client-*-extra.jar; do
    [ -s "$f" ] && echo "  ${f#$MC/libraries/}"
  done
}

repair() {
  echo "$(date '+%m-%d %T') NeoForge $NV repair for $DP (uid=$(id -u) $(cat /proc/self/attr/current 2>/dev/null))"
  case $NV in ''|*[!0-9.]*) echo "RESULT: \"$NV\" isn't a NeoForge version like 21.1.268."; return ;; esac
  if [ ! -d "$MC" ]; then
    echo "RESULT: DroidBridge's .minecraft folder isn't there ($MC). Open DroidBridge and create the instance first."
    return
  fi
  if [ ! -s "$JAR" ]; then
    echo "RESULT: the installer for NeoForge $NV isn't downloaded. Open ThorFixer and try again."
    return
  fi
  echo "generated jars before:"; generated
  # DroidBridge's Java: the newest runtime folder it has (NeoForge 21 needs Java 21).
  J=
  for r in $(ls -d $TFX_RUNTIMES/*/ 2>/dev/null | sort -r); do
    [ -f "${r}bin/java" ] && { J=${r%/}; case $J in *21*) break ;; esac; }
  done
  if [ -z "$J" ]; then
    echo "RESULT: couldn't find DroidBridge's Java in $TFX_RUNTIMES. Launch any instance in DroidBridge once so it unpacks Java, then try again."
    return
  fi
  L=$J/lib; [ -d $L/aarch64 ] && L=$L/aarch64
  S=$L/server; [ -d $S ] || S=$L
  NL=$(pm path $DP 2>/dev/null | head -n 1 | sed 's/^package://'); NL=${NL%/*}/lib/arm64
  echo "java: $J"
  chmod 755 $J/bin/java 2>/dev/null
  rm -rf $W; mkdir -p $W/tmp
  # The installer refuses a folder without a desktop launcher profile, and adds a version folder named
  # neoforge-<v>; DroidBridge uses its own, so both are removed afterwards if the installer made them.
  made_profile=; made_version=
  [ -f $MC/launcher_profiles.json ] || { echo '{"profiles":{}}' > $MC/launcher_profiles.json; made_profile=1; }
  [ -d $MC/versions/neoforge-$NV ] || made_version=1
  echo "running the NeoForge installer (this downloads a few files and can take several minutes)…"
  ( cd $W && HOME=$MC TMPDIR=$W/tmp JAVA_HOME=$J LD_LIBRARY_PATH=$S:$L/jli:$L:$NL \
      timeout 1800 $J/bin/java -Xmx1536m -Djava.awt.headless=true -Djava.io.tmpdir=$W/tmp \
      -Djava.home=$J -Duser.home=$MC -jar $JAR --install-client $MC ) > $W/installer.log 2>&1
  rc=$?
  echo "installer exit code: $rc"
  echo "--- installer log (last 25 lines)"
  grep -v "^  *at \|Downloading\|Checksum\|Considering\|  File exists" $W/installer.log | tail -n 25 | cut -c1-200
  cp $W/installer.log $OUT/neoforge_installer_$DP.log 2>/dev/null
  [ -n "$made_profile" ] && rm -f $MC/launcher_profiles.json $MC/launcher_profiles.json.bak 2>/dev/null
  [ -n "$made_version" ] && rm -rf $MC/versions/neoforge-$NV
  rm -rf $W
  echo "--- generated jars after:"; got=$(generated); echo "$got"
  echo "--- giving DroidBridge its files"
  own=$(sh $T/tfx_owner.sh "$DP" "$DU" "$ME" 2>&1)
  echo "$own" | grep -v "^  " | grep -v "^RESULT: "
  ores=$(echo "$own" | grep "^RESULT: " | tail -n 1 | sed 's/^RESULT: //')
  n=$(echo "$got" | grep -c -E "srg.jar|extra.jar|-client.jar|-universal.jar")
  if [ "$rc" = 0 ] && [ "$n" -ge 4 ]; then
    echo "RESULT: done. NeoForge $NV is fully installed ($n generated jars). Ownership: $ores"
  elif [ "$rc" = 0 ]; then
    echo "RESULT: the installer finished but only $n of 4 generated jars are there. Ownership: $ores"
  else
    echo "RESULT: the installer failed (exit code $rc); see its log above. Ownership: $ores"
  fi
}

save "$(date '+%m-%d %T') NeoForge $NV repair is running… check again in a few minutes.
RESULT: still running"
out=$(repair 2>&1)
echo "$out"
save "$out"
