#!/system/bin/sh
# Starts watch.sh, at most one at a time. KernelSU runs this at boot; action.sh and the PC installer
# run it too. The watcher gets its own session, so "watch.sh stop" can end it with all its children.
MODDIR=${0%/*}
STATE=/data/adb/regionguard
BB=/data/adb/ksu/bin/busybox
mkdir -p "$STATE" && chmod 0700 "$STATE" || exit 1
nohup "$BB" setsid "$BB" flock -n "$STATE/watch.lock" /system/bin/sh "$MODDIR/watch.sh" >/dev/null 2>&1 </dev/null &
