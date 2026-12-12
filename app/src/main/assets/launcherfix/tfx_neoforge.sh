#!/system/bin/sh
# ThorFixer NeoForge repair for DroidBridge Launcher. NeoForge's installer has to generate some jars
# on the device: the patched Minecraft client (libraries/net/minecraft/client/<mcp>/…-srg.jar and
# -extra.jar) and neoforge-<v>-client.jar. When DroidBridge's own installer run fails (Android can kill
# the Java process it starts), those jars never appear, every mod reports minecraft and neoforge as
# [MISSING], and the game stops at the early loading screen.
# This runs the official NeoForge installer as root, straight into DroidBridge's .minecraft, with the
# same Android build of Java 21 DroidBridge uses. ThorFixer downloads both into its own Android/data folder (the
# Thor's Run Script can't see inside other apps' private folders, so DroidBridge's own copy is out of reach)
# and this unpacks the Java into /data/local/tmp/tfx_jre21. Then it cleans up the extra files
# the installer leaves for the desktop launcher and runs tfx_owner.sh so DroidBridge owns everything.
# Usage: sh tfx_neoforge.sh <neoforge version> <droidbridge package> <droidbridge uid|-> <ThorFixer uid|->
#        <installer file> <java .tar.gz file>   (the files are names in ThorFixer's Android/data/…/files/root)
# Without arguments it reads them from /data/local/tmp/tfx_nf.args (NV= DP= DU= ME= IJ= JA=).
T=/data/local/tmp
if [ $# -eq 0 ] && [ -f $T/tfx_nf.args ]; then . $T/tfx_nf.args; else NV=$1; DP=$2; DU=$3; ME=$4; IJ=$5; JA=$6; fi
[ "$DU" = - ] && DU=; [ "$ME" = - ] && ME=
APP=/data/data/com.goob.ddhelper
OUT=$APP/files/launcherfix
DL=/data/media/0/Download/ThorFixer
# ThorFixer's own Android/data folder: its downloads, its root helper's jobs, and a copy of every report.
X=/data/media/0/Android/data/com.goob.ddhelper/files/root
NAME=neoforge_repair_$DP.txt
JAR=$X/$IJ
JZ=$X/$JA
J=$T/tfx_jre21
MC=/data/media/0/Android/data/$DP/files/.minecraft
W=$T/tfx_nf
NFL=$MC/libraries/net/neoforged/neoforge/$NV

save() {
  uid=$ME
  [ -z "$uid" ] && uid=$(stat -c %u /data/media/0/Android/data/com.goob.ddhelper 2>/dev/null)
  [ -z "$uid" ] && uid=$(stat -c %u $APP 2>/dev/null)
  mkdir -p $OUT $DL 2>/dev/null
  [ -n "$uid" ] && chown $uid:$uid $OUT 2>/dev/null
  chmod 755 $OUT 2>/dev/null
  xg=$(stat -c %g $X 2>/dev/null)
  for f in $OUT/$NAME $DL/$NAME $X/$NAME; do
    echo "$1" > $f.tmp 2>/dev/null || continue
    chmod 644 $f.tmp
    case $f in $OUT/*) [ -n "$uid" ] && chown $uid:$uid $f.tmp ;; $X/*) [ -n "$uid" ] && chown $uid:${xg:-$uid} $f.tmp ;; esac
    mv -f $f.tmp $f
  done
}

# The Minecraft+MCP version this NeoForge patches (for example 1.21.1-20240808.144430), from the
# installer's own profile, so only this version's patched client jars count.
MCP=$(unzip -p "$JAR" install_profile.json 2>/dev/null | tr -d ' \n' | grep -o '"MCP_VERSION":{"client":"[^"]*' | sed "s/.*\"//; s/'//g")
case $MCP in ''|*[!A-Za-z0-9._-]*) MCP='*' ;; esac

generated() {
  # Prints this version's generated jars that exist and aren't empty.
  for f in "$NFL/neoforge-$NV-client.jar" "$NFL/neoforge-$NV-universal.jar" \
      $MC/libraries/net/minecraft/client/$MCP/client-$MCP-srg.jar $MC/libraries/net/minecraft/client/$MCP/client-$MCP-extra.jar; do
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
  if [ -z "$IJ" ] || [ ! -s "$JAR" ]; then
    echo "RESULT: the NeoForge installer isn't in ThorFixer's folder ($IJ). Tap Repair NeoForge in ThorFixer again."
    return
  fi
  if [ -z "$JA" ] || [ ! -s "$JZ" ]; then
    echo "RESULT: Java isn't in ThorFixer's folder ($JA). Tap Repair NeoForge in ThorFixer again."
    return
  fi
  echo "Minecraft client version: ${MCP/\*/unknown}"
  echo "generated jars before:"; generated
  # Java is unpacked for this run and removed afterwards (about 135 MB).
  echo "unpacking Java from $JA…"
  rm -rf $J; mkdir -p $J
  if ! tar xzf "$JZ" -C $J; then
    rm -rf $J
    echo "RESULT: couldn't unpack $JA. Tap Repair NeoForge again to download it fresh."
    return
  fi
  chmod -R 755 $J/bin $J/lib/jspawnhelper $J/lib/jexec 2>/dev/null
  L=$J/lib
  # On arm64 Android tags heap pointers in programs started from a shell, and OpenJDK aborts on them
  # (exit 134/135). DroidBridge preloads its libdisable_heap_tagging.so into its installer to turn that off;
  # ThorFixer copies it from the installed launcher, and this does the same.
  NT=
  if [ -s $X/libdisable_heap_tagging.so ]; then
    cp -f $X/libdisable_heap_tagging.so $J/lib/libdisable_heap_tagging.so && chmod 755 $J/lib/libdisable_heap_tagging.so \
      && NT=$J/lib/libdisable_heap_tagging.so
  fi
  if [ -n "$NT" ]; then echo "heap tagging: turned off with DroidBridge's preload library"
  else echo "heap tagging: no preload library (fine on x86_64; arm64 Java may crash)"; fi
  echo "java: $J ($(grep JAVA_RUNTIME_VERSION $J/release 2>/dev/null | cut -d'"' -f2))"
  rm -rf $W; mkdir -p $W/tmp
  # The installer refuses a folder without a desktop launcher profile, and adds a version folder named
  # neoforge-<v>; DroidBridge uses its own, so both are removed afterwards if the installer made them.
  made_profile=; made_version=
  [ -f $MC/launcher_profiles.json ] || { echo '{"profiles":{}}' > $MC/launcher_profiles.json; made_profile=1; }
  [ -d $MC/versions/neoforge-$NV ] || made_version=1
  echo "running the NeoForge installer (this downloads a few files and can take several minutes)…"
  run() {
    ( cd $W && HOME=$MC TMPDIR=$W/tmp JAVA_HOME=$J LD_LIBRARY_PATH=$L/server:$L/jli:$L LD_PRELOAD=$NT \
        timeout 1800 $1 $J/bin/java -Xmx1536m -Djava.awt.headless=true -Djava.io.tmpdir=$W/tmp \
        -Djava.home=$J -Duser.home=$MC -jar "$JAR" --install-client $MC ) >> $W/installer.log 2>&1
  }
  run; rc=$?
  # If Android won't start the binary directly, start it through its own linker, as DroidBridge does.
  if [ "$rc" = 126 ] || [ "$rc" = 127 ]; then
    echo "java wouldn't start directly ($rc); retrying through the system linker"
    run /system/bin/linker64; rc=$?
  fi
  echo "installer exit code: $rc"
  echo "--- installer log (last 25 lines)"
  grep -v -E "^[[:space:]]+at |Downloading|Checksum|Considering|File exists|^  [^ ]+\.class$|^  [^ ]+/$" $W/installer.log | tail -n 25 | cut -c1-200
  cp $W/installer.log $OUT/neoforge_installer_$DP.log 2>/dev/null
  cp $W/installer.log $X/neoforge_installer_$DP.log 2>/dev/null && chmod 644 $X/neoforge_installer_$DP.log
  [ -n "$made_profile" ] && rm -f $MC/launcher_profiles.json $MC/launcher_profiles.json.bak 2>/dev/null
  [ -n "$made_version" ] && rm -rf $MC/versions/neoforge-$NV
  rm -rf $W $J
  echo "--- generated jars after:"; got=$(generated); echo "$got"
  echo "--- giving DroidBridge its files"
  own=$(sh $T/tfx_owner.sh "$DP" "$DU" "$ME" 2>&1)
  echo "$own" | grep -v "^  " | grep -v "^RESULT: "
  ores=$(echo "$own" | grep "^RESULT: " | tail -n 1 | sed 's/^RESULT: //')
  n=$(echo "$got" | grep -c -E "srg.jar|extra.jar|-client.jar|-universal.jar")
  [ "$MCP" = '*' ] && [ "$n" -gt 4 ] && n=4
  if [ "$rc" = 0 ] && [ "$n" -ge 4 ]; then
    echo "RESULT: done. NeoForge $NV is fully installed ($n generated jars). Ownership: $ores"
  elif [ "$rc" = 0 ]; then
    echo "RESULT: the installer finished but only $n of 4 generated jars are there. Ownership: $ores"
  elif [ -z "$NT" ] && { [ "$rc" = 134 ] || [ "$rc" = 135 ] || [ "$rc" = 139 ]; }; then
    echo "RESULT: Java crashed (exit code $rc) because DroidBridge's heap-tagging library wasn't found. Update DroidBridge and try again. Ownership: $ores"
  else
    echo "RESULT: the installer failed (exit code $rc); see its log above. Ownership: $ores"
  fi
}

# One run at a time: two would share the work folder and the unpacked Java.
LK=$T/tfx_nf.lock
if ! mkdir $LK 2>/dev/null; then
  op=$(cat $LK/pid 2>/dev/null)
  if [ -n "$op" ] && grep -q tfx_neoforge "/proc/$op/cmdline" 2>/dev/null; then
    echo "RESULT: a NeoForge repair is already running (pid $op). Wait for it to finish."
    exit 0
  fi
  rm -rf $LK; mkdir $LK
fi
echo $$ > $LK/pid
trap 'rm -rf $LK' EXIT

save "$(date '+%m-%d %T') NeoForge $NV repair is running… check again in a few minutes.
RESULT: still running"
out=$(repair 2>&1)
echo "$out"
save "$out"
