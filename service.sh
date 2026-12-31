#!/system/bin/sh
MODDIR=${0%/*}
while [ "$(getprop sys.boot_completed)" != 1 ]; do
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    sleep 2
done
previous=$(cat "$MODDIR/watch.pid" 2>/dev/null)
if [ -n "$previous" ] && [ -r "/proc/$previous/cmdline" ] && tr '\0' ' ' < "/proc/$previous/cmdline" | grep -Fq "$MODDIR/watch.sh"; then exit 0; fi
rmdir "$MODDIR/.apply-lock" 2>/dev/null
for attempt in 1 2 3; do
    sh "$MODDIR/control.sh" start >> "$MODDIR/service.log" 2>&1 && break
    [ "$(cat "$MODDIR/status.txt" 2>/dev/null)" = 'International app not installed' ] || break
    sleep 2
done
sh "$MODDIR/watch.sh" </dev/null >> "$MODDIR/service.log" 2>&1 &
