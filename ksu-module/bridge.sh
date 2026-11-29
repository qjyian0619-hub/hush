#!/system/bin/sh
# Root side of hush. The WebUI and watch.sh call it:
#   bridge.sh status                        sync the module state, print the state
#   bridge.sh save ZONE ENABLED BROWSERS    save the settings, sync, print the state
# The backend app cannot see KernelSU, so every call hands it the module switch and the kernel boot id.
# Hooked apps compare that id with their own, so a state written during an earlier boot never counts.
MODDIR=${0%/*}
STATE=/data/adb/regionguard
BB=/data/adb/ksu/bin/busybox
umask 077
mkdir -p "$STATE" || exit 1
if [ "$1" != --locked ]; then
  exec "$BB" flock -x "$STATE/control.lock" /system/bin/sh "$0" --locked "$@"
fi
shift

fail() { printf '{"ok":false,"error":"%s"}\n' "$1"; exit 1; }
processes() { ps -A -o NAME | awk -v app="$1" '$0 == app || index($0, app ":") == 1 { n++ } END { print n + 0 }'; }

module=true
if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ]; then module=false; fi
boot=$(cat /proc/sys/kernel/random/boot_id) || fail "Cannot read the kernel boot id."

backend() {
  method=$1
  shift
  for attempt in 1 2; do
    if result=$(/system/bin/content call --user 0 --uri content://dev.local.regionguard.control --method "$method" \
        --extra "module:b:$module" --extra "boot:s:$boot" "$@" 2>&1); then
      case "$result" in *'ok=true'*) return 0 ;; esac
    fi
    # A backend whose LSPosed connection failed exits after replying; the retry starts a new one.
    pid=$(printf '%s\n' "$result" | sed -n 's/.*restarting pid=\([0-9][0-9]*\).*/\1/p' | head -n 1)
    [ -n "$pid" ] || break
    for tick in 1 2 3 4 5 6 7 8 9 10; do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.1
    done
  done
  fail "The backend did not answer. Check that hush is enabled in LSPosed."
}

# Chrome and Edge renderers read the zone from the Zygisk part, which only trusts a line written during
# this boot. Their app zygotes keep the zone they started with, so a change ends them; the next
# renderer comes from a new zygote. Pages already open are not affected.
publish() {
  state=$(cat /data/user_de/0/dev.local.regionguard/files/ksu-state.json) || fail "Cannot read the backend state."
  zone=$(printf '%s' "$state" | sed -n 's/.*"browserZone":"\([^"]*\)".*/\1/p' | sed 's#\\/#/#g')
  previous=$(cat "$STATE/renderer-zone" 2>/dev/null)
  if [ -n "$zone" ]; then
    printf '%s %s\n' "$zone" "$(getprop ro.boottime.init)" >"$STATE/renderer-zone.tmp" \
      && mv -f "$STATE/renderer-zone.tmp" "$STATE/renderer-zone"
  else
    rm -f "$STATE/renderer-zone"
  fi
  if [ "$previous" != "$(cat "$STATE/renderer-zone" 2>/dev/null)" ]; then
    for zygote in com.android.chrome_zygote com.microsoft.emmx_zygote; do
      for pid in $(pidof "$zygote"); do kill "$pid" 2>/dev/null; done
    done
  fi
  # Apps that just became protected may be running unprotected. End their background processes so the
  # next start is protected; "am kill" leaves foreground and foreground-service processes alone.
  for app in $(printf '%s' "$state" | sed -n 's/.*"restart":\[\([^]]*\)\].*/\1/p' | tr ',' ' ' | tr -d '"'); do
    case "$app" in *[!A-Za-z0-9._]*) continue ;; esac
    before=$(processes "$app")
    [ "$before" -gt 0 ] || continue
    /system/bin/am kill --user 0 "$app"
    sleep 0.3
    echo "$(date '+%F %T') $app: $before processes before the restart, $(processes "$app") left" >&2
  done
  printf '%s\n' "$state"
}

case "$1" in
  status)
    backend status
    ;;
  save)
    case "$3:$4" in true:true|true:false|false:true|false:false) ;; *) fail "Invalid settings." ;; esac
    backend save --extra "zone:s:$2" --extra "enabled:b:$3" --extra "browsers:b:$4"
    ;;
  *) fail "Unknown command." ;;
esac
publish
