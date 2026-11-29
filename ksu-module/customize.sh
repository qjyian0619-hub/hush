#!/system/bin/sh
[ "$KSU" = true ] || abort "! This package requires KernelSU."
[ "$ARCH" = arm64 ] || abort "! This build requires arm64 Android."
[ "$API" -ge 28 ] || abort "! Android 9 or newer is required."
[ -f /data/adb/modules/zygisk_lsposed/module.prop ] || abort "! Install and enable LSPosed first."

ui_print "- Installing the backend app for user 0"
apk="$MODPATH/backend.apk"
size=$(stat -c %s "$apk" 2>/dev/null) && [ "$size" -gt 0 ] || abort "! The backend APK is missing."
# Package Manager reads the APK from a pipe, so the file needs no particular SELinux label.
output=$(cat "$apk" | /system/bin/pm install --user 0 -r -S "$size" 2>&1) || abort "! Backend install failed: $output"
rm -f "$apk"
# uninstall.sh disables the backend; a reinstall turns it back on.
/system/bin/pm enable --user 0 dev.local.regionguard >/dev/null 2>&1

set_perm_recursive "$MODPATH" 0 0 0755 0644
for script in action.sh bridge.sh service.sh uninstall.sh watch.sh; do set_perm "$MODPATH/$script" 0 0 0755; done

found=false
for loader in zygisksu rezygisk neozygisk; do [ -d "/data/adb/modules/$loader" ] && found=true; done
[ "$found" = true ] || ui_print "! No Zygisk loader found: a cold-started browser's first page will read the real time zone"

if [ "$KSU_HAS_HOT_INSTALL" = true ]; then
  MODULE_HOT_INSTALL_REQUEST=true
  MODULE_HOT_RUN_SCRIPT=service.sh
  ui_print "- Active now; the Zygisk part loads at the next reboot"
else
  ui_print "- Active after a reboot (or run scripts/install-ksu.ps1 from the PC to skip it)"
fi
ui_print "- Open hush from KernelSU (WebUI or action button)"
