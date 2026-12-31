#!/system/bin/sh
MODDIR=${0%/*}
previous=$(cat "$MODDIR/watch.pid" 2>/dev/null)
if [ -n "$previous" ] && [ -r "/proc/$previous/cmdline" ] && tr '\0' ' ' < "/proc/$previous/cmdline" | grep -Fq "$MODDIR/watch.sh"; then
    kill "$previous"
    sleep 1
    if [ -r "/proc/$previous/cmdline" ] && tr '\0' ' ' < "/proc/$previous/cmdline" | grep -Fq "$MODDIR/watch.sh"; then kill -9 "$previous"; fi
fi
sh "$MODDIR/control.sh" stop
