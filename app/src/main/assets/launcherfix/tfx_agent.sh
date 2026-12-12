#!/system/bin/sh
# ThorFixer root helper. Installed once with the Thor's Run Script (sh tfx_agent.sh install), which also
# adds it to /data/boot_start.sh so AYN's pservice starts it as root after every boot.
# Jobs: the DroidBridge file fix, the NeoForge repair, and starting/stopping the RAM fix.
# It watches ThorFixer's own Android/data folder, which no other app can write to, for job files
# (job_<action>.args, lines of KEY=value), checks every value, then runs the matching ThorFixer script.
# The scripts come from that same folder (ThorFixer refreshes them before each job), so updates to
# ThorFixer reach the helper without another setup. It runs nothing else.
T=/data/local/tmp
SELF=$T/tfx_agent.sh
PID=$T/tfx_agent.pid
OWNER=$T/tfx_agent.uid            # ThorFixer's user id when the helper was set up
BOOT=/data/boot_start.sh
APPX=/data/media/0/Android/data/com.goob.ddhelper
X=$APPX/files/root

# Is this process id a running copy of the helper? A pid saved before a reboot can belong to any
# program afterwards, so the command line is checked too.
ours() { [ -n "$1" ] && [ "$1" != $$ ] && grep -q tfx_agent "/proc/$1/cmdline" 2>/dev/null; }

uninstall() {
  sed -i /tfx_agent.sh/d $BOOT 2>/dev/null
  old=$(cat $PID 2>/dev/null); ours "$old" && kill "$old" 2>/dev/null
  rm -f $PID $OWNER $SELF $X/agent_busy
  exit 0
}

if [ "$1" = install ]; then
  grep -q tfx_agent.sh $BOOT 2>/dev/null || printf '\nsh %s > /dev/null 2>&1 &\n' $SELF >> $BOOT
  case $2 in ''|*[!0-9]*) ;; *) echo "$2" > $OWNER ;; esac
fi
[ "$1" = uninstall ] && uninstall
# One copy at a time: a newer start (setup, or an update below) replaces the running one.
old=$(cat $PID 2>/dev/null)
if ours "$old"; then
  case $1 in install|restart) kill "$old" 2>/dev/null ;; *) exit 0 ;; esac
fi
echo $$ > $PID
rm -f $X/agent_busy 2>/dev/null    # left over if a job was cut short by a reboot

ok() { case $1 in ''|*[!A-Za-z0-9._-]*) return 1 ;; esac; return 0; }

# Gives a file in X to ThorFixer, so it can read and delete it.
give() {
  u=$(stat -c %u $APPX 2>/dev/null); g=$(stat -c %g $X 2>/dev/null)
  [ -n "$u" ] && chown "$u:${g:-$u}" "$1" 2>/dev/null; chmod 664 "$1" 2>/dev/null
}

# The RAM fix (AynRamScript), from the copies ThorFixer leaves in X/ramfiles.
RAMFILES="dropcache_body.sh ddh_ramfix.sh dropcache_tuning.sh dropcache.conf.tfx"
ram() {
  case $1 in
    start|boot)
      for s in $RAMFILES; do
        [ -s $X/ramfiles/$s ] || { echo "rejected ram: $s is missing"; return; }
        cp -f $X/ramfiles/$s $T/$s && chmod 644 $T/$s
      done
      [ $1 = boot ] && { grep -q ddh_ramfix.sh $BOOT 2>/dev/null || printf '\nsh %s > /dev/null 2>&1 &\n' $T/ddh_ramfix.sh >> $BOOT; }
      setsid sh $T/ddh_ramfix.sh < /dev/null > /dev/null 2>&1 &
      echo "ram $1" ;;
    unboot) sed -i /ddh_ramfix.sh/d $BOOT 2>/dev/null; echo "ram unboot" ;;
    stop)
      touch $T/dropcache_stop
      p=$(cat $T/dropcache.lock/pid 2>/dev/null); [ -n "$p" ] && kill -TERM "$p" 2>/dev/null
      echo "ram stop" ;;
    *) echo "rejected ram: unknown mode $1" ;;
  esac
}

job() {
  a=$1; f=$2
  NV=; DP=; DU=; ME=; IJ=; JA=; RM=
  while IFS='=' read -r k v; do
    [ -z "$k" ] && continue
    ok "$v" || { echo "rejected $a: bad value for $k"; return; }
    case $k in NV) NV=$v ;; DP) DP=$v ;; DU) DU=$v ;; ME) ME=$v ;; IJ) IJ=$v ;; JA) JA=$v ;; RM) RM=$v ;;
      *) echo "rejected $a: unknown key $k"; return ;; esac
  done < "$f"
  case $DP in ''|ca.dnamobile.droidbridge*) ;; *) echo "rejected $a: $DP isn't DroidBridge"; return ;; esac
  for s in tfx_owner.sh tfx_neoforge.sh; do
    [ -f $X/$s ] && cp -f $X/$s $T/$s && chmod 644 $T/$s
  done
  case $a in
    ping) ;;
    owner) [ -n "$DP" ] && sh $T/tfx_owner.sh "$DP" "$DU" "$ME" > /dev/null 2>&1 ;;
    ram) ram "$RM" ;;
    neoforge) [ -n "$DP" ] && sh $T/tfx_neoforge.sh "$NV" "$DP" "${DU:--}" "${ME:--}" "$IJ" "$JA" > /dev/null 2>&1 ;;
    *) echo "rejected $a: unknown action" ;;
  esac
}

while true; do
  for j in $X/job_*.args; do
    [ -f "$j" ] || continue
    # Only the ThorFixer it was set up for: if that app was uninstalled and another one now has its
    # package name (a new user id), the helper removes itself instead of taking its jobs.
    # (A helper set up before this check existed records the user id it sees at its first job.)
    want=$(cat $OWNER 2>/dev/null); have=$(stat -c %u $APPX 2>/dev/null)
    [ -z "$want" ] && [ -n "$have" ] && { echo "$have" > $OWNER; want=$have; }
    if [ -n "$want" ] && [ "$have" != "$want" ]; then
      rm -f "$j"; uninstall
    fi
    # ThorFixer's Remove root helper button.
    if [ "$j" = $X/job_uninstall.args ]; then
      rm -f "$j"; echo "uninstall $(date +%s) done removed" > $X/agent_last; give $X/agent_last; uninstall
    fi
    # A newer helper from ThorFixer replaces this one; the job waits for it.
    if [ -s $X/tfx_agent.sh ] && ! cmp -s $X/tfx_agent.sh $SELF; then
      cp -f $X/tfx_agent.sh $SELF && chmod 644 $SELF && exec sh $SELF restart
    fi
    a=${j##*/job_}; a=${a%.args}
    ok "$a" || { rm -f "$j"; continue; }
    cp -f "$j" $T/tfx_job.args && rm -f "$j" || continue
    echo "$a $(date +%s)" > $X/agent_busy; give $X/agent_busy
    out=$(job "$a" $T/tfx_job.args 2>&1)
    rm -f $T/tfx_job.args
    echo "$a $(date +%s) done $out" > $X/agent_last; give $X/agent_last
    rm -f $X/agent_busy
  done
  sleep 2
done
