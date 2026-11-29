#!/system/bin/sh
# KernelSU runs this when it removes the module. The "remove" flag is set, so the status call turns
# protection off. The backend app is disabled rather than uninstalled, so a reinstall keeps its settings.
MODDIR=${0%/*}
sh "$MODDIR/bridge.sh" status >/dev/null 2>&1
sh "$MODDIR/watch.sh" stop
/system/bin/pm disable-user --user 0 dev.local.regionguard >/dev/null 2>&1
rm -rf /data/adb/regionguard
