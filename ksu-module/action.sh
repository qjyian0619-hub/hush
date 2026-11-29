#!/system/bin/sh
# The module's action button: make sure the watcher runs, then open the WebUI.
MODDIR=${0%/*}
sh "$MODDIR/service.sh"
exec /system/bin/am start --user 0 -n me.weishu.kernelsu/.ui.webui.WebUIActivity -d 'ksu://webui?id=regionguard'
