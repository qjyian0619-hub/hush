#!/system/bin/sh
# Run by install-ksu.ps1 after `ksud module install`: swaps the staged module in without a reboot.
# Only the Zygisk part has to wait for the next boot.
STAGE=/data/adb/modules_update/regionguard
LIVE=/data/adb/modules/regionguard
STATE=/data/adb/regionguard
BB=/data/adb/ksu/bin/busybox
fail() { echo "hush activation failed: $1" >&2; exit 1; }
is_module() { [ -d "$1" ] && [ ! -L "$1" ] && grep -qx 'id=regionguard' "$1/module.prop"; }

# A KernelSU with hot install has already put the new module in place.
new=$STAGE
is_module "$new" || new=$LIVE
is_module "$new" || fail "hush is not installed"
for boot_only in system system.prop post-fs-data.sh sepolicy.rule; do
  [ ! -e "$new/$boot_only" ] || fail "the module needs a reboot ($boot_only)"
done
mkdir -p "$STATE" && chmod 0700 "$STATE" || fail "cannot create $STATE"

# The new watch.sh also stops a watcher of an older version; wait until it has let go of the lock.
sh "$new/watch.sh" stop
for tick in 1 2 3 4 5 6 7 8 9 10; do
  "$BB" flock -n "$STATE/watch.lock" true && break
  [ "$tick" -lt 10 ] || fail "the old watcher did not stop"
  sleep 0.5
done

if [ "$new" = "$STAGE" ]; then
  if [ -e "$LIVE" ]; then
    is_module "$LIVE" || fail "unexpected directory at $LIVE"
    retired="$STATE/retired-module"
    rm -rf "$retired" && mv "$LIVE" "$retired" || fail "cannot move the old module aside"
    mv "$STAGE" "$LIVE" || { mv "$retired" "$LIVE"; fail "cannot activate the staged module"; }
    rm -rf "$retired"
  else
    mv "$STAGE" "$LIVE" || fail "cannot activate the staged module"
  fi
fi
rm -f "$LIVE/update"
rm -rf "$STATE"/previous-module-*

sh "$LIVE/service.sh" || fail "cannot start the watcher"
sh "$LIVE/bridge.sh" status || fail "the backend did not answer"
echo
echo "hush is active. No reboot was done; the Zygisk part loads at the next boot."
