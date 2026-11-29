#!/system/bin/sh
# Keeps the backend in step with the module switch in KernelSU, which creates "disable" when the module
# is switched off and "remove" when it is uninstalled. service.sh starts one watcher per boot.
#   watch.sh        sync now, then again whenever either flag appears or goes away
#   watch.sh stop   end the running watcher
MODDIR=${0%/*}
STATE=/data/adb/regionguard
BB=/data/adb/ksu/bin/busybox

if [ "$1" = stop ]; then
  pid=$(cat "$STATE/watch.pid" 2>/dev/null)
  case "$pid" in ''|*[!0-9]*) exit 0 ;; esac
  [ -r "/proc/$pid/cmdline" ] && tr '\0' ' ' <"/proc/$pid/cmdline" | grep -q 'regionguard/watch.sh' || exit 0
  # The watcher leads its own process group (service.sh starts it with setsid).
  kill -TERM -- "-$pid" 2>/dev/null || kill -TERM "$pid"
  exit 0
fi

exec >"$STATE/watch.log" 2>&1
cut -d ' ' -f 5 "/proc/$$/stat" >"$STATE/watch.pid"

# At boot the backend answers once the framework is up; until then, retry with a growing delay.
sync_state() {
  delay=2
  until /system/bin/sh "$MODDIR/bridge.sh" status >"$STATE/last-state.json"; do
    sleep "$delay"
    [ "$delay" -ge 32 ] || delay=$((delay * 2))
  done
}

{ echo start; exec "$BB" inotifyd - "$MODDIR:nmyd"; } | while read -r event _ name; do
  case "$event:$name" in start:|*:disable|*:remove) sync_state ;; esac
done
